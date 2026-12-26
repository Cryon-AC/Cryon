package com.rajozost.anticheat.live.helper;

import com.rajozost.anticheat.api.CryonApi;
import com.rajozost.anticheat.api.CryonBanEvent;
import com.rajozost.anticheat.api.CryonFlagEvent;
import com.rajozost.anticheat.api.CryonSetbackEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Another plugin that uses Cryon's API (docs/API.md), for {@code LiveApiTest}. Loaded by the first {@code liveapi}
 * command only: the other live tests run the helper without it.
 */
final class LiveApi implements Listener {

    /** The plugin's own code: a teleport called from here is one of its setbacks. */
    private static final String CRYON = "com.rajozost.anticheat.spigot.";

    private final JavaPlugin plugin;
    private final CryonApi cryon = Bukkit.getServicesManager().load(CryonApi.class);
    private boolean stop;
    private int flags;
    private int confirmed;
    private int setbacks;
    /** Teleports the plugin made, and those of anybody else. */
    private int teleports;
    private int others;
    private int bans;
    private String last = "-";
    private String offThread = "";

    LiveApi(JavaPlugin plugin) {
        this.plugin = plugin;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /**
     * {@code show <player>}, {@code exempt <player> <check> <ticks>}, {@code stop on|off} (setbacks and bans),
     * {@code teleport <player>} (to where they stand, with the cause a setback has: what that one was counted as).
     */
    void command(String[] args) {
        switch (args[0]) {
            case "exempt":
                plugin.getLogger().info("LIVEAPI exempt "
                        + cryon.exempt(Bukkit.getPlayerExact(args[1]), args[2], Integer.parseInt(args[3])));
                break;
            case "stop":
                stop = args[1].equals("on");
                plugin.getLogger().info("LIVEAPI stop " + stop);
                break;
            case "teleport":
                Player moved = Bukkit.getPlayerExact(args[1]);
                int cryons = teleports;
                int another = others;
                moved.teleport(moved.getLocation(), PlayerTeleportEvent.TeleportCause.UNKNOWN);
                plugin.getLogger().info("LIVEAPI teleport teleports=" + (teleports - cryons) + " others="
                        + (others - another));
                break;
            default:
                Player p = Bukkit.getPlayerExact(args[1]);
                plugin.getLogger().info("LIVEAPI show flags=" + flags + " confirmed=" + confirmed + " setbacks="
                        + setbacks + " teleports=" + teleports + " others=" + others + " bans=" + bans + " online="
                        + (p == null ? 0 : 1)
                        + " total=" + (p == null ? -1 : cryon.getConfirmedFlags(p, "movement"))
                        + " ping=" + (p == null ? -1 : cryon.getPing(p)) + " last=" + last + offThread);
                break;
        }
    }

    private void main(String what) {
        if (!Bukkit.isPrimaryThread()) {
            offThread = " OFF-THREAD:" + what;
        }
    }

    @EventHandler
    public void flag(CryonFlagEvent event) {
        main("flag");
        if (event.getCheck().equals("Movement")) {
            flags++;
            confirmed += event.isConfirmed() ? 1 : 0;
            last = event.getRule();
        }
    }

    @EventHandler
    public void setback(CryonSetbackEvent event) {
        main("setback");
        setbacks++;
        event.setCancelled(stop);
    }

    /**
     * Told apart by who called, not by the cause: the server puts a player back itself when it refuses a move, with the
     * same cause as a setback and often without a word in its log.
     */
    @EventHandler
    public void teleport(PlayerTeleportEvent event) {
        StringBuilder by = new StringBuilder();
        for (StackTraceElement call : new Throwable().getStackTrace()) {
            if (call.getClassName().startsWith(CRYON)) {
                teleports++;
                return;
            }
            if (call.getClassName().startsWith("net.minecraft.")) {
                by.append(' ').append(call.getFileName()).append(':').append(call.getLineNumber());
            }
        }
        others++;
        plugin.getLogger().info("LIVEAPI other teleport of " + event.getPlayer().getName() + " " + place(event.getFrom())
                + " -> " + place(event.getTo()) + " " + event.getCause() + by);
    }

    private static String place(Location l) {
        return l.getX() + "," + l.getY() + "," + l.getZ();
    }

    @EventHandler
    public void ban(CryonBanEvent event) {
        main("ban");
        bans++;
        last = "ban:" + event.getCheck();
        event.setCancelled(stop);
    }
}
