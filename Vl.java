package com.raizen.ac;

import com.raizen.ac.Cfg.CheckCfg;
import com.raizen.ac.Model.Evidence;
import com.raizen.ac.Model.Mode;
import com.raizen.ac.Model.PlayerData;
import com.raizen.ac.Model.VlState;
import java.util.Iterator;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;

/** Central place where every check reports a flag. One VL counter per player and per check. */
final class Vl {
    private final RaizenAC pl;

    Vl(RaizenAC pl) { this.pl = pl; }

    /** High ping or low TPS: timing-sensitive checks should stay quiet. */
    boolean lagging(Player p) {
        return Env.tps() < pl.cfg.minTps || p.getPing() > pl.cfg.maxPing;
    }

    boolean isStaff(Player p) {
        return p.hasPermission(pl.cfg.main.getString("exemptions.staff-permission", "raizenac.staff"));
    }

    private boolean exempt(Player p, PlayerData d, CheckCfg cc) {
        if (d.bedrock && pl.cfg.main.getBoolean("general.bedrock-exempt", true)) return true;
        if (p.hasPermission("raizenac.bypass")) return true;
        if (pl.cfg.exempt(p.getUniqueId())) return true;
        if (p.getGameMode() == GameMode.SPECTATOR) return true;
        return cc.offWorlds.contains(p.getWorld().getName());
    }

    /**
     * Records one suspicious event.
     * @return true when the caller may mitigate (cancel the action / set the player back)
     */
    boolean flag(Player p, PlayerData d, String check, double weight, double conf, String evidence) {
        if (!Bukkit.isPrimaryThread()) {
            Bukkit.getScheduler().runTask(pl, () -> flag(p, d, check, weight, conf, evidence));
            return false;
        }
        CheckCfg cc = pl.cfg.check(check);
        if (cc == null) return false;
        Mode mode = pl.cfg.modeIn(cc, p.getWorld().getName());
        if (mode == Mode.DISABLED || exempt(p, d, cc)) return false;

        long now = System.currentTimeMillis();
        VlState s = d.vl.computeIfAbsent(check, k -> new VlState());
        s.vl += weight;
        s.flags++;
        s.lastFlag = now;
        s.conf = s.flags <= 1 ? conf : s.conf * 0.7 + conf * 0.3;
        s.recent.addLast(now);
        long cut = now - cc.windowSec * 1000L;
        while (!s.recent.isEmpty() && s.recent.peekFirst() < cut) s.recent.pollFirst();

        Evidence ev = new Evidence(now, check, s.vl, s.conf, p.getPing(), Env.tps(), evidence, p.getWorld().getName());
        d.evidence.addLast(ev);
        while (d.evidence.size() > 60) d.evidence.pollFirst();
        pl.store.violation(p.getUniqueId(), p.getName(), ev);
        pl.flagsTotal.increment();

        if (mode.alerts() && now - s.lastAlert >= cc.alertCooldown * 1000L) {
            s.lastAlert = now;
            pl.alerts.cheat(p, cc, mode, s, evidence);
        }

        boolean protectedPlayer = pl.cfg.trusted(p.getUniqueId())
                || (isStaff(p) && !pl.cfg.main.getBoolean("punishments.punish-staff", false));
        boolean mitigate = mode.mitigates() && !protectedPlayer && s.vl >= cc.mitigateAt;

        // Punishment needs: PUNISH mode, enough VL, enough repeated flags in the window, enough confidence, cooldown over.
        if (mode.punishes() && !protectedPlayer && s.vl >= cc.punishAt && s.recent.size() >= cc.minFlags
                && s.conf >= cc.minConf && now - s.lastPunish >= cc.punishCooldown * 1000L) {
            s.lastPunish = now;
            pl.punish.run(p, d, cc, check + ": " + evidence);
        }
        return mitigate;
    }

    /** Called once per second: linear decay per check, cleanup of idle states. */
    void tick() {
        long now = System.currentTimeMillis();
        for (PlayerData d : pl.datas.values()) {
            if (d.vl.isEmpty()) continue;
            Iterator<Map.Entry<String, VlState>> it = d.vl.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, VlState> en = it.next();
                VlState s = en.getValue();
                CheckCfg cc = pl.cfg.check(en.getKey());
                s.vl = Math.max(0, s.vl - (cc == null ? 3 : cc.decayPerMin) / 60.0);
                if (s.vl <= 0 && now - s.lastFlag > 300_000L) it.remove();
            }
        }
    }

    void resetAll(PlayerData d) {
        d.vl.clear();
        d.evidence.clear();
    }
}
