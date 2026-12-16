package com.raizen.ac;

import com.raizen.ac.Cfg.CheckCfg;
import com.raizen.ac.Model.Mode;
import com.raizen.ac.Model.PlayerData;
import java.util.ArrayDeque;
import java.util.Locale;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Block, interaction and inventory checks. All handlers can cancel the action when the check is in MITIGATE/PUNISH mode. */
final class Blocks implements Listener {
    private final RaizenAC pl;

    Blocks(RaizenAC pl) { this.pl = pl; }

    static final class S {
        long digStart, digKey;
        float digSpeed;
        boolean digInsta;
        final ArrayDeque<Long> breaks = new ArrayDeque<>();
        final ArrayDeque<Long> places = new ArrayDeque<>();
        final ArrayDeque<double[]> tower = new ArrayDeque<>();
        final ArrayDeque<Long> clicks = new ArrayDeque<>();
        long useStart, bowStart, wallT, invT;
        Material useItem;
        int wallHits, invHits;
    }

    private static boolean on(CheckCfg c) { return c != null && c.mode != Mode.DISABLED; }

    private static String f(String fmt, Object... a) { return String.format(Locale.ROOT, fmt, a); }

    private static long key(Block b) {
        return (b.getX() * 73856093L) ^ (b.getY() * 19349663L) ^ (b.getZ() * 83492791L);
    }

    private static void trim(ArrayDeque<Long> q, long now, long window) {
        while (!q.isEmpty() && now - q.peekFirst() > window) q.pollFirst();
    }

    /** Distance from the player's eyes to the nearest point of a block. */
    private double blockDist(Player p, Block b) {
        Vector eye = p.getEyeLocation().toVector();
        BoundingBox bb = b.getBoundingBox();
        double nx = Math.max(bb.getMinX(), Math.min(eye.getX(), bb.getMaxX()));
        double ny = Math.max(bb.getMinY(), Math.min(eye.getY(), bb.getMaxY()));
        double nz = Math.max(bb.getMinZ(), Math.min(eye.getZ(), bb.getMaxZ()));
        return Math.sqrt((nx - eye.getX()) * (nx - eye.getX()) + (ny - eye.getY()) * (ny - eye.getY()) + (nz - eye.getZ()) * (nz - eye.getZ()));
    }

    private boolean reach(Player p, PlayerData d, Block b, String what) {
        CheckCfg cc = pl.cfg.check("BlockReach");
        if (!on(cc)) return false;
        double dist = blockDist(p, b);
        double max = Env.attr(p, "block_interaction_range", 4.5) + cc.p("tolerance", 0.7);
        if (dist <= max) return false;
        return pl.vl.flag(p, d, "BlockReach", Math.min(3.0, 1.0 + (dist - max)), 0.7, f("%s at %.2f blocks (max %.2f)", what, dist, max));
    }

    // ---- breaking ---------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDig(BlockDamageEvent e) {
        PlayerData d = pl.data(e.getPlayer());
        if (d == null || d.bedrock) return;
        S s = d.st(S.class, S::new);
        s.digStart = System.currentTimeMillis();
        s.digKey = key(e.getBlock());
        s.digSpeed = e.getBlock().getBreakSpeed(e.getPlayer());
        s.digInsta = e.getInstaBreak();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Player p = e.getPlayer();
        PlayerData d = pl.data(p);
        if (d == null || d.bedrock) return;
        S s = d.st(S.class, S::new);
        long now = System.currentTimeMillis();
        boolean cancel = reach(p, d, e.getBlock(), "broke block");

        CheckCfg fb = pl.cfg.check("FastBreak");
        if (on(fb) && p.getGameMode() != GameMode.CREATIVE) {
            boolean insta = s.digInsta || s.digSpeed >= 1.0f;
            s.breaks.addLast(now);
            trim(s.breaks, now, 1000);
            int maxRate = fb.pi("max-per-second", 24);
            if (!insta && s.breaks.size() > maxRate) {
                cancel |= pl.vl.flag(p, d, "FastBreak", 1.5, 0.7, s.breaks.size() + " blocks broken in one second (max " + maxRate + ")");
            }
            if (!insta && s.digKey == key(e.getBlock()) && s.digSpeed > 0f) {
                double needMs = Math.ceil(1.0 / s.digSpeed) * 50.0;
                double elapsed = now - s.digStart;
                double minMs = needMs * fb.p("min-ratio", 0.6) - Math.min(p.getPing(), 150);
                if (elapsed < minMs) {
                    cancel |= pl.vl.flag(p, d, "FastBreak", 1.5, 0.75, f("broke after %.0f ms, needs about %.0f ms (min %.0f)", elapsed, needMs, minMs));
                }
            }
        }
        if (cancel) e.setCancelled(true);
    }

    // ---- placing ----------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Player p = e.getPlayer();
        PlayerData d = pl.data(p);
        if (d == null || d.bedrock) return;
        S s = d.st(S.class, S::new);
        long now = System.currentTimeMillis();
        Block against = e.getBlockAgainst();
        boolean cancel = reach(p, d, against, "placed block");

        CheckCfg fp = pl.cfg.check("FastPlace");
        if (on(fp) && !(fp.pb("exempt-creative", true) && p.getGameMode() == GameMode.CREATIVE)) {
            s.places.addLast(now);
            trim(s.places, now, 1000);
            int max = fp.pi("max-per-second", 10);
            if (s.places.size() > max && !pl.vl.lagging(p)) {
                cancel |= pl.vl.flag(p, d, "FastPlace", 1.0, 0.65, s.places.size() + " blocks placed in one second (max " + max + ")");
            }
        }

        // Scaffold: the player must be looking at the block it was placed against.
        CheckCfg sc = pl.cfg.check("Scaffold");
        if (on(sc) && p.getPing() <= pl.cfg.maxPing) {
            Location eyeL = p.getEyeLocation();
            RayTraceResult r = against.getBoundingBox().expand(sc.p("expand", 0.25)).rayTrace(eyeL.toVector(), eyeL.getDirection(), 7.0);
            if (r == null) {
                cancel |= pl.vl.flag(p, d, "Scaffold", 1.0, 0.6, "placed against a block outside the look direction (" + against.getType() + ")");
            }
        }

        // Tower: several blocks placed under the feet while rising very fast.
        CheckCfg tw = pl.cfg.check("Tower");
        if (on(tw)) {
            Location l = p.getLocation();
            Block b = e.getBlock();
            if (b.getY() < l.getY() - 0.5 && Math.abs(b.getX() + 0.5 - l.getX()) < 1.0 && Math.abs(b.getZ() + 0.5 - l.getZ()) < 1.0) {
                s.tower.addLast(new double[]{now, l.getY()});
                while (!s.tower.isEmpty() && now - s.tower.peekFirst()[0] > 1000) s.tower.pollFirst();
                double rise = l.getY() - s.tower.peekFirst()[1];
                if (s.tower.size() >= tw.pi("min-blocks", 4) && rise >= tw.p("min-rise", 3.0)) {
                    s.tower.clear();
                    cancel |= pl.vl.flag(p, d, "Tower", 1.5, 0.7, f("rose %.1f blocks in under 1 s while placing blocks below", rise));
                }
            }
        }
        if (cancel) e.setCancelled(true);
    }

    // ---- interaction ------------------------------------------------------------------

    /** Records when item use starts (needed by FastUse / FastBow) and firework use (needed by ElytraFly). */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onUseStart(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack it = e.getItem();
        if (it == null) return;
        PlayerData d = pl.data(e.getPlayer());
        if (d == null) return;
        S s = d.st(S.class, S::new);
        long now = System.currentTimeMillis();
        Material m = it.getType();
        if (m == Material.FIREWORK_ROCKET) d.firework = now;
        if (m == Material.BOW) s.bowStart = now;
        if (m.isEdible() || m == Material.POTION || m == Material.MILK_BUCKET || m == Material.HONEY_BOTTLE) {
            s.useStart = now;
            s.useItem = m;
        }
    }

    /** InvalidPlacement: interacting with a block that is behind another solid block (through walls). */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onWall(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Block clicked = e.getClickedBlock();
        Location point = e.getInteractionPoint();
        if (clicked == null || point == null) return;
        Player p = e.getPlayer();
        PlayerData d = pl.data(p);
        if (d == null || d.bedrock) return;
        CheckCfg cc = pl.cfg.check("InvalidPlacement");
        if (!on(cc) || p.getPing() > pl.cfg.maxPing) return;
        World w = p.getWorld();
        Vector eye = p.getEyeLocation().toVector();
        Vector to = point.toVector();
        double dist = eye.distance(to);
        if (dist < 0.5) return;
        Vector dir = to.clone().subtract(eye).normalize();
        RayTraceResult r = w.rayTraceBlocks(p.getEyeLocation(), dir, dist, FluidCollisionMode.NEVER, true);
        if (r == null || r.getHitBlock() == null || r.getHitBlock().equals(clicked)) return;
        if (r.getHitPosition().distance(eye) >= dist - 0.1) return;
        S s = d.st(S.class, S::new);
        long now = System.currentTimeMillis();
        if (now - s.wallT > 3000) s.wallHits = 0;
        s.wallT = now;
        if (++s.wallHits >= cc.pi("hits", 2)) {
            if (pl.vl.flag(p, d, "InvalidPlacement", 1.5, 0.7, "interacted with " + clicked.getType() + " through " + r.getHitBlock().getType())) e.setCancelled(true);
        }
    }

    // ---- item use ---------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent e) {
        Player p = e.getPlayer();
        PlayerData d = pl.data(p);
        if (d == null || d.bedrock) return;
        CheckCfg cc = pl.cfg.check("FastUse");
        S s = d.st(S.class, S::new);
        long now = System.currentTimeMillis();
        Material m = e.getItem().getType();
        if (s.useItem != m || now - s.useStart > 10_000) { s.useItem = null; return; }
        s.useItem = null;
        if (!on(cc)) return;
        double ticks = m == Material.DRIED_KELP ? 16 : m == Material.HONEY_BOTTLE ? 40 : 32;
        double min = ticks * 50.0 * cc.p("min-ratio", 0.8) - Math.min(p.getPing(), 150);
        double elapsed = now - s.useStart;
        if (elapsed < min && pl.vl.flag(p, d, "FastUse", 1.5, 0.7, f("%s finished after %.0f ms (needs about %.0f ms)", m, elapsed, ticks * 50.0))) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBow(EntityShootBowEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        PlayerData d = pl.data(p);
        if (d == null || d.bedrock) return;
        CheckCfg cc = pl.cfg.check("FastBow");
        if (!on(cc) || e.getBow() == null || e.getBow().getType() != Material.BOW) return;
        S s = d.st(S.class, S::new);
        long now = System.currentTimeMillis();
        if (s.bowStart == 0 || now - s.bowStart > 60_000) return;
        double ticks = (now - s.bowStart + Math.min(p.getPing(), 150)) / 50.0;
        double fo = ticks / 20.0;
        fo = Math.min(1.0, (fo * fo + fo * 2.0) / 3.0);
        double tol = cc.p("tolerance", 0.2);
        if (e.getForce() > fo + tol && pl.vl.flag(p, d, "FastBow", 1.5, 0.75, f("force %.2f after %.0f ms (max about %.2f)", e.getForce(), ticks * 50.0, fo + tol))) {
            e.setCancelled(true);
        }
    }

    // ---- inventory --------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (e.getInventory().getHolder() instanceof Gui.Holder) return;
        PlayerData d = pl.data(p);
        if (d == null || d.bedrock) return;
        CheckCfg cc = pl.cfg.check("InventoryAutomation");
        if (!on(cc) || p.getGameMode() == GameMode.CREATIVE) return;
        S s = d.st(S.class, S::new);
        long now = System.currentTimeMillis();
        boolean cancel = false;

        s.clicks.addLast(now);
        trim(s.clicks, now, 1000);
        int max = cc.pi("max-clicks-per-second", 20);
        if (s.clicks.size() > max) {
            cancel |= pl.vl.flag(p, d, "InventoryAutomation", 1.0, 0.6, s.clicks.size() + " inventory clicks in one second (max " + max + ")");
        }

        // Moving at walking speed while clicking in an inventory (a vanilla client stops moving when a screen is open).
        if (d.hspd > cc.p("max-move-bps", 2.5) && !d.moveGrace(pl.cfg) && now - d.ice > 2500 && !Env.moveExempt(p)) {
            if (now - s.invT > 3000) s.invHits = 0;
            s.invT = now;
            if (++s.invHits >= cc.pi("move-clicks", 3)) {
                cancel |= pl.vl.flag(p, d, "InventoryAutomation", 1.0, 0.6, f("clicking in inventory while moving at %.1f b/s", d.hspd));
            }
        }
        if (cancel) e.setCancelled(true);
    }
}
