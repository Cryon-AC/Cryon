package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * A simulation written for a 1.8.8 server, as a modern one says the same: its entity packets in 1/4096 block and exact
 * positions, the player's motion as the client decodes it, attributes of its own, and every tick end of a 1.21.2+
 * client read from the wire ({@code ModernOutboundBridge}, {@code ModernInboundBridge}).
 */
public final class ModernServer implements InvocationHandler {

    /** 1/32 block in the 1/4096 of a modern move. */
    private static final int DELTA = 128;
    private static final double MOTION = 8000.0D;

    private final ConnectionEvents to;
    private final int server;
    private int self = -1;
    private boolean named;
    private boolean tickEnds;
    private float attackSpeed = 4.0F;

    private ModernServer(ConnectionEvents to, int server) {
        this.to = to;
        this.server = server;
    }

    /** What a simulated server of this protocol gives {@code to}; 1.8.8's own events for {@link Protocols#V1_8}. */
    public static ConnectionEvents of(int server, ConnectionEvents to) {
        return server == Protocols.V1_8 ? to : (ConnectionEvents) Proxy.newProxyInstance(
                ModernServer.class.getClassLoader(), new Class<?>[]{ConnectionEvents.class}, new ModernServer(to, server));
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] a) throws Throwable {
        if (method.getDeclaringClass() == Object.class) {
            return method.invoke(this, a);
        }
        long nanos = (Long) a[0];
        if (!named) {
            named = true;
            to.serverVersion(nanos, server);
        }
        switch (method.getName()) {
            case "serverSpawnPlayer":
                to.serverEntitySpawn(nanos, id(a), -1, fixed(a[2]), fixed(a[3]), fixed(a[4]));
                return null;
            case "serverEntityRelativeMove":
                step(nanos, id(a));
                to.serverEntityDelta(nanos, id(a), (Integer) a[2] * DELTA, (Integer) a[3] * DELTA, (Integer) a[4] * DELTA,
                        (Boolean) a[5]);
                return null;
            case "serverEntityTeleport":
                step(nanos, id(a));
                to.serverEntityPosition(nanos, id(a), fixed(a[2]), fixed(a[3]), fixed(a[4]), true, true);
                return null;
            case "serverEntityVelocity":
                if (id(a) == self) {
                    to.serverOwnMotion(nanos, false, (Integer) a[2] / MOTION, (Integer) a[3] / MOTION,
                            (Integer) a[4] / MOTION);
                }
                return null;
            case "serverEntityFlags":
                to.serverEntityPose(nanos, id(a), ((Integer) a[2] & 2) != 0 ? ConnectionEvents.POSE_CROUCHING
                        : ConnectionEvents.POSE_STANDING);
                return null;
            case "serverViaAttackSpeed":
                attackSpeed = (Float) a[1];
                attackSpeed(nanos);
                return null;
            default:
                break;
        }
        try {
            method.invoke(to, a);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
        after(method.getName(), nanos, a);
        return null;
    }

    private void after(String event, long nanos, Object[] a) {
        switch (event) {
            case "serverJoinGame":
                self = id(a);
                attackSpeed(nanos);
                break;
            case "clientTickEnd":
                tickEnds = true;
                break;
            case "clientFlying":
                if (tickEnds) {
                    to.clientTickDone(nanos);
                }
                break;
            default:
                break;
        }
    }

    /** The server's own attribute, for the player entity the client has. */
    private void attackSpeed(long nanos) {
        if (self != -1) {
            to.serverEntityAttribute(nanos, self, ConnectionEvents.ATTRIBUTE_ATTACK_SPEED, attackSpeed);
        }
    }

    /** 26.3+: every move states its ticks. */
    private void step(long nanos, int id) {
        if (server >= Protocols.V26_3) {
            to.serverEntityStep(nanos, id, 2, false);
        }
    }

    private static int id(Object[] a) {
        return (Integer) a[1];
    }

    private static double fixed(Object value) {
        return (Integer) value / 32.0D;
    }
}
