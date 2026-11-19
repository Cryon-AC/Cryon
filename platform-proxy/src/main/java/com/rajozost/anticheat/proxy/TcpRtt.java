package com.rajozost.anticheat.proxy;

import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * PingSpoofC on the proxy: the kernel's smoothed TCP round trip ({@code tcpi_rtt}, µs) of a connection, read through
 * Netty's epoll channel ({@code EpollSocketChannel.tcpInfo().rtt()}, one {@code getsockopt}). BungeeCord and Velocity
 * keep their Netty channels behind internal types, so the channel is found by reflection: {@code getCh().getHandle()}
 * (BungeeCord's UserConnection and ServerConnection) or {@code getConnection().getChannel()} (Velocity's
 * ConnectedPlayer and VelocityServerConnection). Anything else (NIO or io_uring transport, another proxy version)
 * gives -1, never a guess. Methods are looked up once per class.
 */
public final class TcpRtt {

    private static final Method NONE;
    private static final Map<String, Method> METHODS = new ConcurrentHashMap<>();

    static {
        try {
            NONE = Object.class.getMethod("hashCode");
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private TcpRtt() {
    }

    /**
     * The smoothed round trip in µs of the Netty channel behind {@code connection}, or -1. With {@code peer} set, -1
     * also when the socket's peer is another host (HAProxy/TCPShield in front: the kernel would time the protection
     * proxy, not the client).
     */
    public static long micros(Object connection, InetSocketAddress peer) {
        try {
            Object channel = call(call(connection, "getCh"), "getHandle");
            if (channel == null) {
                channel = call(call(connection, "getConnection"), "getChannel");
            }
            if (peer != null) {
                Object remote = call(channel, "remoteAddress");
                if (!(remote instanceof InetSocketAddress) || peer.getAddress() == null
                        || !peer.getAddress().equals(((InetSocketAddress) remote).getAddress())) {
                    return -1L;
                }
            }
            return channelMicros(channel);
        } catch (Throwable e) {
            return -1L;
        }
    }

    /** The smoothed round trip in µs of an epoll Netty channel, or -1. */
    public static long channelMicros(Object channel) {
        try {
            Object info = call(channel, "tcpInfo");
            Object rtt = call(info, "rtt");
            return rtt instanceof Number ? ((Number) rtt).longValue() : -1L;
        } catch (Throwable e) {
            return -1L;
        }
    }

    private static Object call(Object target, String name) throws Exception {
        if (target == null) {
            return null;
        }
        Class<?> type = target.getClass();
        String key = type.getName() + '#' + name;
        Method m = METHODS.get(key);
        if (m == null) {
            m = find(type, name);
            METHODS.put(key, m);
        }
        return m == NONE ? null : m.invoke(target);
    }

    private static Method find(Class<?> type, String name) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException | RuntimeException e) {
                // Try the superclass.
            }
        }
        try {
            Method m = type.getMethod(name);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException | RuntimeException e) {
            return NONE;
        }
    }
}
