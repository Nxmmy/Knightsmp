package dev.knightsmp.mods.home;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.storage.Database;
import dev.knightsmp.mods.storage.Sql;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Teleport system: /tpa <user> + /tpa accept|decline = request to go to a player,
 * /rtp = random teleport, and the admin master switch (/stp) that closes or opens
 * /tpa /rtp /tps /home for everybody. Every teleport uses the shared stand-still
 * countdown and is refused in combat.
 */
public final class TpSystem {
    private record Request(UUID from, long expires) {}
    private static final String KEY = "tp-system";
    private static final Set<Material> UNSAFE = EnumSet.of(Material.MAGMA_BLOCK, Material.CACTUS, Material.CAMPFIRE, Material.SOUL_CAMPFIRE,
            Material.FIRE, Material.SOUL_FIRE, Material.POINTED_DRIPSTONE, Material.SWEET_BERRY_BUSH, Material.LAVA, Material.WATER, Material.POWDER_SNOW);

    private final KnightPlugin plugin;
    private volatile boolean enabled = true;
    private final Map<UUID, Request> requests = new HashMap<>();         // key = target; server thread only
    private final Map<UUID, Long> lastRandom = new HashMap<>();
    private final Set<UUID> searching = new HashSet<>();

    public TpSystem(KnightPlugin plugin) { this.plugin = plugin; }

    public void load() throws Exception {
        String v = plugin.db.call(c -> {
            try (PreparedStatement ps = Database.bind(c, Sql.META_GET, KEY); ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : null; }
        }).get(10, TimeUnit.SECONDS);
        enabled = !"off".equals(v);
    }

    public boolean isEnabled() { return enabled; }

    public void setEnabled(boolean value, Consumer<Boolean> done) {
        plugin.db.call(c -> Database.run(c, Sql.META_SET, KEY, value ? "on" : "off") == 1).whenComplete((ok, ex) -> {
            try {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (ex != null || !Boolean.TRUE.equals(ok)) { done.accept(false); return; }
                    enabled = value;
                    if (!value) for (Player p : Bukkit.getOnlinePlayers()) plugin.countdown.cancelFor(p, null);   // stop waiting teleports
                    done.accept(true);
                });
            } catch (Exception ignored) { /* disabling */ }
        });
    }

    /** True (and the player is told) when an admin closed the teleport system. */
    public boolean closed(Player p) {
        if (enabled) return false;
        plugin.send(p, "tp-closed");
        return true;
    }

    private boolean blocked(Player p, String kind) {
        if (closed(p)) return true;
        if (plugin.getConfig().getBoolean("rtp.block-in-combat", true) && plugin.combat.inCombat(p)) { plugin.send(p, kind + "-combat"); return true; }
        if (plugin.countdown.isPending(p)) { plugin.send(p, "tp-busy"); return true; }
        return false;
    }

    private int delay(Player p, String path) {
        return p.hasPermission("knightsmp.bypass.delay") ? 0 : Math.max(0, plugin.getConfig().getInt(path, 5));
    }

    private void go(Player p, Location dest, String kind) {
        if (!p.isOnline()) return;
        p.teleportAsync(dest, PlayerTeleportEvent.TeleportCause.PLUGIN).thenAccept(ok ->
                Bukkit.getScheduler().runTask(plugin, () -> plugin.send(p, Boolean.TRUE.equals(ok) ? kind + "-done" : kind + "-failed")));
    }

    // ------------------------------------------------------------ /tpa <user> : send teleport request
    public void tpa(Player from, Player to) {
        if (closed(from)) return;
        if (from.getUniqueId().equals(to.getUniqueId())) { plugin.send(from, "tpa-self"); return; }
        long expire = Math.max(10, plugin.getConfig().getLong("tpa.request-seconds", 60)) * 1000L;
        requests.put(to.getUniqueId(), new Request(from.getUniqueId(), System.currentTimeMillis() + expire));
        plugin.send(from, "tpa-sent", "%player%", to.getName());
        plugin.send(to, "tpa-received", "%player%", from.getName());
    }

    private Request take(Player target) {
        Request r = requests.remove(target.getUniqueId());
        if (r == null || r.expires() < System.currentTimeMillis()) { plugin.send(target, "tpa-none"); return null; }
        return r;
    }

    public void accept(Player target) {
        if (closed(target)) return;
        Request r = take(target);
        if (r == null) return;
        Player from = Bukkit.getPlayer(r.from());
        if (from == null) { plugin.send(target, "tpa-offline"); return; }
        if (blocked(from, "tpa")) { plugin.send(target, "tpa-requester-busy", "%player%", from.getName()); return; }
        plugin.send(target, "tpa-accepted", "%player%", from.getName());
        final UUID targetId = target.getUniqueId();
        plugin.countdown.start(from, "tpa", delay(from, "tpa.delay-seconds"), plugin.getConfig().getBoolean("rtp.cancel-on-move", true),
                plugin.getConfig().getBoolean("rtp.block-in-combat", true), () -> {
                    Player t = Bukkit.getPlayer(targetId);
                    if (closed(from)) return;
                    if (t == null) { plugin.send(from, "tpa-offline"); return; }
                    go(from, t.getLocation(), "tpa");
                });
    }

    public void decline(Player target) {
        Request r = take(target);
        if (r == null) return;
        plugin.send(target, "tpa-declined");
        Player from = Bukkit.getPlayer(r.from());
        if (from != null) plugin.send(from, "tpa-declined-sender", "%player%", target.getName());
    }

    // ------------------------------------------------------------ /rtp : random teleport
    public void rtp(Player p) {
        if (blocked(p, "rtp")) return;
        if (searching.contains(p.getUniqueId())) { plugin.send(p, "tp-busy"); return; }
        long cooldown = Math.max(0, plugin.getConfig().getLong("rtp.cooldown-seconds", 60)) * 1000L;
        Long last = lastRandom.get(p.getUniqueId());
        long now = System.currentTimeMillis();
        if (!p.hasPermission("knightsmp.bypass.cooldown") && last != null && now - last < cooldown) {
            plugin.send(p, "rtp-cooldown", "%seconds%", (cooldown - (now - last) + 999) / 1000); return;
        }
        World w = null;
        String name = plugin.getConfig().getString("rtp.world", "");
        if (name != null && !name.isBlank()) w = Bukkit.getWorld(name);
        if (w == null) w = p.getWorld();
        if (w.getEnvironment() != World.Environment.NORMAL) w = Bukkit.getWorlds().get(0);
        if (w.getEnvironment() != World.Environment.NORMAL) { plugin.send(p, "rtp-failed"); return; }
        searching.add(p.getUniqueId());
        plugin.send(p, "rtp-searching");
        attempt(p, w, Math.max(1, plugin.getConfig().getInt("rtp.attempts", 12)));
    }

    private void attempt(Player p, World w, int tries) {
        if (!p.isOnline()) { searching.remove(p.getUniqueId()); return; }
        if (tries <= 0) { searching.remove(p.getUniqueId()); plugin.send(p, "rtp-failed"); return; }
        ThreadLocalRandom r = ThreadLocalRandom.current();
        double min = plugin.getConfig().getDouble("rtp.min-radius", 500), max = plugin.getConfig().getDouble("rtp.max-radius", 5000);
        max = Math.min(max, w.getWorldBorder().getSize() / 2.0 - 16);
        if (min >= max) min = 0;
        double cx = plugin.getConfig().getDouble("rtp.center-x", 0), cz = plugin.getConfig().getDouble("rtp.center-z", 0);
        double ang = r.nextDouble() * Math.PI * 2, dist = min + r.nextDouble() * (max - min);
        final int x = (int) Math.round(cx + Math.cos(ang) * dist), z = (int) Math.round(cz + Math.sin(ang) * dist);
        w.getChunkAtAsync(x >> 4, z >> 4).whenComplete((chunk, ex) -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (ex != null || !p.isOnline()) { attempt(p, w, tries - 1); return; }
            int y = w.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            Location dest = new Location(w, x + 0.5, y + 1, z + 0.5, p.getLocation().getYaw(), p.getLocation().getPitch());
            if (!safe(w.getBlockAt(x, y, z)) || !w.getWorldBorder().isInside(dest)) { attempt(p, w, tries - 1); return; }
            searching.remove(p.getUniqueId());
            if (blocked(p, "rtp")) return;
            plugin.countdown.start(p, "rtp", delay(p, "rtp.delay-seconds"), plugin.getConfig().getBoolean("rtp.cancel-on-move", true),
                    plugin.getConfig().getBoolean("rtp.block-in-combat", true), () -> {
                        if (closed(p)) return;
                        lastRandom.put(p.getUniqueId(), System.currentTimeMillis());
                        go(p, dest, "rtp");
                    });
        }));
    }

    private boolean safe(Block ground) {
        Material m = ground.getType();
        if (!m.isSolid() || UNSAFE.contains(m) || ground.isLiquid()) return false;
        Block a = ground.getRelative(0, 1, 0), b = ground.getRelative(0, 2, 0);
        return a.isPassable() && b.isPassable() && !a.isLiquid() && !b.isLiquid();
    }

    public void onQuit(Player p) {
        requests.remove(p.getUniqueId());
        requests.values().removeIf(r -> r.from().equals(p.getUniqueId()));
        searching.remove(p.getUniqueId());
    }
}
