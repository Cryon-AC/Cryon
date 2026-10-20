package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;

/**
 * Plugin entry point. Phase 1 only builds the server-authoritative model (latency, own state, other players as each
 * client sees them, attack geometry) and its diagnostics; it does not flag or punish anything yet.
 */
public final class AntiCheatPlugin extends JavaPlugin {

    private final SessionRegistry sessions = new SessionRegistry();
    private PacketListenerCommon inbound;
    private PacketListenerCommon outbound;
    private BukkitTask pinger;
    private Diagnostics diagnostics;

    @Override
    public void onEnable() {
        inbound = PacketEvents.getAPI().getEventManager()
                .registerListener(new InboundBridge(sessions), PacketListenerPriority.LOWEST);
        outbound = PacketEvents.getAPI().getEventManager()
                .registerListener(new OutboundBridge(sessions), PacketListenerPriority.MONITOR);

        // One transaction per tick at the start of the tick (the scheduler runs before world and tracker updates).
        pinger = getServer().getScheduler().runTaskTimer(this, () -> {
            for (Session session : sessions.all()) {
                session.sendTransaction();
            }
        }, 1L, 1L);

        File traceDir = new File(getDataFolder(), "traces");
        diagnostics = new Diagnostics(this, sessions, traceDir);
        PluginCommand command = getCommand("ac");
        if (command != null) {
            command.setExecutor(diagnostics);
        }
        getLogger().info("Phase 1 model active: tracking latency, attacker state and client-side entity positions.");
    }

    @Override
    public void onDisable() {
        if (pinger != null) {
            pinger.cancel();
        }
        if (inbound != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(inbound);
        }
        if (outbound != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(outbound);
        }
        if (diagnostics != null) {
            diagnostics.closeAll();
        }
        sessions.clear();
    }
}
