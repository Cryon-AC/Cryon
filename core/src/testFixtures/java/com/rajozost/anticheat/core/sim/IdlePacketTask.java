package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Random;

/**
 * ViaVersion's {@code IdlePacketTask} with its {@code MovementTracker}, for a translator on the proxy (or a server with
 * {@code nms-player-ticking: false}): a task every 50 ms writes one status-only flying packet when the client's movement
 * packets and earlier fillers are behind its clock. It runs on the translator's clock, so a filler may come between two
 * packets of a client that skipped nothing (a delayed packet), and a skipped tick after a burst gets none.
 */
public final class IdlePacketTask {

    private static final long MILLI = 1_000_000L;
    private static final long DELAY = 50L;
    private static final long LIMIT = 20L;

    private final ConnectionEvents to;
    private final long period;
    private long nextRun = -1L;
    private long nextIdle;
    private boolean ground;
    /** Fillers written. */
    public long fillers;

    private IdlePacketTask(ConnectionEvents to, long seed) {
        this.to = to;
        // A proxy's scheduler: 50 ms, a little late every time.
        this.period = 50L * MILLI + new Random(seed).nextInt(400) * 1_000L;
    }

    /** {@code to} behind such a translator: every client packet first lets the task run up to its arrival. */
    public static ConnectionEvents before(ConnectionEvents to, long seed) {
        IdlePacketTask task = new IdlePacketTask(to, seed);
        return (ConnectionEvents) Proxy.newProxyInstance(IdlePacketTask.class.getClassLoader(),
                new Class<?>[] {ConnectionEvents.class}, (proxy, method, args) -> task.call(method, args));
    }

    private Object call(Method method, Object[] args) throws Throwable {
        boolean flying = method.getName().equals("clientFlying");
        if (method.getName().startsWith("client") && args != null && args[0] instanceof Long) {
            run((Long) args[0]);
        }
        if (flying) {
            sent((Long) args[0]);
            ground = (Boolean) args[args.length - 1];
        }
        try {
            return method.invoke(to, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    private void run(long until) {
        if (nextRun < 0L) {
            nextRun = until + period / 3L;
            return;
        }
        for (; nextRun <= until; nextRun += period) {
            if (nextIdle <= nextRun / MILLI) {
                fillers++;
                sent(nextRun);
                to.clientFlying(nextRun, false, 0.0D, 0.0D, 0.0D, false, 0.0F, 0.0F, ground);
            }
        }
    }

    /** {@code MovementTracker.incrementIdlePacket}. */
    private void sent(long nanos) {
        nextIdle = Math.max(nextIdle + DELAY, nanos / MILLI - DELAY * LIMIT);
    }
}
