package com.rajozost.anticheat.spigot;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPipeline;

import java.util.logging.Logger;

/**
 * Our handlers beside ViaVersion's on this server, in the pipeline of a client that it translates: {@link ViaInputTap}
 * and {@link ViaPacketLimit} in front of its decoder, {@link ViaAttributeTap} behind its encoder. None behind a proxy-side ViaVersion: the server
 * sees its own protocol then.
 */
final class ViaTaps {

    private ViaTaps() {
    }

    /** Puts those the connection needs in, on its event loop. */
    static void install(Session session, Logger log) {
        int client = session.protocol();
        int server = session.engine().protocol();
        boolean input = ViaInputTap.wanted(client, server);
        boolean attributes = ViaAttributeTap.wanted(client, server);
        boolean limit = ViaPacketLimit.wanted(client);
        Object channel = session.user().getChannel();
        if (!input && !attributes && !limit || !(channel instanceof Channel)) {
            return;
        }
        Channel ch = (Channel) channel;
        try {
            ch.eventLoop().execute(() -> {
                if (input) {
                    ViaInputTap.add(session, ch, log);
                }
                if (attributes) {
                    ViaAttributeTap.add(session, ch, log);
                }
                if (limit) {
                    ViaPacketLimit.add(session, ch);
                }
            });
        } catch (RuntimeException e) {
            // The event loop is shutting down (the server stops).
        }
    }

    /** Takes them out (the plugin disables, or the connection may join again); they only pass frames on until then. */
    static void remove(Session session) {
        ViaInputTap input = session.inputTap;
        ViaAttributeTap attributes = session.attributeTap;
        Object channel = session.user().getChannel();
        boolean limit = ViaPacketLimit.wanted(session.protocol());
        if (input == null && attributes == null && !limit || !(channel instanceof Channel)) {
            return;
        }
        session.inputTap = null;
        session.attributeTap = null;
        if (input != null) {
            input.stop();
        }
        if (attributes != null) {
            attributes.stop();
        }
        Channel ch = (Channel) channel;
        try {
            ch.eventLoop().execute(() -> {
                remove(ch, ViaInputTap.NAME, input);
                remove(ch, ViaAttributeTap.NAME, attributes);
                remove(ch, ViaPacketLimit.NAME, ch.pipeline().get(ViaPacketLimit.NAME));
            });
        } catch (RuntimeException e) {
            // The event loop is shutting down (the server stops): the connection goes with it.
        }
    }

    /** Event loop: whether {@code tap} is now right before ViaVersion's handler {@code via}, the only one of its name. */
    static boolean add(Channel ch, String via, String name, ChannelHandler tap) {
        ChannelPipeline pipeline = ch.pipeline();
        if (!ch.isOpen() || pipeline.get(via) == null || pipeline.get(name) != null) {
            return false;
        }
        try {
            pipeline.addBefore(via, name, tap);
            return true;
        } catch (RuntimeException e) {
            // ViaVersion's went away (the connection closed) between the check and the add.
            return false;
        }
    }

    /** Event loop: takes {@code tap} out if it is still in the pipeline. */
    static void remove(Channel ch, String name, ChannelHandler tap) {
        ChannelPipeline pipeline = ch.pipeline();
        if (tap != null && pipeline.get(name) == tap) {
            try {
                pipeline.remove(tap);
            } catch (RuntimeException ignored) {
                // Already gone with the connection.
            }
        }
    }
}
