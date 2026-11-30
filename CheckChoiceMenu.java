package dev.knightsmp.mods.gui;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.util.Items;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.List;

/** /check step 1: choose which storage to look at. */
public final class CheckChoiceMenu extends Menu {
    public CheckChoiceMenu(KnightPlugin plugin, Player admin) { super(plugin, admin, 3, "&5&lCheck &8» &7What to look at?"); }

    @Override
    protected void build() {
        frame();
        set(11, Items.make(Material.CHEST, "&f&lInventory", List.of("&7See a player's inventory and armour.", "&7Read-only.", " ", "&dClick to choose a player"), false),
                e -> go(new CheckPlayerMenu(plugin, player, ViewMenu.Mode.INVENTORY)));
        set(15, Items.make(Material.ENDER_CHEST, "&5&lEnder Chest", List.of("&7See a player's Ender Chest.", "&7Read-only.", " ", "&dClick to choose a player"), false),
                e -> go(new CheckPlayerMenu(plugin, player, ViewMenu.Mode.ENDER)));
        set(22, Items.make(Material.BARRIER, "&cClose"), e -> close());
    }
}
