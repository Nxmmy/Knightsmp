package dev.knightsmp.mods.fun;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.storage.Database;
import dev.knightsmp.mods.storage.Sql;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Teams of up to 10 players: /rteam <user> asks, /team accept|decline|disband|list. Saved in SQLite; teammates cannot hurt each other. */
public final class TeamManager {
    public static final int MAX_TEAM_SIZE = 10;

    private record Request(UUID from, String fromName, long expires) {}

    private final KnightPlugin plugin;
    private final Map<UUID, UUID> partner = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> members = new ConcurrentHashMap<>();  // team leader -> all members
    private final Map<UUID, Request> requests = new HashMap<>();     // key = target; server thread only

    public TeamManager(KnightPlugin plugin) { this.plugin = plugin; }

    public void load() throws Exception {
        plugin.db.call(c -> {
            try (PreparedStatement ps = Database.bind(c, Sql.TEAM_ALL); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID a = UUID.fromString(rs.getString(1)), b = UUID.fromString(rs.getString(2));
                    partner.put(a, b);
                    partner.put(b, a);
                    members.computeIfAbsent(a, k -> ConcurrentHashMap.newKeySet()).add(b);
                    members.computeIfAbsent(b, k -> ConcurrentHashMap.newKeySet()).add(a);
                }
            }
            return null;
        }).get(10, TimeUnit.SECONDS);
    }

    public boolean areTeammates(UUID a, UUID b) { return b.equals(partner.get(a)); }

    public int teamSize(UUID leader) {
        Set<UUID> m = members.get(leader);
        return m == null ? 0 : m.size();
    }

    public void request(Player from, Player to) {
        if (from.getUniqueId().equals(to.getUniqueId())) { plugin.send(from, "team-self"); return; }
        if (partner.containsKey(from.getUniqueId())) { plugin.send(from, "team-already-you"); return; }
        if (partner.containsKey(to.getUniqueId())) { plugin.send(from, "team-already-them", "%player%", to.getName()); return; }
        UUID leader = from.getUniqueId();
        if (members.containsKey(leader) && members.get(leader).size() >= MAX_TEAM_SIZE) {
            plugin.send(from, "team-full", "%max%", MAX_TEAM_SIZE);
            return;
        }
        long expire = Math.max(10, plugin.getConfig().getLong("team.request-seconds", 60)) * 1000L;
        requests.put(to.getUniqueId(), new Request(from.getUniqueId(), from.getName(), System.currentTimeMillis() + expire));
        plugin.send(from, "team-sent", "%player%", to.getName());
        plugin.send(to, "team-received", "%player%", from.getName());
    }

    private Request take(Player target) {
        Request r = requests.remove(target.getUniqueId());
        if (r == null || r.expires() < System.currentTimeMillis()) { plugin.send(target, "team-none"); return null; }
        return r;
    }

    public void accept(Player me) {
        Request r = take(me);
        if (r == null) return;
        Player from = Bukkit.getPlayer(r.from());
        if (from == null) { plugin.send(me, "team-offline"); return; }
        if (partner.containsKey(me.getUniqueId()) || partner.containsKey(from.getUniqueId())) { plugin.send(me, "team-already-you"); return; }
        UUID leader = from.getUniqueId();
        if (members.containsKey(leader) && members.get(leader).size() >= MAX_TEAM_SIZE) {
            plugin.send(me, "team-full", "%max%", MAX_TEAM_SIZE);
            return;
        }
        final String a = me.getUniqueId().toString(), b = from.getUniqueId().toString();
        plugin.db.call(c -> Database.run(c, Sql.TEAM_SET, a, b) == 1 && Database.run(c, Sql.TEAM_SET, b, a) == 1).whenComplete((ok, ex) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (ex != null || !Boolean.TRUE.equals(ok)) { plugin.send(me, "team-failed"); return; }
                    partner.put(me.getUniqueId(), from.getUniqueId());
                    partner.put(from.getUniqueId(), me.getUniqueId());
                    members.computeIfAbsent(leader, k -> ConcurrentHashMap.newKeySet()).add(me.getUniqueId());
                    members.computeIfAbsent(me.getUniqueId(), k -> ConcurrentHashMap.newKeySet()).add(from.getUniqueId());
                    plugin.send(me, "team-formed", "%player%", from.getName());
                    if (from.isOnline()) plugin.send(from, "team-formed", "%player%", me.getName());
                }));
    }

    public void decline(Player me) {
        Request r = take(me);
        if (r == null) return;
        plugin.send(me, "team-declined");
        Player from = Bukkit.getPlayer(r.from());
        if (from != null) plugin.send(from, "team-declined-sender", "%player%", me.getName());
    }

    public void disband(Player me) {
        UUID other = partner.get(me.getUniqueId());
        if (other == null) { plugin.send(me, "team-no-team"); return; }
        final String a = me.getUniqueId().toString(), b = other.toString();
        plugin.db.call(c -> Database.run(c, Sql.TEAM_DELETE, a, b) >= 0).whenComplete((ok, ex) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (ex != null || !Boolean.TRUE.equals(ok)) { plugin.send(me, "team-failed"); return; }
                    partner.remove(me.getUniqueId());
                    partner.remove(other);
                    plugin.send(me, "team-disbanded");
                    Player o = Bukkit.getPlayer(other);
                    if (o != null) plugin.send(o, "team-disbanded-by", "%player%", me.getName());
                }));
    }

    public void info(Player me) {
        UUID other = partner.get(me.getUniqueId());
        if (other == null) { plugin.send(me, "team-no-team"); return; }
        org.bukkit.OfflinePlayer o = Bukkit.getOfflinePlayer(other);
        plugin.send(me, "team-info", "%player%", o.getName() == null ? other.toString() : o.getName());
    }
}
