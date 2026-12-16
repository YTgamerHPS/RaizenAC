package com.raizen.ac;

import com.raizen.ac.Model.Mode;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Loads every yml file, builds per-check settings and keeps runtime data (exempt/trusted/overrides). */
final class Cfg {
    private final RaizenAC pl;
    private final File dataFile;
    YamlConfiguration main, msgs, client, data;
    private volatile Map<String, CheckCfg> checks = new LinkedHashMap<>();
    private final Set<UUID> exempt = ConcurrentHashMap.newKeySet();
    private final Set<UUID> trusted = ConcurrentHashMap.newKeySet();

    long gTp = 2000, gVel = 3000, gDmg = 1500, gGlide = 3000, gRip = 3000, gVeh = 2000, gResp = 3000,
            gWorld = 3000, gGm = 2000, gFlight = 2000, gJoin = 3000, gEffect = 1000;
    double minTps = 18.0;
    int maxPing = 450;

    Cfg(RaizenAC pl) {
        this.pl = pl;
        this.dataFile = new File(pl.getDataFolder(), "data.yml");
    }

    private YamlConfiguration yaml(String name) {
        File f = new File(pl.getDataFolder(), name);
        if (!f.exists()) pl.saveResource(name, false);
        return YamlConfiguration.loadConfiguration(f);
    }

    /** Safe to call at any time on the main thread; the new check map replaces the old one atomically. */
    void load() {
        pl.getDataFolder().mkdirs();
        main = yaml("config.yml");
        msgs = yaml("messages.yml");
        client = yaml("client.yml");
        data = YamlConfiguration.loadConfiguration(dataFile);

        ConfigurationSection g = main.getConfigurationSection("grace");
        if (g != null) {
            gTp = g.getLong("teleport", gTp); gVel = g.getLong("velocity", gVel); gDmg = g.getLong("damage", gDmg);
            gGlide = g.getLong("glide", gGlide); gRip = g.getLong("riptide", gRip); gVeh = g.getLong("vehicle", gVeh);
            gResp = g.getLong("respawn", gResp); gWorld = g.getLong("world-change", gWorld);
            gGm = g.getLong("gamemode", gGm); gFlight = g.getLong("flight-toggle", gFlight);
            gJoin = g.getLong("join", gJoin); gEffect = g.getLong("potion-effect", gEffect);
        }
        minTps = main.getDouble("general.health.min-tps", 18.0);
        maxPing = main.getInt("general.health.max-ping", 450);

        exempt.clear();
        trusted.clear();
        for (String s : data.getStringList("exempt")) { try { exempt.add(UUID.fromString(s)); } catch (IllegalArgumentException ignored) { } }
        for (String s : data.getStringList("trusted")) { try { trusted.add(UUID.fromString(s)); } catch (IllegalArgumentException ignored) { } }

        Map<String, CheckCfg> m = new LinkedHashMap<>();
        String[][] files = {{"checks.yml", "world"}, {"combat.yml", "combat"}, {"movement.yml", "movement"}, {"packets.yml", "packets"}};
        for (String[] f : files) {
            YamlConfiguration y = yaml(f[0]);
            ConfigurationSection defs = y.getConfigurationSection("defaults");
            ConfigurationSection sec = y.getConfigurationSection("checks");
            if (sec == null) continue;
            for (String name : sec.getKeys(false)) {
                ConfigurationSection cs = sec.getConfigurationSection(name);
                if (cs != null) m.put(name, new CheckCfg(name, f[1], cs, defs));
            }
        }
        ConfigurationSection ov = data.getConfigurationSection("overrides");
        if (ov != null) {
            for (String n : ov.getKeys(false)) {
                CheckCfg c = m.get(n);
                if (c != null && ov.contains(n + ".mode")) c.mode = Mode.parse(ov.getString(n + ".mode"), c.mode);
            }
        }
        checks = m;
        pl.maxQueue = main.getInt("performance.max-queue-per-player", 400);
    }

    CheckCfg check(String name) { return checks.get(name); }
    Collection<CheckCfg> all() { return checks.values(); }

    /** Effective mode for a world (per-world overrides in config.yml, section "worlds"). */
    Mode modeIn(CheckCfg c, String world) {
        if (main.getStringList("disabled-worlds").contains(world)) return Mode.DISABLED;
        ConfigurationSection w = main.getConfigurationSection("worlds." + world);
        if (w != null) {
            if (w.getStringList("disabled-checks").contains(c.name)) return Mode.DISABLED;
            String o = w.getString("modes." + c.name);
            if (o != null) return Mode.parse(o, c.mode);
        }
        return c.mode;
    }

    String prefix() { return main.getString("general.prefix", "<gray>[RaizenAC] "); }

    String msg(String key) {
        if (msgs.isList(key)) return String.join("\n", msgs.getStringList(key));
        return msgs.getString(key, "<red>Missing message: " + key);
    }

    boolean exempt(UUID u) { return exempt.contains(u); }
    boolean trusted(UUID u) { return trusted.contains(u); }
    Set<UUID> exemptSet() { return exempt; }
    Set<UUID> trustedSet() { return trusted; }

    void setExempt(UUID u, boolean on) { if (on) exempt.add(u); else exempt.remove(u); saveData(); }
    void setTrusted(UUID u, boolean on) { if (on) trusted.add(u); else trusted.remove(u); saveData(); }

    /** Runtime change from /raizenac check mode|enable|disable. Stored in data.yml, never edits your yml files. */
    void setMode(String check, Mode m) {
        CheckCfg c = checks.get(check);
        if (c == null) return;
        c.mode = m;
        data.set("overrides." + check + ".mode", m == c.baseMode ? null : m.name());
        saveData();
    }

    /** Snapshot on the main thread, write on an async thread so the tick never waits for disk. */
    void saveData() {
        List<String> e = new ArrayList<>(); for (UUID u : exempt) e.add(u.toString());
        List<String> t = new ArrayList<>(); for (UUID u : trusted) t.add(u.toString());
        data.set("exempt", e);
        data.set("trusted", t);
        final String text = data.saveToString();
        Bukkit.getScheduler().runTaskAsynchronously(pl, () -> {
            try { Files.writeString(dataFile.toPath(), text); }
            catch (IOException ex) { pl.getLogger().warning("Could not save data.yml: " + ex.getMessage()); }
        });
    }

    /** Settings of one check. Values fall back: check section -> file "defaults" -> built-in default. */
    static final class CheckCfg {
        final String name, category, description;
        volatile Mode mode;
        final Mode baseMode;
        final double punishAt, mitigateAt, decayPerMin, minConf;
        final int minFlags, windowSec, punishCooldown, alertCooldown;
        final List<String> actions;
        final Set<String> offWorlds = new HashSet<>();
        final ConfigurationSection params;

        CheckCfg(String name, String cat, ConfigurationSection s, ConfigurationSection d) {
            this.name = name;
            this.category = cat;
            this.description = s.getString("description", "");
            this.baseMode = Mode.parse(str(s, d, "mode", "ALERT_ONLY"), Mode.ALERT_ONLY);
            this.mode = baseMode;
            this.punishAt = num(s, d, "punish-threshold", 20);
            this.mitigateAt = num(s, d, "mitigate-threshold", 3);
            this.decayPerMin = num(s, d, "decay-per-minute", 3);
            this.minConf = num(s, d, "min-confidence", 0.6);
            this.minFlags = (int) num(s, d, "min-flags", 5);
            this.windowSec = (int) num(s, d, "flag-window-seconds", 60);
            this.punishCooldown = (int) num(s, d, "punish-cooldown-seconds", 120);
            this.alertCooldown = (int) num(s, d, "alert-cooldown-seconds", 4);
            if (s.contains("actions")) this.actions = s.getStringList("actions");
            else if (d != null && d.contains("actions")) this.actions = d.getStringList("actions");
            else this.actions = List.of("WARN");
            this.offWorlds.addAll(s.getStringList("disabled-worlds"));
            this.params = s.getConfigurationSection("params");
        }

        private static double num(ConfigurationSection s, ConfigurationSection d, String k, double def) {
            if (s.contains(k)) return s.getDouble(k);
            return d != null && d.contains(k) ? d.getDouble(k) : def;
        }

        private static String str(ConfigurationSection s, ConfigurationSection d, String k, String def) {
            if (s.contains(k)) return s.getString(k, def);
            return d != null && d.contains(k) ? d.getString(k, def) : def;
        }

        double p(String k, double def) { return params == null ? def : params.getDouble(k, def); }
        int pi(String k, int def) { return params == null ? def : params.getInt(k, def); }
        boolean pb(String k, boolean def) { return params == null ? def : params.getBoolean(k, def); }
    }
}
