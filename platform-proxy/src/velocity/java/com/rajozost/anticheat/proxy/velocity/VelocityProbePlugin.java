package com.rajozost.anticheat.proxy.velocity;

import com.google.inject.Inject;
import com.rajozost.anticheat.proxy.ProbeConfig;
import com.rajozost.anticheat.proxy.ProbeService;
import com.rajozost.anticheat.proxy.TcpRtt;
import com.rajozost.anticheat.proxyprobe.ProbeProtocol;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import org.slf4j.Logger;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.UUID;

/** Velocity entry point of AntiCheat189-Proxy (described by velocity-plugin.json). See {@link ProbeService}. */
public final class VelocityProbePlugin {

    private static final MinecraftChannelIdentifier CHANNEL = MinecraftChannelIdentifier.create("ac189", "probe");

    private final ProxyServer server;
    private final Logger logger;
    private final Path folder;
    private ProbeService service;

    @Inject
    public VelocityProbePlugin(ProxyServer server, Logger logger, @DataDirectory Path folder) {
        this.server = server;
        this.logger = logger;
        this.folder = folder;
    }

    @Subscribe
    public void onInit(ProxyInitializeEvent event) {
        String secret;
        try {
            secret = ProbeConfig.secret(folder, logger::info);
        } catch (IOException e) {
            logger.error("BlinkG: cannot read or write " + ProbeConfig.FILE + " (" + e + "), not answering");
            return;
        }
        service = new ProbeService(secret, logger::info, logger::warn);
        server.getChannelRegistrar().register(CHANNEL);
        service.start();
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent event) {
        if (service != null) {
            service.stop();
        }
    }

    @Subscribe
    public void onMessage(PluginMessageEvent event) {
        if (!CHANNEL.equals(event.getIdentifier())) {
            return;
        }
        // Never forwarded: not to the client (the question is the proxy's), not to the backend from a client (only
        // the proxy answers).
        event.setResult(PluginMessageEvent.ForwardResult.handled());
        if (service == null || !(event.getSource() instanceof ServerConnection)) {
            return;
        }
        ServerConnection connection = (ServerConnection) event.getSource();
        if (ProbeProtocol.isRequest(event.getData())) {
            service.ask(new Asker(connection, server.getBoundAddress()), ProbeProtocol.nonce(event.getData()));
        } else if (ProbeProtocol.isRttRequest(event.getData())) {
            service.askRtt(new Asker(connection, server.getBoundAddress()), ProbeProtocol.nonce(event.getData()));
        } else if (ProbeProtocol.isVersionRequest(event.getData())) {
            service.askVersion(new Asker(connection, server.getBoundAddress()), ProbeProtocol.nonce(event.getData()));
        }
    }

    private static final class Asker implements ProbeService.Asker {
        private final ServerConnection connection;
        private final Player player;
        private final InetSocketAddress bound;

        Asker(ServerConnection connection, InetSocketAddress bound) {
            this.connection = connection;
            this.player = connection.getPlayer();
            this.bound = bound;
        }

        @Override
        public UUID player() {
            return player.getUniqueId();
        }

        @Override
        public InetSocketAddress client() {
            // With haproxy-protocol this is the real client, not the socket's peer: no table row matches, so the
            // answer is 'unknown', never a proof.
            return player.getRemoteAddress();
        }

        @Override
        public int localPort() {
            return bound == null ? -1 : bound.getPort();
        }

        @Override
        public void answer(byte[] reply) {
            connection.sendPluginMessage(CHANNEL, reply);
        }

        @Override
        public long clientRttMicros() {
            return TcpRtt.micros(player, player.getRemoteAddress());
        }

        @Override
        public long backendRttMicros() {
            return TcpRtt.micros(connection, null);
        }

        @Override
        public int protocol() {
            return player.getProtocolVersion().getProtocol();
        }
    }
}
