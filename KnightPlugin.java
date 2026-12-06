package dev.knightsmp.mods;

import dev.knightsmp.mods.admin.ResetManager;
import dev.knightsmp.mods.bounty.BountyManager;
import dev.knightsmp.mods.combat.CombatManager;
import dev.knightsmp.mods.commands.Commands;
import dev.knightsmp.mods.economy.EconomyManager;
import dev.knightsmp.mods.fx.PaymentFx;
import dev.knightsmp.mods.home.HomeManager;
import dev.knightsmp.mods.home.SpawnManager;
import dev.knightsmp.mods.home.TeleportCountdown;
import dev.knightsmp.mods.hud.HudManager;
import dev.knightsmp.mods.kits.KitManager;
import dev.knightsmp.mods.listeners.Listeners;
import dev.knightsmp.mods.market.MarketManager;
import dev.knightsmp.mods.settings.SettingsManager;
import dev.knightsmp.mods.shop.ShopManager;
import dev.knightsmp.mods.stats.StatsManager;
import dev.knightsmp.mods.storage.Database;
import dev.knightsmp.mods.util.Text;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.logging.Level;

public final class KnightPlugin extends JavaPlugin {
    public Database db;
    public EconomyManager economy;
    public BountyManager bounty;
    public CombatManager combat;
    public ShopManager shop;
    public KitManager kits;
    public MarketManager market;
    public HomeManager home;
    public SpawnManager spawn;
    public TeleportCountdown countdown;
    public HudManager hud;
    public StatsManager stats;
    public PaymentFx fx;
    public SettingsManager settings;
    public dev.knightsmp.mods.admin.AdminManager admins;
    public dev.knightsmp.mods.anti.AntiNetheriteManager anti;
    public dev.knightsmp.mods.fun.AewManager aew;
    public dev.knightsmp.mods.fun.OffendManager offend;
    public dev.knightsmp.mods.fun.TeamManager teams;
    public dev.knightsmp.mods.fun.CodeManager codes;
    public dev.knightsmp.mods.fun.AnnounceManager announce;
    public dev.knightsmp.mods.fun.WaypointManager waypoints;
    public dev.knightsmp.mods.home.TpSystem tp;
    public dev.knightsmp.mods.bounty.KingManager king;
    public ResetManager reset;
    private volatile boolean shuttingDown;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        // Add any NEW keys from the bundled config.yml (existing values are kept untouched).
        try (java.io.InputStream in = getResource("config.yml")) {
            if (in != null) getConfig().setDefaults(YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.io.IOException e) { getLogger().warning("Could not read bundled config.yml defaults: " + e.getMessage()); }
        getConfig().options().copyDefaults(true);
        saveConfig();
        for (String f : new String[]{"shop.yml", "kits.yml", "market.yml", "blocks.yml", "enchants.yml", "potions.yml"})
            ensureDataFile(f);

        db = new Database(this);
        try { db.open(); }
        catch (Exception e) {
            getLogger().log(Level.SEVERE, "Could not open SQLite database - disabling plugin.", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        economy = new EconomyManager(this);
        combat = new CombatManager(this);
        countdown = new TeleportCountdown(this);
        home = new HomeManager(this);
        spawn = new SpawnManager(this);
        hud = new HudManager(this);
        stats = new StatsManager(this);
        fx = new PaymentFx(this);
        settings = new SettingsManager(this);
        admins = new dev.knightsmp.mods.admin.AdminManager(this);
        anti = new dev.knightsmp.mods.anti.AntiNetheriteManager(this);
        aew = new dev.knightsmp.mods.fun.AewManager(this);
        offend = new dev.knightsmp.mods.fun.OffendManager(this);
        teams = new dev.knightsmp.mods.fun.TeamManager(this);
        codes = new dev.knightsmp.mods.fun.CodeManager(this);
        announce = new dev.knightsmp.mods.fun.AnnounceManager(this);
        tp = new dev.knightsmp.mods.home.TpSystem(this);
        king = new dev.knightsmp.mods.bounty.KingManager(this);
        reset = new ResetManager(this);
        bounty = new BountyManager(this);
        shop = new ShopManager(this);
        kits = new KitManager(this);
        market = new MarketManager(this);

        shop.load();
        kits.load();
        market.load();
        try { admins.load(); anti.load(); spawn.load(); aew.load(); offend.load(); teams.load(); codes.load(); tp.load(); waypoints.load(); }
        catch (Exception e) { getLogger().log(Level.SEVERE, "Could not load admin, anti-netherite or /tps settings", e); }
        anti.start();
        king.start();

        getServer().getPluginManager().registerEvents(new Listeners(this), this);
        Commands cmds = new Commands(this);
        for (String name : getDescription().getCommands().keySet()) {
            var c = getCommand(name);
            if (c != null) { c.setExecutor(cmds); c.setTabCompleter(cmds); }
        }
        combat.start();
        stats.start();
        market.start();

        // /reload or late enable: load accounts of players already online
        for (Player p : Bukkit.getOnlinePlayers()) {
            try { economy.loadBlocking(p.getUniqueId(), p.getName()); bounty.onJoin(p); hud.attach(p); stats.onJoin(p); settings.applyAll(p); }
            catch (Exception e) { p.kick(Text.c("&cKnightSMP could not load your data. Please rejoin.")); }
        }
        bounty.refreshRole();
        getLogger().info("Mods For KnightSMP enabled.");
    }

    @Override
    public void onDisable() {
        shuttingDown = true;
        if (combat != null) combat.stop();
        if (fx != null) fx.shutdown();
        if (countdown != null) countdown.shutdown();
        if (anti != null) anti.shutdown();
        if (king != null) king.shutdown();
        if (stats != null) stats.shutdown();     // saves playtime before the database closes
        if (hud != null) hud.shutdown();
        if (bounty != null) bounty.shutdown();
        if (economy != null) economy.shutdown(); // finishes any in-flight transaction before the database closes
        if (db != null) db.close();
    }

    /**
     * Makes sure a shop/economy data file exists and is current. A missing file is created. An older file (lower 'schema:'
     * than the one bundled in this version) is moved aside to <name>.old-<time> and replaced, so the new categories and
     * prices really reach the server. Nothing is deleted, and the old file can be copied back by hand.
     */
    private void ensureDataFile(String name) {
        File file = new File(getDataFolder(), name);
        int bundled = 0;
        try (java.io.InputStream in = getResource(name)) {
            if (in != null) bundled = YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)).getInt("schema", 1);
        } catch (java.io.IOException e) { getLogger().warning("Could not read bundled " + name + ": " + e.getMessage()); }
        if (!file.exists()) { saveResource(name, false); return; }
        int current = YamlConfiguration.loadConfiguration(file).getInt("schema", 1);
        if (current >= bundled) return;
        File old = new File(getDataFolder(), name + ".old-" + System.currentTimeMillis());
        if (!file.renameTo(old)) { getLogger().warning("Could not back up " + name + "; keeping the existing file. Delete it to get the new defaults."); return; }
        saveResource(name, false);
        getLogger().warning("Updated " + name + " to the new defaults (schema " + current + " -> " + bundled + "). Your old file was kept as " + old.getName() + " - copy any prices you changed back into the new file.");
    }

    public boolean isStopping() { return shuttingDown || Bukkit.isStopping(); }

    public void reloadAll() {
        reloadConfig();
        shop.load();
        kits.load();
        market.reloadDefinitions();
        hud.reloadAll();
        bounty.refreshRole();
    }

    public YamlConfiguration yaml(String file) {
        return YamlConfiguration.loadConfiguration(new File(getDataFolder(), file));
    }

    // ---------- messages ----------
    public Component msg(String key, Object... kv) {
        String t = getConfig().getString("messages.prefix", "") + getConfig().getString("messages." + key, key);
        for (int i = 0; i + 1 < kv.length; i += 2) t = t.replace(String.valueOf(kv[i]), String.valueOf(kv[i + 1]));
        return Text.c(t);
    }
    public String raw(String key, Object... kv) {
        String t = getConfig().getString("messages." + key, key);
        for (int i = 0; i + 1 < kv.length; i += 2) t = t.replace(String.valueOf(kv[i]), String.valueOf(kv[i + 1]));
        return t;
    }
    public void send(CommandSender to, String key, Object... kv) { to.sendMessage(msg(key, kv)); }
    public void broadcast(String key, Object... kv) { Bukkit.broadcast(msg(key, kv)); }
}
