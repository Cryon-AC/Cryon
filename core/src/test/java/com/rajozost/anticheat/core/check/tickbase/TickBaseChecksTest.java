package com.rajozost.anticheat.core.check.tickbase;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.timer.TimerSimulation;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TickBaseChecksTest {

    private static final long MS = 1_000_000L;

    private final List<Violation> violations = new ArrayList<>();
    /** The line's round trip, which is also its floor. */
    private long rtt = 20 * MS;
    private final TickBaseChecks checks = new TickBaseChecks(CheckConfig::defaults, violations::add, (p, now) -> rtt);
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private long seq;
    private long now;

    private void answer(long at, long roundTrip) {
        checks.onTransactionAck(ctx, seq++, roundTrip, at);
    }

    /** One normal tick: a transaction is answered, then the flying packet. */
    private void tick() {
        now += 50 * MS;
        answer(now - MS, rtt);
        checks.onClientTick(ctx, now);
    }

    private void ticks(int n) {
        for (int i = 0; i < n; i++) {
            tick();
        }
    }

    private void attack(long at) {
        AttackResult r = new AttackResult();
        r.arrivalNanos = at;
        checks.onAttack(ctx, r);
    }

    /** {@code n} ticks {@code gap} apart from now on, with an attack in the last one when {@code hit}; then normal play. */
    private void burst(int n, long gap, boolean hit) {
        for (int i = 0; i < n; i++) {
            if (hit && i == n - 1) {
                attack(now);
            }
            checks.onClientTick(ctx, now);
            now += gap;
        }
        now -= gap;
        ticks(10);
    }

    /**
     * {@code paused} ticks without flying packets; frames keep answering when {@code framesRun}, then
     * {@code burst} ticks within a millisecond, with an attack before the last one when {@code hit}.
     */
    private void pause(int paused, boolean framesRun, int burst, boolean hit) {
        pause(paused, framesRun, 1);
        burst(burst, 300_000L, hit);
    }

    /** With frames running, the server writes {@code perTick} transactions per 50 ms, all answered promptly. */
    private void pause(int paused, boolean framesRun, int perTick) {
        long start = now;
        if (framesRun) {
            long step = 50 * MS / perTick;
            int answers = perTick == 1 ? paused : (paused + 1) * perTick - 1;
            for (int i = 1; i <= answers; i++) {
                answer(start + i * step - MS, rtt);
            }
        } else {
            // A frozen game answers everything at once in its first frame after the freeze.
            for (int i = 1; i <= paused; i++) {
                answer(start + paused * 50 * MS + MS, rtt + (paused - i) * 50 * MS);
            }
        }
        now = start + (paused + 1) * 50 * MS;
    }

    /** Long enough for the floor to be trusted and the join's slow timer to have healed. */
    private void warm() {
        ticks(800);
    }

    @Test
    void tickBaseBeforeHitsFailsAndConfirms() {
        warm();
        pause(4, true, 5, true);
        assertEquals(1, violations.size());
        pause(6, true, 7, true);
        assertEquals(2, violations.size());
        assertEquals(CheckType.TICKBASE_A, violations.get(1).check);
        assertTrue(violations.get(1).confirmed);
    }

    /** At 150 ms every answer of a 3-tick pause is for a transaction written before it: no lead, but a skipped tick. */
    @Test
    void aDistantLineProvesTheSkippedTickToo() {
        rtt = 150 * MS;
        warm();
        for (int i = 0; i < 3; i++) {
            pause(3, true, 4, true);
        }
        assertEquals(3, violations.size());
        assertEquals(CheckType.TICKBASE_B, violations.get(0).check);
        assertTrue(violations.get(2).confirmed);
    }

    /** LiquidBounce's PauseAfterTick loses some of the skipped ticks: 6 skipped, 3 made up. */
    @Test
    void aPartlyMadeUpPauseFails() {
        warm();
        pause(6, true, 3, true);
        assertEquals(1, violations.size());
    }

    /** The skipped ticks come back over several frames, at three times the normal speed or a fifth faster. */
    @Test
    void ticksMadeUpOverSeveralFramesFail() {
        warm();
        pause(4, true, 1);
        burst(6, 50 * MS / 3, true);
        assertEquals(1, violations.size());
        pause(4, true, 1);
        burst(12, 50 * MS * 5 / 6, true);
        assertEquals(2, violations.size());
    }

    /**
     * Two skipped ticks whose answers come 3 ms after them (only a line without any delay proves the second frame) or
     * 20 ms after them, at any ping: the round trip may be longer than the pause.
     */
    @Test
    void aTwoTickPauseOnASteadyLineFails() {
        for (long ping : new long[]{20 * MS, 200 * MS}) {
            for (long first : new long[]{3 * MS, 20 * MS}) {
                rtt = ping;
                warm();
                for (int i = 0; i < 3; i++) {
                    answer(now + first, rtt);
                    answer(now + first + 50 * MS, rtt);
                    answer(now + first + 100 * MS, rtt);
                    now += 150 * MS;
                    burst(3, 300_000L, true);
                }
                assertEquals(3, violations.size(), ping / MS + " ms, first answer after " + first / MS + " ms");
                assertEquals(CheckType.TICKBASE_B, violations.get(0).check);
                violations.clear();
            }
        }
    }

    /** Without any allowance two answers alone are no proof, nor is a pause in which the server wrote late. */
    @Test
    void theProofWithoutAllowanceNeedsMoreAnswers() {
        warm();
        answer(now + 51 * MS, rtt);
        answer(now + 101 * MS, rtt);
        now += 102 * MS;
        burst(2, 300_000L, true);
        answer(now + 3 * MS, rtt);
        answer(now + 53 * MS, rtt);
        answer(now + 113 * MS, rtt);
        answer(now + 114 * MS, rtt);
        now += 150 * MS;
        burst(3, 300_000L, true);
        assertEquals(0, violations.size());
    }

    /**
     * A line that reaches its floor once in 30 s and is 12 ms slower else: two frames 58 and 100 ms after the last tick
     * prove a skipped one only where the floor is reached every second.
     */
    @Test
    void anUnsteadyLineNeedsALargerAllowance() {
        for (long slower : new long[]{0L, 12 * MS}) {
            PlayerContext line = new PlayerContext(UUID.randomUUID(), "line");
            TickBaseChecks c = new TickBaseChecks(CheckConfig::defaults, violations::add);
            line.addListeners(c);
            short id = -1;
            long t = 0;
            for (int i = 0; i < 800; i++) {
                t += 50 * MS;
                line.serverTransaction(t - 40 * MS, 0, id, false);
                line.clientTransaction(t - (i % 500 == 0 ? 20 * MS : 20 * MS - slower), 0, id--, true);
                c.onClientTick(line, t);
            }
            for (long at : new long[]{58 * MS, 100 * MS}) {
                line.serverTransaction(t + at - 20 * MS, 0, id, false);
                line.clientTransaction(t + at, 0, id--, true);
            }
            for (int i = 0; i < 20; i++) {
                AttackResult hit = new AttackResult();
                hit.arrivalNanos = t + 110 * MS;
                c.onAttack(line, hit);
                c.onClientTick(line, t + 110 * MS + (i < 3 ? 0L : i * 50 * MS));
            }
            assertEquals(slower == 0L ? 1 : 0, violations.size());
            violations.clear();
        }
    }

    /** The floor is not the line's yet in the first seconds of a session. */
    @Test
    void theFirstSecondsAreNotJudged() {
        ticks(150);
        pause(4, true, 5, true);
        assertEquals(0, violations.size());
        assertEquals(0, checks.episodes());
    }

    /**
     * Packet fuzzer, kits: 8 fps and a server that writes more than one transaction a tick. All answers of a frame waited
     * for it, so after 500 of them the floor is still above the line's, and a frame whose packets come 12 ms apart looks
     * like two.
     */
    @Test
    void aFewSlowFramesDoNotSetTheFloor() {
        rtt = 156 * MS;
        for (int frame = 0; frame < 100; frame++) {
            now += 125 * MS;
            for (int i = 4; i >= 0; i--) {
                answer(now - MS, rtt + i * 25 * MS);
            }
            for (int i = 0; i < (frame % 2 == 0 ? 2 : 3); i++) {
                checks.onClientTick(ctx, now);
            }
        }
        long last = now;
        answer(last + 109 * MS, 196 * MS);
        answer(last + 122 * MS, 158 * MS);
        now += 123 * MS;
        burst(3, 0L, true);
        assertEquals(0, violations.size());
        assertEquals(0, checks.episodes());
    }

    /**
     * Packet fuzzer, modern server: {@code /tick rate} slows the client down after the pause. The ticks before that were
     * as short as ever, and only real time made them.
     */
    @Test
    void aSlowerTickRateAfterThePauseMakesUpNothing() {
        ctx.clientVersion(0, Protocols.V1_21);
        warm();
        pause(2, true, 2);
        for (int i = 0; i < 6; i++) {
            if (i == 5) {
                ctx.serverTickRate(now, 14.7F, false);
                for (long acked = 1_000; acked < 1_003; acked++) {
                    ctx.tickRate().onTick(acked);
                }
            }
            attack(now);
            checks.onClientTick(ctx, now);
            now += 50 * MS;
        }
        ticks(20);
        assertEquals(0, violations.size());
        assertTrue(checks.episodes() > 0);
    }

    /** Uses 75 seconds apart still add up (decay 0.6 a minute). */
    @Test
    void rareUsesConfirm() {
        warm();
        pause(4, true, 5, true);
        ticks(1500);
        pause(4, true, 5, true);
        ticks(1500);
        pause(4, true, 5, true);
        assertEquals(3, violations.size());
        assertTrue(violations.get(2).confirmed);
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
            answer(start + 20 * MS, rtt);
            for (int w = 30; w <= 380; w += 50) {
                answer(start + 421 * MS, (421 - w) * MS);
            }
            now = start + 422 * MS;
            burst(8, 300_000L, true);
        }
        assertEquals(0, violations.size());
    }

    /** The same hitched frame, whose ticks waited for the retransmission of a lost segment behind its answers. */
    @Test
    void aLostSegmentBehindTheHitchedFramesAnswersIsNotProof() {
        warm();
        for (int k = 0; k < 5; k++) {
            long start = now;
            answer(start + 20 * MS, rtt);
            for (int w = 30; w <= 380; w += 50) {
                answer(start + 421 * MS, (421 - w) * MS);
            }
            now = start + 651 * MS;
            burst(12, 300_000L, true);
        }
        assertEquals(0, violations.size());
    }

    /**
     * Vanilla after a freeze of over 1 s (client reference M6): its first frame answers and runs no tick, the next tick
     * comes up to 50 ms later, and two of them share a lost segment.
     */
    @Test
    void theFrameAfterALongFreezeHasNoTick() {
        warm();
        for (int k = 0; k < 5; k++) {
            long start = now;
            for (int w = 0; w <= 1450; w += 50) {
                answer(start + 1500 * MS, (1500 - w) * MS);
            }
            answer(start + 1535 * MS, rtt);
            now = start + 1540 * MS;
            burst(2, 300_000L, true);
            ticks(1600);
        }
        assertEquals(0, violations.size());
    }

    /** The same freeze slows the vanilla timer (62.5 ms a tick): a frame 66 ms after the last tick proves nothing yet. */
    @Test
    void theTimerIsSlowAfterALongFreeze() {
        warm();
        long start = now;
        answer(start + 3000 * MS, rtt);
        now = start + 3020 * MS;
        burst(1, 0L, false);
        answer(now + 66 * MS, rtt);
        answer(now + 210 * MS, rtt);
        now += 211 * MS;
        burst(3, 300_000L, true);
        assertEquals(0, violations.size());
        // Without the freeze the same frame skipped a due tick.
        warm();
        answer(now + 66 * MS, rtt);
        answer(now + 210 * MS, rtt);
        now += 211 * MS;
        burst(3, 300_000L, true);
        assertEquals(1, violations.size());
    }

    /** A line that falls silent for over half a second again and again: the timer's bound stays a time (no overflow). */
    @Test
    void manySilencesNeverFail() {
        warm();
        for (int k = 0; k < 300; k++) {
            now += 550 * MS;
            ticks(3);
        }
        // Two frames without a tick due, then two ticks that arrive together.
        answer(now + 20 * MS, rtt);
        answer(now + 45 * MS, rtt);
        now += 100 * MS;
        burst(2, 300_000L, true);
        assertEquals(0, violations.size());
    }

    /** A respawn has frames without ticks; the hitch while the world loads brings a few at once. */
    @Test
    void aRespawnIsNotAPause() {
        warm();
        long start = now;
        for (int i = 1; i <= 8; i++) {
            answer(start + i * 50 * MS, rtt);
            if (i == 4) {
                ctx.serverRespawn(start + i * 50 * MS);
            }
        }
        now = start + 450 * MS;
        burst(4, 300_000L, true);
        assertEquals(0, violations.size());
        assertEquals(1, checks.episodes());
    }

    /** The floor was too high (every answer so far was slow): the frame after the last tick had none due yet. */
    @Test
    void aFasterAnswerTakesTheProofBack() {
        rtt = 90 * MS;
        warm();
        answer(now + 60 * MS, 90 * MS);
        rtt = 40 * MS;
        answer(now + 100 * MS, 40 * MS);
        now += 101 * MS;
        burst(2, 300_000L, true);
        assertEquals(0, violations.size());
    }

    @Test
    void pauseWithoutHitOrWithoutMadeUpTicksPasses() {
        warm();
        pause(6, true, 7, false);
        pause(6, true, 1, true);
        pause(6, true, 1);
        burst(2, 35 * MS, true); // nothing made up: the second tick only had less delay than the first
        pause(1, true, 2, true); // one skipped tick: no second frame before the next one was due
        assertEquals(0, violations.size());
        assertEquals(3, checks.episodes());
    }

    /** A slow client needs a few ms per made-up tick, and the hit may come two ticks after them. */
    @Test
    void theHitAfterASlowBurstCounts() {
        warm();
        pause(4, true, 1);
        burst(2, 5 * MS, false);
        assertEquals(0, violations.size());
        pause(4, true, 1);
        checks.onClientTick(ctx, now);
        checks.onClientTick(ctx, now + 5 * MS);
        now += 5 * MS;
        ticks(2);
        attack(now);
        ticks(10);
        assertEquals(1, violations.size());
    }

    /** A 2-tick pause with a transaction every ~17 ms, all answered promptly: lead ~97 ms, TickBaseB, not A. */
    @Test
    void shortResponsivePauseFailsB() {
        warm();
        for (int i = 0; i < 3; i++) {
            pause(2, true, 3);
            burst(3, 300_000L, true);
        }
        assertEquals(3, violations.size());
        assertEquals(CheckType.TICKBASE_B, violations.get(0).check);
        assertTrue(violations.get(2).confirmed);
    }

    /** The same pause where the frames stalled (the first answer of the pause late): no proof. */
    @Test
    void hitchIsNotResponsive() {
        warm();
        for (int k = 0; k < 4; k++) {
            long start = now;
            answer(start + 24 * MS, rtt);
            // Written at +30, +55, +80 and +105, all answered in the frame after a hitch, at +129 (lead 81 ms).
            for (int w = 30; w <= 105; w += 25) {
                answer(start + 129 * MS, (129 - w) * MS);
            }
            now = start + 130 * MS;
            burst(3, 300_000L, true);
        }
        assertEquals(0, violations.size());
    }

    /** Hitches or freezes, jitter, lost segments and frame rates by turns. */
    private static TimerSimulation.Profile lagging(int seed) {
        TimerSimulation.Profile p = new TimerSimulation.Profile();
        p.pingMs = 10 + seed * 47 % 290;
        p.jitterMs = seed % 4 * 6;
        p.fps = new double[]{20, 30, 60, 144, 300}[seed % 5];
        p.freezePerSecond = 1 + seed % 4;
        p.freezeMinMs = 30;
        p.freezeMaxMs = seed % 4 == 0 ? 3000 : 300;
        p.packetLoss = seed % 3 * 0.01;
        p.extraTransactionsPerSecond = seed % 2 * 15;
        return p;
    }

    /** An attack in every tick of a vanilla timer, with hitches or freezes of up to 3 s, jitter and lost segments. */
    @Test
    void vanillaTimersNeverConfirm() {
        long failures = 0;
        for (int seed = 1; seed <= 60; seed++) {
            TimerSimulation.Profile p = lagging(seed);
            long run = seed * 7919L;
            TickBaseChecks c = simulated(ctx -> new TimerSimulation(p, run).run(600_000, 1.0D, 0, ctx));
            failures += c.failures(CheckType.TICKBASE_A) + c.failures(CheckType.TICKBASE_B);
            assertEquals(0, c.violations(CheckType.TICKBASE_A) + c.violations(CheckType.TICKBASE_B), "seed " + seed);
        }
        assertTrue(failures <= 1, failures + " failures in 10 hours");
    }

    /**
     * The same timer on a 1.9-1.21.1 client: one tick in ten begins 1-6 ticks with nothing to send, the others turn. An
     * attack in every tick it sends.
     */
    @Test
    void idleTicksOfAModernClientNeverConfirm() {
        long failures = 0;
        for (int seed = 1; seed <= 60; seed++) {
            TimerSimulation.Profile p = lagging(seed);
            long run = seed * 7919L;
            int protocol = seed % 2 == 0 ? Protocols.V1_9 : Protocols.V1_21;
            TickBaseChecks c = simulated(ctx -> {
                ctx.clientVersion(0, protocol);
                new TimerSimulation(p, run).run(600_000, 1.0D, 0, skipping(ctx, new Random(run)));
            });
            failures += c.failures(CheckType.TICKBASE_A) + c.failures(CheckType.TICKBASE_B);
            assertEquals(0, c.violations(CheckType.TICKBASE_A) + c.violations(CheckType.TICKBASE_B), "seed " + seed);
        }
        assertTrue(failures <= 1, failures + " failures in 10 hours");
    }

    /**
     * 1.7 and 1.14+ also handle what comes while a frame works on chunks: many answers in one frame, before the ticks it
     * was too late for. An attack in every tick.
     */
    @Test
    void loadingChunksIsNotAPause() {
        for (int protocol : new int[]{Protocols.V1_7_6, Protocols.V1_21_11}) {
            for (int seed = 1; seed <= 12; seed++) {
                TimerSimulation.Profile p = new TimerSimulation.Profile();
                p.pingMs = 5 + seed * 47 % 150;
                p.jitterMs = seed % 3 * 3;
                p.fps = new double[]{30, 60, 200}[seed % 3];
                p.loadsPerSecond = 0.5D;
                p.loadMs = seed % 2 == 0 ? 5 : 10;
                long run = seed * 7919L;
                TickBaseChecks c = simulated(ctx -> {
                    ctx.clientVersion(0, protocol);
                    new TimerSimulation(p.client(protocol), run).run(120_000, 1.0D, 0, ctx);
                });
                assertEquals(0, c.failures(CheckType.TICKBASE_A) + c.failures(CheckType.TICKBASE_B),
                        protocol + ", seed " + seed);
            }
        }
    }

    /** A chunk early in the pause only starts the proof again: the frames after it still skip the ticks. */
    @Test
    void aChunkDoesNotHideAPause() {
        ctx.clientVersion(0, Protocols.V1_21_11);
        warm();
        for (int use = 0; use < 3; use++) {
            while (ctx.latency().sentSequence() < seq) {
                ctx.serverTransaction(now, 0, (short) (-1 - ctx.latency().sentSequence()), false);
            }
            ctx.traceChunk(now, ConnectionEvents.CHUNK_LOAD, 0, 0);
            pause(5, true, 6, true);
            ticks(40);
        }
        assertTrue(violations.stream().anyMatch(v -> v.confirmed), violations.size() + " failures");
    }

    /** Passes everything on, its status-only packets as a client that skips idle ticks would send them. */
    private static ConnectionEvents skipping(PlayerContext ctx, Random rnd) {
        int[] state = {0, 0};
        return (ConnectionEvents) Proxy.newProxyInstance(TickBaseChecksTest.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("clientFlying")) {
                        return method.invoke(ctx, args);
                    }
                    if (state[0] > 0) {
                        state[0]--;
                    } else if (rnd.nextInt(10) == 0) {
                        state[0] = rnd.nextInt(6);
                    } else {
                        ctx.clientFlying((Long) args[0], false, 0, 0, 0, true, ++state[1] * 0.5F, 0, true);
                    }
                    return null;
                });
    }

    private static TickBaseChecks simulated(Consumer<PlayerContext> run) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        TickBaseChecks c = new TickBaseChecks(CheckConfig::defaults, v -> { });
        AttackResult hit = new AttackResult();
        ctx.addTickListener((p, nanos) -> {
            hit.arrivalNanos = nanos;
            c.onAttack(p, hit);
        });
        ctx.addListeners(c);
        run.accept(ctx);
        return c;
    }

    /** Skipped ticks at every ping, all or some made up, at once or over several frames. */
    @Test
    void everyPauseOfThreeTicksIsConfirmedAtAnyPing() {
        for (int ping : new int[]{20, 80, 150, 250}) {
            for (int shift : new int[]{3, 6}) {
                for (int lost : new int[]{0, 4}) {
                    for (double speed : new double[]{0, 2}) {
                        NetworkSimulation.Config c = new NetworkSimulation.Config();
                        c.seed = ping + shift;
                        c.movingTarget = true;
                        c.strafeHalfWidth = 3.0D;
                        c.down.baseMs = c.up.baseMs = ping / 2.0D;
                        c.down.jitterMs = c.up.jitterMs = 5;
                        c.cheat = NetworkSimulation.Cheat.TICKBASE_PAST;
                        c.tickShift = shift;
                        c.tickShiftLost = lost;
                        c.tickShiftCatchUp = speed;
                        c.tickShiftCooldownMs = 2_000;
                        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                        TickBaseChecks t = new TickBaseChecks(CheckConfig::defaults, v -> { });
                        ctx.addListeners(t);
                        new NetworkSimulation(c, ctx).run();
                        assertTrue(t.violations(CheckType.TICKBASE_A) + t.violations(CheckType.TICKBASE_B) > 0,
                                shift + " ticks, " + lost + " lost, speed " + speed + " at " + ping + " ms");
                    }
                }
            }
        }
    }
}
