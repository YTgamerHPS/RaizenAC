package com.raizen.ac;

import com.raizen.ac.Cfg.CheckCfg;
import com.raizen.ac.Model.Mode;
import com.raizen.ac.Model.PlayerData;
import com.raizen.ac.Model.Pkt;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/**
 * Combat checks.
 * Hit-based checks (Reach, Hitbox, KillAura, Criticals, ImpossibleAttack) run inside the damage event so they can cancel a hit.
 * Timing and rotation checks (AutoClicker, Aimbot, AimAssist, BadRotations) use exact packet data from the packet queue.
 */
final class Combat implements Listener {
    private final RaizenAC pl;

    Combat(RaizenAC pl) { this.pl = pl; }

    static final class S {
        long lastSwingNs;
        final double[] iv = new double[200];
        int ivN;
        double lastDYaw;
        int robot, snaps;
        long snapT;
        final ArrayDeque<long[]> hits = new ArrayDeque<>();
    }

    private static boolean on(CheckCfg c) { return c != null && c.mode != Mode.DISABLED; }

    private static String f(String fmt, Object... a) { return String.format(Locale.ROOT, fmt, a); }

    private double speedOf(Entity e) {
        if (e instanceof Player q) {
            PlayerData qd = pl.data(q);
            if (qd != null) return qd.hspd;
        }
        return Math.hypot(e.getVelocity().getX(), e.getVelocity().getZ()) * 20.0;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p)) return;
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return; // sweep attacks are a different cause
        PlayerData d = pl.data(p);
        if (d == null || d.bedrock) return;
        Entity v = e.getEntity();
        long now = System.currentTimeMillis();
        d.lastAttack = now;
        S s = d.st(S.class, S::new);
        boolean cancel = false;

        // ImpossibleAttack: states in which the vanilla client cannot attack at all.
        CheckCfg ia = pl.cfg.check("ImpossibleAttack");
        if (on(ia)) {
            String why = null;
            if (p.isDead()) why = "attacking while dead";
            else if (p.isSleeping()) why = "attacking while sleeping";
            else if (v.getWorld() != p.getWorld()) why = "target in another world";
            else if (v.getUniqueId().equals(p.getUniqueId())) why = "attacking self";
            if (why != null) cancel |= pl.vl.flag(p, d, "ImpossibleAttack", 2.0, 0.9, why);
        }

        Location eyeL = p.getEyeLocation();
        Vector eye = eyeL.toVector();
        Vector dir = eyeL.getDirection();
        BoundingBox bb = v.getBoundingBox();
        double nx = Math.max(bb.getMinX(), Math.min(eye.getX(), bb.getMaxX()));
        double ny = Math.max(bb.getMinY(), Math.min(eye.getY(), bb.getMaxY()));
        double nz = Math.max(bb.getMinZ(), Math.min(eye.getZ(), bb.getMaxZ()));
        double dist = Math.sqrt((nx - eye.getX()) * (nx - eye.getX()) + (ny - eye.getY()) * (ny - eye.getY()) + (nz - eye.getZ()) * (nz - eye.getZ()));
        double range = Env.attr(p, "entity_interaction_range", 3.0);

        // Reach: eye to nearest point of the target hitbox. Allowance grows with ping and movement speed (position uncertainty).
        CheckCfg rc = pl.cfg.check("Reach");
        double lag = 0;
        if (on(rc)) {
            lag = Math.min(rc.p("max-lag-comp", 1.0), p.getPing() / 1000.0 * (speedOf(p) + speedOf(v)));
            double max = range + rc.p("tolerance", 0.3) + lag;
            if (dist > max) {
                double ex = dist - max;
                cancel |= pl.vl.flag(p, d, "Reach", Math.min(4.0, 1.0 + ex * 4.0), Math.min(1.0, 0.5 + ex),
                        f("dist=%.2f max=%.2f (range %.1f + lag %.2f) ping=%d", dist, max, range, lag, p.getPing()));
            }
        }

        // Hitbox: the look ray must pass through the (slightly expanded) target box.
        CheckCfg hb = pl.cfg.check("Hitbox");
        if (on(hb) && dist > 0.8) {
            double expand = hb.p("expand", 0.15) + lag / 2.0 + Math.min(0.3, p.getPing() / 1000.0);
            RayTraceResult rr = bb.clone().expand(expand).rayTrace(eye, dir, range + 3.0);
            if (rr == null) {
                cancel |= pl.vl.flag(p, d, "Hitbox", 1.5, 0.6, f("look ray misses target box (expand %.2f) dist=%.2f", expand, dist));
            }
        }

        // KillAura: several targets in the same instant, or very fast target switching.
        CheckCfg ka = pl.cfg.check("KillAura");
        if (on(ka)) {
            int id = v.getEntityId();
            while (!s.hits.isEmpty() && now - s.hits.peekFirst()[0] > 1000) s.hits.pollFirst();
            boolean multi = false;
            Set<Integer> ids = new HashSet<>();
            Iterator<long[]> it = s.hits.iterator();
            while (it.hasNext()) {
                long[] h = it.next();
                ids.add((int) h[1]);
                if ((int) h[1] != id && now - h[0] < ka.pi("same-tick-ms", 40)) multi = true;
            }
            ids.add(id);
            s.hits.addLast(new long[]{now, id});
            if (multi) cancel |= pl.vl.flag(p, d, "KillAura", 2.0, 0.85, "two different targets hit within " + ka.pi("same-tick-ms", 40) + " ms");
            else if (ids.size() >= ka.pi("max-switches", 3)) cancel |= pl.vl.flag(p, d, "KillAura", 0.7, 0.4, ids.size() + " different targets within 1 s");
        }

        // Criticals: a critical hit with almost no fall distance while a block is right under the feet (mini-hop spoof).
        CheckCfg cr = pl.cfg.check("Criticals");
        if (on(cr) && e.isCritical()) {
            Location l = p.getLocation();
            if (p.getFallDistance() < cr.p("min-fall", 0.12) && Env.support(p.getWorld(), l.getX(), l.getY(), l.getZ(), 0.08)) {
                cancel |= pl.vl.flag(p, d, "Criticals", 1.5, 0.7, f("critical hit with fallDistance=%.3f while on ground", p.getFallDistance()));
            }
        }

        if (cancel) e.setCancelled(true);
    }

    /** Called from the packet pump for every flying packet (rotation part). d.yaw/d.pitch still hold the previous values. */
    void rotation(Player p, PlayerData d, Pkt k) {
        if (!k.rot()) return;
        S s = d.st(S.class, S::new);
        long now = System.currentTimeMillis();

        CheckCfg br = pl.cfg.check("BadRotations");
        if (on(br) && (Float.isNaN(k.pitch()) || Float.isNaN(k.yaw()) || Math.abs(k.pitch()) > 90.001f)) {
            pl.vl.flag(p, d, "BadRotations", 2.0, 0.95, f("invalid rotation yaw=%s pitch=%s", k.yaw(), k.pitch()));
            return;
        }
        if (!d.posValid) return;
        float dyaw = k.yaw() - d.yaw;
        while (dyaw > 180f) dyaw -= 360f;
        while (dyaw < -180f) dyaw += 360f;

        CheckCfg aa = pl.cfg.check("AimAssist");
        if (on(aa) && now - d.lastAttack < 3000 && Math.abs(dyaw) > 1.0f) {
            // A human mouse never repeats exactly the same rotation delta many times in a row.
            if (Math.abs(dyaw - s.lastDYaw) < 1.0E-4) s.robot++; else s.robot = Math.max(0, s.robot - 1);
            s.lastDYaw = dyaw;
            if (s.robot >= aa.pi("repeat", 8)) {
                s.robot = 0;
                pl.vl.flag(p, d, "AimAssist", 1.0, 0.5, f("identical rotation delta %.4f deg repeated", dyaw));
            }
        }

        CheckCfg ab = pl.cfg.check("Aimbot");
        if (on(ab) && Math.abs(dyaw) >= ab.p("snap-degrees", 100.0) && now - d.lastAttack < 150) {
            if (now - s.snapT > 10_000) s.snaps = 0;
            s.snapT = now;
            if (++s.snaps >= ab.pi("snaps", 3)) {
                s.snaps = 0;
                pl.vl.flag(p, d, "Aimbot", 1.5, 0.5, f("rotation snap %.0f deg right before a hit, repeated", Math.abs(dyaw)));
            }
        }
    }

    /** Called from the packet pump for every arm swing packet (exact arrival time from the netty thread). */
    void swing(Player p, PlayerData d, Pkt k) {
        CheckCfg cc = pl.cfg.check("AutoClicker");
        if (!on(cc)) return;
        S s = d.st(S.class, S::new);
        double dt = (k.ns() - s.lastSwingNs) / 1.0e6;
        s.lastSwingNs = k.ns();
        if (dt <= 0 || dt > 1000) { s.ivN = 0; return; }
        long now = System.currentTimeMillis();
        // Holding left click to mine also swings every tick; ignore swings aimed at blocks when not fighting.
        if (now - d.lastAttack > 2500) {
            RayTraceResult r = p.rayTraceBlocks(5.0);
            if (r != null && r.getHitBlock() != null) { s.ivN = 0; return; }
        }
        if (p.getPing() > pl.cfg.maxPing) { s.ivN = 0; return; } // packet bunching ruins interval statistics
        int n = Math.max(10, Math.min(s.iv.length, cc.pi("samples", 40)));
        s.iv[s.ivN++] = dt;
        if (s.ivN < n) return;
        double sum = 0;
        for (int i = 0; i < n; i++) sum += s.iv[i];
        double mean = sum / n, var = 0;
        for (int i = 0; i < n; i++) var += (s.iv[i] - mean) * (s.iv[i] - mean);
        double std = Math.sqrt(var / n), cps = 1000.0 / mean;
        s.ivN = 0;
        double maxCps = cc.p("max-cps", 21.0);
        if (cps > maxCps) {
            pl.vl.flag(p, d, "AutoClicker", Math.min(3.0, 1.0 + (cps - maxCps) / 2.0), 0.7, f("cps=%.1f over %d clicks (max %.0f)", cps, n, maxCps));
        } else if (cps >= cc.p("std-min-cps", 8.0) && std < cc.p("min-std-ms", 7.5)) {
            pl.vl.flag(p, d, "AutoClicker", 1.0, 0.55, f("click interval std=%.1f ms at %.1f cps (too consistent)", std, cps));
        }
    }
}
