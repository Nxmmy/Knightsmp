package dev.knightsmp.mods.gui;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.shop.ShopManager.Category;
import dev.knightsmp.mods.shop.ShopManager.ShopItem;
import dev.knightsmp.mods.util.Items;
import dev.knightsmp.mods.util.Text;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** Category picker (paged, so any number of categories fits). */
public final class ShopMainMenu extends PagedMenu<Category> {
    public ShopMainMenu(KnightPlugin plugin, Player player) {
        super(plugin, player, "&5&lKnightSMP &8» &7Shop", null);
        this.entries = new ArrayList<>(plugin.shop.categories().values());
    }

    @Override
    protected ItemStack render(Category c, int index) {
        List<String> lore = new ArrayList<>(c.desc());
        lore.add("&8" + c.items().size() + " items");
        lore.add("&dClick to browse");
        return Items.make(c.icon(), "&f&l" + c.name(), lore, false);
    }

    @Override protected void onClick(Category c, InventoryClickEvent e) { go(new ShopItemsMenu(plugin, player, c)); }

    @Override
    protected void extra() {
        // Search button at the bottom (slot 51)
        set(51, Items.make(Material.OAK_SIGN, "&e&lSEARCH", "&7Type an item name to find it", "&7in the shop"), e -> go(new ShopSearchMenu(plugin, player)));
    }
}
