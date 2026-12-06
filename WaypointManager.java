package dev.knightsmp.mods.fun;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.storage.Database;
import dev.knightsmp.mods.storage.Sql;
import dev.knightsmp.mods.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.bukkit.entity.Entity;

/** Floating text waypoints: /wp add, /wp list, /wp rename <old> <new>. Saved in SQLite. */
public final class WaypointManager {
    private record Waypoint(String name, double x, double y, double z, String world, UUID owner) {}

    private final KnightPlugin plugin;
    private final NamespacedKey wpKey;
    private final Map<String, Waypoint> waypoints = new HashMap<>();  // name -> waypoint (global, shared)

    public WaypointManager(KnightPlugin plugin) { this.plugin = plugin; this.wpKey = new NamespacedKey(plugin, "waypoint"); }

    public void load() throws Exception {
        plugin.db.call(c -> {
            try (PreparedStatement ps = Database.bind(c, Sql.WP_ALL); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    double x = rs.getDouble(2), y = rs.getDouble(3), z = rs.getDouble(4);
                    String world = rs.getString(5);
                    UUID owner = UUID.fromString(rs.getString(6));
                    waypoints.put(name, new Waypoint(name, x, y, z, world, owner));
                }
            }
            return null;
        }).get(10, TimeUnit.SECONDS);
    }

    /** Add a waypoint at the player's location. */
    public void add(Player p, String name) {
        if (name == null || name.isBlank()) { plugin.send(p, "wp-invalid-name"); return; }
        if (waypoints.containsKey(name)) { plugin.send(p, "wp-exists", "%name%", name); return; }
        Location loc = p.getLocation();
        Waypoint wp = new Waypoint(name, loc.getX(), loc.getY(), loc.getZ(), loc.getWorld().getName(), p.getUniqueId());
        waypoints.put(name, wp);
        save(wp);
        spawnText(wp);
        plugin.send(p, "wp-added", "%name%", name);
    }

    /** List all waypoints. */
    public void list(Player p) {
        if (waypoints.isEmpty()) { plugin.send(p, "wp-none"); return; }
        plugin.send(p, "wp-list-header");
        for (Waypoint wp : waypoints.values()) {
            Player owner = Bukkit.getPlayer(wp.owner());
            String ownerName = owner == null ? wp.owner().toString() : owner.getName();
            plugin.send(p, "wp-list-entry", "%name%", wp.name(), "%x%", Math.round(wp.x()), "%y%", Math.round(wp.y()), "%z%", Math.round(wp.z()), "%owner%", ownerName);
        }
    }

    /** Rename a waypoint. */
    public void rename(Player p, String oldName, String newName) {
        if (oldName == null || newName == null || oldName.isBlank() || newName.isBlank()) { plugin.send(p, "wp-invalid-name"); return; }
        Waypoint wp = waypoints.remove(oldName);
        if (wp == null) { plugin.send(p, "wp-not-found", "%name%", oldName); return; }
        if (waypoints.containsKey(newName)) { waypoints.put(oldName, wp); plugin.send(p, "wp-exists", "%name%", newName); return; }
        Waypoint renamed = new Waypoint(newName, wp.x(), wp.y(), wp.z(), wp.world(), wp.owner());
        waypoints.put(newName, renamed);
        delete(wp);
        save(renamed);
        despawnText(wp);
        spawnText(renamed);
        plugin.send(p, "wp-renamed", "%old%", oldName, "%new%", newName);
    }

    /** Remove a waypoint. */
    public void remove(Player p, String name) {
        Waypoint wp = waypoints.remove(name);
        if (wp == null) { plugin.send(p, "wp-not-found", "%name%", name); return; }
        delete(wp);
        despawnText(wp);
        plugin.send(p, "wp-removed", "%name%", name);
    }

    /** Teleport to a waypoint. */
    public void teleport(Player p, String name) {
        Waypoint wp = waypoints.get(name);
        if (wp == null) { plugin.send(p, "wp-not-found", "%name%", name); return; }
        org.bukkit.World w = Bukkit.getWorld(wp.world());
        if (w == null) { plugin.send(p, "wp-no-world"); return; }
        p.teleport(new Location(w, wp.x(), wp.y(), wp.z()));
        plugin.send(p, "wp-teleported", "%name%", name);
    }

    // ---------- persistence ----------

    private void save(Waypoint wp) {
        plugin.db.call(c -> Database.run(c, Sql.WP_SET, wp.name(), wp.x(), wp.y(), wp.z(), wp.world(), wp.owner().toString()));
    }

    private void delete(Waypoint wp) {
        plugin.db.call(c -> Database.run(c, Sql.WP_DELETE, wp.name()));
    }

    // ---------- floating text ----------

    private void spawnText(Waypoint wp) {
        org.bukkit.World w = Bukkit.getWorld(wp.world());
        if (w == null) return;
        Location loc = new Location(w, wp.x(), wp.y() + 1.0, wp.z());
        TextDisplay td = (TextDisplay) w.spawnEntity(loc, EntityType.TEXT_DISPLAY);
        td.text(Text.c("&e&lWAYPOINT&r &7" + wp.name()));
        td.setBillboard(TextDisplay.Billboard.CENTER);
        td.setSeeThrough(true);
        td.setShadowRadius(0);
        td.setShadowStrength(0);
        td.setPersistent(true);
        td.getPersistentDataContainer().set(wpKey, PersistentDataType.STRING, wp.name());
    }

    private void despawnText(Waypoint wp) {
        for (Object o : wp.world() == null ? List.of() : Bukkit.getWorld(wp.world()).getNearbyEntities(new Location(Bukkit.getWorld(wp.world()), wp.x(), wp.y(), wp.z()), 1, 1, 1)) {
            if (!(o instanceof Entity e)) continue;
            if (e instanceof TextDisplay td && td.getPersistentDataContainer().has(wpKey, PersistentDataType.STRING)
                    && wp.name().equals(td.getPersistentDataContainer().get(wpKey, PersistentDataType.STRING))) {
                e.remove();
            }
        }
    }
}
