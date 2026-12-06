package dev.knightsmp.mods.fun;

import dev.knightsmp.mods.KnightPlugin;
import dev.knightsmp.mods.util.Text;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.scheduler.BukkitTask;

import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;

/** /announce, /arena (gather everyone on the admin) and /arenastart (countdown + fireworks). All operators-only. */
public final class AnnounceManager {
    private final KnightPlugin plugin;
    private boolean counting;      // server thread only

    public AnnounceManager(KnightPlugin plugin) { this.plugin = plugin; }

    /** /announce <message> [anonymous] */
    public void announce(Player admin, String[] args) {
        boolean anonymous = args.length > 1 && args[args.length - 1].equalsIgnoreCase("anonymous");
        String msg = String.join(" ", anonymous ? Arrays.copyOf(args, args.length - 1) : args).replace("\u00a7", "").trim();
        if (msg.isEmpty()) { plugin.send(admin, "usage", "%usage%", "/announce <message> [anonymous]"); return; }
        String head = anonymous ? "&6&lANNOUNCE: &f" : "&6&lANNOUNCE: &f" + admin.getName() + " said : ";
        Bukkit.broadcast(Text.c(head).append(Component.text(msg)));
        plugin.getLogger().info("[ANNOUNCE] " + admin.getName() + (anonymous ? " (anonymous)" : "") + ": " + msg);
    }

    /** /arena: everybody else is teleported to the admin. */
    public void arena(Player admin) {
        Location here = admin.getLocation();
        int moved = 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getUniqueId().equals(admin.getUniqueId())) continue;
            p.teleportAsync(here);
            moved++;
        }
        plugin.send(admin, "arena-gathered", "%count%", moved);
        for (Player p : Bukkit.getOnlinePlayers()) if (!p.getUniqueId().equals(admin.getUniqueId())) plugin.send(p, "arena-gathered-notice");
    }

    /** /arenastart: ARENA:3.... 2.... 1!!!! then the battle message and fireworks around the admin. */
    public void arenaStart(Player admin) {
        if (counting) { plugin.send(admin, "arena-busy"); return; }
        counting = true;
        final int[] step = {0};
        Bukkit.getScheduler().runTaskTimer(plugin, (BukkitTask task) -> {
            int s = step[0]++;
            if (s == 0) say("ARENA:3....");
            else if (s == 1) say("ARENA:2....");
            else if (s == 2) say("ARENA:1!!!!");
            else {
                say("ARENA:The Battle has begun!");
                if (admin.isOnline()) fireworks(admin.getLocation());
                counting = false;
                task.cancel();
                return;
            }
            for (Player p : Bukkit.getOnlinePlayers()) p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.0f + 0.2f * s);
        }, 0L, 20L);
    }

    private void say(String text) { Bukkit.broadcast(Text.c("&c&l" + text)); }

    private void fireworks(Location center) {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        Color[][] palettes = {{Color.RED, Color.ORANGE}, {Color.YELLOW, Color.WHITE}, {Color.AQUA, Color.BLUE}, {Color.LIME, Color.GREEN}};
        for (int i = 0; i < 10; i++) {
            double ang = i * (2 * Math.PI / 10);
            Location l = center.clone().add(Math.cos(ang) * (3 + r.nextDouble() * 3), 0.5, Math.sin(ang) * (3 + r.nextDouble() * 3));
            Firework fw = center.getWorld().spawn(l, Firework.class);
            FireworkMeta meta = fw.getFireworkMeta();
            Color[] pal = palettes[r.nextInt(palettes.length)];
            meta.addEffect(FireworkEffect.builder().with(FireworkEffect.Type.BALL_LARGE).withColor(pal).withFade(Color.WHITE).flicker(true).trail(true).build());
            meta.setPower(0);
            fw.setFireworkMeta(meta);
            fw.detonate();
        }
    }
}
