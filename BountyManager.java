package dev.knightsmp.mods.bounty;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.economy.Account;
import dev.knightsmp.mods.economy.EconomyManager.Change;
import dev.knightsmp.mods.gui.BountyMenu;
import dev.knightsmp.mods.storage.Database;
import dev.knightsmp.mods.storage.Sql;
import dev.knightsmp.mods.util.Money;
import dev.knightsmp.mods.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

import java.net.InetAddress;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class BountyManager {
    public record Entry(UUID id, String name, long bounty) {}
    private record Kill(UUID killer, UUID victim, long time) {}
    private static final String TEAM = "knightsmp_wanted";

    private final KnightPlugin plugin;
    private final Deque<Kill> kills = new ArrayDeque<>();
    private final Set<UUID> claiming = new HashSet<>();   // victims whose death is being processed (blocks duplicate events)
    private UUID wantedId;
    private String wantedName;

    public BountyManager(KnightPlugin plugin) { this.plugin = plugin; }

    private boolean enabled() { return plugin.getConfig().getBoolean("bounty.enabled", true); }

    // ---------- leaderboard ----------
    public CompletableFuture<List<Entry>> leaderboard(int limit, long minBounty) {
        return plugin.db.call(c -> {
            List<Entry> out = new ArrayList<>();
            try (PreparedStatement ps = Database.bind(c, Sql.LEADERBOARD, minBounty, limit); ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(new Entry(UUID.fromString(rs.getString(1)), rs.getString(2), rs.getLong(3)));
            }
            return out;
        });
    }

    // ---------- PvP kill handling ----------
    /** Only genuine PvP counts: the last damage must come from a player (melee or projectile). Environment/mob deaths are ignored. */
    public Player pvpKiller(Player victim) {
        EntityDamageEvent last = victim.getLastDamageCause();
        if (last instanceof EntityDamageByEntityEvent ed) {
            Entity d = ed.getDamager();
            if (d instanceof Projectile pr && pr.getShooter() instanceof Player s) return s;
            if (d instanceof Player pl) return pl;
        }
        return null;
    }

    /**
     * One transaction per death: victim's bounty is claimed (compare-and-set, so it can only pay out once),
     * the reward is credited, and the killer's bounty rises - all or nothing.
     * A kill blocked by anti-abuse rules changes nothing at all (so an alt cannot "wash" a bounty by killing its main).
     */
    public void handleDeath(Player victim) {
        if (!enabled()) return;
        Player killer = pvpKiller(victim);
        if (killer == null || killer.getUniqueId().equals(victim.getUniqueId())) return;
        Account va = plugin.economy.get(victim), ka = plugin.economy.get(killer);
        if (va == null || ka == null) return;
        if (!claiming.add(victim.getUniqueId())) return; // duplicate death event or claim already in flight

        String blocked = abuseCheck(killer, victim);
        if (blocked != null) {
            claiming.remove(victim.getUniqueId());
            plugin.send(killer, blocked);
            return;
        }
        final long victimBounty = va.bounty;
        final long max = Math.max(0, plugin.getConfig().getLong("bounty.max-bounty", 1_000_000L));
        final long inc = Math.max(0, plugin.getConfig().getLong("bounty.increase-per-kill", 50));
        long reward = 0;
        if (victimBounty > 0) {
            double mult = Math.max(0, plugin.getConfig().getDouble("bounty.reward-multiplier", 1.0));
            reward = Math.max(0, Math.min(Math.round(victimBounty * mult), plugin.economy.cap() - ka.dollars));
        }

        final long fReward = reward;
        final String vid = va.id.toString(), kid = ka.id.toString();
        // every valid kill pays the killer a flat Dollar reward on top of any bounty (money.kill-reward, default $150)
        final long killReward = Math.max(0, Math.min(plugin.getConfig().getLong("money.kill-reward", 150), plugin.economy.cap() - ka.dollars - reward));
        List<Change> changes = new ArrayList<>();
        if (reward > 0) changes.add(new Change(ka.id, reward, va.id, "BOUNTY"));
        if (killReward > 0) changes.add(new Change(ka.id, killReward, va.id, "KILL_REWARD"));
        kills.addLast(new Kill(killer.getUniqueId(), victim.getUniqueId(), System.currentTimeMillis()));
        prune();

        plugin.economy.commit("BOUNTY", changes, c -> {
            if (victimBounty > 0 && Database.run(c, Sql.BOUNTY_CLAIM, vid, victimBounty) != 1) return false; // already claimed
            if (inc > 0 && Database.run(c, Sql.BOUNTY_ADD, max, inc, kid) != 1) return false;
            return Database.run(c, Sql.KILLS_ADD, kid) == 1;   // every valid PvP kill is counted exactly once
        }, () -> {
            va.bounty = 0;
            ka.bounty = Math.min(max, ka.bounty + inc);
            ka.kills++;
            ka.streak++;
            ka.bestStreak = Math.max(ka.bestStreak, ka.streak);
        }, ok -> {
            claiming.remove(victim.getUniqueId());
            if (!ok) return;
            if (inc > 0) plugin.send(killer, "bounty-gain", "%bounty%", Money.fmt(ka.bounty));
            if (victimBounty > 0) {
                plugin.send(victim, "bounty-reset", "%bounty%", Money.fmt(victimBounty));
                if (fReward > 0) plugin.broadcast("bounty-claimed-broadcast", "%killer%", killer.getName(), "%victim%", victim.getName(), "%reward%", Money.fmt(fReward));
            }
            if (killReward > 0) plugin.send(killer, "kill-reward", "%amount%", Money.fmt(killReward));
            plugin.hud.touch(ka.id);
            plugin.hud.touch(va.id);
            pickPocket(killer, victim, ka, va);
            debuff(killer);
            refreshRole();
            BountyMenu.refreshAll(plugin);
        });
    }

    /** Pick pocket: a kill has a chance (default 50%) to also move $1-$50 from the victim's balance to the killer. */
    private void pickPocket(Player killer, Player victim, Account ka, Account va) {
        if (!plugin.getConfig().getBoolean("pickpocket.enabled", true)) return;
        if (java.util.concurrent.ThreadLocalRandom.current().nextDouble() >= plugin.getConfig().getDouble("pickpocket.chance", 0.5)) return;
        long min = Math.max(1, plugin.getConfig().getLong("pickpocket.min", 1));
        long maxAmount = Math.max(min, plugin.getConfig().getLong("pickpocket.max", 50));
        long amount = Math.min(java.util.concurrent.ThreadLocalRandom.current().nextLong(min, maxAmount + 1), va.dollars);   // never more than the victim has
        if (amount <= 0 || ka.dollars > plugin.economy.cap() - amount) return;
        plugin.economy.commit("PICKPOCKET", List.of(new Change(va.id, -amount, ka.id, "PICKPOCKET_LOST"), new Change(ka.id, amount, va.id, "PICKPOCKET")), null, null, ok -> {
            if (!ok) return;          // the victim spent it meanwhile: nothing is taken
            plugin.send(killer, "pickpocket-got", "%amount%", Money.fmt(amount), "%player%", victim.getName());
            if (victim.isOnline()) plugin.send(victim, "pickpocket-lost", "%amount%", Money.fmt(amount), "%player%", killer.getName());
        });
    }

    private final java.util.Map<UUID, Deque<Long>> recentKills = new java.util.HashMap<>();   // server thread only

    /** Killing sprees: N kills (default 3) inside the window (default 5 minutes) gives the killer a short debuff. */
    private void debuff(Player killer) {
        if (!plugin.getConfig().getBoolean("debuff.enabled", true)) return;
        long window = Math.max(1, plugin.getConfig().getLong("debuff.window-seconds", 300)) * 1000L;
        int need = Math.max(1, plugin.getConfig().getInt("debuff.kills", 3));
        Deque<Long> q = recentKills.computeIfAbsent(killer.getUniqueId(), k -> new ArrayDeque<>());
        long now = System.currentTimeMillis();
        q.addLast(now);
        while (!q.isEmpty() && now - q.peekFirst() > window) q.pollFirst();
        if (q.size() < need) return;
        q.clear();
        int seconds = Math.max(1, plugin.getConfig().getInt("debuff.duration-seconds", 60));
        int amp = Math.max(0, plugin.getConfig().getInt("debuff.amplifier", 0));
        killer.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, seconds * 20, amp));
        killer.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, seconds * 20, amp));
        killer.addPotionEffect(new PotionEffect(PotionEffectType.MINING_FATIGUE, seconds * 20, amp));
        plugin.send(killer, "debuff-applied", "%seconds%", seconds);
    }

    private void prune() {
        long keep = plugin.getConfig().getLong("bounty.repeat-window-seconds", 3600) * 1000L;
        long now = System.currentTimeMillis();
        while (!kills.isEmpty() && now - kills.peekFirst().time() > keep) kills.pollFirst();
    }

    /** Returns a message key if this kill must not count, else null. */
    private String abuseCheck(Player killer, Player victim) {
        long now = System.currentTimeMillis();
        long minAge = plugin.getConfig().getLong("bounty.min-account-age-minutes", 10) * 60_000L;
        if (minAge > 0 && (now - killer.getFirstPlayed() < minAge || now - victim.getFirstPlayed() < minAge)) return "bounty-blocked-age";

        if (plugin.getConfig().getBoolean("bounty.block-same-ip", true) && killer.getAddress() != null && victim.getAddress() != null) {
            InetAddress a = killer.getAddress().getAddress(), b = victim.getAddress().getAddress();
            // loopback/private addresses are shared by Geyser/proxy setups, so they say nothing about alts
            if (a != null && a.equals(b) && !a.isLoopbackAddress() && !a.isAnyLocalAddress() && !a.isSiteLocalAddress()) return "bounty-blocked-ip";
        }
        prune();
        int max = plugin.getConfig().getInt("bounty.max-repeat-kills", 1);
        int n = 0;
        for (Kill k : kills) {
            boolean pair = (k.killer().equals(killer.getUniqueId()) && k.victim().equals(victim.getUniqueId()))
                    || (k.killer().equals(victim.getUniqueId()) && k.victim().equals(killer.getUniqueId()));
            if (pair) n++;
        }
        return n >= max ? "bounty-blocked-repeat" : null;
    }

    // ---------- WANTED #1 role ----------
    public void refreshRole() {
        if (!plugin.getConfig().getBoolean("wanted-role.enabled", true)) return;
        long min = Math.max(1, plugin.getConfig().getLong("wanted-role.min-bounty", 1));
        leaderboard(1, min).thenAccept(list -> {
            try { Bukkit.getScheduler().runTask(plugin, () -> apply(list.isEmpty() ? null : list.get(0))); }
            catch (Exception ignored) { /* plugin disabling */ }
        });
    }

    /** Main scoreboard plus every player's HUD scoreboard, so the WANTED #1 prefix shows no matter which board a viewer uses. */
    private List<Scoreboard> allBoards() {
        List<Scoreboard> out = new ArrayList<>();
        out.add(Bukkit.getScoreboardManager().getMainScoreboard());
        out.addAll(plugin.hud.boards());
        return out;
    }

    private Team team(Scoreboard sb) {
        Team t = sb.getTeam(TEAM);
        if (t == null) t = sb.registerNewTeam(TEAM);
        t.prefix(Text.c(kingDisplay()));
        t.color(NamedTextColor.YELLOW);                // the glow outline is yellow
        return t;
    }

    /** Called when a HUD scoreboard is created so it also knows the current WANTED #1 holder. */
    public void syncBoard(Scoreboard sb) {
        if (wantedName == null) return;
        Team t = team(sb);
        if (!t.hasEntry(wantedName)) t.addEntry(wantedName);
    }

    private void apply(Entry top) {
        UUID newTop = top == null ? null : top.id();
        if (!Objects.equals(newTop, wantedId)) {
            if (wantedId != null) {
                strip(wantedId, wantedName);
                runCommands("wanted-role.on-lose-commands", wantedName);
            }
            wantedId = newTop;
            wantedName = top == null ? null : top.name();
            if (newTop != null) {
                runCommands("wanted-role.on-gain-commands", wantedName);
                if (plugin.getConfig().getBoolean("wanted-role.announce", true))
                    plugin.broadcast("wanted-gain-broadcast", "%player%", wantedName, "%role%", kingDisplay());
            }
        }
        if (wantedId != null) { Player p = Bukkit.getPlayer(wantedId); if (p != null) decorate(p); }
    }

    private void decorate(Player p) {
        for (Scoreboard sb : allBoards()) { Team t = team(sb); if (!t.hasEntry(p.getName())) t.addEntry(p.getName()); }
        p.playerListName(Text.c(plugin.admins.badge(p) + kingDisplay() + p.getName()));
        plugin.king.glow(p, true);
    }
    private void strip(UUID id, String name) {
        if (name != null) for (Scoreboard sb : allBoards()) { Team t = team(sb); if (t.hasEntry(name)) t.removeEntry(name); }
        Player p = Bukkit.getPlayer(id);
        if (p != null) {
            plugin.king.glow(p, false);
            plugin.king.removeCrown(p);
            plugin.king.removeEffects(p);
            p.playerListName(plugin.admins.isAdmin(p) ? Text.c(plugin.admins.badge(p) + p.getName()) : null);
        }
    }
    private void runCommands(String path, String name) {
        if (name == null) return;
        for (String cmd : plugin.getConfig().getStringList(path))
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.replace("%player%", name));
    }

    public void onJoin(Player p) {
        if (wantedId != null && wantedId.equals(p.getUniqueId())) decorate(p);
        refreshRole();
    }
    public void shutdown() { if (wantedId != null) strip(wantedId, wantedName); }

    /** The player who currently has the highest bounty (THE KING), or null. */
    public UUID kingId() { return wantedId; }

    private String kingDisplay() { return plugin.getConfig().getString("king.display", "&e&l[THE KING]&r"); }

    public boolean isWanted(Player p) { return wantedId != null && wantedId.equals(p.getUniqueId()); }

    /** /bounty add <player> <amount>: deduct dollars from sender, add bounty to target. */
    public void bountyAdd(Player from, String targetName, long amount, java.util.function.Consumer<Boolean> done) {
        Account fa = plugin.economy.get(from);
        if (fa == null) { plugin.send(from, "db-error"); done.accept(false); return; }
        if (amount <= 0 || amount > plugin.economy.max()) { plugin.send(from, "invalid-amount"); done.accept(false); return; }
        if (fa.dollars < amount) { plugin.send(from, "pay-not-enough"); done.accept(false); return; }

        OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(targetName);
        if (target == null) { plugin.send(from, "player-not-found"); done.accept(false); return; }

        final String tid = target.getUniqueId().toString();
        final long max = Math.max(0, plugin.getConfig().getLong("bounty.max-bounty", 1_000_000L));

        plugin.economy.withAccount(target.getUniqueId(), ta -> {
            if (ta.bounty + amount > max) {
                plugin.send(from, "bounty-cap", "%player%", targetName);
                done.accept(false);
                return;
            }
            final String fid = fa.id.toString();
            plugin.economy.commit("BOUNTY_ADD",
                List.of(new Change(fa.id, -amount, target.getUniqueId(), "BOUNTY_ADD")),
                c -> Database.run(c, Sql.BOUNTY_ADD, amount, tid) == 1,
                () -> {
                    fa.dollars -= amount;
                    ta.bounty += amount;
                    plugin.hud.touch(fa.id);
                    plugin.hud.touch(target.getUniqueId());
                    plugin.send(from, "bounty-add-sent", "%player%", targetName, "%amount%", Money.fmt(amount));
                    Player tp = Bukkit.getPlayer(target.getUniqueId());
                    if (tp != null) plugin.send(tp, "bounty-add-received", "%player%", from.getName(), "%amount%", Money.fmt(amount), "%bounty%", Money.fmt(ta.bounty));
                },
                ok -> done.accept(ok));
        }, () -> {
            plugin.send(from, "player-not-found");
            done.accept(false);
        });
    }

    // ---------- admin ----------
    public void setBounty(Account a, long amount, java.util.function.Consumer<Boolean> done) {
        final long v = Math.max(0, Math.min(amount, plugin.getConfig().getLong("bounty.max-bounty", 1_000_000L)));
        final String id = a.id.toString();
        plugin.economy.commit("BOUNTY_ADMIN", List.of(), c -> Database.run(c, Sql.BOUNTY_SET, v, id) == 1, () -> a.bounty = v, ok -> {
            if (ok) { plugin.hud.touch(a.id); refreshRole(); BountyMenu.refreshAll(plugin); }
            done.accept(ok);
        });
    }
}
