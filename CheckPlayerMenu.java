package dev.knightsmp.mods.gui;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.util.Items;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;

import java.util.List;

/** /check step 2: pick an online player (player heads, paginated). */
public final class CheckPlayerMenu extends PagedMenu<Player> {
    private final ViewMenu.Mode mode;

    public CheckPlayerMenu(KnightPlugin plugin, Player admin, ViewMenu.Mode mode) {
        super(plugin, admin, "&5&lCheck &8» &7Choose player", () -> new CheckChoiceMenu(plugin, admin));
        this.mode = mode;
        entries.addAll(Bukkit.getOnlinePlayers());
    }

    @Override
    protected ItemStack render(Player p, int index) {
        return Items.head(p, "&f" + p.getName(), List.of("&7Click to view their " + (mode == ViewMenu.Mode.ENDER ? "Ender Chest" : "inventory"), "&7(read-only)"), false);
    }

    @Override
    protected void onClick(Player p, InventoryClickEvent e) { go(new ViewMenu(plugin, player, p, mode)); }
}
