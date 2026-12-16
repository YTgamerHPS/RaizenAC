package com.raizen.ac;

import com.raizen.ac.Model.Pkt;
import com.raizen.ac.Model.PlayerData;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerRiptideEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.event.player.PlayerVelocityEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;

/**
 * Player lifecycle, the "legitimate movement change" grace windows (teleport, knockback, elytra, vehicles, ...)
 * and the one-per-tick pump that hands queued packets to the check modules in their original order.
 */
final class Detect implements Listener {
    private final RaizenAC pl;

    Detect(RaizenAC pl) { this.pl = pl; }

    /** Creates the data object for a player (join, or already online during a plugin reload). */
    void attach(Player p) {
        PlayerData d = new PlayerData(p.getUniqueId(), p.getName());
        d.bedrock = Env.bedrock(p);
        pl.datas.put(p.getUniqueId(), d);
        pl.client.noteJoin(p, d);
        pl.client.scheduleJoin(p);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) { attach(e.getPlayer()); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        pl.datas.remove(e.getPlayer().getUniqueId());
        pl.client.remove(e.getPlayer().getUniqueId());
        pl.alerts.off.remove(e.getPlayer().getUniqueId());
    }

    private PlayerData d(org.bukkit.entity.Entity e) {
        return e instanceof Player p ? pl.data(p) : null;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onTeleport(PlayerTeleportEvent e) {
        PlayerData d = pl.data(e.getPlayer());
        if (d != null) { d.tp = System.currentTimeMillis(); d.posValid = false; }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onVelocity(PlayerVelocityEvent e) {
        PlayerData d = pl.data(e.getPlayer());
        if (d != null) d.vel = System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDamage(EntityDamageEvent e) {
        PlayerData d = d(e.getEntity());
        if (d != null) d.dmg = System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onGlide(EntityToggleGlideEvent e) {
        PlayerData d = d(e.getEntity());
        if (d != null) d.glide = System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRiptide(PlayerRiptideEvent e) {
        PlayerData d = pl.data(e.getPlayer());
        if (d != null) d.riptide = System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEnter(VehicleEnterEvent e) {
        PlayerData d = d(e.getEntered());
        if (d != null) d.vehicle = System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onExit(VehicleExitEvent e) {
        PlayerData d = d(e.getExited());
        if (d != null) d.vehicle = System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent e) {
        PlayerData d = pl.data(e.getPlayer());
        if (d != null) { d.respawn = System.currentTimeMillis(); d.posValid = false; }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorld(PlayerChangedWorldEvent e) {
        PlayerData d = pl.data(e.getPlayer());
        if (d != null) { d.world = System.currentTimeMillis(); d.posValid = false; }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onGm(PlayerGameModeChangeEvent e) {
        PlayerData d = pl.data(e.getPlayer());
        if (d != null) d.gm = System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onFlight(PlayerToggleFlightEvent e) {
        PlayerData d = pl.data(e.getPlayer());
        if (d != null) d.flight = System.currentTimeMillis();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEffect(EntityPotionEffectEvent e) {
        PlayerData d = d(e.getEntity());
        if (d != null) d.effect = System.currentTimeMillis();
    }

    /** Runs every tick: drains each player's packet queue in arrival order and runs the modules. */
    void pump() {
        long t0 = System.nanoTime();
        for (Player p : Bukkit.getOnlinePlayers()) {
            PlayerData d = pl.datas.get(p.getUniqueId());
            if (d == null || d.bedrock) continue;
            Pkt k;
            int n = 0;
            while (n < 600 && (k = d.q.poll()) != null) {
                d.qn.decrementAndGet();
                n++;
                try {
                    if (k.type() == Model.FLY) {
                        pl.packets.flying(p, d, k);
                        pl.movement.flying(p, d, k);
                        pl.combat.rotation(p, d, k);
                        if (k.pos()) { d.px = k.x(); d.py = k.y(); d.pz = k.z(); d.posValid = true; }
                        if (k.rot()) { d.yaw = k.yaw(); d.pitch = k.pitch(); }
                        d.ground = k.ground();
                    } else if (k.type() == Model.SWING) {
                        pl.combat.swing(p, d, k);
                        pl.packets.swing(p, d, k);
                    }
                    pl.pumped.increment();
                } catch (Throwable t) {
                    pl.debug("pump error for " + p.getName() + ": " + t);
                }
            }
        }
        double ms = (System.nanoTime() - t0) / 1.0e6;
        pl.pumpAvgMs = pl.pumpAvgMs * 0.95 + ms * 0.05;
        if (ms > pl.pumpMaxMs) pl.pumpMaxMs = ms;
    }
}
