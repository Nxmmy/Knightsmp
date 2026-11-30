package dev.knightsmp.mods.gui;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.util.Items;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.List;
import java.util.UUID;

/** /check step 3: a READ-ONLY look at someone's inventory or Ender Chest. Every click is cancelled, so nothing can be taken. */
public final class ViewMenu extends Menu {
    public enum Mode { INVENTORY, ENDER }

    private final UUID targetId;
    private final Mode mode;

    public ViewMenu(KnightPlugin plugin, Player viewer, Player target, Mode mode) {
        super(plugin, viewer, 6, "&5&lCheck &8» &7" + target.getName() + (mode == Mode.ENDER ? " &8(Ender Chest)" : " &8(Inventory)"));
        this.targetId = target.getUniqueId();
        this.mode = mode;
    }

    private static ItemStack copy(ItemStack s) { return s == null || s.getType().isAir() ? null : s.clone(); }

    @Override
    protected void build() {
        Player target = Bukkit.getPlayer(targetId);
        if (target == null) { plugin.send(player, "check-offline"); close(); return; }
        if (mode == Mode.INVENTORY) {
            PlayerInventory pi = target.getInventory();
            ItemStack[] c = pi.getContents();                  // 0-35 storage, 36-39 armour (boots..helmet), 40 offhand
            for (int i = 0; i < 36 && i < c.length; i++) inv.setItem(i, copy(c[i]));
            inv.setItem(45, copy(pi.getHelmet()));
            inv.setItem(46, copy(pi.getChestplate()));
            inv.setItem(47, copy(pi.getLeggings()));
            inv.setItem(48, copy(pi.getBoots()));
            inv.setItem(49, copy(pi.getItemInOffHand()));
        } else {
            ItemStack[] c = target.getEnderChest().getContents();
            for (int i = 0; i < 27 && i < c.length; i++) inv.setItem(i, copy(c[i]));
        }
        set(52, Items.make(Material.ENDER_EYE, "&eRefresh", List.of("&7Reload the current contents"), false), e -> rebuild());
        set(53, Items.make(Material.BARRIER, "&cClose", List.of("&7Read-only view"), false), e -> close());
    }
}
