package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.tracking.SkippedTicks;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The 1.9+ branches of KillAura and AutoClicker (ViaVersion): a 1.9+ attack is followed directly by its swing and comes
 * before its tick's sprint and sneak changes, two players attacked in a span that may hold skipped ticks are not one
 * tick, and clicks of such a span are spread over its ticks.
 */
class ModernAuraTest {

    private static final long TICK = 50_000_000L;
    private static final int A = 7;
    private static final int B = 8;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final Map<CheckType, Integer> failed = new EnumMap<>(CheckType.class);
    private final KillAuraChecks aura = new KillAuraChecks(CheckConfig::defaults,
            v -> failed.merge(v.check, 1, Integer::sum));
    private final AutoClickerChecks clicker = new AutoClickerChecks(CheckConfig::defaults,
            v -> failed.merge(v.check, 1, Integer::sum));
    private long now = 1_000_000_000L;
    private short nextTx = -1;
    private double x;
    private double y = 64;
    private boolean turn;

    private void start(int protocol) {
        ctx.clientVersion(0, protocol);
        ctx.addListeners(aura);
        ctx.addListeners(clicker);
        ctx.serverJoinGame(now, 1);
        ctx.serverSpawnPlayer(now, A, 96, 64 * 32, 0);
        ctx.serverSpawnPlayer(now, B, 96, 64 * 32, 32);
        sync();
        tick();
        sync();
        tick();
    }

    private void sync() {
        short id = nextTx--;
        ctx.serverTransaction(now, 0, id, false);
        ctx.clientTransaction(now + 1, 0, id, true);
    }

    /** A flying packet one tick after the last one (with a turn, so a 1.9+ client sends it). */
    private void tick() {
        now += TICK;
        flying(now);
    }

    /** {@link #tick} at full sprint, falling: the move alone proves that the client left no tick out before it. */
    private void run() {
        x -= 0.28D;
        y -= 0.1D;
        tick();
    }

    private void flying(long nanos) {
        turn = !turn;
        ctx.clientFlying(nanos, true, x, y, 0, true, turn ? -90F : -89.9F, 0F, true);
    }

    private void attack(int id) {
        ctx.clientAttack(now + 3, id);
        ctx.clientSwing(now + 4);
    }

    private int failed(CheckType type) {
        return failed.getOrDefault(type, 0);
    }

    private long noSwing() {
        return ctx.attacksWithoutSwing();
    }

    @Test
    void modernAttackSwingsAfter() {
        start(340);
        ctx.clientAttack(now + 1, A);
        ctx.clientSwing(now + 2);
        tick();
        assertEquals(0L, noSwing());
        assertEquals(1L, clicker.clicks(), "the swing is the click");
        assertEquals(0, failed.getOrDefault(CheckType.KILLAURA_A, 0));
        assertEquals(1L, aura.judged(CheckType.KILLAURA_A));
    }

    @Test
    void modernAttackWithoutSwingFails() {
        start(340);
        ctx.clientAttack(now + 1, A);
        tick();
        assertEquals(1L, noSwing());
        assertEquals(A, ctx.noSwingTarget());
        assertEquals(1, failed.getOrDefault(CheckType.KILLAURA_A, 0));
    }

    @Test
    void modernSwingBeforeTheAttackIsNotItsSwing() {
        start(340);
        ctx.clientSwing(now + 1);
        ctx.clientAttack(now + 2, A);
        tick();
        assertEquals(1L, noSwing());
    }

    @Test
    void answersAndIdleFillerMayComeBetween() {
        start(340);
        ctx.clientAttack(now + 1, A);
        sync();
        // ViaVersion's idle filler: status only, ground unchanged.
        ctx.clientFlying(now + 3, false, 0, 0, 0, false, 0F, 0F, true);
        ctx.clientSwing(now + 4);
        tick();
        assertEquals(0L, noSwing());
    }

    @Test
    void anotherPacketBetweenBreaksThePair() {
        start(340);
        ctx.clientAttack(now + 1, A);
        ctx.clientEntityAction(now + 2, 3);
        ctx.clientSwing(now + 3);
        tick();
        assertEquals(1L, noSwing());
    }

    @Test
    void twoAttacksWithOneSwing() {
        start(340);
        ctx.clientAttack(now + 1, A);
        ctx.clientAttack(now + 2, A);
        ctx.clientSwing(now + 3);
        tick();
        assertEquals(1L, noSwing());
        assertEquals(1, failed.getOrDefault(CheckType.KILLAURA_A, 0));
        assertEquals(2L, aura.judged(CheckType.KILLAURA_A));
    }

    @Test
    void oneEightOrderIsUnchanged() {
        start(47);
        ctx.clientSwing(now + 1);
        ctx.clientAttack(now + 2, A);
        tick();
        assertEquals(0L, noSwing());
        ctx.clientAttack(now + 1, A);
        ctx.clientSwing(now + 2);
        tick();
        assertEquals(1L, noSwing());
    }

    /** 1.21.11+ spectators attack without a swing (Grim PacketOrderB). */
    @Test
    void lateSpectatorsDoNotSwing() {
        start(Protocols.V1_21_11);
        ctx.serverGameMode(now, GameModeTracker.SPECTATOR);
        sync();
        tick();
        ctx.clientAttack(now + 1, A);
        tick();
        assertEquals(0L, noSwing());
    }

    /** A successful 1.9+ item use (a snowball held down every 4 ticks) swings after it: not a click. */
    @Test
    void useSwingIsNotAClick() {
        start(340);
        for (int i = 0; i < 40; i++) {
            if (i % 4 == 0) {
                ctx.clientBlockPlace(now + 1, 255);
                ctx.clientSwing(now + 2);
            }
            tick();
        }
        assertEquals(0L, clicker.clicks());
    }

    private void bothTargets() {
        attack(A);
        attack(B);
    }

    /** From 26.3 a use swings on the client's own screen only: a swing after it is a click. */
    @Test
    void aSwingAfterAUseIsAClickFrom263() {
        start(Protocols.V26_3);
        for (int i = 0; i < 40; i++) {
            if (i % 4 == 0) {
                ctx.clientBlockPlace(now + 1, i % 8 == 0 ? 255 : 1);
                ctx.clientSwing(now + 2);
            }
            tick();
        }
        assertEquals(10L, clicker.clicks());
    }

    @Test
    void twoTargetsInOneTickFailB() {
        start(340);
        bothTargets();
        run();
        assertEquals(0, ctx.skippedBeforeTick());
        assertEquals(1, failed(CheckType.KILLAURA_B));
    }

    /** Standing still, only the packets' timing says that the span was one tick: a lone failure stays unreported. */
    @Test
    void twoTargetsInTicksProvenByTimingFailBTogether() {
        start(340);
        bothTargets();
        tick();
        assertEquals(0, ctx.skippedBeforeTick());
        assertEquals(0, failed(CheckType.KILLAURA_B));
        bothTargets();
        tick();
        assertEquals(1, failed(CheckType.KILLAURA_B));
        assertEquals(1, aura.violations(CheckType.KILLAURA_B));
    }

    /**
     * An uplink stall of 2 s: all its packets arrive at once, and after a second of them no packet sent before the
     * stall is left in {@link SkippedTicks}' window. The client hits A in a tick it stands still in (no flying packet)
     * and B in the next: two ticks, and KillAuraB took them for one until 2026-12-22 (every packet of the burst came
     * earlier than the ones before it allowed, which read as no tick to spare).
     */
    @Test
    void burstAfterALongStallProvesNoTick() {
        start(340);
        long stall = now;
        short first = nextTx;
        for (int i = 1; i < 40; i++) {
            ctx.serverTransaction(stall + i * TICK, 0, nextTx--, false);
        }
        long burst = stall + 40 * TICK;
        for (int i = 1; i < 40; i++) {
            now = burst + 10 * i;
            ctx.clientTransaction(now, 0, (short) (first - i + 1), true);
            if (i == 30) {
                attack(A);
                continue;
            }
            if (i == 31) {
                attack(B);
            }
            flying(now + 5);
            assertTrue(ctx.skippedBeforeTick() > 0, "packet " + i + " of the burst");
        }
        assertEquals(0, failed(CheckType.KILLAURA_B));
        // Its last packets were sent as the stall ended, and the next ones in time: they bound the spans as before.
        for (int i = 0; i < 3; i++) {
            sync();
            tick();
        }
        assertEquals(0, ctx.skippedBeforeTick());
    }

    /** One sprint change before the attack of the same tick, as a sprint-reset aura sends them. */
    private void sprintReset() {
        ctx.clientEntityAction(now + 1, ConnectionEvents.ACTION_STOP_SPRINTING);
        ctx.clientEntityAction(now + 2, ConnectionEvents.ACTION_START_SPRINTING);
    }

    /** Vanilla attacks before its tick's sprint and sneak changes, on every release. */
    @Test
    void sprintResetBeforeTheAttackFailsA() {
        for (int protocol : new int[]{340, 767, Protocols.V1_21_11}) {
            ModernAuraTest t = new ModernAuraTest();
            t.start(protocol);
            for (int i = 0; i < 5; i++) {
                t.sprintReset();
                t.attack(A);
                t.run();
                assertTrue(t.ctx.tickCertain());
            }
            assertEquals(5, t.failed(CheckType.KILLAURA_A), "protocol " + protocol);
            assertEquals(4, t.aura.violations(CheckType.KILLAURA_A), "each certain tick is a full failure");
        }
    }

    @Test
    void sprintChangeAfterTheAttackPassesA() {
        start(340);
        for (int i = 0; i < 20; i++) {
            attack(A);
            ctx.clientEntityAction(now + 5, i % 2 == 0 ? ConnectionEvents.ACTION_STOP_SPRINTING
                    : ConnectionEvents.ACTION_START_SPRINTING);
            run();
        }
        assertEquals(0, failed(CheckType.KILLAURA_A));
        assertEquals(20L, aura.judged(CheckType.KILLAURA_A));
    }

    /** The client answers transactions before a frame's ticks, so none comes between an attack and its flying packet. */
    @Test
    void attackAfterItsMovementPacketFailsA() {
        start(340);
        ctx.clientEntityAction(now + 1, ConnectionEvents.ACTION_START_SPRINTING);
        run();
        for (int i = 0; i < 5; i++) {
            attack(A);
            sync();
            run();
        }
        assertEquals(5, failed(CheckType.KILLAURA_A));
        assertEquals(4, aura.violations(CheckType.KILLAURA_A));
    }

    /** The same standing still, where only the packets' timing proves the ticks: reported once ten confirm. */
    @Test
    void orderProvenByTimingAloneNeedsARun() {
        start(340);
        for (int i = 0; i < 9; i++) {
            sprintReset();
            attack(A);
            tick();
        }
        assertEquals(9L, aura.failures(CheckType.KILLAURA_A));
        assertEquals(0, failed(CheckType.KILLAURA_A));
        sprintReset();
        attack(A);
        tick();
        assertEquals(1, failed(CheckType.KILLAURA_A));
        assertEquals(1, aura.violations(CheckType.KILLAURA_A));
    }

    /** A player standing still sneaks in a tick without a flying packet and attacks in the next one. */
    @Test
    void changeInASkippedTickBeforeTheAttackSaysNothing() {
        start(340);
        for (int i = 0; i < 40; i++) {
            ctx.clientEntityAction(now + 1, i % 2 == 0 ? ConnectionEvents.ACTION_START_SNEAKING
                    : ConnectionEvents.ACTION_STOP_SNEAKING);
            now += TICK;
            attack(A);
            tick();
            tick();
        }
        assertEquals(0, failed(CheckType.KILLAURA_A));
    }

    /** A mod that removes a crystal at the hit picks again: the next hit meets who stands behind it. */
    @Test
    void whoStandsBehindACrystalThatWasHitPassesB() {
        start(340);
        ctx.serverEntitySpawn(now, 70, ConnectionEvents.SPAWN_END_CRYSTAL, 3.5D, 64D, 0.5D);
        sync();
        ctx.clientAttack(now + 1, 70);
        ctx.clientSwing(now + 2);
        ctx.clientAttack(now + 3, B);
        ctx.clientSwing(now + 4);
        tick();
        assertEquals(0, ctx.skippedBeforeTick());
        assertEquals(0, failed.getOrDefault(CheckType.KILLAURA_B, 0));
        ctx.clientAttack(now + 1, B);
        ctx.clientSwing(now + 2);
        ctx.clientAttack(now + 3, 70);
        ctx.clientSwing(now + 4);
        tick();
        assertEquals(1, failed.getOrDefault(CheckType.KILLAURA_B, 0));
    }

    /** Several ticks without a flying packet may each have picked another player. */
    @Test
    void twoTargetsInASpanThatMayHoldSkippedTicksPass() {
        start(340);
        for (int i = 0; i < 20; i++) {
            tick();
        }
        now += 2 * TICK;
        ctx.clientAttack(now + 1, A);
        ctx.clientSwing(now + 2);
        ctx.clientAttack(now + 3, B);
        ctx.clientSwing(now + 4);
        tick();
        assertEquals(2, ctx.skippedBeforeTick());
        assertEquals(0, failed.getOrDefault(CheckType.KILLAURA_B, 0));
    }

    /**
     * A span that may hold skipped ticks: its clicks are spread over all of them for the rates, and an interval that
     * starts or ends in it has no known length. Bursts of a click every tick are AutoClickerI's held clicker when the
     * spans are one tick each; after a gap in the flying packets the next ones may each hide a skipped tick
     * ({@code SkippedTicks}), so not.
     */
    @Test
    void clicksOfSpansWithSkippedTicksAreNoIntervals() {
        assertEquals(0, heldBursts(false));
        assertEquals(60L, clicker.clicks());
        assertEquals(60L, clicker.unsureSpans(), "every span of the bursts");
        assertEquals(59L, clicker.unknownIntervals());
    }

    @Test
    void clicksOfOneTickSpansAreIntervals() {
        assertEquals(true, heldBursts(true) > 0);
        assertEquals(0L, clicker.unsureSpans());
    }

    /** Four bursts of 15 ticks with a click each, after two ticks without (sent, or skipped); AutoClickerI fails. */
    private int heldBursts(boolean sent) {
        start(340);
        for (int round = 0; round < 4; round++) {
            for (int i = 0; i < 2; i++) {
                if (sent) {
                    tick();
                } else {
                    now += TICK;
                }
            }
            for (int i = 0; i < 15; i++) {
                ctx.clientSwing(now + 1);
                tick();
            }
        }
        return failed.getOrDefault(CheckType.AUTOCLICKER_I, 0);
    }

    /** ViaVersion's idle packet: status only, ground unchanged, on the translator's own clock. */
    private void idlePacket() {
        ctx.clientFlying(now + 3, false, 0, 0, 0, false, 0F, 0F, true);
    }

    /** Attacks around the translator's idle packet, a skipped tick later: they may lie in two ticks of the client's. */
    @Test
    void twoTargetsAroundAnIdlePacketPass() {
        start(340);
        now += TICK;
        ctx.clientAttack(now + 1, A);
        ctx.clientSwing(now + 2);
        idlePacket();
        now += TICK;
        ctx.clientAttack(now + 4, B);
        ctx.clientSwing(now + 5);
        tick();
        assertEquals(0, failed.getOrDefault(CheckType.KILLAURA_B, 0));
        assertEquals(0L, noSwing());
    }

    /** An idle packet, the translator's or its own, does not split a tick (proven by timing: the second is reported). */
    @Test
    void twoTargetsInOneTickAroundAnIdlePacketFail() {
        start(340);
        for (int i = 0; i < 2; i++) {
            ctx.clientAttack(now + 1, A);
            ctx.clientSwing(now + 2);
            idlePacket();
            ctx.clientAttack(now + 4, B);
            ctx.clientSwing(now + 5);
            tick();
            assertEquals(i, failed.getOrDefault(CheckType.KILLAURA_B, 0));
        }
        assertEquals(0L, noSwing());
    }

    /** An idle packet between an attack and its swing: one click, judged with the next flying packet's span. */
    @Test
    void idlePacketIsNoTickForClicks() {
        start(340);
        for (int i = 0; i < 30; i++) {
            tick();
        }
        // A skipped tick, filled by the translator; the attack's swing comes after its idle packet.
        now += TICK;
        ctx.clientAttack(now + 1, A);
        idlePacket();
        ctx.clientSwing(now + 4);
        tick();
        assertEquals(1L, clicker.clicks());
        assertEquals(1L, clicker.unsureSpans(), "the idle packet may stand for a skipped tick");
        ctx.clientSwing(now + 1);
        tick();
        assertEquals(1L, clicker.unknownIntervals(), "1 or 2 ticks");
    }

    /** An idle packet whose time shows no skipped tick (the flying packet was only late) leaves the interval known. */
    @Test
    void idlePacketInTimeLeavesTheIntervalKnown() {
        start(340);
        for (int i = 0; i < 30; i++) {
            tick();
        }
        ctx.clientSwing(now + 1);
        idlePacket();
        tick();
        ctx.clientSwing(now + 1);
        tick();
        assertEquals(0L, clicker.unknownIntervals());
    }

    /**
     * A bounded random delay of 1-3 ticks (the shape of a Vape-style clicker) from a 1.12.2 client that stands still
     * for a tick every 10 s: after each skipped tick the next second's spans may each hold it, but all together they
     * hold one, so the intervals there are known to a tick and AutoClickerH judges the blocks they fit in.
     */
    @Test
    void boundedClickerWithSkippedTicksFailsH() {
        start(340);
        java.util.Random r = new java.util.Random(7);
        int next = 1;
        for (int i = 0; i < 3000; i++) {
            if (i % 200 == 199) {
                // An idle tick: no flying packet.
                now += TICK;
                continue;
            }
            // The server's transaction every tick (a server that stands still leaves AutoClickerH's blocks unjudged).
            sync();
            if (--next == 0) {
                ctx.clientSwing(now + 2);
                next = 1 + r.nextInt(3);
            }
            tick();
        }
        assertEquals(true, clicker.unsureSpans() > 0);
        assertEquals(true, failed.getOrDefault(CheckType.AUTOCLICKER_H, 0) > 0,
                "unknown " + clicker.unknownIntervals() + " of " + clicker.clicks() + ", blocks unjudged "
                        + clicker.boundUnknown() + ", paused " + clicker.boundPaused() + ", H run "
                        + clicker.maxBoundRun());
    }

    /**
     * A clicker in every tick (a cooldown aura on ViaVersion) from a 1.12.2 client over 0-80 ms of jitter: most spans
     * may hold a skipped tick, but the second's spans hold at most the few the time allows, so AutoClickerD still
     * finds nearly all intervals at 1 tick.
     */
    @Test
    void everyTickClickerOverJitterFailsD() {
        start(340);
        java.util.Random r = new java.util.Random(3);
        long base = now;
        long last = now;
        for (int i = 1; i <= 400; i++) {
            long arrival = Math.max(last + 1_000_000L, base + i * TICK + (long) (r.nextDouble() * 80_000_000L));
            last = arrival;
            if (i % 10 == 0) {
                short id = nextTx--;
                ctx.serverTransaction(arrival - 2_000_000L, 0, id, false);
                ctx.clientTransaction(arrival - 1_000_000L, 0, id, true);
            }
            ctx.clientAttack(arrival - 500_000L, A);
            ctx.clientSwing(arrival - 400_000L);
            ctx.clientFlying(arrival, true, 0, 64, 0, true, -90F + (i % 2) * 0.1F, 0F, true);
        }
        assertEquals(true, clicker.unknownIntervals() > 100, "unknown " + clicker.unknownIntervals());
        assertEquals(true, failed.getOrDefault(CheckType.AUTOCLICKER_D, 0) > 0, failed.toString());
    }
}
