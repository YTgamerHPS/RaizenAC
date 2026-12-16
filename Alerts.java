package com.raizen.ac;

import com.raizen.ac.Cfg.CheckCfg;
import com.raizen.ac.Model.Mode;
import com.raizen.ac.Model.Risk;
import com.raizen.ac.Model.VlState;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** Staff alerts. Message templates live in messages.yml (MiniMessage format). */
final class Alerts {
    private static final MiniMessage MM = MiniMessage.miniMessage();
    private final RaizenAC pl;
    final Set<UUID> off = ConcurrentHashMap.newKeySet();
    private final Discord discord;

    Alerts(RaizenAC pl) {
        this.pl = pl;
        this.discord = new Discord(pl);
    }

    Component mm(String s) { return MM.deserialize(s); }

    /** Replaces %prefix% and key/value placeholders. Values are escaped so player data cannot inject tags. */
    String fill(String tpl, String... kv) {
        String out = tpl.replace("%prefix%", pl.cfg.prefix());
        for (int i = 0; i + 1 < kv.length; i += 2) out = out.replace(kv[i], MM.escapeTags(kv[i + 1]));
        return out;
    }

    void broadcast(String perm, Component c) {
        for (Player s : Bukkit.getOnlinePlayers()) {
            if (s.hasPermission(perm) && !off.contains(s.getUniqueId())) s.sendMessage(c);
        }
        if (pl.cfg.main.getBoolean("general.console-alerts", true)) Bukkit.getConsoleSender().sendMessage(c);
    }

    /** Toggles alerts for one staff member; returns the new state. */
    boolean toggle(Player p) {
        if (off.remove(p.getUniqueId())) return true;
        off.add(p.getUniqueId());
        return false;
    }

    static String riskOf(VlState s, CheckCfg cc) {
        double r = s.vl / Math.max(1.0, cc.punishAt);
        return (r < 0.35 ? Risk.LOW : r < 0.8 ? Risk.MEDIUM : Risk.HIGH).name();
    }

    void cheat(Player p, CheckCfg cc, Mode mode, VlState s, String ev) {
        if (!pl.cfg.main.getBoolean("alerts.cheat.enabled", true)) return;
        String action = switch (mode) {
            case DISABLED -> "None";
            case LOG_ONLY -> "Logging";
            case ALERT_ONLY -> "Alert only";
            case MONITOR -> "Monitoring";
            case MITIGATE -> "Mitigating";
            case PUNISH -> "Punishing";
        };
        String risk = riskOf(s, cc);
        String text = fill(pl.cfg.msg("alert-cheat"),
                "%player%", p.getName(), "%check%", cc.name, "%risk%", risk, "%evidence%", ev, "%action%", action,
                "%vl%", String.format(Locale.ROOT, "%.1f", s.vl), "%confidence%", String.format(Locale.ROOT, "%.0f%%", s.conf * 100),
                "%ping%", String.valueOf(p.getPing()), "%tps%", String.format(Locale.ROOT, "%.1f", Env.tps()), "%mode%", mode.name());
        broadcast("raizenac.alerts.violations", mm(text));
        if (pl.cfg.main.getBoolean("discord.send-cheat", true)) {
            discord.send("Detection: " + cc.name, "Player: " + p.getName() + "\nRisk: " + risk + "\nEvidence: " + ev
                    + "\nVL: " + String.format(Locale.ROOT, "%.1f", s.vl) + " | Action: " + action, risk.equals("HIGH") ? 0xE74C3C : 0xF1C40F);
        }
    }

    void join(Player p, Client.Profile pr) {
        if (!pl.cfg.main.getBoolean("alerts.join.enabled", true)) return;
        StringBuilder sig = new StringBuilder();
        for (Client.Signal s : pr.signals) {
            if (s.kind().equals("SUSPICIOUS")) { if (sig.length() > 0) sig.append("; "); sig.append(s.text()); }
        }
        if (sig.length() == 0) sig.append("none");
        String action = pr.risk == Risk.HIGH ? "Monitoring (no automatic punishment)" : "Logged";
        String text = fill(pl.cfg.msg("alert-join"), "%player%", p.getName(), "%brand%", pr.brand == null ? "unknown" : pr.brand,
                "%risk%", pr.risk.name(), "%score%", String.valueOf(pr.score), "%signals%", sig.toString(),
                "%version%", pr.version == null ? "unknown" : pr.version, "%action%", action);
        broadcast("raizenac.alerts.join", mm(text));
        if (pl.cfg.main.getBoolean("discord.send-join", true)) {
            discord.send("Join check: " + p.getName(), "Risk: " + pr.risk + " (score " + pr.score + ")\nBrand: " + pr.brand
                    + "\nSignals: " + sig, pr.risk == Risk.HIGH ? 0xE74C3C : 0x3498DB);
        }
    }

    void punish(Player p, String check, String reason, String actions) {
        String text = fill(pl.cfg.msg("alert-punish"), "%player%", p.getName(), "%check%", check, "%reason%", reason, "%actions%", actions);
        broadcast("raizenac.alerts.violations", mm(text));
        if (pl.cfg.main.getBoolean("discord.send-punish", true)) discord.send("Punishment: " + p.getName(), check + "\n" + reason + "\nActions: " + actions, 0x9B59B6);
    }

    void stop() { discord.stop(); }

    /** Webhook sender: a single worker thread, a bounded queue and a minimum delay between messages. */
    static final class Discord {
        private final RaizenAC pl;
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        private final ExecutorService ex = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "RaizenAC-Discord"); t.setDaemon(true); return t; });
        private final AtomicInteger pending = new AtomicInteger();

        Discord(RaizenAC pl) { this.pl = pl; }

        private static String esc(String s) {
            StringBuilder b = new StringBuilder();
            for (char c : s.toCharArray()) {
                switch (c) {
                    case '"' -> b.append("\\\"");
                    case '\\' -> b.append("\\\\");
                    case '\n' -> b.append("\\n");
                    case '\r' -> { }
                    case '\t' -> b.append(' ');
                    default -> { if (c >= 0x20) b.append(c); }
                }
            }
            return b.toString();
        }

        void send(String title, String text, int color) {
            if (!pl.cfg.main.getBoolean("discord.enabled", false)) return;
            String url = pl.cfg.main.getString("discord.webhook-url", "");
            if (url.isBlank() || !url.startsWith("https://")) return;
            if (pending.get() >= pl.cfg.main.getInt("discord.max-queue", 50)) return; // drop instead of growing without limit
            final String user = pl.cfg.main.getString("discord.username", "RaizenAC");
            final long gap = pl.cfg.main.getLong("discord.min-interval-ms", 1000);
            final String json = "{\"username\":\"" + esc(user) + "\",\"embeds\":[{\"title\":\"" + esc(title)
                    + "\",\"description\":\"" + esc(text) + "\",\"color\":" + color + "}]}";
            pending.incrementAndGet();
            ex.execute(() -> {
                try {
                    HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(8))
                            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build();
                    HttpResponse<Void> r = http.send(req, HttpResponse.BodyHandlers.discarding());
                    if (r.statusCode() >= 300) pl.getLogger().warning("Discord webhook returned HTTP " + r.statusCode());
                    Thread.sleep(gap);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    pl.getLogger().warning("Discord webhook failed: " + e.getMessage());
                } finally {
                    pending.decrementAndGet();
                }
            });
        }

        void stop() { ex.shutdownNow(); }
    }
}
