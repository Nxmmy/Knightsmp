package dev.knightsmp.mods.fun;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.economy.Account;
import dev.knightsmp.mods.economy.EconomyManager.Change;
import dev.knightsmp.mods.storage.Database;
import dev.knightsmp.mods.storage.Sql;
import dev.knightsmp.mods.util.Money;
import dev.knightsmp.mods.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

import java.math.BigInteger;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * /aew - "Give money to user" - the abuse trap. 1..1000 pays that many Dollars. Anything above 1000 gets the player kicked,
 * announced to the server and suspended (saved), after which the command only answers that they must ask an admin.
 * Only /unaew (admin) lifts a suspension. Operators are not kicked (they just get the limit message).
 */
public final class AewManager {
    private final KnightPlugin plugin;
    private final Set<UUID> suspended = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> lastUse = new HashMap<>();     // server thread only

    public AewManager(KnightPlugin plugin) { this.plugin = plugin; }

    public void load() throws Exception {
        List<String> ids = plugin.db.call(c -> {
            List<String> out = new java.util.ArrayList<>();
            try (PreparedStatement ps = Database.bind(c, Sql.AEW_ALL); ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(rs.getString(1)); }
            return out;
        }).get(10, TimeUnit.SECONDS);
        suspended.clear();
        for (String id : ids) suspended.add(UUID.fromString(id));
    }

    public boolean isSuspended(UUID id) { return suspended.contains(id); }

    public void use(Player p, String[] args) {
        if (suspended.contains(p.getUniqueId())) { plugin.send(p, "aew-suspended"); return; }
        if (args.length != 1 || !args[0].matches("\\d+")) { plugin.send(p, "usage", "%usage%", "/aew <amount>"); return; }
        final BigInteger typed = new BigInteger(args[0]);                  // any size: huge numbers must still hit the trap
        final long max = Math.max(1, plugin.getConfig().getLong("aew.max-amount", 1000));
        if (typed.signum() <= 0) { plugin.send(p, "invalid-amount"); return; }
        if (typed.compareTo(BigInteger.valueOf(max)) > 0) { trap(p, typed.toString()); return; }

        final long amount = typed.longValue();
        Account a = plugin.economy.get(p);
        if (a == null) { plugin.send(p, "db-error"); return; }
        long cooldown = Math.max(0, plugin.getConfig().getLong("aew.cooldown-seconds", 0)) * 1000L;
        long now = System.currentTimeMillis();
        Long last = lastUse.get(a.id);
        if (cooldown > 0 && last != null && now - last < cooldown) { plugin.send(p, "aew-cooldown", "%seconds%", (cooldown - (now - last) + 999) / 1000); return; }
        if (a.dollars > plugin.economy.cap() - amount) { plugin.send(p, "pay-cap"); return; }
        if (!plugin.economy.tryLock(a.id)) { plugin.send(p, "tx-busy"); return; }
        plugin.economy.commit("AEW", List.of(new Change(a.id, amount, null, "AEW")), null, null, ok -> {
            plugin.economy.unlock(a.id);
            if (!ok) { plugin.send(p, "aew-failed"); return; }
            lastUse.put(a.id, System.currentTimeMillis());
            plugin.send(p, "aew-given", "%amount%", Money.fmt(amount));
        });
    }

    /** Over the limit: save the suspension, kick, announce. */
    private void trap(Player p, String shown) {
        if (p.isOp()) { plugin.send(p, "aew-op-limit", "%max%", plugin.getConfig().getLong("aew.max-amount", 1000)); return; }
        final UUID id = p.getUniqueId();
        final String name = p.getName();
        suspended.add(id);                                                  // effective immediately, even before the save finishes
        plugin.getLogger().warning("[AEW] " + name + " tried /aew " + shown + " - kicked and suspended.");
        boolean saved;
        try {
            saved = plugin.db.call(c -> Database.run(c, Sql.AEW_SUSPEND, id.toString(), name, shown, System.currentTimeMillis()) == 1)
                    .get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            saved = false;
            plugin.getLogger().log(java.util.logging.Level.SEVERE, "[AEW] Could not save suspension for " + name, e);
        }
        if (!saved) { suspended.remove(id); plugin.send(p, "db-error"); return; }
        plugin.broadcast("aew-kick-broadcast", "%player%", name, "%amount%", shown);
        p.kick(Text.c(plugin.raw("aew-kick-reason")));
    }

    /** /unaew <user> (operators). */
    public void unsuspend(OfflinePlayer target, java.util.function.Consumer<Boolean> done) {
        final UUID id = target.getUniqueId();
        plugin.db.call(c -> Database.run(c, Sql.AEW_UNSUSPEND, id.toString()) >= 0).whenComplete((ok, ex) -> {
            try {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (ex != null || !Boolean.TRUE.equals(ok)) { done.accept(false); return; }
                    suspended.remove(id);
                    done.accept(true);
                });
            } catch (Exception ignored) { /* disabling */ }
        });
    }
}
