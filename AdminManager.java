package dev.knightsmp.mods.admin;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.storage.Database;
import dev.knightsmp.mods.storage.Sql;
import dev.knightsmp.mods.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Admin rank. Admins are real server operators (so every command works, including vanilla ones). They get no OP chat
 * message; instead "[ADMIN]" is shown before their name in chat, the tab list and name tags. /gamemode is locked for admins.
 * The rank is stored in the admins table and re-applied on every join.
 */
public final class AdminManager {
    public record Admin(UUID id, String name) {}

    private final KnightPlugin plugin;
    private final Map<UUID, String> admins = new ConcurrentHashMap<>();

    public AdminManager(KnightPlugin plugin) { this.plugin = plugin; }

    /** Loads the admin list (blocking, called once at startup). */
    public void load() throws Exception {
        List<Admin> rows = plugin.db.call(c -> {
            List<Admin> out = new ArrayList<>();
            try (PreparedStatement ps = Database.bind(c, Sql.ADMIN_ALL); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new Admin(UUID.fromString(rs.getString(1)), rs.getString(2)));
            }
            return out;
        }).get(10, TimeUnit.SECONDS);
        admins.clear();
        for (Admin a : rows) admins.put(a.id(), a.name());
    }

    public boolean isAdmin(UUID id) { return admins.containsKey(id); }
    public boolean isAdmin(Player p) { return p != null && admins.containsKey(p.getUniqueId()); }

    public List<Admin> list() {
        List<Admin> out = new ArrayList<>();
        for (Map.Entry<UUID, String> e : admins.entrySet()) out.add(new Admin(e.getKey(), e.getValue()));
        out.sort((x, y) -> x.name().compareToIgnoreCase(y.name()));
        return out;
    }

    /** "[ADMIN]" for admins, empty otherwise (no space: [ADMIN]Name). */
    public String badge(Player p) { return isAdmin(p) ? plugin.getConfig().getString("admin.badge", "&c&l[ADMIN]&r") : ""; }

    /** Grants the admin rank (saved first; the rank is only shown after the save succeeded). */
    public void add(OfflinePlayer target, Consumer<Boolean> done) {
        final UUID id = target.getUniqueId();
        final String name = target.getName() != null ? target.getName() : id.toString();
        plugin.db.call(c -> Database.run(c, Sql.ADMIN_UPSERT, id.toString(), name) == 1).whenComplete((ok, ex) -> runMain(() -> {
            if (ex != null || !Boolean.TRUE.equals(ok)) { done.accept(false); return; }
            admins.put(id, name);
            target.setOp(true);
            Player online = target.getPlayer();
            if (online != null) onJoin(online);
            plugin.getLogger().info("[ADMIN] " + name + " was granted the admin rank.");
            done.accept(true);
        }));
    }

    /** Removes the admin rank and operator status that came with it. */
    public void remove(OfflinePlayer target, Consumer<Boolean> done) {
        final UUID id = target.getUniqueId();
        plugin.db.call(c -> Database.run(c, Sql.ADMIN_DELETE, id.toString()) >= 0).whenComplete((ok, ex) -> runMain(() -> {
            if (ex != null || !Boolean.TRUE.equals(ok)) { done.accept(false); return; }
            admins.remove(id);
            target.setOp(false);
            Player online = target.getPlayer();
            if (online != null) refreshName(online);
            plugin.getLogger().info("[ADMIN] " + target.getName() + " lost the admin rank.");
            done.accept(true);
        }));
    }

    /** Called on every join: admins get operator status back and their badge. */
    public void onJoin(Player p) {
        if (!isAdmin(p)) return;
        if (!p.isOp()) p.setOp(true);
        refreshName(p);
    }

    /** Sets the chat name, and the tab-list name unless the player is the WANTED #1 (the bounty code owns that line then). */
    public void refreshName(Player p) {
        String shown = badge(p) + p.getName();
        p.displayName(Text.c(shown));
        if (!plugin.bounty.isWanted(p)) p.playerListName(Text.c(shown));
    }

    private void runMain(Runnable r) {
        try { Bukkit.getScheduler().runTask(plugin, r); }
        catch (IllegalPluginAccessException ignored) { /* plugin disabling */ }
    }
}
