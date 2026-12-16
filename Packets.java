package com.raizen.ac;

import com.raizen.ac.Cfg.CheckCfg;
import com.raizen.ac.Model.Mode;
import com.raizen.ac.Model.PlayerData;
import com.raizen.ac.Model.Pkt;
import java.util.ArrayDeque;
import java.util.Locale;
import org.bukkit.entity.Player;

/**
 * Packet-level checks. Timestamps are taken on the netty thread when a packet arrives, so server lag
 * (TPS drops) cannot create false Timer or spam results. Client-side lag is handled with a capped "credit".
 *
 * Honest limits: a long client-side lag spike followed by a burst looks like Blink/Timer. That is why these
 * checks default to LOG_ONLY / MONITOR, need repeated flags, and never punish after a single event.
 */
final class Packets {
    private final RaizenAC pl;

    Packets(RaizenAC pl) { this.pl = pl; }

    static final class S {
        long lastNs;
        double balance;
        // flying packet rate window
        long winNs;
        int winCount;
        // blink burst tracking
        boolean inBurst;
        long burstStart;
        int burstN;
        double bx, bz;
        // swing rate
        final ArrayDeque<Long> swings = new ArrayDeque<>();
    }

    private static boolean on(CheckCfg c) { return c != null && c.mode != Mode.DISABLED; }

    private static String f(String fmt, Object... a) { return String.format(Locale.ROOT, fmt, a); }

    /** Called for every flying packet. d.px/pz still hold the previous packet position. */
    void flying(Player p, PlayerData d, Pkt k) {
        S s = d.st(S.class, S::new);
        long now = k.ns();
        long gapMs = s.lastNs == 0 ? 0 : (now - s.lastNs) / 1_000_000L;
        long prev = s.lastNs;
        s.lastNs = now;

        // BadPackets: values a vanilla client can never send.
        CheckCfg bp = pl.cfg.check("BadPackets");
        if (on(bp)) {
            if (k.pos() && (!Double.isFinite(k.x()) || !Double.isFinite(k.y()) || !Double.isFinite(k.z())
                    || Math.abs(k.x()) > 3.0E7 || Math.abs(k.z()) > 3.0E7 || Math.abs(k.y()) > 2.0E7)) {
                pl.vl.flag(p, d, "BadPackets", 2.0, 0.95, "A: invalid or out-of-world position in movement packet");
            }
            if (d.overflow > 0) {
                int o = d.overflow;
                d.overflow = 0;
                pl.vl.flag(p, d, "BadPackets", 1.0, 0.5, "B: packet queue overflow (" + o + " packets dropped)");
            }
            // flying packets per second (vanilla: 20, plus occasional extra)
            if (s.winNs == 0) { s.winNs = now; s.winCount = 0; }
            s.winCount++;
            if (now - s.winNs >= 1_000_000_000L) {
                int max = bp.pi("max-flying-per-second", 80);
                if (s.winCount > max && !pl.vl.lagging(p)) {
                    pl.vl.flag(p, d, "BadPackets", 1.0, 0.4, "C: " + s.winCount + " movement packets in one second (max " + max + ")");
                }
                s.winNs = now; s.winCount = 0;
            }
        }

        if (!d.posValid) { s.balance = 0; return; }
        long nowMs = System.currentTimeMillis();
        boolean grace = nowMs - d.tp < pl.cfg.gTp || nowMs - d.respawn < pl.cfg.gResp || nowMs - d.world < pl.cfg.gWorld
                || nowMs - d.joinMs < pl.cfg.gJoin;

        // Timer: the client must send one packet per 50 ms. "balance" = time passed minus time consumed by packets.
        CheckCfg tm = pl.cfg.check("Timer");
        if (on(tm) && prev != 0) {
            if (grace) {
                s.balance = 0;
            } else {
                s.balance += gapMs - 50.0;
                double credit = tm.p("max-credit-ms", 1500.0);
                if (s.balance > credit) s.balance = credit; // legitimate lag spikes build credit that later bursts may use
                double limit = tm.p("threshold-ms", 250.0);
                if (s.balance < -limit) {
                    double ahead = -s.balance;
                    s.balance = 0;
                    pl.vl.flag(p, d, "Timer", Math.min(3.0, 0.5 + ahead / 200.0), 0.6, f("client is %.0f ms ahead of real time (~%.1f ticks of extra speed)", ahead, ahead / 50.0));
                }
            }
        }

        // Blink-like: silence, then a burst of packets that moves the player far in a very short time.
        CheckCfg bl = pl.cfg.check("Blink");
        if (on(bl) && !grace) {
            if (gapMs >= bl.pi("min-pause-ms", 1200)) {
                s.inBurst = true; s.burstStart = now; s.burstN = 0; s.bx = d.px; s.bz = d.pz;
            }
            if (s.inBurst) {
                s.burstN++;
                if ((now - s.burstStart) / 1_000_000L > bl.pi("burst-window-ms", 300)) {
                    s.inBurst = false;
                    double disp = Math.hypot((k.pos() ? k.x() : d.px) - s.bx, (k.pos() ? k.z() : d.pz) - s.bz);
                    if (s.burstN >= bl.pi("min-packets", 10) && disp >= bl.p("min-distance", 6.0)) {
                        pl.vl.flag(p, d, "Blink", 1.0, 0.35, f("%d packets moved %.1f blocks right after %d ms of silence (can also be a lag spike)", s.burstN, disp, bl.pi("min-pause-ms", 1200)));
                    }
                }
            }
        }
    }

    /** Called for every arm swing packet. */
    void swing(Player p, PlayerData d, Pkt k) {
        CheckCfg ps = pl.cfg.check("PacketSpam");
        if (!on(ps)) return;
        S s = d.st(S.class, S::new);
        long nowMs = k.ns() / 1_000_000L;
        s.swings.addLast(nowMs);
        while (!s.swings.isEmpty() && nowMs - s.swings.peekFirst() > 1000) s.swings.pollFirst();
        int max = ps.pi("max-swings-per-second", 60);
        if (s.swings.size() > max) {
            int n = s.swings.size();
            s.swings.clear();
            pl.vl.flag(p, d, "PacketSpam", 1.0, 0.5, n + " arm swings in one second (max " + max + ")");
        }
    }
}
