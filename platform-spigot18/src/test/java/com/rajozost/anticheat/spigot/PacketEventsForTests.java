package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.injector.ChannelInjector;
import com.github.retrooper.packetevents.manager.player.PlayerManager;
import com.github.retrooper.packetevents.manager.protocol.ProtocolManager;
import com.github.retrooper.packetevents.manager.server.ServerManager;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.NettyManager;
import io.github.retrooper.packetevents.impl.netty.NettyManagerImpl;

/** Just enough of PacketEvents, without a server, for its type tables and {@code ByteBufHelper}. */
final class PacketEventsForTests extends PacketEventsAPI<Object> {

    private final NettyManager netty = new NettyManagerImpl();

    private PacketEventsForTests() {
    }

    static void install() {
        if (PacketEvents.getAPI() == null) {
            PacketEvents.setAPI(new PacketEventsForTests());
        }
    }

    @Override
    public ServerManager getServerManager() {
        return () -> ServerVersion.V_1_21_11;
    }

    @Override
    public NettyManager getNettyManager() {
        return netty;
    }

    @Override
    public void load() {
    }

    @Override
    public boolean isLoaded() {
        return true;
    }

    @Override
    public void init() {
    }

    @Override
    public boolean isInitialized() {
        return true;
    }

    @Override
    public void terminate() {
    }

    @Override
    public boolean isTerminated() {
        return false;
    }

    @Override
    public Object getPlugin() {
        return this;
    }

    @Override
    public ProtocolManager getProtocolManager() {
        throw new UnsupportedOperationException();
    }

    @Override
    public PlayerManager getPlayerManager() {
        throw new UnsupportedOperationException();
    }

    @Override
    public ChannelInjector getInjector() {
        throw new UnsupportedOperationException();
    }
}
