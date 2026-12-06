package dev.knightsmp.mods.anti;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.storage.Database;
import dev.knightsmp.mods.storage.Sql;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.scheduler.BukkitTask;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Anti-Netherite Mode 1.2.0 (admin switch). While ON nobody can wear, hold or use netherite armour, tools or weapons:
 *  - armour and the offhand are emptied into the inventory (Ender Chest if full, ground if that is full too);
 *  - a netherite tool can never be the SELECTED hotbar item: selecting one jumps to the next hotbar slot without netherite
 *    (if all nine are netherite the held one is moved into the inventory);
 *  - using one (clicking, hitting, mining, swapping hands) is cancelled.
 * The "Anti-Netherite mode is On!" message is shown once per notice period, not every time.
 */
public final class AntiNetheriteManager {
    private static final Pattern ARMOUR = Pattern.compile("NETHERITE_(HELMET|CHESTPLATE|LEGGINGS|BOOTS)");
    private static final Pattern GEAR = Pattern.compile("NETHERITE_(HELMET|CHESTPLATE|LEGGINGS|BOOTS|SWORD|PICKAXE|AXE|SHOVEL|HOE|SPEAR)");
    private static final String KEY = "anti-netherite";
    private static final long ALERT_COOLDOWN_MS = 3000;

    private final KnightPlugin plugin;
    private volatile boolean on;
    private BukkitTask task;
    private final Map<UUID, Long> lastAlert = new HashMap<>();    // server thread only
    private final Map<UUID, Long> lastNotice = new HashMap<>();

    public AntiNetheriteManager(KnightPlugin plugin) { this.plugin = plugin; }

    public boolean isOn() { return on; }
    public static boolean isArmourPiece(ItemStack s) { return s != null && ARMOUR.matcher(s.getType().name()).matches(); }
    public static boolean isGear(ItemStack s) { return s != null && GEAR.matcher(s.getType().name()).matches(); }

    /** True while the mode is on and this player is holding netherite gear in the main hand. */
    public boolean holdingGear(Player p) { return on && isGear(p.getInventory().getItemInMainHand()); }

    public void load() throws Exception {
        String v = plugin.db.call(c -> {
            try (PreparedStatement ps = Database.bind(c, Sql.META_GET, KEY); ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }).get(10, TimeUnit.SECONDS);
        on = "on".equals(v);
    }

    public void start() { task = Bukkit.getScheduler().runTaskTimer(plugin, this::sweep, 2L, 2L); }
    public void shutdown() { if (task != null) task.cancel(); }

    /** Saves the switch; when turned on, everybody online is cleaned up right away. */
    public void setOn(boolean value, Consumer<Boolean> done) {
        plugin.db.call(c -> Database.run(c, Sql.META_SET, KEY, value ? "on" : "off") == 1).whenComplete((ok, ex) -> {
            try {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (ex != null || !Boolean.TRUE.equals(ok)) { done.accept(false); return; }
                    on = value;
                    if (value) for (Player p : Bukkit.getOnlinePlayers()) clean(p);
                    done.accept(true);
                });
            } catch (IllegalPluginAccessException ignored) { /* disabling */ }
        });
    }

    private void sweep() {
        if (!on) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (wearing(p)) alertAdmins(p);
            clean(p);
        }
    }

    private boolean wearing(Player p) {
        PlayerInventory inv = p.getInventory();
        return isGear(inv.getHelmet()) || isGear(inv.getChestplate()) || isGear(inv.getLeggings())
                || isGear(inv.getBoots()) || isGear(inv.getItemInOffHand());
    }

    /** Removes worn netherite and fixes the held slot; shows the notice (once per period) if anything changed. */
    public void clean(Player p) {
        boolean changed = unequipWorn(p) > 0;
        if (fixHeld(p)) changed = true;
        if (changed) notice(p);
    }

    /** The "Anti-Netherite mode is On!" message, shown at most once per notice period per player. */
    public void notice(Player p) {
        long period = Math.max(1, plugin.getConfig().getLong("anti.notice-seconds", 20)) * 1000L;
        long now = System.currentTimeMillis();
        Long last = lastNotice.get(p.getUniqueId());
        if (last != null && now - last < period) return;
        lastNotice.put(p.getUniqueId(), now);
        plugin.send(p, "anti-unequipped");
    }

    /** Armour pieces and the offhand go into the inventory / Ender Chest. @return items moved. */
    private int unequipWorn(Player p) {
        PlayerInventory inv = p.getInventory();
        List<ItemStack> taken = new ArrayList<>();
        if (isGear(inv.getHelmet())) { taken.add(inv.getHelmet().clone()); inv.setHelmet(null); }
        if (isGear(inv.getChestplate())) { taken.add(inv.getChestplate().clone()); inv.setChestplate(null); }
        if (isGear(inv.getLeggings())) { taken.add(inv.getLeggings().clone()); inv.setLeggings(null); }
        if (isGear(inv.getBoots())) { taken.add(inv.getBoots().clone()); inv.setBoots(null); }
        if (isGear(inv.getItemInOffHand())) { taken.add(inv.getItemInOffHand().clone()); inv.setItemInOffHand(null); }
        for (ItemStack it : taken) store(p, it, -1);
        return taken.size();
    }

    /**
     * If the selected hotbar item is netherite gear, select the next hotbar slot that holds no netherite gear (empty is fine).
     * If every hotbar slot is netherite gear, the held item is moved into the inventory instead.
     * @return true if something was changed
     */
    public boolean fixHeld(Player p) {
        PlayerInventory inv = p.getInventory();
        int held = inv.getHeldItemSlot();
        if (!isGear(inv.getItem(held))) return false;
        int safe = safeSlot(inv, held, 1);
        if (safe >= 0) { inv.setHeldItemSlot(safe); return true; }
        ItemStack it = inv.getItem(held).clone();
        inv.setItem(held, null);
        store(p, it, held);
        return true;
    }

    /** First hotbar slot after {@code from}, walking in direction {@code step} (+1/-1), that holds no netherite gear; -1 if none. */
    public static int safeSlot(PlayerInventory inv, int from, int step) {
        for (int i = 1; i <= 9; i++) {
            int slot = Math.floorMod(from + step * i, 9);
            if (!isGear(inv.getItem(slot))) return slot;
        }
        return -1;
    }

    /** Inventory first (never the held slot), then the Ender Chest, then the ground. Tells the player when the inventory was full. */
    private void store(Player p, ItemStack item, int heldSlot) {
        PlayerInventory inv = p.getInventory();
        if (placeInStorage(inv, item, heldSlot)) return;
        plugin.send(p, "anti-ender");
        for (ItemStack rest : p.getEnderChest().addItem(item).values()) {
            plugin.send(p, "anti-ender-full");
            p.getWorld().dropItemNaturally(p.getLocation(), rest);
        }
    }

    private static boolean placeInStorage(PlayerInventory inv, ItemStack item, int heldSlot) {
        for (int pass = 0; pass < 2; pass++) {
            int from = pass == 0 ? 9 : 0, to = pass == 0 ? 36 : 9;
            for (int slot = from; slot < to; slot++) {
                if (slot == heldSlot) continue;
                ItemStack cur = inv.getItem(slot);
                if (cur == null || cur.getType().isAir()) { inv.setItem(slot, item); return true; }
            }
        }
        return false;
    }

    /** A player tried to put netherite on while the mode is on. */
    public void attempt(Player p) {
        plugin.send(p, "anti-attempt");
        alertAdmins(p);
    }

    private void alertAdmins(Player p) {
        long now = System.currentTimeMillis();
        Long last = lastAlert.get(p.getUniqueId());
        if (last != null && now - last < ALERT_COOLDOWN_MS) return;
        lastAlert.put(p.getUniqueId(), now);
        plugin.getLogger().info("[ANTI-NETHERITE] " + p.getName() + " tried to wear netherite.");
        for (Player a : Bukkit.getOnlinePlayers())
            if (plugin.admins.isAdmin(a)) plugin.send(a, "anti-admin-alert", "%player%", p.getName());
    }
}
