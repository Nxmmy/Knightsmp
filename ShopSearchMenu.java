package dev.knightsmp.mods.gui;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.shop.ShopManager.ShopItem;
import dev.knightsmp.mods.util.Items;
import dev.knightsmp.mods.util.Money;
import dev.knightsmp.mods.util.Text;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import net.kyori.adventure.text.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Search popup for the shop: player types an item name and matching items are shown. */
public final class ShopSearchMenu extends Menu {
    private String query = "";

    public ShopSearchMenu(KnightPlugin plugin, Player player) {
        super(plugin, player, 4, "&5&lKnightSMP &8» &7Search");
    }

    /** Set a search term (from /shop search <term>) and open the menu. */
    public void search(String term) {
        query = term == null ? "" : term.trim();
        open();
    }

    @Override
    protected void build() {
        frame();
        // Query display at top (slot 4)
        set(4, Items.make(Material.PAPER, "&e&lSearch: &f" + (query.isEmpty() ? "type item name" : query),
                "&7Click to enter a search term"), e -> {
            plugin.send(player, "shop-search-hint", "%usage%", "/shop search <item name>");
        });

        // Collect all matching items across all categories
        List<ShopItem> matches = new ArrayList<>();
        for (var cat : plugin.shop.categories().values()) {
            for (ShopItem it : cat.items()) {
                if (query.isEmpty() || it.label().toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))) {
                    matches.add(it);
                }
            }
        }

        // Show matches (slots 10-35)
        int slot = 10;
        int shown = 0;
        for (ShopItem it : matches) {
            if (shown >= 26) break; // fit in the middle rows
            ItemStack st = it.display().clone();
            var meta = st.getItemMeta();
            if (meta != null) {
                List<Component> lore = new ArrayList<>();
                if (it.desc() != null) lore.add(Text.c("&7" + it.desc()));
                lore.add(Text.c("&8Price: " + dev.knightsmp.mods.util.Money.price(it.price())));
                lore.add(Text.c("&dClick to buy"));
                meta.lore(lore);
                meta.addItemFlags(org.bukkit.inventory.ItemFlag.HIDE_ATTRIBUTES);
                st.setItemMeta(meta);
            }
            set(slot++, st, e2 -> go(new SearchPurchaseMenu(plugin, player, it)));
            shown++;
        }

        // Back button
        set(49, Items.make(Material.BARRIER, "&cBack"), e -> go(new ShopMainMenu(plugin, player)));
        set(53, Items.make(Material.BARRIER, "&cClose"), e -> close());
    }
}

/** Purchase confirmation for items bought from search results - goes back to search on cancel. */
final class SearchPurchaseMenu extends Menu {
    private final ShopItem item;
    private int qty = 1;

    SearchPurchaseMenu(KnightPlugin plugin, Player player, ShopItem item) {
        super(plugin, player, 4, "&5&lShop &8» &7Confirm Purchase");
        this.item = item;
    }

    private void adjust(int d) { qty = Math.max(1, Math.min(plugin.shop.maxQuantity(item), qty + d)); rebuild(); }

    @Override
    protected void build() {
        frame();
        long total = item.price() * qty;
        ItemStack preview = item.display().clone();
        preview.setAmount(Math.max(1, Math.min(item.display().getAmount() * qty, Math.max(1, preview.getMaxStackSize()))));
        ItemMeta meta = preview.getItemMeta();
        if (meta != null) {
            List<Component> lore = meta.lore() == null ? new ArrayList<>() : new ArrayList<>(meta.lore());
            lore.add(Text.c("&8&m                    "));
            lore.add(Text.c("&8Quantity: &f" + qty + (item.contents().size() > 1 ? " set(s)" : "")));
            lore.add(Text.c("&8Total price: " + Money.price(total)));
            lore.add(Text.c("&8Your balance: " + Money.fmt(plugin.economy.balance(player))));
            meta.lore(lore);
            preview.setItemMeta(meta);
        }
        set(13, preview, null);
        if (plugin.shop.maxQuantity(item) > 1) {
            set(10, Items.make(Material.RED_STAINED_GLASS_PANE, "&c-8"), e -> adjust(-8));
            set(11, Items.make(Material.RED_STAINED_GLASS_PANE, "&c-1"), e -> adjust(-1));
            set(15, Items.make(Material.LIME_STAINED_GLASS_PANE, "&a+1"), e -> adjust(1));
            set(16, Items.make(Material.LIME_STAINED_GLASS_PANE, "&a+8"), e -> adjust(8));
        }
        set(20, Items.make(Material.LIME_CONCRETE, "&a&lBUY", "&7Pay " + Money.price(total)), e -> plugin.shop.purchase(player, item, qty, this::rebuild));
        set(24, Items.make(Material.RED_CONCRETE, "&c&lCANCEL", "&7Back to search"), e -> go(new ShopSearchMenu(plugin, player)));
    }
}
