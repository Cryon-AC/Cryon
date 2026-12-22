package com.rajozost.anticheat.core.check.tickbase;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TickBaseChecksTest {

    private static final long MS = 1_000_000L;
    private static final long RTT = 20 * MS;

    private final List<Violation> violations = new ArrayList<>();
    private final TickBaseChecks checks = new TickBaseChecks(CheckConfig::defaults, violations::add, (p, now) -> RTT);
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private long seq;
    private long now;

    /** One normal tick: the transaction written 50 ms ago is answered, then the flying packet. */
    private void tick() {
        now += 50 * MS;
        checks.onTransactionAck(ctx, seq++, RTT, now - 1 * MS);
        checks.onClientTick(ctx, now);
    }

    private void attack(long at) {
        AttackResult r = new AttackResult();
        r.arrivalNanos = at;
        checks.onAttack(ctx, r);
    }

    /**
     * {@code paused} ticks without flying packets; frames keep answering when {@code framesRun}, then
     * {@code burst} ticks within a millisecond, with an attack before the last one when {@code hit}.
     */
    private void pause(int paused, boolean framesRun, int burst, boolean hit) {
        pause(paused, framesRun, burst, hit, 1);
    }

    /** As above; with frames running, the server writes {@code perTick} transactions per 50 ms, all answered promptly. */
    private void pause(int paused, boolean framesRun, int burst, boolean hit, int perTick) {
        long start = now;
        if (framesRun) {
            long step = 50 * MS / perTick;
            int answers = perTick == 1 ? paused : (paused + 1) * perTick - 1;
            for (int i = 1; i <= answers; i++) {
                checks.onTransactionAck(ctx, seq++, RTT, start + i * step - 1 * MS);
            }
        } else {
            // A frozen game answers everything at once in its first frame after the freeze.
            for (int i = 1; i <= paused; i++) {
                checks.onTransactionAck(ctx, seq++, RTT + (paused - i) * 50 * MS, start + paused * 50 * MS + MS);
            }
        }
        now = start + (paused + 1) * 50 * MS;
        for (int i = 0; i < burst; i++) {
            if (hit && i == burst - 1) {
                attack(now);
            }
            checks.onClientTick(ctx, now);
            now += 300_000L;
        }
        now = now - 300_000L;
        for (int i = 0; i < 10; i++) {
            tick();
        }
    }

    private void warm() {
        for (int i = 0; i < 40; i++) {
            tick();
        }
    }

    @Test
    void tickBaseBeforeHitsFailsAndConfirms() {
        warm();
        pause(4, true, 5, true);
        assertEquals(1, violations.size());
        pause(6, true, 7, true);
        assertEquals(2, violations.size());
        assertTrue(violations.get(1).confirmed);
    }

    @Test
    void freezeIsNotProof() {
        warm();
        for (int i = 0; i < 5; i++) {
            pause(8, false, 9, true);
        }
        assertEquals(0, violations.size());
    }

    /**
     * Vanilla: a frame answers without a tick (one not due yet), the next frame hitches 400 ms, then answers what was
     * written meanwhile and runs the 8 catch-up ticks with a hit queued during the hitch (packet fuzzer, e.g. seed 8).
     */
    @Test
    void oneHitchedFrameIsNotProof() {
        warm();
        for (int k = 0; k < 5; k++) {
            long start = now;
            checks.onTransactionAck(ctx, seq++, RTT, start + 20 * MS);
            for (int w = 30; w <= 380; w += 50) {
                checks.onTransactionAck(ctx, seq++, (421 - w) * MS, start + 421 * MS);
            }
            now = start + 422 * MS;
            for (int i = 0; i < 8; i++) {
                if (i == 3) {
                    attack(now);
                }
                checks.onClientTick(ctx, now);
                now += 300_000L;
            }
            for (int i = 0; i < 10; i++) {
                tick();
            }
        }
        assertEquals(0, violations.size());
    }

    @Test
    void pauseWithoutHitOrWithoutFullBurstPasses() {
        warm();
        pause(6, true, 7, false);
        pause(6, true, 2, true);
        pause(1, true, 2, true); // one missing tick: lead under 100 ms
        assertEquals(0, violations.size());
        assertTrue(checks.episodes() >= 2);
    }

    /** A 2-tick pause with a transaction every ~17 ms, all answered promptly: lead ~97 ms, TickBaseB, not A. */
    @Test
    void shortResponsivePauseFailsB() {
        warm();
        for (int i = 0; i < 3; i++) {
            pause(2, true, 3, true, 3);
        }
        assertEquals(3, violations.size());
        assertEquals(com.rajozost.anticheat.core.check.CheckType.TICKBASE_B, violations.get(0).check);
        assertTrue(violations.get(2).confirmed);
    }

    /** The proof is lead + round trip, so a round trip longer than the pause (a negative lead) proves as much. */
    @Test
    void shortResponsivePauseFailsBWhateverThePing() {
        long rtt = 200 * MS;
        List<Violation> raised = new ArrayList<>();
        TickBaseChecks far = new TickBaseChecks(CheckConfig::defaults, raised::add, (player, nanos) -> rtt);
        long t = 0;
        long s = 1;
        for (int k = 0; k < 3; k++) {
            for (int i = 0; i < 40; i++) {
                t += 50 * MS;
                far.onTransactionAck(ctx, s++, rtt, t - MS);
                far.onClientTick(ctx, t);
            }
            // Two ticks held: three prompt answers 50 ms apart in the 150 ms before the burst.
            for (int i = 0; i < 3; i++) {
                far.onTransactionAck(ctx, s++, rtt, t + (20 + i * 50) * MS);
            }
            t += 150 * MS;
            for (int i = 0; i < 3; i++) {
                far.onClientTick(ctx, t + i * 300_000L);
            }
            AttackResult hit = new AttackResult();
            hit.arrivalNanos = t + 600_000L;
            far.onAttack(ctx, hit);
        }
        for (int i = 0; i < 10; i++) {
            t += 50 * MS;
            far.onTransactionAck(ctx, s++, rtt, t - MS);
            far.onClientTick(ctx, t);
        }
        assertEquals(3, raised.size());
        assertEquals(com.rajozost.anticheat.core.check.CheckType.TICKBASE_B, raised.get(0).check);
    }

    /** The same pause where the frames stalled (the first answer of the pause late): no proof. */
    @Test
    void hitchIsNotResponsive() {
        warm();
        for (int k = 0; k < 4; k++) {
            long start = now;
            checks.onTransactionAck(ctx, seq++, RTT, start + 24 * MS);
            // Written at +30, +55, +80 and +105, all answered in the frame after a hitch, at +129 (lead 81 ms).
            for (int w = 30; w <= 105; w += 25) {
                checks.onTransactionAck(ctx, seq++, (129 - w) * MS, start + 129 * MS);
            }
            now = start + 130 * MS;
            for (int i = 0; i < 3; i++) {
                if (i == 2) {
                    attack(now);
                }
                checks.onClientTick(ctx, now);
                now += 300_000L;
            }
            for (int i = 0; i < 10; i++) {
                tick();
            }
        }
        assertEquals(0, violations.size());
    }
}
