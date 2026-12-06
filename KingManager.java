package dev.knightsmp.mods.bounty;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.util.Text;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

/**
 * THE KING visuals: a glowing yellow outline (saved marker so it is cleared even after a restart) and a textured crown.
 * The crown is shown to OTHER players by sending a fake helmet packet (the king's real helmet is never touched).
 * The crown texture comes from config.yml (king.crown-texture) because a skin texture has to be hosted by Mojang.
 * THE KING also gets Strength II, Regeneration II, and Sharpness V via a netherite sword enchantment
 * while holding the title.
 */
public final class KingManager {
    private final KnightPlugin plugin;
    private final NamespacedKey glowKey;
    private final NamespacedKey effectsKey;
    private ItemStack crown;
    private boolean warned;
    private BukkitTask task;

    public KingManager(KnightPlugin plugin) { this.plugin = plugin; this.glowKey = new NamespacedKey(plugin, "king_glow"); this.effectsKey = new NamespacedKey(plugin, "king_effects"); }

    public void start() {
        rebuildCrown();
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::showCrown, 40L, 40L);
    }
    public void shutdown() { if (task != null) task.cancel(); }

    /** (Re)reads the crown texture from config; null when none is configured. */
    public void rebuildCrown() {
        crown = null;
        String tex = plugin.getConfig().getString("king.crown-texture", "").trim();
        if (tex.isEmpty()) {
            if (!warned) { warned = true; plugin.getLogger().info("king.crown-texture is empty: THE KING gets the [THE KING] tag and yellow glow, but no crown. Paste a crown head texture in config.yml to enable it."); }
            return;
        }
        String value = tex.startsWith("http")
                ? Base64.getEncoder().encodeToString(("{\"textures\":{\"SKIN\":{\"url\":\"" + tex + "\"}}}").getBytes(StandardCharsets.UTF_8))
                : tex;
        try {
            ItemStack it = new ItemStack(Material.PLAYER_HEAD);
            SkullMeta meta = (SkullMeta) it.getItemMeta();
            PlayerProfile profile = Bukkit.createProfile(UUID.randomUUID(), "KingCrown");
            profile.setProperty(new ProfileProperty("textures", value));
            meta.setPlayerProfile(profile);
            meta.displayName(Text.c("&e&lThe King's Crown"));
            it.setItemMeta(meta);
            crown = it;
        } catch (Exception e) { plugin.getLogger().warning("Could not build the crown from king.crown-texture: " + e.getMessage()); }
    }

    /** Sends the crown as the king's helmet to every other player nearby (refreshed every 2 seconds). */
    private void showCrown() {
        UUID id = plugin.bounty.kingId();
        if (id == null || crown == null) return;
        Player king = Bukkit.getPlayer(id);
        if (king == null) return;
        // Apply king potion effects: Strength II, Regeneration II
        king.addPotionEffect(new PotionEffect(PotionEffectType.INCREASE_DAMAGE, 200, 1, false, false));
        king.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 200, 1, false, false));
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (viewer.getUniqueId().equals(id) || !viewer.getWorld().equals(king.getWorld())) continue;
            if (viewer.getLocation().distanceSquared(king.getLocation()) > 64 * 64) continue;
            viewer.sendEquipmentChange(king, EquipmentSlot.HEAD, crown);
        }
    }

    /** Gives everybody the king's real helmet back (used when the crown moves to someone else). */
    public void removeCrown(Player oldKing) {
        ItemStack real = oldKing.getInventory().getHelmet();
        ItemStack show = real == null ? new ItemStack(Material.AIR) : real;
        for (Player viewer : Bukkit.getOnlinePlayers())
            if (!viewer.getUniqueId().equals(oldKing.getUniqueId())) viewer.sendEquipmentChange(oldKing, EquipmentSlot.HEAD, show);
    }

    /** Remove all king potion effects from a former king. */
    public void removeEffects(Player p) {
        p.removePotionEffect(PotionEffectType.INCREASE_DAMAGE);
        p.removePotionEffect(PotionEffectType.REGENERATION);
        p.getPersistentDataContainer().remove(effectsKey);
    }

    public void glow(Player p, boolean on) {
        p.setGlowing(on);
        if (on) p.getPersistentDataContainer().set(glowKey, PersistentDataType.BYTE, (byte) 1);
        else p.getPersistentDataContainer().remove(glowKey);
    }

    /** On join: a former king who was offline when the crown moved loses the leftover glow. */
    public void onJoin(Player p) {
        if (!p.getUniqueId().equals(plugin.bounty.kingId()) && p.getPersistentDataContainer().has(glowKey, PersistentDataType.BYTE)) glow(p, false);
        if (!p.getUniqueId().equals(plugin.bounty.kingId()) && p.getPersistentDataContainer().has(effectsKey, PersistentDataType.BYTE)) removeEffects(p);
    }
}
