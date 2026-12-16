package com.raizen.ac;

import com.raizen.ac.Model.PlayerData;
import com.raizen.ac.Model.Risk;
import java.net.InetSocketAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

/**
 * Join-time analysis. Strictly separates:
 *  - VERIFIED signals: facts the server really received (brand string, channels, protocol version, ping).
 *  - SUSPICIOUS signals: weak, spoofable hints with a weight. They only raise a risk level and NEVER cause punishment.
 * Confirmed gameplay violations come from the checks, not from here.
 */
final class Client {
    record Signal(String kind, String id, int weight, String text) {}

    static final class Profile {
        String brand;
        String version;
        String channels = "";
        int ping;
        int score;
        Risk risk = Risk.LOW;
        long time;
        int analyses;
        final List<Signal> signals = new ArrayList<>();
    }

    private final RaizenAC pl;
    final Map<UUID, Profile> profiles = new ConcurrentHashMap<>();
    private final Map<String, ArrayDeque<Long>> ipJoins = new HashMap<>();

    Client(RaizenAC pl) { this.pl = pl; }

    /** Counts recent joins from the same address (bot / reconnect-spam signal). Main thread only. */
    void noteJoin(Player p, PlayerData d) {
        InetSocketAddress a = p.getAddress();
        if (a == null || a.getAddress() == null) return;
        String ip = a.getAddress().getHostAddress();
        long now = System.currentTimeMillis();
        long window = pl.cfg.client.getLong("connection.rapid-rejoin.window-seconds", 60) * 1000L;
        if (ipJoins.size() > 2000) ipJoins.clear(); // hard cap: no unbounded growth
        ArrayDeque<Long> q = ipJoins.computeIfAbsent(ip, k -> new ArrayDeque<>());
        while (!q.isEmpty() && now - q.peekFirst() > window) q.pollFirst();
        q.addLast(now);
        d.rejoins = q.size();
    }

    void remove(UUID u) { profiles.remove(u); }

    /** Runs the analysis. first=true on the automatic join check, false for manual rechecks. */
    Profile analyze(Player p, PlayerData d, boolean first) {
        Profile pr = new Profile();
        pr.time = System.currentTimeMillis();
        pr.ping = p.getPing();
        pr.version = d.clientVer;
        Profile old = profiles.get(p.getUniqueId());
        pr.analyses = old == null ? 1 : old.analyses + 1;

        if (d.bedrock) {
            pr.brand = "Bedrock (Geyser/Floodgate)";
            pr.signals.add(new Signal("VERIFIED", "bedrock", 0, "Bedrock player via Geyser/Floodgate: Java client checks skipped"));
            profiles.put(p.getUniqueId(), pr);
            return pr;
        }

        ConfigurationSection c = pl.cfg.client;
        String brand = p.getClientBrandName();
        pr.brand = brand;
        pr.signals.add(new Signal("VERIFIED", "brand", 0, "Client brand (client-reported, can be spoofed): " + (brand == null ? "not received" : brand)));
        pr.signals.add(new Signal("VERIFIED", "version", 0, "Client version (from protocol): " + (pr.version == null ? "not available yet" : pr.version)));
        pr.signals.add(new Signal("VERIFIED", "ping", 0, "Ping at check time: " + pr.ping + " ms"));

        // ---- brand ----
        if (brand == null || brand.isBlank()) {
            add(pr, c, "missing-brand", "brand.missing-weight", 25, "No client brand received (vanilla clients always send one)");
        } else {
            String lower = brand.toLowerCase(Locale.ROOT);
            if (lower.equals("illegal")) add(pr, c, "illegal-brand", "brand.illegal-weight", 30, "Server rejected the brand packet as malformed");
            if (brand.length() > c.getInt("brand.max-length", 64)) add(pr, c, "long-brand", "brand.long-weight", 15, "Unusually long brand string (" + brand.length() + " chars)");
            for (char ch : brand.toCharArray()) {
                if (ch < 0x20 || ch == 0x7f) { add(pr, c, "control-chars", "brand.control-chars-weight", 25, "Brand contains control characters"); break; }
            }
            for (String known : c.getStringList("brand.known-clients")) {
                if (lower.contains(known.toLowerCase(Locale.ROOT))) {
                    pr.signals.add(new Signal("VERIFIED", "known-brand", 0, "Recognised brand family: " + known + " (informational, not a verdict)"));
                    break;
                }
            }
            for (String pat : c.getStringList("brand.suspicious-patterns")) {
                try {
                    if (Pattern.compile(pat, Pattern.CASE_INSENSITIVE).matcher(brand).find()) {
                        add(pr, c, "brand-pattern", "brand.suspicious-weight", 35, "Brand matches unverified pattern '" + pat + "' (names can be faked)");
                    }
                } catch (RuntimeException ex) {
                    pl.getLogger().warning("Invalid regex in client.yml brand.suspicious-patterns: " + pat);
                }
            }
        }

        // ---- plugin channels ----
        Set<String> ch = p.getListeningPluginChannels();
        pr.channels = String.join(", ", ch);
        if (!ch.isEmpty()) pr.signals.add(new Signal("VERIFIED", "channels", 0, "Registered plugin channels: " + pr.channels));
        int maxCh = c.getInt("channels.max-count", 12);
        if (ch.size() > maxCh) add(pr, c, "many-channels", "channels.many-weight", 10, ch.size() + " plugin channels registered (limit " + maxCh + ")");
        for (String cp : c.getStringList("channels.suspicious-patterns")) {
            try {
                Pattern pt = Pattern.compile(cp, Pattern.CASE_INSENSITIVE);
                for (String x : ch) {
                    if (pt.matcher(x).find()) { add(pr, c, "channel-pattern", "channels.pattern-weight", 20, "Channel '" + x + "' matches unverified pattern"); break; }
                }
            } catch (RuntimeException ex) {
                pl.getLogger().warning("Invalid regex in client.yml channels.suspicious-patterns: " + cp);
            }
        }

        // ---- protocol / connection ----
        if (pr.version != null) {
            for (String legacy : c.getStringList("protocol.legacy-versions")) {
                if (pr.version.equalsIgnoreCase(legacy)) add(pr, c, "legacy-protocol", "protocol.legacy-weight", 5, "Legacy client version " + pr.version + " (usually via ViaVersion; not proof of anything)");
            }
        }
        int rj = c.getInt("connection.rapid-rejoin.count", 5);
        if (d.rejoins >= rj) add(pr, c, "rapid-rejoin", "connection.rapid-rejoin.weight", 15, d.rejoins + " joins from the same address in the last window");
        if (pr.ping > c.getInt("connection.high-ping-ms", 800)) add(pr, c, "high-ping", "connection.high-ping-weight", 5, "Very high ping at join (" + pr.ping + " ms)");

        // ---- risk ----
        int medium = c.getInt("risk.medium-at", 30), high = c.getInt("risk.high-at", 60);
        pr.risk = pr.score >= high ? Risk.HIGH : pr.score >= medium ? Risk.MEDIUM : Risk.LOW;
        profiles.put(p.getUniqueId(), pr);

        StringBuilder sb = new StringBuilder();
        for (Signal s : pr.signals) if (s.kind().equals("SUSPICIOUS")) sb.append(s.id()).append(' ');
        pl.store.profile(p.getUniqueId(), p.getName(), pr.brand, pr.risk.name(), pr.score, sb.toString().trim(), first ? 1 : 0);

        Risk min = Risk.parse(pl.cfg.main.getString("alerts.join.min-risk", "MEDIUM"), Risk.MEDIUM);
        if (first && (pr.risk.ordinal() >= min.ordinal() || pl.cfg.main.getBoolean("alerts.join.alert-all", false))) pl.alerts.join(p, pr);
        return pr;
    }

    private void add(Profile pr, ConfigurationSection c, String id, String weightKey, int def, String text) {
        int w = c.getInt(weightKey, def);
        pr.score += w;
        pr.signals.add(new Signal("SUSPICIOUS", id, w, text + " [+" + w + "]"));
    }

    /** Schedules the automatic join analysis (and an optional follow-up) after the brand packet had time to arrive. */
    void scheduleJoin(Player p) {
        long delay = pl.cfg.client.getLong("analysis-delay-ticks", 40);
        long follow = pl.cfg.client.getLong("followup-delay-ticks", 200);
        Bukkit.getScheduler().runTaskLater(pl, () -> {
            PlayerData d = pl.data(p);
            if (p.isOnline() && d != null) analyze(p, d, true);
        }, delay);
        if (follow > 0) {
            Bukkit.getScheduler().runTaskLater(pl, () -> {
                PlayerData d = pl.data(p);
                if (!p.isOnline() || d == null) return;
                Profile before = profiles.get(p.getUniqueId());
                Profile now = analyze(p, d, false);
                if (before != null && now.risk.ordinal() > before.risk.ordinal()) pl.alerts.join(p, now);
            }, follow);
        }
    }
}
