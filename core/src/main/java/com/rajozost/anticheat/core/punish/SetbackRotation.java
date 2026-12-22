package com.rajozost.anticheat.core.punish;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Which {@code S08} is one of our own setbacks, so it can go out with relative yaw/pitch of 0 instead of the server's
 * last known rotation. A setback sent through {@code player.teleport} carries that rotation as absolute values, which
 * is the client's look of half a round trip ago: the view would snap back by whatever the player turned since. With
 * relative 0 the client keeps its own look (1.8.9 {@code handlePlayerPosLook} adds the packet's yaw/pitch to its own,
 * then wraps yaw to +-360 in {@code setRotation}: the same direction). The server takes the rotation from the answer.
 *
 * <p>Matched by the exact target: the server writes the teleport's doubles unchanged. A setback another plugin
 * redirected or cancelled leaves its target here unmatched; the next setback replaces it. An identical teleport of the
 * server's own to the same doubles would be taken for it, which only keeps the client's look.
 *
 * <p>Threads: {@link #expect} and {@link #clear} on the main thread, {@link #take} on the connection's network thread.
 * One small array per setback, nothing per packet.
 */
public final class SetbackRotation {

    private final AtomicReference<double[]> expected = new AtomicReference<>();

    /** Main thread, right before one of our setback teleports to {@code x, y, z}. */
    public void expect(double x, double y, double z) {
        expected.set(new double[]{x, y, z});
    }

    /** Main thread: the setback did not go out (cancelled by another plugin). */
    public void clear() {
        expected.set(null);
    }

    /**
     * Network thread, for every {@code S08} with absolute position: true (once) if it is the setback last expected,
     * whose rotation the caller then sends as relative 0.
     */
    public boolean take(double x, double y, double z) {
        double[] t = expected.get();
        return t != null && t[0] == x && t[1] == y && t[2] == z && expected.compareAndSet(t, null);
    }
}
