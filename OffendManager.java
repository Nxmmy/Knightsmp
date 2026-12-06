package dev.knightsmp.mods.fun;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.storage.Database;
import dev.knightsmp.mods.storage.Sql;
import dev.knightsmp.mods.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** /offend <user> <s|m|hr|d> <amount> - timed ban stored in the plugin's own table, checked at login. /unoffend lifts it. */
public final class OffendManager {
    private final KnightPlugin plugin;
    private final Map<UUID, Long> until = new ConcurrentHashMap<>();   // uuid -> epoch millis the ban ends

    public OffendManager(KnightPlugin plugin) { this.plugin = plugin; }

    public void load() throws Exception {
        plugin.db.call(c -> {
            try (PreparedStatement ps = Database.bind(c, Sql.OFFEND_ALL); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) until.put(UUID.fromString(rs.getString(1)), rs.getLong(3));
            }
            return null;
        }).get(10, TimeUnit.SECONDS);
    }

    /** Milliseconds of ban left for this player (0 = not banned). Safe to call from the async login thread. */
    public long remaining(UUID id) {
        Long end = until.get(id);
        if (end == null) return 0;
        long left = end - System.currentTimeMillis();
        if (left <= 0) { until.remove(id); plugin.db.update(Sql.OFFEND_DELETE, id.toString()); return 0; }
        return left;
    }

    /** Seconds for a unit token (s, m, hr/h, d), or -1 if the unit is not recognised. */
    public static long unitSeconds(String unit) {
        switch (unit.toLowerCase(java.util.Locale.ROOT)) {
            case "s": return 1;
            case "m": return 60;
            case "hr": case "h": return 3600;
            case "d": return 86400;
            default: return -1;
        }
    }

    public static String describe(long millis) {
        return Text.duration(Math.max(1, (millis + 999) / 1000));
    }

    public void offend(Player admin, OfflinePlayer target, long seconds, String by, Consumer<Boolean> done) {
        final UUID id = target.getUniqueId();
        final String name = target.getName() != null ? target.getName() : id.toString();
        final long end = System.currentTimeMillis() + seconds * 1000L;
        plugin.db.call(c -> Database.run(c, Sql.OFFEND_SET, id.toString(), name, end, by, System.currentTimeMillis()) == 1).whenComplete((ok, ex) -> {
            try {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (ex != null || !Boolean.TRUE.equals(ok)) { done.accept(false); return; }
                    until.put(id, end);
                    Player online = target.getPlayer();
                    if (online != null) online.kick(Text.c(plugin.raw("offend-kick", "%time%", describe(end - System.currentTimeMillis()))));
                    plugin.getLogger().info("[OFFEND] " + by + " banned " + name + " for " + seconds + "s.");
                    done.accept(true);
                });
            } catch (Exception ignored) { /* disabling */ }
        });
    }

    public void unoffend(OfflinePlayer target, Consumer<Boolean> done) {
        final UUID id = target.getUniqueId();
        plugin.db.call(c -> Database.run(c, Sql.OFFEND_DELETE, id.toString()) >= 0).whenComplete((ok, ex) -> {
            try {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (ex != null || !Boolean.TRUE.equals(ok)) { done.accept(false); return; }
                    until.remove(id);
                    done.accept(true);
                });
            } catch (Exception ignored) { /* disabling */ }
        });
    }
}
