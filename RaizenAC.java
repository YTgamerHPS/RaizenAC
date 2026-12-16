package com.raizen.ac;

import com.github.retrooper.packetevents.PacketEvents;
import com.raizen.ac.Model.PlayerData;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** RaizenAC main class. Creates every module once and wires them together. */
public final class RaizenAC extends JavaPlugin {
    final ConcurrentHashMap<UUID, PlayerData> datas = new ConcurrentHashMap<>();
    final LongAdder pktIn = new LongAdder();
    final LongAdder pumped = new LongAdder();
    final LongAdder flagsTotal = new LongAdder();
    volatile double pumpAvgMs;
    volatile double pumpMaxMs;
    volatile int maxQueue = 400;
    volatile boolean debug;
    long startMs;

    Cfg cfg;
    Store store;
    Alerts alerts;
    Vl vl;
    Punish punish;
    Client client;
    Combat combat;
    Movement movement;
    Packets packets;
    Blocks blocks;
    Detect detect;
    Gui gui;
    PacketIn packetIn;

    @Override
    public void onEnable() {
        startMs = System.currentTimeMillis();
        cfg = new Cfg(this);
        cfg.load();
        store = new Store(this);
        store.start();
        alerts = new Alerts(this);
        vl = new Vl(this);
        punish = new Punish(this);
        client = new Client(this);
        combat = new Combat(this);
        movement = new Movement(this);
        packets = new Packets(this);
        blocks = new Blocks(this);
        detect = new Detect(this);
        gui = new Gui(this);

        getServer().getPluginManager().registerEvents(detect, this);
        getServer().getPluginManager().registerEvents(combat, this);
        getServer().getPluginManager().registerEvents(movement, this);
        getServer().getPluginManager().registerEvents(blocks, this);
        getServer().getPluginManager().registerEvents(gui, this);

        packetIn = new PacketIn(this);
        PacketEvents.getAPI().getEventManager().registerListener(packetIn);

        Cmd cmd = new Cmd(this);
        PluginCommand pc = getCommand("raizenac");
        if (pc != null) {
            pc.setExecutor(cmd);
            pc.setTabCompleter(cmd);
        }

        Bukkit.getScheduler().runTaskTimer(this, detect::pump, 1L, 1L);
        Bukkit.getScheduler().runTaskTimer(this, vl::tick, 20L, 20L);
        Bukkit.getScheduler().runTaskTimerAsynchronously(this,
                () -> store.purge(cfg.main.getInt("database.retention-days", 30)), 20L * 60, 20L * 3600 * 6);

        for (Player p : Bukkit.getOnlinePlayers()) detect.attach(p); // plugin loaded while players are online
        getLogger().info("RaizenAC enabled. Checks loaded: " + cfg.all().size() + ". Default modes are alert/monitor only.");
    }

    @Override
    public void onDisable() {
        if (packetIn != null) packetIn.active = false;
        Bukkit.getScheduler().cancelTasks(this);
        if (alerts != null) alerts.stop();
        if (store != null) store.stop();
        datas.clear();
    }

    PlayerData data(Player p) { return datas.get(p.getUniqueId()); }

    Component mm(String s) { return MiniMessage.miniMessage().deserialize(s); }

    /** Sends a message from messages.yml with the prefix and key/value placeholders. */
    void msg(CommandSender to, String key, String... kv) {
        to.sendMessage(alerts.mm(alerts.fill(cfg.msg(key), kv)));
    }

    /** Sends free text (MiniMessage) with the prefix. */
    void say(CommandSender to, String text) {
        to.sendMessage(mm(cfg.prefix() + text));
    }

    void debug(String s) {
        if (debug) getLogger().info("[debug] " + s);
    }
}
