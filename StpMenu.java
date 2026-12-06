package dev.knightsmp.mods.gui;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.util.Items;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.List;

/** /stp - admin popup that closes or opens the teleport system (/tpa /rtp /tps /home). */
public final class StpMenu extends Menu {
    public StpMenu(KnightPlugin plugin, Player admin) { super(plugin, admin, 3, "&5&lTeleport System"); }

    @Override
    protected void build() {
        frame();
        boolean on = plugin.tp.isEnabled();
        set(13, Items.make(on ? Material.LIME_CONCRETE : Material.RED_CONCRETE,
                on ? "&a&lTeleport System: OPEN" : "&c&lTeleport System: CLOSED",
                List.of("&7Controls /tpa, /rtp, /tps and /home", "&7for every player.", " ", "&dClick to " + (on ? "CLOSE" : "OPEN") + " it"), on),
                e -> plugin.tp.setEnabled(!on, ok -> {
                    plugin.send(player, !ok ? "db-error" : (on ? "stp-closed" : "stp-opened"));
                    rebuild();
                }));
        set(22, Items.make(Material.BARRIER, "&cClose"), e -> close());
    }
}
