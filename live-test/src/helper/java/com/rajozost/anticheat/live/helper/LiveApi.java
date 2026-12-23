package com.rajozost.anticheat.live.helper;

import com.rajozost.anticheat.api.CryonApi;
import com.rajozost.anticheat.api.CryonBanEvent;
import com.rajozost.anticheat.api.CryonFlagEvent;
import com.rajozost.anticheat.api.CryonSetbackEvent;
import org.bukkit.Bukkit;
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

    private final JavaPlugin plugin;
    private final CryonApi cryon = Bukkit.getServicesManager().load(CryonApi.class);
    private boolean stop;
    private int flags;
    private int confirmed;
    private int setbacks;
    private int teleports;
    private int bans;
    private String last = "-";
    private String offThread = "";

    LiveApi(JavaPlugin plugin) {
        this.plugin = plugin;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** {@code show <player>}, {@code exempt <player> <check> <ticks>}, {@code stop on|off} (setbacks and bans). */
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
            default:
                Player p = Bukkit.getPlayerExact(args[1]);
                plugin.getLogger().info("LIVEAPI show flags=" + flags + " confirmed=" + confirmed + " setbacks="
                        + setbacks + " teleports=" + teleports + " bans=" + bans + " online=" + (p == null ? 0 : 1)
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

    @EventHandler
    public void teleport(PlayerTeleportEvent event) {
        teleports += event.getCause() == PlayerTeleportEvent.TeleportCause.UNKNOWN ? 1 : 0;
    }

    @EventHandler
    public void ban(CryonBanEvent event) {
        main("ban");
        bans++;
        last = "ban:" + event.getCheck();
        event.setCancelled(stop);
    }
}
