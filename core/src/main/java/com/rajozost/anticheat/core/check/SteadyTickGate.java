package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;

/**
 * Passes an attack on to its delegate only while the client has sent a flying packet for every tick of the last
 * {@link #WINDOW_TICKS} ticks. For clients joining through ViaVersion (1.9+), which send no flying packet in a tick
 * where they neither moved nor turned.
 *
 * <p>The entity model advances one client tick per flying packet, so a client that skips idle ticks is modelled that
 * many ticks behind: its targets would be judged at older interpolation states. While it moves or turns every tick
 * (any fight), it sends one flying per tick and the 1.8 model holds; the gate lets those attacks through and drops
 * the rest. A tick the client skipped makes the span from the window's first tick to the attack at least 50 ms longer
 * than {@code WINDOW_TICKS} ticks; jitter can also lengthen it, which only drops attacks, never fails one.
 */
public final class SteadyTickGate implements AttackListener, PlayerContext.TickListener {

    /** Ticks that must all have been sent before an attack is judged: one second. */
    static final int WINDOW_TICKS = 20;
    private static final long TICK_NANOS = 50_000_000L;
    /** Allowed excess of the window's span: below one tick, so a single skipped tick closes the gate. */
    static final long SLACK_NANOS = 40_000_000L;

    private final AttackListener delegate;
    private final long[] tickNanos = new long[WINDOW_TICKS];
    private int ticks;
    private long passed;
    private long dropped;

    public SteadyTickGate(AttackListener delegate) {
        this.delegate = delegate;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        tickNanos[ticks % WINDOW_TICKS] = nanos;
        ticks++;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        if (ticks < WINDOW_TICKS) {
            dropped++;
            return;
        }
        // Oldest tick in the ring; the attack belongs to the tick after the newest one.
        long span = attack.arrivalNanos - tickNanos[ticks % WINDOW_TICKS];
        if (span > WINDOW_TICKS * TICK_NANOS + SLACK_NANOS) {
            dropped++;
            return;
        }
        passed++;
        delegate.onAttack(player, attack);
    }

    public long passedAttacks() {
        return passed;
    }

    public long droppedAttacks() {
        return dropped;
    }
}
