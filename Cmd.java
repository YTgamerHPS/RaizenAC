package com.raizen.ac;

import com.raizen.ac.Cfg.CheckCfg;
import com.raizen.ac.Model.Evidence;
import com.raizen.ac.Model.Mode;
import com.raizen.ac.Model.PlayerData;
import com.raizen.ac.Model.Risk;
import com.raizen.ac.Model.VlState;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** /raizenac command with sub-commands, permission checks and tab completion. */
final class Cmd implements CommandExecutor, TabCompleter {
    private static final Map<String, String> PERMS = new LinkedHashMap<>();
    static {
        String[][] m = {{"help", "use"}, {"info", "use"}, {"status", "use"}, {"alerts", "alerts"}, {"inspect", "inspect"},
                {"profile", "inspect"}, {"client", "inspect"}, {"scan", "scan"}, {"recheck", "recheck"}, {"evidence", "evidence"},
                {"history", "evidence"}, {"violations", "violations"}, {"check", "check"}, {"exempt", "exempt"}, {"trust", "trust"},
                {"punish", "punish"}, {"reload", "reload"}, {"debug", "debug"}, {"performance", "performance"}, {"version", "use"},
                {"tp", "teleport"}};
        for (String[] e : m) PERMS.put(e[0], "raizenac." + e[1]);
    }

    private final RaizenAC pl;

    Cmd(RaizenAC pl) { this.pl = pl; }

    private static String esc(String s) { return MiniMessage.miniMessage().escapeTags(s == null ? "null" : s); }

    private boolean perm(CommandSender s, String p) {
        if (s.hasPermission(p)) return true;
        pl.msg(s, "no-permission");
        return false;
    }

    private Player target(CommandSender s, String[] a, int idx) {
        if (a.length <= idx) { pl.msg(s, "usage", "%usage%", "/raizenac " + a[0] + " <player>"); return null; }
        Player t = Bukkit.getPlayerExact(a[idx]);
        if (t == null) pl.msg(s, "player-not-found", "%player%", a[idx]);
        return t;
    }

    private OfflinePlayer offline(CommandSender s, String name) {
        Player on = Bukkit.getPlayerExact(name);
        if (on != null) return on;
        OfflinePlayer op = Bukkit.getOfflinePlayerIfCached(name);
        if (op == null) pl.msg(s, "player-not-found", "%player%", name);
        return op;
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        String sub = a.length == 0 ? "help" : a[0].toLowerCase(Locale.ROOT);
        String need = PERMS.get(sub);
        if (need == null) { pl.msg(s, "unknown-command"); return true; }
        if (!perm(s, need)) return true;
        String[] arg = a.length == 0 ? new String[]{"help"} : a;
        try {
            switch (sub) {
                case "help" -> { for (String line : pl.cfg.msg("help").split("\n")) s.sendMessage(pl.mm(line)); }
                case "info", "version" -> pl.say(s, "<white>RaizenAC <gray>v" + pl.getPluginMeta().getVersion()
                        + " <dark_gray>| <gray>Paper 1.21.11 / Java 21 / PacketEvents. Checks: <white>" + pl.cfg.all().size()
                        + "<gray>. No tool detects every cheat.");
                case "status" -> status(s);
                case "alerts" -> {
                    if (!(s instanceof Player p)) { pl.say(s, "<red>Players only."); break; }
                    pl.msg(s, pl.alerts.toggle(p) ? "alerts-on" : "alerts-off");
                }
                case "inspect" -> {
                    if (!(s instanceof Player p)) { pl.say(s, "<red>Players only."); break; }
                    Player t = target(s, arg, 1);
                    if (t != null) pl.gui.open(p, t);
                }
                case "profile" -> profile(s, arg);
                case "client" -> { Player t = target(s, arg, 1); if (t != null) printClient(s, t, pl.data(t), pl.client.profiles.get(t.getUniqueId())); }
                case "scan" -> {
                    Player t = target(s, arg, 1);
                    PlayerData d = t == null ? null : pl.data(t);
                    if (d != null) printClient(s, t, d, pl.client.analyze(t, d, false));
                }
                case "recheck" -> {
                    Player t = target(s, arg, 1);
                    PlayerData d = t == null ? null : pl.data(t);
                    if (d == null) break;
                    Client.Profile pr = pl.client.analyze(t, d, false);
                    if (pr.risk != Risk.LOW) pl.alerts.join(t, pr);
                    printClient(s, t, d, pr);
                }
                case "evidence" -> evidence(s, arg);
                case "history" -> history(s, arg);
                case "violations" -> violations(s, arg);
                case "check" -> check(s, arg);
                case "exempt", "trust" -> listFlag(s, arg, sub.equals("exempt"));
                case "punish" -> {
                    Player t = target(s, arg, 1);
                    PlayerData d = t == null ? null : pl.data(t);
                    if (d != null) { pl.punish.manual(t, d, s.getName()); pl.say(s, "<green>Manual punishment executed on " + esc(t.getName()) + "."); }
                }
                case "reload" -> { pl.cfg.load(); pl.msg(s, "reloaded"); }
                case "debug" -> { pl.debug = !pl.debug; pl.say(s, "<gray>Debug logging: <white>" + pl.debug); }
                case "performance" -> performance(s);
                case "tp" -> {
                    if (!(s instanceof Player p)) { pl.say(s, "<red>Players only."); break; }
                    Player t = target(s, arg, 1);
                    if (t != null) p.teleport(t.getLocation());
                }
                default -> pl.msg(s, "unknown-command");
            }
        } catch (RuntimeException ex) {
            pl.say(s, "<red>Command failed: " + esc(String.valueOf(ex.getMessage())));
            pl.getLogger().warning("Command error: " + ex);
        }
        return true;
    }

    private void status(CommandSender s) {
        long up = (System.currentTimeMillis() - pl.startMs) / 1000;
        int[] modes = new int[Mode.values().length];
        for (CheckCfg c : pl.cfg.all()) modes[c.mode.ordinal()]++;
        StringBuilder m = new StringBuilder();
        for (Mode md : Mode.values()) m.append(md).append('=').append(modes[md.ordinal()]).append(' ');
        pl.say(s, "<gray>Uptime <white>" + up / 60 + " min <gray>| Tracked players <white>" + pl.datas.size()
                + " <gray>| Database <white>" + (pl.store.ok() ? "online" : "memory-only") + " <gray>| TPS <white>" + String.format(Locale.ROOT, "%.1f", Env.tps()));
        pl.say(s, "<gray>Check modes: <white>" + m);
    }

    private void performance(CommandSender s) {
        long q = 0;
        for (PlayerData d : pl.datas.values()) q += d.qn.get();
        Runtime r = Runtime.getRuntime();
        pl.say(s, "<gray>Packets received <white>" + pl.pktIn.sum() + " <gray>| processed <white>" + pl.pumped.sum() + " <gray>| queued now <white>" + q
                + " <gray>| flags <white>" + pl.flagsTotal.sum());
        pl.say(s, "<gray>Pump time per tick: avg <white>" + String.format(Locale.ROOT, "%.3f", pl.pumpAvgMs) + " ms <gray>max <white>"
                + String.format(Locale.ROOT, "%.2f", pl.pumpMaxMs) + " ms <gray>| Heap used <white>" + (r.totalMemory() - r.freeMemory()) / 1048576 + " MB");
    }

    private void printClient(CommandSender s, Player t, PlayerData d, Client.Profile pr) {
        pl.say(s, "<gold>Client report for <white>" + esc(t.getName()));
        if (pr == null) { pl.say(s, "<gray>No analysis yet. Use /raizenac recheck " + esc(t.getName())); return; }
        pl.say(s, "<green>Verified (received by the server):");
        for (Client.Signal sg : pr.signals) if (sg.kind().equals("VERIFIED")) s.sendMessage(pl.mm("<gray> - " + esc(sg.text())));
        pl.say(s, "<yellow>Suspicious signals (unverified hints, join risk " + pr.risk + ", score " + pr.score + "):");
        boolean any = false;
        for (Client.Signal sg : pr.signals) if (sg.kind().equals("SUSPICIOUS")) { any = true; s.sendMessage(pl.mm("<gray> - " + esc(sg.text()))); }
        if (!any) s.sendMessage(pl.mm("<gray> - none"));
        pl.say(s, "<red>Confirmed gameplay violations (from checks):");
        if (d == null || d.vl.isEmpty()) s.sendMessage(pl.mm("<gray> - none"));
        else for (Map.Entry<String, VlState> en : d.vl.entrySet())
            s.sendMessage(pl.mm("<gray> - " + esc(en.getKey()) + " vl " + String.format(Locale.ROOT, "%.1f", en.getValue().vl)
                    + " conf " + String.format(Locale.ROOT, "%.0f%%", en.getValue().conf * 100)));
    }

    private void profile(CommandSender s, String[] a) {
        if (a.length < 2) { pl.msg(s, "usage", "%usage%", "/raizenac profile <player>"); return; }
        Player t = Bukkit.getPlayerExact(a[1]);
        if (t != null) printClient(s, t, pl.data(t), pl.client.profiles.get(t.getUniqueId()));
        pl.store.profileLine(a[1]).thenAccept(line -> Bukkit.getScheduler().runTask(pl, () -> pl.say(s, "<gray>History: <white>" + esc(line))));
    }

    private void evidence(CommandSender s, String[] a) {
        if (a.length < 2) { pl.msg(s, "usage", "%usage%", "/raizenac evidence <player>"); return; }
        Player t = Bukkit.getPlayerExact(a[1]);
        PlayerData d = t == null ? null : pl.data(t);
        if (d != null) {
            pl.say(s, "<gold>Latest evidence for <white>" + esc(t.getName()) + "<gold> (this session):");
            Evidence[] arr = d.evidence.toArray(new Evidence[0]);
            if (arr.length == 0) s.sendMessage(pl.mm("<gray> - none"));
            for (int i = arr.length - 1; i >= 0 && i >= arr.length - 12; i--)
                s.sendMessage(pl.mm("<gray> - <white>" + esc(arr[i].check()) + " <gray>vl " + String.format(Locale.ROOT, "%.1f", arr[i].vl())
                        + " ping " + arr[i].ping() + " tps " + String.format(Locale.ROOT, "%.1f", arr[i].tps()) + " | " + esc(arr[i].text())));
        } else history(s, a);
    }

    private void history(CommandSender s, String[] a) {
        if (a.length < 2) { pl.msg(s, "usage", "%usage%", "/raizenac history <player>"); return; }
        final String name = a[1];
        pl.store.history(name, 15).thenAccept(list -> Bukkit.getScheduler().runTask(pl, () -> {
            pl.say(s, "<gold>Violation history of <white>" + esc(name) + "<gold> (latest 15):");
            if (list.isEmpty()) s.sendMessage(pl.mm("<gray> - none stored"));
            for (String l : list) s.sendMessage(pl.mm("<gray> - " + esc(l)));
            pl.store.punishments(name, 10).thenAccept(pu -> Bukkit.getScheduler().runTask(pl, () -> {
                pl.say(s, "<gold>Punishment history:");
                if (pu.isEmpty()) s.sendMessage(pl.mm("<gray> - none stored"));
                for (String l : pu) s.sendMessage(pl.mm("<gray> - " + esc(l)));
            }));
        }));
    }

    private void violations(CommandSender s, String[] a) {
        if (a.length >= 2 && a[1].equalsIgnoreCase("reset")) {
            if (!perm(s, "raizenac.violations.reset")) return;
            Player t = target(s, new String[]{"violations", "reset", a.length > 2 ? a[2] : ""}, 2);
            PlayerData d = t == null ? null : pl.data(t);
            if (d != null) { pl.vl.resetAll(d); pl.say(s, "<green>Violations of " + esc(t.getName()) + " reset."); }
            return;
        }
        Player t = target(s, a, 1);
        PlayerData d = t == null ? null : pl.data(t);
        if (d == null) return;
        pl.say(s, "<gold>Active violations of <white>" + esc(t.getName()) + ":");
        if (d.vl.isEmpty()) s.sendMessage(pl.mm("<gray> - none"));
        for (Map.Entry<String, VlState> en : d.vl.entrySet()) {
            CheckCfg cc = pl.cfg.check(en.getKey());
            s.sendMessage(pl.mm("<gray> - <white>" + esc(en.getKey()) + " <gray>vl " + String.format(Locale.ROOT, "%.1f", en.getValue().vl)
                    + (cc == null ? "" : "/" + (int) cc.punishAt) + " conf " + String.format(Locale.ROOT, "%.0f%%", en.getValue().conf * 100)
                    + " flags " + en.getValue().flags));
        }
    }

    private void check(CommandSender s, String[] a) {
        String op = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "list";
        if (op.equals("list")) {
            pl.say(s, "<gold>Checks (name = mode):");
            StringBuilder b = new StringBuilder();
            for (CheckCfg c : pl.cfg.all()) b.append(modeColor(c.mode)).append(c.name).append("<dark_gray>, ");
            s.sendMessage(pl.mm(b.toString()));
            return;
        }
        if (a.length < 3) { pl.msg(s, "usage", "%usage%", "/raizenac check <list|info|enable|disable|mode> <check> [mode]"); return; }
        CheckCfg cc = pl.cfg.check(a[2]);
        if (cc == null) { pl.msg(s, "check-not-found", "%check%", a[2]); return; }
        switch (op) {
            case "info" -> {
                pl.say(s, "<gold>" + esc(cc.name) + " <gray>(" + cc.category + ") mode <white>" + cc.mode + " <gray>base <white>" + cc.baseMode);
                s.sendMessage(pl.mm("<gray>" + esc(cc.description)));
                s.sendMessage(pl.mm("<gray>punish at vl <white>" + cc.punishAt + "<gray>, mitigate at <white>" + cc.mitigateAt + "<gray>, decay/min <white>" + cc.decayPerMin
                        + "<gray>, min flags <white>" + cc.minFlags + " <gray>in <white>" + cc.windowSec + "s<gray>, min confidence <white>" + cc.minConf));
                s.sendMessage(pl.mm("<gray>actions: <white>" + esc(String.join(", ", cc.actions))));
            }
            case "enable", "disable", "mode" -> {
                if (!perm(s, "raizenac.check.manage")) return;
                Mode m;
                if (op.equals("enable")) m = cc.baseMode == Mode.DISABLED ? Mode.ALERT_ONLY : cc.baseMode;
                else if (op.equals("disable")) m = Mode.DISABLED;
                else {
                    if (a.length < 4) { pl.msg(s, "usage", "%usage%", "/raizenac check mode <check> <DISABLED|LOG_ONLY|ALERT_ONLY|MONITOR|MITIGATE|PUNISH>"); return; }
                    m = Mode.parse(a[3], null);
                    if (m == null) { pl.msg(s, "invalid-mode", "%mode%", a[3]); return; }
                }
                pl.cfg.setMode(cc.name, m);
                pl.say(s, "<green>" + esc(cc.name) + " is now <white>" + m + "<green>. Saved in data.yml (your yml files are untouched).");
            }
            default -> pl.msg(s, "unknown-command");
        }
    }

    private static String modeColor(Mode m) {
        return switch (m) {
            case DISABLED -> "<dark_gray>";
            case LOG_ONLY -> "<gray>";
            case ALERT_ONLY -> "<yellow>";
            case MONITOR -> "<gold>";
            case MITIGATE -> "<red>";
            case PUNISH -> "<dark_red>";
        };
    }

    private void listFlag(CommandSender s, String[] a, boolean exempt) {
        if (a.length < 3) { pl.msg(s, "usage", "%usage%", "/raizenac " + a[0] + " <add|remove> <player>"); return; }
        OfflinePlayer op = offline(s, a[2]);
        if (op == null) return;
        UUID u = op.getUniqueId();
        boolean add = a[1].equalsIgnoreCase("add");
        if (!add && !a[1].equalsIgnoreCase("remove")) { pl.msg(s, "unknown-command"); return; }
        if (exempt) pl.cfg.setExempt(u, add); else pl.cfg.setTrusted(u, add);
        pl.say(s, "<green>" + esc(a[2]) + (add ? " added to " : " removed from ") + (exempt ? "exempt (no checks at all)" : "trusted (checks run, never mitigated or punished)") + ".");
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String label, String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length == 1) {
            for (Map.Entry<String, String> e : PERMS.entrySet()) if (s.hasPermission(e.getValue()) && e.getKey().startsWith(a[0].toLowerCase(Locale.ROOT))) out.add(e.getKey());
            return out;
        }
        String sub = a[0].toLowerCase(Locale.ROOT);
        if (!s.hasPermission(PERMS.getOrDefault(sub, "raizenac.admin"))) return out;
        String cur = a[a.length - 1].toLowerCase(Locale.ROOT);
        List<String> pool = new ArrayList<>();
        switch (sub) {
            case "inspect", "profile", "client", "scan", "recheck", "evidence", "history", "punish", "tp" -> { if (a.length == 2) addPlayers(pool); }
            case "violations" -> { if (a.length == 2) { pool.add("reset"); addPlayers(pool); } else if (a.length == 3) addPlayers(pool); }
            case "exempt", "trust" -> { if (a.length == 2) { pool.add("add"); pool.add("remove"); } else if (a.length == 3) addPlayers(pool); }
            case "check" -> {
                if (a.length == 2) pool.addAll(List.of("list", "info", "enable", "disable", "mode"));
                else if (a.length == 3) for (CheckCfg cc : pl.cfg.all()) pool.add(cc.name);
                else if (a.length == 4 && a[1].equalsIgnoreCase("mode")) for (Mode m : Mode.values()) pool.add(m.name());
            }
            default -> { }
        }
        for (String x : pool) if (x.toLowerCase(Locale.ROOT).startsWith(cur)) out.add(x);
        return out;
    }

    private void addPlayers(List<String> pool) {
        for (Player p : Bukkit.getOnlinePlayers()) pool.add(p.getName());
    }
}
