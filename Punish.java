package com.raizen.ac;

import com.raizen.ac.Cfg.CheckCfg;
import com.raizen.ac.Model.PlayerData;
import java.util.List;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Runs the configured action list of a check.
 * Actions: WARN, SETBACK, KICK[:message], TEMPBAN[:duration], BAN, CMD:<console command>, ALERT.
 */
final class Punish {
    private final RaizenAC pl;

    Punish(RaizenAC pl) { this.pl = pl; }

    /** Automatic punishment from a check. Refuses staff (unless punish-staff) and duplicate punishments. */
    boolean run(Player p, PlayerData d, CheckCfg cc, String reason) {
        long now = System.currentTimeMillis();
        long dup = pl.cfg.main.getLong("punishments.duplicate-window-seconds", 15) * 1000L;
        if (now - d.lastPunishMs < dup) return false;
        if (pl.vl.isStaff(p) && !pl.cfg.main.getBoolean("punishments.punish-staff", false)) return false;
        d.lastPunishMs = now;
        execAll(p, d, cc.actions, cc.name, reason, "AutoPunish");
        return true;
    }

    /** Used by /raizenac punish (manual, always allowed for the sender's permission level). */
    void manual(Player p, PlayerData d, String by) {
        List<String> acts = pl.cfg.main.getStringList("punishments.manual-actions");
        if (acts.isEmpty()) acts = List.of("KICK");
        d.lastPunishMs = System.currentTimeMillis();
        execAll(p, d, acts, "Manual", "Manual punishment by " + by, by);
    }

    private void execAll(Player p, PlayerData d, List<String> actions, String check, String reason, String by) {
        for (String a : actions) exec(p, d, a, check, reason, by);
        pl.alerts.punish(p, check, reason, String.join(",", actions));
    }

    private static String clean(String s) {
        return s.replaceAll("[^A-Za-z0-9 _.:=,/()%+-]", " ");
    }

    private String sub(String t, Player p, String check, String reason, String duration) {
        return t.replace("%player%", p.getName()).replace("%uuid%", p.getUniqueId().toString())
                .replace("%check%", check).replace("%reason%", clean(reason)).replace("%duration%", duration);
    }

    private void exec(Player p, PlayerData d, String action, String check, String reason, String by) {
        String[] parts = action.split(":", 2);
        String type = parts[0].trim().toUpperCase(Locale.ROOT);
        String arg = parts.length > 1 ? parts[1].trim() : "";
        try {
            switch (type) {
                case "WARN" -> p.sendMessage(pl.alerts.mm(pl.alerts.fill(pl.cfg.msg("warn"), "%check%", check)));
                case "SETBACK" -> pl.movement.setback(p, d);
                case "KICK" -> {
                    String m = arg.isEmpty() ? pl.cfg.msg("kick") : arg;
                    p.kick(pl.alerts.mm(pl.alerts.fill(m, "%check%", check)));
                }
                case "TEMPBAN" -> {
                    String dur = arg.isEmpty() ? "1d" : arg;
                    String cmd = pl.cfg.main.getString("punishments.commands.tempban", "");
                    if (cmd.isBlank()) p.kick(pl.alerts.mm(pl.alerts.fill(pl.cfg.msg("kick"), "%check%", check)));
                    else Bukkit.dispatchCommand(Bukkit.getConsoleSender(), sub(cmd, p, check, reason, dur));
                }
                case "BAN" -> {
                    String cmd = pl.cfg.main.getString("punishments.commands.ban", "ban %player% %reason%");
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), sub(cmd, p, check, reason, ""));
                }
                case "CMD", "COMMAND" -> {
                    if (!arg.isEmpty()) Bukkit.dispatchCommand(Bukkit.getConsoleSender(), sub(arg, p, check, reason, ""));
                }
                case "ALERT" -> { /* the staff alert is always sent by execAll */ }
                default -> pl.getLogger().warning("Unknown punishment action: " + action);
            }
        } catch (Exception e) {
            pl.getLogger().warning("Punishment action failed (" + action + "): " + e.getMessage());
        }
        pl.store.punishment(p.getUniqueId(), p.getName(), check, type, clean(reason), by);
    }
}
