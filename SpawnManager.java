package dev.knightsmp.mods.home;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.storage.Database;
import dev.knightsmp.mods.storage.Sql;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * /tps - the server's one general teleport. The destination is set by an admin with /settps (saved in the database),
 * otherwise it is the default from config.yml (791, 73, 609). Same safety rules as /home: not in combat, a stand-still
 * countdown that is cancelled by moving or taking damage, and the player is never moved onto a blocked or lava spot.
 */
public final class SpawnManager {
    private static final String KEY = "tps";

    /** A destination. The world is looked up by name when it is used, so an unloaded world is reported, not guessed. */
    private record Dest(String world, double x, double y, double z, float yaw, float pitch) {}

    private final KnightPlugin plugin;
    private Dest saved;        // set by /settps; null = use config.yml

    public SpawnManager(KnightPlugin plugin) { this.plugin = plugin; }

    /** Reads the destination saved by /settps (blocking, called once at startup). */
    public void load() throws Exception {
        String v = plugin.db.call(c -> {
            try (PreparedStatement ps = Database.bind(c, Sql.META_GET, KEY); ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }).get(10, TimeUnit.SECONDS);
        if (v == null) return;
        String[] p = v.split("\\|");
        if (p.length != 6) { plugin.getLogger().warning("Saved /tps destination is malformed - using config.yml instead."); return; }
        saved = new Dest(p[0], Double.parseDouble(p[1]), Double.parseDouble(p[2]), Double.parseDouble(p[3]), Float.parseFloat(p[4]), Float.parseFloat(p[5]));
    }

    private Dest dest() {
        if (saved != null) return saved;
        String world = plugin.getConfig().getString("tps.world", "");
        return new Dest(world == null ? "" : world, plugin.getConfig().getDouble("tps.x", 791), plugin.getConfig().getDouble("tps.y", 73),
                plugin.getConfig().getDouble("tps.z", 609), 0f, 0f);
    }

    private World worldFor(Dest d) {
        if (d.world() != null && !d.world().isBlank()) return Bukkit.getWorld(d.world());
        return Bukkit.getWorlds().isEmpty() ? null : Bukkit.getWorlds().get(0);
    }

    /** Human-readable current destination, e.g. "791, 73, 609 (world)". */
    public String describe() {
        Dest d = dest();
        return String.format("%.1f, %.1f, %.1f (%s)", d.x(), d.y(), d.z(), d.world() == null || d.world().isBlank() ? "main world" : d.world());
    }

    /** /settps: saves the admin's current position as the /tps destination. Nothing changes unless the save succeeds. */
    public void setTps(Player admin, Consumer<Boolean> done) {
        Location l = admin.getLocation();
        if (l.getWorld() == null || invalid(l) != null) { plugin.send(admin, "settps-invalid"); done.accept(false); return; }
        final Dest d = new Dest(l.getWorld().getName(), l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch());
        final String value = d.world() + "|" + d.x() + "|" + d.y() + "|" + d.z() + "|" + d.yaw() + "|" + d.pitch();
        plugin.db.call(c -> Database.run(c, Sql.META_SET, KEY, value) == 1).whenComplete((ok, ex) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (ex != null || !Boolean.TRUE.equals(ok)) { plugin.send(admin, "settps-failed"); done.accept(false); return; }
                    saved = d;
                    plugin.send(admin, "settps-done", "%coords%", String.format("%.1f, %.1f, %.1f", d.x(), d.y(), d.z()), "%world%", d.world());
                    done.accept(true);
                }));
    }

    private String invalid(Location l) {
        World w = l.getWorld();
        if (!Double.isFinite(l.getX()) || !Double.isFinite(l.getY()) || !Double.isFinite(l.getZ())) return "bad";
        if (l.getY() < w.getMinHeight() || l.getY() > w.getMaxHeight()) return "bad";
        if (!w.getWorldBorder().isInside(l)) return "bad";
        return null;
    }

    public void tps(Player p) {
        if (!p.hasPermission("knightsmp.tps")) { plugin.send(p, "no-permission"); return; }
        if (plugin.tp.closed(p)) return;
        World w = worldFor(dest());
        if (w == null) { plugin.send(p, "tps-world"); return; }
        boolean blockInCombat = plugin.getConfig().getBoolean("tps.block-in-combat", true);
        if (blockInCombat && plugin.combat.inCombat(p)) { plugin.send(p, "tps-combat"); return; }
        if (plugin.countdown.isPending(p)) { plugin.send(p, "tps-busy"); return; }
        int delay = p.hasPermission("knightsmp.bypass.delay") ? 0 : Math.max(0, plugin.getConfig().getInt("tps.delay-seconds", 5));
        plugin.countdown.start(p, "tps", delay, plugin.getConfig().getBoolean("tps.cancel-on-move", true), blockInCombat, () -> arrive(p));
    }

    private void arrive(Player p) {
        if (!p.isOnline()) return;
        Dest d = dest();
        World w = worldFor(d);                                    // looked up again: the world may have been unloaded meanwhile
        if (w == null) { plugin.send(p, "tps-world"); return; }
        final Location target = new Location(w, Math.floor(d.x()) + 0.5, d.y(), Math.floor(d.z()) + 0.5, d.yaw(), d.pitch());
        if (!w.getWorldBorder().isInside(target) || d.y() < w.getMinHeight() || d.y() > w.getMaxHeight()) { plugin.send(p, "tps-unsafe"); return; }
        w.getChunkAtAsync(target).whenComplete((chunk, ex) -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (ex != null || !p.isOnline()) { if (p.isOnline()) plugin.send(p, "tps-failed"); return; }
            if (!isSafe(target)) {
                plugin.getLogger().warning("/tps destination " + target.getWorld().getName() + " " + d.x() + ", " + d.y() + ", " + d.z() + " is blocked or in lava - " + p.getName() + " was not moved.");
                plugin.send(p, "tps-unsafe");
                return;
            }
            p.teleportAsync(target, PlayerTeleportEvent.TeleportCause.PLUGIN).thenAccept(ok ->
                    Bukkit.getScheduler().runTask(plugin, () -> plugin.send(p, Boolean.TRUE.equals(ok) ? "tps-done" : "tps-failed")));
        }));
    }

    /** Feet and head must be free, and the player must not land in lava or fall into the void. */
    private boolean isSafe(Location l) {
        Block feet = l.getBlock(), head = feet.getRelative(0, 1, 0), below = feet.getRelative(0, -1, 0);
        if (!feet.isPassable() || !head.isPassable()) return false;
        if (feet.getType() == Material.LAVA || head.getType() == Material.LAVA || below.getType() == Material.LAVA) return false;
        return l.getY() > l.getWorld().getMinHeight() + 1;
    }
}
