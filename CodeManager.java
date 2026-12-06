package dev.knightsmp.mods.fun;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.economy.Account;
import dev.knightsmp.mods.economy.EconomyManager.Change;
import dev.knightsmp.mods.storage.Database;
import dev.knightsmp.mods.storage.Sql;
import dev.knightsmp.mods.util.Money;
import dev.knightsmp.mods.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Reward codes. One code can be used by many players but only once per player (enforced by a database primary key).
 * Types: RFAM (an admin is told to hand out the reward), MONEY (Dollars are added automatically), BOUNTY (bounty is added).
 */
public final class CodeManager {
    public record Code(String code, String type, long amount, boolean active) {}

    private final KnightPlugin plugin;
    private final Map<String, Code> codes = new ConcurrentHashMap<>();           // key = lower-case code
    private final Map<String, Set<UUID>> used = new ConcurrentHashMap<>();        // lower-case code -> players who used it
    private final Map<UUID, Long> lastTry = new HashMap<>();                      // server thread only (stops code guessing)

    public CodeManager(KnightPlugin plugin) { this.plugin = plugin; }

    public void load() throws Exception {
        plugin.db.call(c -> {
            try (PreparedStatement ps = Database.bind(c, Sql.CODES_ALL); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) codes.put(rs.getString(1).toLowerCase(Locale.ROOT), new Code(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getInt(4) == 1));
            }
            try (PreparedStatement ps = Database.bind(c, Sql.CODE_USES_ALL); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) used.computeIfAbsent(rs.getString(1).toLowerCase(Locale.ROOT), k -> ConcurrentHashMap.newKeySet()).add(UUID.fromString(rs.getString(2)));
            }
            return null;
        }).get(10, TimeUnit.SECONDS);
    }

    /** /newcode <code> <RFAM|money|bounty> <amount> (operators). */
    public void create(CommandSender admin, String code, String typeRaw, String amountRaw) {
        final String type = typeRaw.toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Za-z0-9_-]{1,32}") || !(type.equals("RFAM") || type.equals("MONEY") || type.equals("BOUNTY"))) {
            plugin.send(admin, "usage", "%usage%", "/newcode <code> <RFAM|money|bounty> <amount>"); return;
        }
        long parsed;
        try { parsed = Long.parseLong(amountRaw); } catch (NumberFormatException e) { parsed = -1; }
        final long amount = parsed;
        long limit = type.equals("BOUNTY") ? plugin.getConfig().getLong("bounty.max-bounty", 1_000_000L) : plugin.economy.max();
        if (amount <= 0 || (!type.equals("RFAM") && amount > limit)) { plugin.send(admin, "invalid-amount"); return; }
        final String key = code.toLowerCase(Locale.ROOT);
        if (codes.containsKey(key)) { plugin.send(admin, "code-exists", "%code%", code); return; }
        final String by = admin.getName();
        plugin.db.call(c -> Database.run(c, Sql.CODE_INSERT, code, type, amount, by, System.currentTimeMillis()) == 1).whenComplete((ok, ex) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (ex != null || !Boolean.TRUE.equals(ok)) { plugin.send(admin, "code-exists", "%code%", code); return; }
                    codes.put(key, new Code(code, type, amount, true));
                    plugin.send(admin, "code-created", "%code%", code, "%type%", type, "%amount%", amount);
                }));
    }

    /** /closecode <code> (operators): the code stops working, its history stays. */
    public void close(CommandSender admin, String code) {
        final String key = code.toLowerCase(Locale.ROOT);
        Code c = codes.get(key);
        if (c == null) { plugin.send(admin, "code-invalid"); return; }
        plugin.db.call(cc -> Database.run(cc, Sql.CODE_CLOSE, c.code()) >= 0).whenComplete((ok, ex) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (ex != null || !Boolean.TRUE.equals(ok)) { plugin.send(admin, "db-error"); return; }
                    codes.put(key, new Code(c.code(), c.type(), c.amount(), false));
                    plugin.send(admin, "code-closed", "%code%", c.code());
                }));
    }

    /** /codelist (operators): the codes that can still be used. */
    public void list(CommandSender admin) {
        List<Code> active = new ArrayList<>();
        for (Code c : codes.values()) if (c.active()) active.add(c);
        if (active.isEmpty()) { plugin.send(admin, "code-none"); return; }
        active.sort((a, b) -> a.code().compareToIgnoreCase(b.code()));
        plugin.send(admin, "code-list-header", "%count%", active.size());
        for (Code c : active) {
            int uses = used.getOrDefault(c.code().toLowerCase(Locale.ROOT), Set.of()).size();
            admin.sendMessage(Text.c("&8- &f" + c.code() + " &7" + c.type() + " " + c.amount() + " &8(used by " + uses + ")"));
        }
    }

    /** /code <code> (everyone). */
    public void redeem(Player p, String raw) {
        final UUID id = p.getUniqueId();
        long now = System.currentTimeMillis();
        Long last = lastTry.get(id);
        if (last != null && now - last < 1500) { plugin.send(p, "code-slow"); return; }
        lastTry.put(id, now);
        final String key = raw.toLowerCase(Locale.ROOT);
        final Code c = codes.get(key);
        if (c == null || !c.active()) { plugin.send(p, "code-invalid"); return; }
        final Set<UUID> users = used.computeIfAbsent(key, k -> ConcurrentHashMap.newKeySet());
        if (users.contains(id)) { plugin.send(p, "code-used"); return; }
        final Account a = plugin.economy.get(p);
        if (a == null) { plugin.send(p, "db-error"); return; }
        if (!plugin.economy.tryLock(a.id)) { plugin.send(p, "tx-busy"); return; }

        final String uid = id.toString();
        final long max = plugin.getConfig().getLong("bounty.max-bounty", 1_000_000L);
        java.util.function.Consumer<Boolean> done = ok -> {
            plugin.economy.unlock(a.id);
            if (!ok) { plugin.send(p, "code-failed"); return; }
            switch (c.type()) {
                case "MONEY" -> plugin.send(p, "code-redeemed", "%reward%", Money.fmt(c.amount()));
                case "BOUNTY" -> plugin.send(p, "code-redeemed", "%reward%", "&c+$" + Text.num(c.amount()) + " bounty");
                default -> {
                    plugin.send(p, "code-redeemed", "%reward%", "&7an admin will give you your reward");
                    for (Player admin : Bukkit.getOnlinePlayers())
                        if (admin.isOp()) plugin.send(admin, "code-rfam-notice", "%player%", p.getName(), "%code%", c.code());
                    plugin.getLogger().info("[CODE] " + p.getName() + " used RFAM code " + c.code() + " - reward must be given by an admin.");
                }
            }
        };
        switch (c.type()) {
            case "MONEY" -> {
                if (a.dollars > plugin.economy.cap() - c.amount()) { plugin.economy.unlock(a.id); plugin.send(p, "pay-cap"); return; }
                plugin.economy.commit("CODE", List.of(new Change(a.id, c.amount(), null, "CODE")),
                        cc -> Database.run(cc, Sql.CODE_USE, c.code(), uid, now) == 1, () -> users.add(id), done);
            }
            case "BOUNTY" -> plugin.economy.commit("CODE", List.of(),
                    cc -> Database.run(cc, Sql.CODE_USE, c.code(), uid, now) == 1 && Database.run(cc, Sql.BOUNTY_ADD, c.amount(), uid) == 1,
                    () -> { users.add(id); a.bounty = Math.min(max, a.bounty + c.amount()); plugin.hud.touch(a.id); }, done);
            default -> plugin.economy.commit("CODE", List.of(),
                    cc -> Database.run(cc, Sql.CODE_USE, c.code(), uid, now) == 1, () -> users.add(id), done);
        }
    }
}
