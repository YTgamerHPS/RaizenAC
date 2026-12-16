package com.raizen.ac;

import com.raizen.ac.Model.Evidence;
import com.raizen.ac.Model.PlayerData;
import com.raizen.ac.Model.Risk;
import com.raizen.ac.Model.VlState;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

/** Investigation GUI opened with /raizenac inspect <player>. Read-only; buttons run permission-checked actions. */
final class Gui implements Listener {
    private final RaizenAC pl;

    Gui(RaizenAC pl) { this.pl = pl; }

    static final class Holder implements InventoryHolder {
        Inventory inv;
        UUID target;

        @Override
        public Inventory getInventory() { return inv; }
    }

    private Component c(String s) { return pl.alerts.mm("<!italic>" + s); }

    private ItemStack item(Material m, String name, List<String> lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(c(name));
        List<Component> l = new ArrayList<>();
        for (String s : lore) l.add(c(s));
        meta.lore(l);
        it.setItemMeta(meta);
        return it;
    }

    void open(Player staff, Player target) {
        PlayerData d = pl.data(target);
        if (d == null) { pl.msg(staff, "player-not-found"); return; }
        Holder h = new Holder();
        h.target = target.getUniqueId();
        Inventory inv = Bukkit.createInventory(h, 27, c("<dark_red>RaizenAC <gray>" + target.getName()));
        h.inv = inv;

        Client.Profile pr = pl.client.profiles.get(target.getUniqueId());
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta sm = (SkullMeta) head.getItemMeta();
        sm.setOwningPlayer(target);
        sm.displayName(c("<yellow>" + target.getName()));
        List<Component> hl = new ArrayList<>();
        hl.add(c("<gray>Ping: <white>" + target.getPing() + " ms"));
        hl.add(c("<gray>World: <white>" + target.getWorld().getName()));
        hl.add(c("<gray>Bedrock: <white>" + d.bedrock));
        hl.add(c("<gray>Exempt: <white>" + pl.cfg.exempt(target.getUniqueId()) + " <gray>Trusted: <white>" + pl.cfg.trusted(target.getUniqueId())));
        sm.lore(hl);
        head.setItemMeta(sm);
        inv.setItem(4, head);

        List<String> cl = new ArrayList<>();
        if (pr == null) cl.add("<gray>No analysis yet. Use Recheck.");
        else {
            cl.add("<gray>Brand: <white>" + pr.brand + " <dark_gray>(client-reported)");
            cl.add("<gray>Version: <white>" + pr.version);
            cl.add("<gray>Join risk: <white>" + pr.risk + " <dark_gray>(score " + pr.score + ")");
            for (Client.Signal s : pr.signals) if (s.kind().equals("SUSPICIOUS")) cl.add("<red>! <gray>" + s.text());
        }
        inv.setItem(10, item(Material.PAPER, "<aqua>Client information", cl));

        List<String> vl = new ArrayList<>();
        Iterator<Map.Entry<String, VlState>> it = d.vl.entrySet().iterator();
        int n = 0;
        while (it.hasNext() && n < 10) {
            Map.Entry<String, VlState> en = it.next();
            vl.add("<white>" + en.getKey() + " <gray>vl " + String.format(Locale.ROOT, "%.1f", en.getValue().vl)
                    + " conf " + String.format(Locale.ROOT, "%.0f%%", en.getValue().conf * 100) + " flags " + en.getValue().flags);
            n++;
        }
        if (vl.isEmpty()) vl.add("<green>No active violations");
        inv.setItem(12, item(Material.BOOK, "<gold>Violations", vl));

        List<String> ev = new ArrayList<>();
        Evidence[] arr = d.evidence.toArray(new Evidence[0]);
        for (int i = arr.length - 1; i >= 0 && ev.size() < 6; i--) ev.add("<white>" + arr[i].check() + " <gray>" + arr[i].text());
        if (ev.isEmpty()) ev.add("<green>No evidence recorded");
        inv.setItem(14, item(Material.WRITABLE_BOOK, "<gold>Latest evidence", ev));

        Risk r = pr == null ? Risk.LOW : pr.risk;
        Material rm = r == Risk.HIGH ? Material.RED_WOOL : r == Risk.MEDIUM ? Material.YELLOW_WOOL : Material.LIME_WOOL;
        inv.setItem(16, item(rm, "<white>Join risk: " + r, List.of("<gray>Based on unverified client signals only.", "<gray>Never an automatic punishment.")));

        inv.setItem(20, item(Material.COMPASS, "<green>Recheck client", List.of("<gray>Runs the join analysis again.")));
        inv.setItem(22, item(Material.ENDER_PEARL, "<light_purple>Teleport to player", List.of("<gray>Requires raizenac.teleport")));
        inv.setItem(24, item(Material.BARRIER, "<red>Reset violations", List.of("<gray>Requires raizenac.violations.reset")));
        staff.openInventory(inv);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Holder h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player staff)) return;
        Player t = Bukkit.getPlayer(h.target);
        if (t == null) { staff.closeInventory(); return; }
        PlayerData d = pl.data(t);
        if (d == null) return;
        int slot = e.getRawSlot();
        if (slot == 20 && staff.hasPermission("raizenac.recheck")) {
            pl.client.analyze(t, d, false);
            open(staff, t);
        } else if (slot == 22 && staff.hasPermission("raizenac.teleport")) {
            staff.closeInventory();
            staff.teleport(t.getLocation());
        } else if (slot == 24 && staff.hasPermission("raizenac.violations.reset")) {
            pl.vl.resetAll(d);
            open(staff, t);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Holder) e.setCancelled(true);
    }
}
