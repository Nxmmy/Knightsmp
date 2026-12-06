package dev.knightsmp.mods.listeners;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.gui.Menu;
import dev.knightsmp.mods.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class Listeners implements Listener {
    private final KnightPlugin plugin;
    public Listeners(KnightPlugin plugin) { this.plugin = plugin; }

    // ---------- account lifecycle ----------
    @EventHandler
    public void onPreLogin(AsyncPlayerPreLoginEvent e) {
        long banned = plugin.offend.remaining(e.getUniqueId());
        if (banned > 0) {
            e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, Text.c(plugin.raw("offend-kick", "%time%", dev.knightsmp.mods.fun.OffendManager.describe(banned))));
            return;
        }
        try { plugin.economy.loadBlocking(e.getUniqueId(), e.getName()); }
        catch (Exception ex) {
            plugin.getLogger().severe("Could not load account for " + e.getName() + ": " + ex.getMessage());
            e.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, Text.c("&cKnightSMP could not load your data. Please try again shortly."));
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        plugin.bounty.onJoin(p);
        plugin.hud.attach(p);
        plugin.stats.onJoin(p);
        plugin.settings.applyAll(p);        // re-applies saved per-player settings (e.g. Mob Spawn) after every login
        plugin.admins.onJoin(p);            // admins: operator status and [ADMIN] badge
        plugin.king.onJoin(p);              // clears a leftover King glow
        if (plugin.anti.isOn()) Bukkit.getScheduler().runTaskLater(plugin, () -> plugin.anti.clean(p), 20L);
        plugin.kits.giveStarter(p);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        // Combat-log punishment: only for genuine disconnects/timeouts, never for server shutdown or admin kicks.
        if (plugin.combat.inCombat(p) && !plugin.isStopping()) {
            PlayerQuitEvent.QuitReason r = e.getReason();
            boolean genuine = r == PlayerQuitEvent.QuitReason.DISCONNECTED
                    || (r == PlayerQuitEvent.QuitReason.TIMED_OUT && plugin.getConfig().getBoolean("combat.punish-timeouts", true));
            if (genuine) {
                if (plugin.getConfig().getBoolean("combat.logout.broadcast", true)) plugin.broadcast("combat-logout-broadcast", "%player%", p.getName());
                if ("KILL".equalsIgnoreCase(plugin.getConfig().getString("combat.logout.punishment", "KILL"))) p.setHealth(0.0); // drops items, counts as PvP death
                for (String cmd : plugin.getConfig().getStringList("combat.logout.commands"))
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.replace("%player%", p.getName()));
            }
        }
        plugin.combat.untag(p);
        plugin.countdown.cancelFor(p, null);
        plugin.tp.onQuit(p);
        plugin.fx.onQuit(p);
        plugin.stats.onQuit(p);
        plugin.hud.detach(p);
    }

    // ---------- combat ----------
    private Player attacker(Entity d) {
        if (d instanceof Player p) return p;
        if (d instanceof Projectile pr && pr.getShooter() instanceof Player s) return s;
        return null;
    }

    /** Teammates (/rteam) cannot damage each other (config team.friendly-fire: false). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeamDamage(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim) || plugin.getConfig().getBoolean("team.friendly-fire", false)) return;
        Entity d = e.getDamager();
        Player attacker = d instanceof Player pl ? pl : (d instanceof Projectile pr && pr.getShooter() instanceof Player s ? s : null);
        if (attacker == null || !plugin.teams.areTeammates(attacker.getUniqueId(), victim.getUniqueId())) return;
        e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player victim)) return;
        Player atk = attacker(e.getDamager());
        if (atk == null || atk.getUniqueId().equals(victim.getUniqueId()) || e.getFinalDamage() <= 0) return;
        plugin.combat.tag(atk);
        plugin.combat.tag(victim);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && e.getFinalDamage() > 0 && plugin.countdown.isPending(p)
                && (plugin.getConfig().getBoolean("home.cancel-on-damage", true)))
            plugin.countdown.cancelFor(p, "damage");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        plugin.bounty.handleDeath(victim);
        plugin.stats.onDeath(victim);
        plugin.combat.untag(victim);
    }

    /** Mob Spawn (per player): natural spawns are cancelled near every player who turned Mob Spawn Closed. */
    @EventHandler(ignoreCancelled = true)
    public void onNaturalSpawn(CreatureSpawnEvent e) {
        if (e.getSpawnReason() != CreatureSpawnEvent.SpawnReason.NATURAL) return;
        if (!plugin.getConfig().getBoolean("mob-spawn.enabled", true)) return;
        double radius = Math.max(0, plugin.getConfig().getDouble("mob-spawn.radius", 64));
        double r2 = radius * radius;
        org.bukkit.Location at = e.getLocation();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!p.getWorld().equals(at.getWorld())) continue;
            double dx = p.getLocation().getX() - at.getX(), dz = p.getLocation().getZ() - at.getZ();
            if (dx * dx + dz * dz <= r2 && plugin.settings.mobSpawnClosed(p)) { e.setCancelled(true); return; }
        }
    }

    /**
     * Anti-Netherite: cancels every inventory click that would put netherite on a player:
     *  - placing it from the cursor into an armour slot or the offhand,
     *  - swapping it in with a number key or the offhand key,
     *  - shift-clicking an armour piece (vanilla auto-equips it, from the player's own inventory or from a chest).
     * Taking armour OFF with a click is always allowed.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEquipClick(org.bukkit.event.inventory.InventoryClickEvent e) {
        if (!plugin.anti.isOn() || !(e.getWhoClicked() instanceof Player p)) return;
        if (e.getView().getTopInventory().getHolder() instanceof dev.knightsmp.mods.gui.Menu) return;   // menus cancel their own clicks
        boolean armourOrOffhandSlot = e.getClickedInventory() instanceof org.bukkit.inventory.PlayerInventory
                && (e.getSlotType() == org.bukkit.event.inventory.InventoryType.SlotType.ARMOR || e.getSlot() == 40);

        org.bukkit.inventory.ItemStack incoming = null;
        switch (e.getAction()) {
            case PLACE_ALL, PLACE_ONE, PLACE_SOME, SWAP_WITH_CURSOR -> incoming = e.getCursor();
            case HOTBAR_SWAP -> {
                int button = e.getHotbarButton();                                   // -1 = the offhand key
                incoming = button >= 0 ? p.getInventory().getItem(button) : p.getInventory().getItemInOffHand();
            }
            case MOVE_TO_OTHER_INVENTORY -> {
                boolean fromArmourSlot = armourOrOffhandSlot;                       // shift-click OFF an armour slot is allowed
                if (!fromArmourSlot && dev.knightsmp.mods.anti.AntiNetheriteManager.isArmourPiece(e.getCurrentItem())) {
                    e.setCancelled(true);
                    plugin.anti.attempt(p);
                }
                return;
            }
            default -> { return; }
        }
        if (armourOrOffhandSlot && dev.knightsmp.mods.anti.AntiNetheriteManager.isGear(incoming)) {
            e.setCancelled(true);
            plugin.anti.attempt(p);
        }
    }

    /** Anti-Netherite: dispensers cannot put netherite armour on players either. */
    @EventHandler(ignoreCancelled = true)
    public void onDispenseArmour(org.bukkit.event.block.BlockDispenseArmorEvent e) {
        if (!plugin.anti.isOn() || !(e.getTargetEntity() instanceof Player p)) return;
        if (!dev.knightsmp.mods.anti.AntiNetheriteManager.isArmourPiece(e.getItem())) return;
        e.setCancelled(true);
        plugin.anti.attempt(p);
    }

    /** Anti-Netherite 1.2.0: scrolling/pressing onto a netherite tool jumps to a hotbar slot without netherite instead. */
    @EventHandler(ignoreCancelled = true)
    public void onHeldChange(org.bukkit.event.player.PlayerItemHeldEvent e) {
        if (!plugin.anti.isOn()) return;
        Player p = e.getPlayer();
        org.bukkit.inventory.PlayerInventory inv = p.getInventory();
        if (!dev.knightsmp.mods.anti.AntiNetheriteManager.isGear(inv.getItem(e.getNewSlot()))) return;
        e.setCancelled(true);                                   // stay on the previous slot ...
        int prev = e.getPreviousSlot(), next = e.getNewSlot();
        int step = (next > prev || (prev == 8 && next == 0)) ? 1 : -1;
        int safe = dev.knightsmp.mods.anti.AntiNetheriteManager.safeSlot(inv, next, step);
        if (safe >= 0 && safe != prev) Bukkit.getScheduler().runTask(plugin, () -> inv.setHeldItemSlot(safe));   // ... or go to the next safe one
        plugin.anti.notice(p);
    }

    /** Anti-Netherite 1.2.0: netherite tools cannot be used - no clicking, hitting, mining or hand swapping with them. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGearInteract(org.bukkit.event.player.PlayerInteractEvent e) {
        if (!plugin.anti.holdingGear(e.getPlayer())) return;
        e.setCancelled(true);
        plugin.anti.notice(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGearHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p) || !plugin.anti.holdingGear(p)) return;
        e.setCancelled(true);
        plugin.anti.notice(p);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGearBreak(org.bukkit.event.block.BlockBreakEvent e) {
        if (!plugin.anti.holdingGear(e.getPlayer())) return;
        e.setCancelled(true);
        plugin.anti.notice(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGearDamageBlock(org.bukkit.event.block.BlockDamageEvent e) {
        if (!plugin.anti.holdingGear(e.getPlayer())) return;
        e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGearSwap(org.bukkit.event.player.PlayerSwapHandItemsEvent e) {
        if (!plugin.anti.isOn()) return;
        if (dev.knightsmp.mods.anti.AntiNetheriteManager.isGear(e.getMainHandItem()) || dev.knightsmp.mods.anti.AntiNetheriteManager.isGear(e.getOffHandItem())) {
            e.setCancelled(true);
            plugin.anti.notice(e.getPlayer());
        }
    }

    /** Anti-Netherite: cancels right-clicking a netherite armour piece (vanilla equips it from the hand). */
    @EventHandler(ignoreCancelled = true)
    public void onEquipInteract(org.bukkit.event.player.PlayerInteractEvent e) {
        if (!plugin.anti.isOn()) return;
        if (e.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_AIR && e.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) return;
        if (!dev.knightsmp.mods.anti.AntiNetheriteManager.isArmourPiece(e.getItem())) return;
        e.setCancelled(true);
        plugin.anti.attempt(e.getPlayer());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) { plugin.stats.onRespawn(e.getPlayer()); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        String gmLabel = e.getMessage().substring(1).trim().split("\\s+")[0].toLowerCase(Locale.ROOT);
        int gmNamespace = gmLabel.indexOf(':');
        if (gmNamespace >= 0) gmLabel = gmLabel.substring(gmNamespace + 1);
        if (plugin.admins.isAdmin(p) && (gmLabel.equals("gamemode") || gmLabel.equals("gm"))) {   // admins have full access except gamemode
            e.setCancelled(true);
            plugin.send(p, "gamemode-locked");
            return;
        }
        if (plugin.getConfig().getBoolean("tps.override-paper-tps", true) && e.getMessage().trim().toLowerCase(Locale.ROOT).matches("^/tps(\\s.*)?$")) {
            e.setCancelled(true);                      // Paper's own /tps (server TPS) is replaced for players; the console keeps it
            plugin.spawn.tps(p);
            return;
        }
        if (!plugin.combat.inCombat(p)) return;
        String msg = e.getMessage().substring(1).trim();
        if (msg.isEmpty()) return;
        String label = msg.split("\\s+")[0].toLowerCase(Locale.ROOT);
        int colon = label.indexOf(':');
        if (colon >= 0) label = label.substring(colon + 1);
        Set<String> blocked = new HashSet<>();
        for (String s : plugin.getConfig().getStringList("combat.blocked-commands")) blocked.add(s.toLowerCase(Locale.ROOT));
        boolean hit = blocked.contains(label);
        if (!hit) {
            Command c = Bukkit.getCommandMap().getCommand(label); // resolves aliases of other plugins
            if (c != null) {
                if (blocked.contains(c.getName().toLowerCase(Locale.ROOT))) hit = true;
                for (String al : c.getAliases()) if (blocked.contains(al.toLowerCase(Locale.ROOT))) hit = true;
            }
        }
        if (hit) { e.setCancelled(true); plugin.send(p, "combat-command-blocked", "%seconds%", plugin.combat.remaining(p)); }
    }

    // ---------- GUI ----------
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        e.setCancelled(true); // nothing may be moved in or out of a menu - prevents duplication
        if (e.getClickedInventory() == null || e.getClickedInventory() != e.getView().getTopInventory()) return;
        if (e.getWhoClicked() instanceof Player) menu.click(e);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }
}
