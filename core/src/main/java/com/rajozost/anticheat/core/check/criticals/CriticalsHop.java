package com.rajozost.anticheat.core.check.criticals;

import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.movement.MovementPredictor;

import java.util.UUID;

/**
 * CriticalsE: a critical hit at the end of a hop that no 1.8.9 input makes (mini jumps, low hops, packet hops). Main
 * thread, fed by {@code PredictionChecks.drain} after each predicted tick. See {@code docs/checks/criticals.md}.
 *
 * <p>The server gives a critical when the last movement packet was in the air with a fall distance above 0 (sum of the
 * downward moves since the last on-ground packet). A hop starts at the first in-the-air packet after an on-ground one.
 * The hop is a mini jump when one of its packets, within {@link #MAX_HOP_TICKS} of the take-off, misses the prediction
 * strictly (state known, tolerance 1E-5) in height: 1.8.9 leaves the ground only by a 0.42 jump (or a step, knockback,
 * a slime bounce, which the prediction has), so a hop of 0.1 or 0.0625 is no client tick. An attack whose server state
 * is that hop falling is a critical bought with the illegal hop. Fails once per hop; other critical attacks take
 * {@code decay} off. Allocation free except on a failure.
 */
public final class CriticalsHop {

    /** A 1.8.9 jump lands at its take-off height after 12 ticks; mini jumps are far shorter. */
    static final int MAX_HOP_TICKS = 12;
    static final double WEIGHT = 2.0D;

    private boolean groundKnown;
    private boolean air;
    private boolean hop;
    private double takeoffY;
    private double lastY;
    private double fallen;
    private int hopTicks;
    private boolean miss;
    private boolean failedHop;
    private double missDy;
    private double missY;
    private int missTick;
    private String missKind;

    private double buffer;
    private int violations;
    private long failures;
    private long criticals;
    private long hops;
    private long missedHops;

    /** Starts over: unknown state, a teleport, possible flight. */
    public void reset() {
        groundKnown = false;
        air = false;
        hop = false;
        miss = false;
    }

    public void tick(MovementPredictor p, MovementPredictor.Tick t, CheckSettings s, ViolationSink sink, UUID uuid,
                     String name, long pingNanos) {
        if (t.unknown || t.reset) {
            reset();
            return;
        }
        // Attacks of this tick arrived before its flying packet: the server judges them on the last packet.
        if (t.attacks > 0 && air && hop && fallen > 0.0D) {
            criticals++;
            if (miss && !failedHop) {
                failedHop = true;
                fail(s, sink, uuid, name, pingNanos);
            } else if (!miss) {
                buffer = Math.max(0.0D, buffer - s.decay);
            }
        }
        if (t.onGround) {
            groundKnown = true;
            air = false;
            hop = false;
            miss = false;
            takeoffY = t.y;
            return;
        }
        if (!air) {
            air = true;
            hop = groundKnown;
            hopTicks = 0;
            fallen = 0.0D;
            miss = false;
            failedHop = false;
            lastY = takeoffY;
            if (hop) {
                hops++;
            }
        }
        hopTicks++;
        if (t.y < lastY) {
            fallen += lastY - t.y;
        }
        lastY = t.y;
        if (p.predictedFallReset()) {
            // Water, lava, cobweb, ladder: 1.8.9 clears the fall there (and gives no critical on a ladder or in water).
            fallen = 0.0D;
        }
        if (!hop || miss || hopTicks > MAX_HOP_TICKS) {
            return;
        }
        double limit = p.tolerance() + s.margin;
        double dy = t.y - p.predictedY();
        if (p.judged() && p.strict() && t.exact && p.offset() > limit && Math.abs(dy) > limit) {
            miss = true;
            missedHops++;
            missDy = dy;
            missY = t.y - takeoffY;
            missTick = hopTicks;
            missKind = p.missKind(t);
        }
    }

    private void fail(CheckSettings s, ViolationSink sink, UUID uuid, String name, long pingNanos) {
        if (!s.enabled) {
            return;
        }
        failures++;
        buffer = Math.min(2.0D * s.threshold, buffer + WEIGHT);
        boolean confirmed = buffer >= s.threshold;
        if (confirmed) {
            violations++;
        }
        String detail = String.format("critical hit after a hop no 1.8.9 input makes (%s): tick %d of the hop at "
                        + "%+.5f over the take-off, %+.5f from the closest legit height; fallen %.5f at the hit",
                missKind, missTick, missY, missDy, fallen);
        sink.onViolation(new Violation(CheckType.CRITICALS_E, uuid, name, (int) failures, confirmed, buffer,
                Math.abs(missDy), detail, pingNanos));
    }

    public double buffer() {
        return buffer;
    }

    public int violations() {
        return violations;
    }

    public long failures() {
        return failures;
    }

    /** Attacks the server judged in a falling hop (critical hits). */
    public long criticals() {
        return criticals;
    }

    public long hops() {
        return hops;
    }

    /** Hops with a strict height miss in their first {@link #MAX_HOP_TICKS} ticks (with or without a hit). */
    public long missedHops() {
        return missedHops;
    }
}
