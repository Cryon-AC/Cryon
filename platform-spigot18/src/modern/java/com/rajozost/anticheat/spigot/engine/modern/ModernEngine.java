package com.rajozost.anticheat.spigot.engine.modern;

import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import org.bukkit.entity.Player;

/**
 * Paper 1.20.5-26.x ({@code docs/design/multi-server-version.md}), compiled against the Spigot API 1.17.1 for Java
 * 17 and loaded only on such a server ({@code ServerEngines}). For now only sessions and pings run on it, behind
 * {@code -Dcryon.modernServer=true}: no check judges anyone until the engine knows the server's world, items and rules.
 */
public final class ModernEngine implements ServerEngine {

    private final int protocol;
    private final String release;

    public ModernEngine(int protocol, String release) {
        this.protocol = protocol;
        this.release = release;
    }

    @Override
    public int protocol() {
        return protocol;
    }

    @Override
    public String describe() {
        return release + " (protocol " + protocol + "), experimental: sessions and pings only, no checks";
    }

    @Override
    public boolean fullPlatform() {
        return false;
    }

    @Override
    public PacketWrapper<?> transaction(short id) {
        return new WrapperPlayServerPing(id);
    }

    @Override
    public PacketWrapper<?> canary(short id) {
        return null;
    }

    @Override
    public void send(User user, PacketWrapper<?> packet) {
        // PacketEvents switches the encoder's state as it writes CONFIGURATION_START, on this same thread. 2.14.0 also
        // drops a play packet sent after that; nothing here relies on it.
        if (user.getEncoderState() == ConnectionState.PLAY) {
            user.sendPacket(packet);
        }
    }

    @Override
    public int heldItem(Object bukkitPlayer, int heldSlot) {
        return -1;
    }

    @Override
    public int heldItemId(Object bukkitPlayer, int heldSlot) {
        return -1;
    }

    @Override
    public int itemUse(Object bukkitPlayer, int heldSlot) {
        return ConnectionEvents.USE_UNKNOWN;
    }

    @Override
    public int digTarget(ConnectionEvents sink, long now, Player player, int wireSlot, Vector3i p) {
        sink.digTarget(now, p.getX(), p.getY(), p.getZ(), -1, 0, 0);
        return -1;
    }
}
