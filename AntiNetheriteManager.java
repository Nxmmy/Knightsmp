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
 * Anti-Netherite Mode (admin switch). While ON nobody may wear or hold netherite armour, tools or weapons: such items are
 * moved out of the armour, offhand and hand slots into the inventory (or the Ender Chest if the inventory is full).
 * Attempts to put them on are cancelled and reported to every online admin in red.
 */
public final class AntiNetheriteManager {
    private static final Pattern ARMOUR = Pattern.compile("NETHERITE_(HELMET|CHESTPLATE|LEGGINGS|BOOTS)");
    private static final Pattern GEAR = Pattern.compile("NETHERITE_(HELMET|CHESTPLATE|LEGGINGS|BOOTS|SWORD|PICKAXE|AXE|SHOVEL|HOE|SPEAR)");
    private static final String KEY = "anti-netherite";
    private static final long ALERT_COOLDOWN_MS = 3000;

    private final KnightPlugin plugin;
    private volatile boolean on;
    private BukkitTask task;
    private final Map<UUID, Long> lastAlert = new HashMap<>();   // server thread only

    public AntiNetheriteManager(KnightPlugin plugin) { this.plugin = plugin; }

    public boolean isOn() { return on; }
    public static boolean isArmourPiece(ItemStack s) { return s != null && ARMOUR.matcher(s.getType().name()).matches(); }
    public static boolean isGear(ItemStack s) { return s != null && GEAR.matcher(s.getType().name()).matches(); }

    /** Reads the saved state (blocking, called once at startup). */
    public void load() throws Exception {
        String v = plugin.db.call(c -> {
            try (PreparedStatement ps = Database.bind(c, Sql.META_GET, KEY); ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }).get(10, TimeUnit.SECONDS);
        on = "on".equals(v);
    }

    public void start() { task = Bukkit.getScheduler().runTaskTimer(plugin, this::sweep, 10L, 10L); }
    public void shutdown() { if (task != null) task.cancel(); }

    /** Saves the switch; when turned on, everybody online is unequipped right away. */
    public void setOn(boolean value, Consumer<Boolean> done) {
        plugin.db.call(c -> Database.run(c, Sql.META_SET, KEY, value ? "on" : "off") == 1).whenComplete((ok, ex) -> {
            try {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (ex != null || !Boolean.TRUE.equals(ok)) { done.accept(false); return; }
                    on = value;
                    if (value) for (Player p : Bukkit.getOnlinePlayers()) unequip(p, true);
                    done.accept(true);
                });
            } catch (IllegalPluginAccessException ignored) { /* disabling */ }
        });
    }

    private void sweep() {
        if (!on) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (wearing(p)) alertAdmins(p);
            unequip(p, true);
        }
    }

    private boolean wearing(Player p) {
        PlayerInventory inv = p.getInventory();
        return isGear(inv.getHelmet()) || isGear(inv.getChestplate()) || isGear(inv.getLeggings())
                || isGear(inv.getBoots()) || isGear(inv.getItemInOffHand());
    }

    /**
     * Moves every netherite armour/tool/weapon out of the armour, offhand and hand slots into the inventory.
     * Overflow goes to the Ender Chest, and anything that does not fit there is dropped at the player's feet.
     * @return how many items were moved
     */
    public int unequip(Player p, boolean notify) {
        PlayerInventory inv = p.getInventory();
        List<ItemStack> taken = new ArrayList<>();
        if (isGear(inv.getHelmet())) { taken.add(inv.getHelmet().clone()); inv.setHelmet(null); }
        if (isGear(inv.getChestplate())) { taken.add(inv.getChestplate().clone()); inv.setChestplate(null); }
        if (isGear(inv.getLeggings())) { taken.add(inv.getLeggings().clone()); inv.setLeggings(null); }
        if (isGear(inv.getBoots())) { taken.add(inv.getBoots().clone()); inv.setBoots(null); }
        if (isGear(inv.getItemInOffHand())) { taken.add(inv.getItemInOffHand().clone()); inv.setItemInOffHand(null); }
        if (isGear(inv.getItemInMainHand())) { taken.add(inv.getItemInMainHand().clone()); inv.setItemInMainHand(null); }
        if (taken.isEmpty()) return 0;
        if (notify) plugin.send(p, "anti-unequipped");
        boolean overflow = false, dropped = false;
        for (ItemStack it : taken) {
            for (ItemStack left : inv.addItem(it).values()) {
                overflow = true;
                for (ItemStack e : p.getEnderChest().addItem(left).values()) {
                    dropped = true;
                    p.getWorld().dropItemNaturally(p.getLocation(), e);
                }
            }
        }
        if (notify && overflow) plugin.send(p, "anti-ender");
        if (notify && dropped) plugin.send(p, "anti-ender-full");
        return taken.size();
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
