package com.raizen.ac;

import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.raizen.ac.Model.Pkt;
import com.raizen.ac.Model.PlayerData;
import java.util.UUID;

/**
 * Runs on the netty thread. It only copies a few primitive fields into an immutable record and queues it.
 * No Bukkit API and no world access happens here; the checks run later on the main thread (see Detect.pump).
 */
final class PacketIn extends PacketListenerAbstract {
    private final RaizenAC pl;
    volatile boolean active = true;

    PacketIn(RaizenAC pl) {
        super(PacketListenerPriority.LOW);
        this.pl = pl;
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent e) {
        if (!active) return;
        boolean fly = WrapperPlayClientPlayerFlying.isFlying(e.getPacketType());
        boolean swing = e.getPacketType() == PacketType.Play.Client.ANIMATION;
        if (!fly && !swing) return;
        User u = e.getUser();
        if (u == null) return;
        UUID id = u.getUUID();
        if (id == null) return;
        PlayerData d = pl.datas.get(id);
        if (d == null || d.bedrock) return;
        long ns = System.nanoTime();
        if (d.clientVer == null) {
            try { d.clientVer = u.getClientVersion().name(); } catch (Throwable ignored) { /* version not known yet */ }
        }
        pl.pktIn.increment();
        if (d.qn.get() > pl.maxQueue) { d.overflow++; return; }
        Pkt k;
        if (fly) {
            WrapperPlayClientPlayerFlying w = new WrapperPlayClientPlayerFlying(e);
            com.github.retrooper.packetevents.protocol.world.Location l = w.getLocation();
            k = new Pkt(Model.FLY, ns, l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch(), w.isOnGround(), w.hasPositionChanged(), w.hasRotationChanged());
        } else {
            k = new Pkt(Model.SWING, ns, 0, 0, 0, 0f, 0f, false, false, false);
        }
        d.q.add(k);
        d.qn.incrementAndGet();
    }
}
