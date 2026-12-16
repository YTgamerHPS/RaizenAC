package com.raizen.ac;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.entity.Shulker;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BoundingBox;

/** Static helpers shared by all checks. Everything here must run on the main thread. */
final class Env {
    private Env() {}

    static int fl(double v) { return (int) Math.floor(v); }

    static double tps() {
        try {
            double[] t = Bukkit.getTPS();
            return t.length > 0 ? Math.min(20.0, t[0]) : 20.0;
        } catch (Throwable e) {
            return 20.0;
        }
    }

    // ---- Bedrock / Geyser / Floodgate -------------------------------------------------

    private static boolean fgInit;
    private static Object fgApi;
    private static Method fgIs;

    /** Floodgate UUIDs have a zero most-significant half; the Floodgate API is used when present. */
    static boolean bedrock(Player p) {
        UUID u = p.getUniqueId();
        if (u.getMostSignificantBits() == 0L) return true;
        try {
            if (!fgInit) {
                fgInit = true;
                if (Bukkit.getPluginManager().getPlugin("floodgate") != null) {
                    Class<?> c = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
                    fgApi = c.getMethod("getInstance").invoke(null);
                    fgIs = c.getMethod("isFloodgatePlayer", UUID.class);
                }
            }
            if (fgApi != null && fgIs != null) return (Boolean) fgIs.invoke(fgApi, u);
        } catch (Throwable ignored) {
            // Floodgate missing or API changed: fall back to the UUID rule only
        }
        return false;
    }

    // ---- blocks -----------------------------------------------------------------------

    /** Returns null when the chunk is not loaded, so no check ever forces a chunk load. */
    static Block blk(World w, int x, int y, int z) {
        if (y < w.getMinHeight() || y >= w.getMaxHeight()) return null;
        if (!w.isChunkLoaded(x >> 4, z >> 4)) return null;
        return w.getBlockAt(x, y, z);
    }

    /** True if any block collision box intersects the given box. Unloaded chunks count as no collision. */
    static boolean solidIn(World w, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        BoundingBox probe = new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ);
        for (int bx = fl(minX); bx <= fl(maxX); bx++)
            for (int by = fl(minY); by <= fl(maxY); by++)
                for (int bz = fl(minZ); bz <= fl(maxZ); bz++) {
                    Block b = blk(w, bx, by, bz);
                    if (b == null || b.getType().isAir()) continue;
                    for (BoundingBox bb : b.getCollisionShape().getBoundingBoxes()) {
                        if (bb.clone().shift(bx, by, bz).overlaps(probe)) return true;
                    }
                }
        return false;
    }

    /** Is something solid directly below a standing player at this position? Unloaded chunk = assume yes. */
    static boolean support(World w, double x, double y, double z, double down) {
        double x0 = x - 0.3 + 0.001, x1 = x + 0.3 - 0.001, z0 = z - 0.3 + 0.001, z1 = z + 0.3 - 0.001;
        for (int bx = fl(x0); bx <= fl(x1); bx++)
            for (int by = fl(y - down); by <= fl(y); by++)
                for (int bz = fl(z0); bz <= fl(z1); bz++) {
                    Block b = blk(w, bx, by, bz);
                    if (b == null) return true;
                    if (b.getType().isAir()) continue;
                    BoundingBox probe = new BoundingBox(x0, y - down, z0, x1, y, z1);
                    for (BoundingBox bb : b.getCollisionShape().getBoundingBoxes()) {
                        if (bb.clone().shift(bx, by, bz).overlaps(probe)) return true;
                    }
                }
        return false;
    }

    static boolean overlapsSolid(World w, double x, double y, double z, double h, double shrink) {
        return solidIn(w, x - 0.3 + shrink, y + shrink, z - 0.3 + shrink, x + 0.3 - shrink, y + h - shrink, z + 0.3 - shrink);
    }

    /** Solid block touching the player's sides (used to tell Spider from Fly). */
    static boolean wall(World w, double x, double y, double z) {
        return solidIn(w, x - 0.5, y + 0.1, z - 0.5, x + 0.5, y + 1.7, z + 0.5);
    }

    private static boolean liqBlock(Block b) {
        if (b == null) return false;
        if (b.isLiquid() || b.getType() == Material.BUBBLE_COLUMN) return true;
        return b.getBlockData() instanceof Waterlogged wl && wl.isWaterlogged();
    }

    static boolean liquid(World w, double x, double y, double z) {
        return liqBlock(blk(w, fl(x), fl(y + 0.1), fl(z))) || liqBlock(blk(w, fl(x), fl(y + 0.9), fl(z)));
    }

    static boolean climb(World w, double x, double y, double z) {
        Block b = blk(w, fl(x), fl(y + 0.1), fl(z));
        return b != null && Tag.CLIMBABLE.isTagged(b.getType());
    }

    private static boolean webMat(Material m) {
        return m == Material.COBWEB || m == Material.SWEET_BERRY_BUSH || m == Material.POWDER_SNOW
                || m == Material.HONEY_BLOCK || m == Material.SCAFFOLDING;
    }

    static boolean web(World w, double x, double y, double z) {
        Block a = blk(w, fl(x), fl(y + 0.1), fl(z));
        Block b = blk(w, fl(x), fl(y - 0.2), fl(z));
        return (a != null && webMat(a.getType())) || (b != null && webMat(b.getType()));
    }

    static Material under(World w, double x, double y, double z) {
        Block b = blk(w, fl(x), fl(y - 0.2), fl(z));
        return b == null ? Material.AIR : b.getType();
    }

    static boolean icy(Material m) {
        return m == Material.ICE || m == Material.PACKED_ICE || m == Material.BLUE_ICE || m == Material.FROSTED_ICE;
    }

    static boolean near(World w, double x, double y, double z, int r, Predicate<Material> f) {
        int cx = fl(x), cy = fl(y), cz = fl(z);
        for (int ix = -r; ix <= r; ix++)
            for (int iy = -r; iy <= r; iy++)
                for (int iz = -r; iz <= r; iz++) {
                    Block b = blk(w, cx + ix, cy + iy, cz + iz);
                    if (b != null && f.test(b.getType())) return true;
                }
        return false;
    }

    /** Standing on a boat, minecart or shulker looks like "no support" to block checks. */
    static boolean entitySupport(Player p) {
        for (Entity e : p.getNearbyEntities(1.3, 2.0, 1.3)) {
            if (e instanceof Boat || e instanceof Minecart || e instanceof Shulker) return true;
        }
        return false;
    }

    // ---- attributes / effects ---------------------------------------------------------

    /** Reads an attribute by its vanilla key; returns def when the attribute does not exist. */
    static double attr(Player p, String key, double def) {
        try {
            Attribute a = Registry.ATTRIBUTE.get(NamespacedKey.minecraft(key));
            if (a == null) return def;
            AttributeInstance i = p.getAttribute(a);
            return i == null ? def : i.getValue();
        } catch (Throwable t) {
            return def;
        }
    }

    /** Current speed relative to vanilla (potions, plugins changing walk speed, sprint modifier removed). */
    static double speedFactor(Player p) {
        double v = attr(p, "movement_speed", 0.1);
        double base = 0.1 * (p.isSprinting() ? 1.3 : 1.0);
        return Math.max(0.3, v / base);
    }

    static int level(Player p, PotionEffectType t) {
        PotionEffect e = p.getPotionEffect(t);
        return e == null ? 0 : e.getAmplifier() + 1;
    }

    /** Movement states where normal movement rules do not apply. */
    static boolean moveExempt(Player p) {
        GameMode g = p.getGameMode();
        return p.getAllowFlight() || p.isFlying() || p.isGliding() || p.isInsideVehicle()
                || g == GameMode.CREATIVE || g == GameMode.SPECTATOR || p.isDead() || p.isSleeping() || p.isRiptiding();
    }
}
