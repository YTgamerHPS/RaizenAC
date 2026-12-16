package com.raizen.ac;

import com.raizen.ac.Cfg.CheckCfg;
import com.raizen.ac.Model.Mode;
import com.raizen.ac.Model.PlayerData;
import com.raizen.ac.Model.Pkt;
import java.util.Locale;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/**
 * Movement checks. Every client flying packet is one client tick, so vertical motion can be compared against
 * vanilla gravity tick by tick. All block lookups happen on the main thread (no cross-thread world access).
 * Packets that arrive with unusual spacing (lag bunching) are excluded from per-tick physics ("steady" filter).
 */
final class Movement implements Listener {
    private final RaizenAC pl;

    Movement(RaizenAC pl) { this.pl = pl; }

    static final class S {
        long lastNs;
        // data of the packet being processed
        double cox, coy, coz, cx, cy, cz, cdx, cdy, cdz, ch;
        boolean csup, csteady, cliq, ccl, cweb, hasEnv;
        Material cunder = Material.AIR;
        // history
        double prevDy;
        boolean havePrev, wasSup;
        int air, hover, rise, slow, noSup, jesus, elytra, boat;
        double airY, ax, az, maxRise;
        boolean tainted, hjDone;
        // speed window / item use window
        long winNs;
        double winDist, winFactor;
        boolean winSprint;
        long useNs;
        double useDist;
    }

    private static boolean on(CheckCfg c) { return c != null && c.mode != Mode.DISABLED; }

    private static String f(String fmt, Object... a) { return String.format(Locale.ROOT, fmt, a); }

    /** Sends the player back to the last safe position (cooldown prevents setback spam). */
    void setback(Player p, PlayerData d) {
        long now = System.currentTimeMillis();
        if (d.safe == null || now - d.lastSetback < 400) return;
        d.lastSetback = now;
        d.tp = now;
        d.posValid = false;
        p.teleport(d.safe.clone());
    }

    private boolean flag(Player p, PlayerData d, String check, double w, double c, String ev) {
        boolean m = pl.vl.flag(p, d, check, w, c, ev);
        if (m) setback(p, d);
        return m;
    }

    private void clearV(S s) {
        s.air = 0; s.hover = 0; s.rise = 0; s.slow = 0; s.noSup = 0; s.jesus = 0; s.elytra = 0;
        s.havePrev = false; s.tainted = true;
    }

    private void clearAll(S s) {
        clearV(s);
        s.winNs = 0; s.winDist = 0; s.useNs = 0; s.useDist = 0;
    }

    /** Entry point from the packet pump. d.px/py/pz still hold the position of the previous packet. */
    void flying(Player p, PlayerData d, Pkt k) {
        S s = d.st(S.class, S::new);
        long dtMs = s.lastNs == 0 ? 0 : (k.ns() - s.lastNs) / 1_000_000L;
        s.lastNs = k.ns();
        if (!d.posValid) { clearAll(s); s.wasSup = true; return; }

        World w = p.getWorld();
        double ox = d.px, oy = d.py, oz = d.pz;
        double x = k.pos() ? k.x() : ox, y = k.pos() ? k.y() : oy, z = k.pos() ? k.z() : oz;
        s.cox = ox; s.coy = oy; s.coz = oz; s.cx = x; s.cy = y; s.cz = z;
        s.cdx = x - ox; s.cdy = y - oy; s.cdz = z - oz;
        s.ch = Math.hypot(s.cdx, s.cdz);
        s.csteady = dtMs >= 30 && dtMs <= 75;
        d.hspd = d.hspd * 0.6 + s.ch * 20.0 * 0.4;
        long nowMs = System.currentTimeMillis();

        // Environment is only recomputed when the position changed (idle players cost almost nothing).
        boolean moved = k.pos() && (s.cdx != 0 || s.cdy != 0 || s.cdz != 0);
        if (moved || !s.hasEnv) {
            s.csup = Env.support(w, x, y, z, 0.03);
            s.cliq = Env.liquid(w, x, y, z);
            s.ccl = Env.climb(w, x, y, z);
            s.cweb = Env.web(w, x, y, z);
            s.cunder = Env.under(w, x, y, z);
            s.hasEnv = true;
        }
        if (s.cliq) d.liquid = nowMs;
        if (s.ccl) d.climb = nowMs;
        if (s.cweb) d.web = nowMs;
        if (s.cunder == Material.SLIME_BLOCK || Tag.BEDS.isTagged(s.cunder)) d.bounce = nowMs;
        if (Env.icy(s.cunder)) d.ice = nowMs;

        if (p.isGliding() && !p.isInsideVehicle() && !d.moveGrace(pl.cfg)) elytra(p, d, s, nowMs);

        boolean hard = Env.moveExempt(p) || d.moveGrace(pl.cfg) || p.getPing() > pl.cfg.maxPing;
        if (hard) {
            clearAll(s);
            s.wasSup = s.csup;
            return;
        }

        boolean flagged = false;
        flagged |= jesus(p, d, s, w);
        flagged |= phaseClip(p, d, s, w);
        noSlow(p, d, s, k, nowMs);

        if (nowMs - d.liquid < 1500) { s.winNs = 0; s.winDist = 0; } else flagged |= speed(p, d, s, k, nowMs);

        boolean envGrace = nowMs - d.liquid < 1500 || nowMs - d.climb < 900 || nowMs - d.web < 2500 || nowMs - d.bounce < 3500;
        if (envGrace) {
            clearV(s);
            s.wasSup = s.csup;
            return;
        }
        flagged |= vertical(p, d, s, k, w);
        s.wasSup = s.csup;

        if (!flagged && s.csup && nowMs - d.lastSetback > 1000) {
            d.safe = new Location(w, x, y, z, k.rot() ? k.yaw() : d.yaw, k.rot() ? k.pitch() : d.pitch);
        }
    }

    // ---- Speed ------------------------------------------------------------------------

    private boolean speed(Player p, PlayerData d, S s, Pkt k, long nowMs) {
        CheckCfg cc = pl.cfg.check("Speed");
        if (!on(cc)) return false;
        if (s.winNs == 0) { s.winNs = k.ns(); s.winDist = 0; s.winFactor = 0; s.winSprint = false; }
        s.winDist += s.ch;
        s.winFactor = Math.max(s.winFactor, Env.speedFactor(p));
        s.winSprint |= p.isSprinting();
        long el = (k.ns() - s.winNs) / 1_000_000L;
        if (el < (long) cc.p("window-ms", 1500)) return false;
        double bps = s.winDist / (el / 1000.0);
        double base = s.winSprint ? cc.p("sprint-bps", 7.4) : cc.p("walk-bps", 5.2);
        double max = base * s.winFactor * cc.p("tolerance", 1.12);
        if (nowMs - d.ice < 2500) max *= cc.p("ice-multiplier", 1.9);
        boolean sprint = s.winSprint;
        s.winNs = 0; s.winDist = 0;
        if (bps <= max) return false;
        double ex = bps / max - 1.0;
        return flag(p, d, "Speed", Math.min(3.0, 0.5 + ex * 6.0), Math.min(1.0, 0.55 + ex * 2.0), f("%.2f b/s > %.2f b/s (sprint=%s)", bps, max, sprint));
    }

    // ---- Vertical physics ------------------------------------------------------------

    private boolean vertical(Player p, PlayerData d, S s, Pkt k, World w) {
        double dy = s.cdy;
        boolean flagged = false;
        boolean levit = Env.level(p, PotionEffectType.LEVITATION) > 0;
        boolean slowFall = Env.level(p, PotionEffectType.SLOW_FALLING) > 0;

        if (!s.csup) {
            if (s.air == 0) { s.airY = s.coy; s.ax = s.cox; s.az = s.coz; s.maxRise = 0; s.tainted = false; s.hjDone = false; }
            s.air++;
            s.maxRise = Math.max(s.maxRise, s.cy - s.airY);
        } else if (s.air > 0) {
            // landing: LongJump
            CheckCfg lj = pl.cfg.check("LongJump");
            if (on(lj) && !s.tainted && s.air >= 4 && Math.abs(s.cy - s.airY) < 1.0) {
                double hd = Math.hypot(s.cx - s.ax, s.cz - s.az);
                double lim = lj.p("max-distance", 4.8) * Env.speedFactor(p) * lj.p("tolerance", 1.12);
                if (hd > lim) flagged |= flag(p, d, "LongJump", 1.5, 0.6, f("jump distance %.2f > %.2f blocks", hd, lim));
            }
            s.air = 0; s.hover = 0; s.rise = 0; s.slow = 0; s.noSup = 0; s.jesus = 0;
        }

        // NoFall: the client claims to be on the ground while falling with nothing underneath.
        CheckCfg nf = pl.cfg.check("NoFall");
        if (on(nf)) {
            if (s.csteady && k.ground() && !s.csup && dy < -0.08) s.noSup++;
            else if (s.csteady && k.ground() && !s.csup && dy > 0.1 && s.air >= 3) s.noSup += 2;
            else s.noSup = 0;
            if (s.noSup >= nf.pi("packets", 3)) {
                s.noSup = 0;
                if (!Env.entitySupport(p)) flagged |= flag(p, d, "NoFall", 1.5, 0.75, f("onGround claimed in mid-air (dy=%.3f)", dy));
            }
        }

        // Step: supported -> supported with an upward jump above the step height.
        CheckCfg st = pl.cfg.check("Step");
        if (on(st) && s.csteady && s.wasSup && s.csup && dy > 0) {
            double allowed = Env.attr(p, "step_height", 0.6) + 0.1 * Env.level(p, PotionEffectType.JUMP_BOOST) + st.p("tolerance", 0.08);
            if (dy > allowed && !Env.near(w, s.cx, s.cy, s.cz, 2, m -> m == Material.PISTON || m == Material.STICKY_PISTON
                    || m == Material.PISTON_HEAD || m == Material.MOVING_PISTON)) {
                flagged |= flag(p, d, "Step", 1.5, 0.7, f("stepped up %.3f blocks (max %.3f)", dy, allowed));
            }
        }

        if (s.csup) { s.prevDy = dy; s.havePrev = true; return flagged; }

        if (!s.csteady) { s.hover = 0; s.rise = 0; s.slow = 0; s.havePrev = false; return flagged; }

        // HighJump: total rise since leaving the ground.
        CheckCfg hj = pl.cfg.check("HighJump");
        if (on(hj) && !s.hjDone && !levit) {
            double jf = Env.attr(p, "jump_strength", 0.42) / 0.42;
            double allowed = (1.252 + 0.65 * Env.level(p, PotionEffectType.JUMP_BOOST)) * jf * jf + hj.p("tolerance", 0.35);
            if (s.maxRise > allowed) {
                s.hjDone = true;
                flagged |= flag(p, d, "HighJump", 1.5, 0.7, f("rose %.2f blocks (max %.2f)", s.maxRise, allowed));
            }
        }

        // AirJump: upward movement after already falling in mid-air.
        CheckCfg aj = pl.cfg.check("AirJump");
        if (on(aj) && !levit && s.havePrev && s.air >= 4 && s.prevDy < -0.02 && dy > 0.1) {
            flagged |= flag(p, d, "AirJump", 2.0, 0.8, f("moved up %.3f after falling (prev %.3f)", dy, s.prevDy));
        }

        // Gravity: falling slower (or rising faster) than vanilla gravity allows, several ticks in a row.
        if (s.havePrev && s.air >= 3 && !levit && !slowFall) {
            double exp = (s.prevDy - 0.08) * 0.98;
            CheckCfg gl = pl.cfg.check(dy < 0 ? "Glide" : "Fly");
            if (on(gl)) {
                if (dy - exp > gl.p("gravity-tolerance", 0.06)) s.slow++; else s.slow = 0;
                if (s.slow >= gl.pi("ticks", 6)) {
                    s.slow = 0;
                    if (!Env.entitySupport(p)) flagged |= flag(p, d, dy < 0 ? "Glide" : "Fly", 1.5, 0.7, f("dy=%.3f expected<=%.3f (gravity)", dy, exp));
                }
            }
        }

        // Fly: hovering (no vertical movement) in mid-air.
        CheckCfg fl = pl.cfg.check("Fly");
        if (on(fl)) {
            if (s.air >= 4 && Math.abs(dy) < 0.02 && !levit) s.hover++; else s.hover = 0;
            if (s.hover >= fl.pi("hover-ticks", 10)) {
                s.hover = 0;
                if (!Env.entitySupport(p)) flagged |= flag(p, d, "Fly", 2.0, 0.8, "hovering in mid-air for " + fl.pi("hover-ticks", 10) + " ticks");
            }
        }

        // Spider / Fly: rising without slowing down (vanilla jump decelerates every tick).
        if (s.havePrev && dy > 0.03 && dy >= s.prevDy - 0.003 && s.air >= 2 && !levit) s.rise++; else s.rise = 0;
        boolean wall = false;
        int rt = pl.cfg.check("Spider") != null ? pl.cfg.check("Spider").pi("ticks", 5) : 5;
        if (s.rise >= rt) {
            s.rise = 0;
            wall = Env.wall(w, s.cx, s.cy, s.cz);
            String name = wall ? "Spider" : "Fly";
            if (on(pl.cfg.check(name)) && !Env.entitySupport(p)) flagged |= flag(p, d, name, 2.0, 0.75, f("rising %.3f/tick without decelerating", dy));
        }

        s.prevDy = dy;
        s.havePrev = true;
        return flagged;
    }

    // ---- Jesus ------------------------------------------------------------------------

    private boolean jesus(Player p, PlayerData d, S s, World w) {
        CheckCfg cc = pl.cfg.check("Jesus");
        if (!on(cc)) return false;
        Block below = Env.blk(w, Env.fl(s.cx), Env.fl(s.cy - 0.3), Env.fl(s.cz));
        boolean cond = !s.csup && below != null && below.getType() == Material.WATER && !p.isInWater()
                && Math.abs(s.cdy) < 0.02 && s.ch > 0.05 && s.csteady;
        if (cond) s.jesus++; else s.jesus = 0;
        if (s.jesus >= cc.pi("ticks", 8)) {
            s.jesus = 0;
            if (!Env.entitySupport(p)) return flag(p, d, "Jesus", 2.0, 0.7, "moving on top of water without support");
        }
        return false;
    }

    // ---- Phase / Clip -----------------------------------------------------------------

    private boolean phaseClip(Player p, PlayerData d, S s, World w) {
        boolean flagged = false;
        CheckCfg cl = pl.cfg.check("Clip");
        if (on(cl) && s.csteady && (s.cdy > cl.p("max-up", 1.7) || s.ch > cl.p("max-horizontal", 3.0))) {
            flagged |= flag(p, d, "Clip", 2.5, 0.8, f("single-tick displacement h=%.2f up=%.2f", s.ch, s.cdy));
        }
        CheckCfg ph = pl.cfg.check("Phase");
        double len = Math.sqrt(s.cdx * s.cdx + s.cdy * s.cdy + s.cdz * s.cdz);
        if (on(ph) && len > 0.3 && len < 8.0 && !Env.overlapsSolid(w, s.cox, s.coy, s.coz, 1.8, 0.1)) {
            Vector dir = new Vector(s.cdx, s.cdy, s.cdz).multiply(1.0 / len);
            RayTraceResult r = w.rayTraceBlocks(new Location(w, s.cox, s.coy + 0.9, s.coz), dir, len, FluidCollisionMode.NEVER, true);
            if (r != null && r.getHitBlock() != null && r.getHitPosition().distance(new Vector(s.cox, s.coy + 0.9, s.coz)) < len - 0.1) {
                flagged |= flag(p, d, "Phase", 2.0, 0.65, f("passed through %s over %.2f blocks", r.getHitBlock().getType(), len));
            }
        }
        return flagged;
    }

    // ---- NoSlow -----------------------------------------------------------------------

    private void noSlow(Player p, PlayerData d, S s, Pkt k, long nowMs) {
        CheckCfg cc = pl.cfg.check("NoSlow");
        if (!on(cc)) return;
        if (!p.isHandRaised() || nowMs - d.ice < 2500 || nowMs - d.liquid < 1500) { s.useNs = 0; s.useDist = 0; return; }
        if (s.useNs == 0) { s.useNs = k.ns(); s.useDist = 0; }
        s.useDist += s.ch;
        long el = (k.ns() - s.useNs) / 1_000_000L;
        if (el < (long) cc.p("window-ms", 800)) return;
        double bps = s.useDist / (el / 1000.0);
        double max = cc.p("max-bps", 2.8) * Env.speedFactor(p);
        s.useNs = 0; s.useDist = 0;
        if (bps > max) flag(p, d, "NoSlow", 1.5, 0.65, f("%.2f b/s while using an item (max %.2f)", bps, max));
    }

    // ---- ElytraFly --------------------------------------------------------------------

    private void elytra(Player p, PlayerData d, S s, long nowMs) {
        CheckCfg cc = pl.cfg.check("ElytraFly");
        if (!on(cc)) return;
        if (nowMs - d.firework < 10_000 || s.csup) { s.elytra = 0; return; }
        if (s.csteady && Math.abs(s.cdy) < 0.01 && s.ch < 0.1) s.elytra++; else s.elytra = 0;
        if (s.elytra >= cc.pi("hover-ticks", 15)) {
            s.elytra = 0;
            flag(p, d, "ElytraFly", 2.0, 0.7, "hovering while gliding without a firework boost");
        }
    }

    // ---- BoatFly ----------------------------------------------------------------------

    @EventHandler(ignoreCancelled = true)
    public void onVehicle(VehicleMoveEvent e) {
        if (!(e.getVehicle() instanceof Boat b)) return;
        if (b.getPassengers().isEmpty() || !(b.getPassengers().get(0) instanceof Player p)) return;
        PlayerData d = pl.data(p);
        if (d == null || d.bedrock) return;
        CheckCfg cc = pl.cfg.check("BoatFly");
        if (!on(cc)) return;
        S s = d.st(S.class, S::new);
        double dy = e.getTo().getY() - e.getFrom().getY();
        Location l = b.getLocation();
        boolean air = !b.isInWater() && !b.isOnGround() && !Env.liquid(b.getWorld(), l.getX(), l.getY(), l.getZ());
        if (air && dy >= -0.02) s.boat++; else s.boat = 0;
        if (s.boat >= cc.pi("ticks", 12)) {
            s.boat = 0;
            pl.vl.flag(p, d, "BoatFly", 2.0, 0.7, f("boat stays or rises in the air (dy=%.3f)", dy));
        }
    }
}
