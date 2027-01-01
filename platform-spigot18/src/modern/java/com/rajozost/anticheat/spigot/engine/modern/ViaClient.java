package com.rajozost.anticheat.spigot.engine.modern;

import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CodecException;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * A client of an older release who is not there: its packets go through the ViaVersion plugins of this server as a real
 * one's do, so what comes out is what they show it, whatever their versions and rules. By reflection, so everything is
 * asked once and the answer kept.
 */
final class ViaClient {

    private static final String API = "com.viaversion.viaversion.api.";

    /** Tells that a packet is not sent on; they need no stack of their own. */
    private static final class Cancelled extends CodecException {
        private static final long serialVersionUID = 1L;

        Cancelled(Throwable cause) {
            super(cause);
        }
    }

    private final Channel channel;
    private final Object user;
    private final Method clientbound;

    private ViaClient(Channel channel, Object user, Method clientbound) {
        this.channel = channel;
        this.user = user;
        this.clientbound = clientbound;
    }

    /** Null if no ViaVersion here takes a client of that protocol onto a server of this one. */
    static ViaClient of(int client, int server) throws ReflectiveOperationException {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("ViaVersion");
        if (plugin == null) {
            return null;
        }
        ClassLoader via = plugin.getClass().getClassLoader();
        Class<?> release = Class.forName(API + "protocol.version.ProtocolVersion", true, via);
        Class<?> connection = Class.forName(API + "connection.UserConnection", true, via);
        Class<?> state = Class.forName(API + "protocol.packet.State", true, via);
        Class<?> info = Class.forName(API + "connection.ProtocolInfo", true, via);
        Method byNumber = release.getMethod("getProtocol", int.class);
        Object old = byNumber.invoke(null, client);
        Object own = byNumber.invoke(null, server);
        List<Object> steps = steps(via, old, own);
        if (steps == null) {
            return null;
        }
        Channel channel = new EmbeddedChannel();
        Object user = Class.forName("com.viaversion.viaversion.connection.UserConnectionImpl", true, via)
                .getConstructor(Channel.class, boolean.class).newInstance(channel, false);
        Object pipeline = Class.forName("com.viaversion.viaversion.protocol.ProtocolPipelineImpl", true, via)
                .getConstructor(connection).newInstance(user);
        Object of = connection.getMethod("getProtocolInfo").invoke(user);
        info.getMethod("setProtocolVersion", release).invoke(of, old);
        info.getMethod("setServerProtocolVersion", release).invoke(of, own);
        info.getMethod("setState", state).invoke(of, state.getField("PLAY").get(null));
        Class.forName(API + "protocol.ProtocolPipeline", true, via).getMethod("add", java.util.Collection.class)
                .invoke(pipeline, steps);
        return new ViaClient(channel, user, connection.getMethod("transformClientbound", ByteBuf.class, Function.class));
    }

    private static List<Object> steps(ClassLoader via, Object client, Object server) throws ReflectiveOperationException {
        Class<?> release = client.getClass().getSuperclass() == Object.class ? client.getClass()
                : Class.forName(API + "protocol.version.ProtocolVersion", true, via);
        Class<?> manager = Class.forName(API + "protocol.ProtocolManager", true, via);
        Object platform = Class.forName(API + "Via", true, via).getMethod("getManager").invoke(null);
        Object protocols = Class.forName(API + "ViaManager", true, via).getMethod("getProtocolManager").invoke(platform);
        List<?> path = (List<?>) manager.getMethod("getProtocolPath", release, release).invoke(protocols, client, server);
        if (path == null) {
            return null;
        }
        Method protocol = Class.forName(API + "protocol.ProtocolPathEntry", true, via).getMethod("protocol");
        Method load = manager.getMethod("completeMappingDataLoading", Class.class);
        List<Object> steps = new ArrayList<>();
        for (Object entry : path) {
            Object step = protocol.invoke(entry);
            load.invoke(protocols, step.getClass());
            steps.add(step);
        }
        return steps;
    }

    /** A packet as this server sends it. */
    synchronized ByteBuf write(PacketWrapper<?> packet) {
        packet.prepareForSend(channel, true, false);
        return (ByteBuf) packet.buffer;
    }

    /** Makes the client's packet of the server's, in the same buffer. False if it gets none, or by another way. */
    synchronized boolean show(ByteBuf packet) {
        try {
            clientbound.invoke(user, packet, (Function<Throwable, CodecException>) Cancelled::new);
            return true;
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Cancelled) {
                return false;
            }
            throw new IllegalStateException(e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }
}
