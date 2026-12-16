package com.raizen.ac;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.bukkit.Location;

/** Shared types: check modes, risk levels, packet records and per-player state. */
public final class Model {
    private Model() {}

    /** Per-check behaviour. Higher modes include everything below them. */
    public enum Mode {
        DISABLED, LOG_ONLY, ALERT_ONLY, MONITOR, MITIGATE, PUNISH;

        public boolean alerts() { return ordinal() >= ALERT_ONLY.ordinal(); }
        public boolean mitigates() { return ordinal() >= MITIGATE.ordinal(); }
        public boolean punishes() { return this == PUNISH; }

        public static Mode parse(String s, Mode def) {
            if (s == null) return def;
            try { return valueOf(s.trim().toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException e) { return def; }
        }
    }

    public enum Risk {
        LOW, MEDIUM, HIGH;

        public static Risk parse(String s, Risk def) {
            if (s == null) return def;
            try { return valueOf(s.trim().toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException e) { return def; }
        }
    }

    public static final byte FLY = 0;
    public static final byte SWING = 1;

    /** Immutable copy of one client packet, produced on the netty thread, consumed on the main thread. */
    public record Pkt(byte type, long ns, double x, double y, double z, float yaw, float pitch,
                      boolean ground, boolean pos, boolean rot) {}

    /** One stored piece of evidence for a flag. */
    public record Evidence(long time, String check, double vl, double conf, int ping, double tps,
                           String text, String world) {}

    /** Violation state for one player and one check. */
    public static final class VlState {
        public double vl;
        public double conf;
        public int flags;
        public long lastFlag;
        public long lastAlert;
        public long lastPunish;
        public final ArrayDeque<Long> recent = new ArrayDeque<>();
    }

    /** All per-player data. Everything except the packet queue is touched on the main thread only. */
    public static final class PlayerData {
        public final UUID uuid;
        public final String name;
        public final long joinMs = System.currentTimeMillis();

        // netty -> main hand-off
        public final ConcurrentLinkedQueue<Pkt> q = new ConcurrentLinkedQueue<>();
        public final AtomicInteger qn = new AtomicInteger();
        public volatile boolean bedrock;
        public volatile String clientVer;
        public volatile int overflow;

        // grace timestamps (ms since epoch)
        public long tp, vel, dmg, glide, riptide, vehicle, respawn, world, gm, effect, flight, firework;
        public long ice, bounce, liquid, climb, web;

        // last known flying packet state (updated after all modules processed a packet)
        public boolean posValid;
        public double px, py, pz;
        public float yaw, pitch;
        public boolean ground;
        public double hspd; // smoothed horizontal speed, blocks per second

        public Location safe;
        public long lastSetback;
        public long lastAttack;
        public long lastPunishMs;
        public int rejoins;

        public final Map<String, VlState> vl = new HashMap<>();
        public final ArrayDeque<Evidence> evidence = new ArrayDeque<>();
        private final Map<Class<?>, Object> states = new HashMap<>();

        public PlayerData(UUID uuid, String name) {
            this.uuid = uuid;
            this.name = name;
        }

        /** Lazily created per-module state, discarded together with the player. */
        @SuppressWarnings("unchecked")
        public <T> T st(Class<T> c, Supplier<T> f) {
            return (T) states.computeIfAbsent(c, k -> f.get());
        }

        /** True while something other than the player legitimately changed movement recently. */
        public boolean moveGrace(Cfg c) {
            long n = System.currentTimeMillis();
            return n - tp < c.gTp || n - vel < c.gVel || n - dmg < c.gDmg || n - glide < c.gGlide
                    || n - riptide < c.gRip || n - vehicle < c.gVeh || n - respawn < c.gResp
                    || n - world < c.gWorld || n - gm < c.gGm || n - flight < c.gFlight
                    || n - joinMs < c.gJoin || n - effect < c.gEffect;
        }
    }
}
