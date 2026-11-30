package dev.knightsmp.mods.gui;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.util.Items;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.List;

/** /anti - admin switch for Anti-Netherite Mode. One big toggle tile; the current state is shown in its name and colour. */
public final class AntiMenu extends Menu {
    public AntiMenu(KnightPlugin plugin, Player admin) { super(plugin, admin, 3, "&4&lAnti-Netherite Mode"); }

    @Override
    protected void build() {
        frame();
        boolean on = plugin.anti.isOn();
        set(13, Items.make(on ? Material.LIME_CONCRETE : Material.RED_CONCRETE,
                on ? "&a&lAnti-Netherite Mode: ON" : "&c&lAnti-Netherite Mode: OFF",
                List.of("&7While ON, nobody can wear or hold",
                        "&7netherite armour, tools or weapons.",
                        "&7Attempts are reported to admins.", " ",
                        "&dClick to turn it " + (on ? "OFF" : "ON")), on),
                e -> plugin.anti.setOn(!on, ok -> {
                    plugin.send(player, !ok ? "db-error" : (on ? "anti-set-off" : "anti-set-on"));
                    rebuild();
                }));
        set(22, Items.make(Material.BARRIER, "&cClose"), e -> close());
    }
}
