package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The 1.9+ version rules of the aim checks on hand-written ticks: the target stands 2 blocks east (yaw -90 faces it)
 * and the player walks away from it 0.04 block a tick (above every release's move threshold), so a 1.9+ client sends
 * every tick.
 */
class ViaAimRulesTest {

    private static final int TARGET = 7;
    private static final float ON_TARGET = -90.0F;

    /** One client of a release. */
    private static final class Client {
        private final int protocol;
        private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        private final List<Violation> raised = new ArrayList<>();
        private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
        private long t = 10;
        private double x = 0.5D;

        Client(int protocol) {
            this.protocol = protocol;
            if (protocol != Protocols.V1_8) {
                ctx.clientVersion(0, protocol);
            }
            ctx.addListeners(checks);
            ctx.serverJoinGame(0, 1);
            // x = 80 / 32 = 2.5, z = 16 / 32 = 0.5: 2 blocks east of the player at (0.5, 0.5).
            ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
            ctx.serverTransaction(2, 0, (short) -1, false);
            ctx.clientTransaction(3, 0, (short) -1, true);
            tick(0.0F);
            tick(0.0F);
        }

        private void tick(float yaw) {
            x -= 0.04D;
            ctx.clientFlying(t++, true, x, 64, 0.5, true, yaw, 0F, true);
        }

        /** A click on the target with the version's order. */
        private void attack() {
            if (Protocols.swingsAfterAttack(protocol)) {
                ctx.clientAttack(t++, TARGET);
                ctx.clientSwing(t++);
            } else {
                ctx.clientSwing(t++);
                ctx.clientAttack(t++, TARGET);
            }
        }

        private long failures(CheckType type) {
            return checks.failures(type);
        }

        /** A flick in one frame onto the centre, attacked in its tick; {@code after}: the next tick's yaw. */
        private void snap(float after) {
            tick(0.0F);
            attack();
            tick(ON_TARGET);
            tick(after);
            tick(0.0F);
            tick(0.0F);
        }

        /** A jump of 63 degrees onto the target attacked in its tick, held for {@code held} ticks, then back. */
        private void silent(float... held) {
            tick(-30.0F);
            tick(-30.0F);
            attack();
            tick(ON_TARGET + 3.0F);
            for (float yaw : held) {
                tick(yaw);
            }
            tick(-30.5F);
            tick(-30.5F);
        }

        /** Combat yaw turns of exactly -5 degrees, {@code repeats} of them among turns of +5. */
        private void repeatedTurns(int repeats) {
            attack();
            tick(2.5F);
            for (int i = 0; i < repeats; i++) {
                tick(-2.5F);
                tick(2.5F);
            }
        }
    }

    @Test
    void oneFrameSnapOfA111ClientIsNotJudged() {
        for (int protocol : new int[]{Protocols.V1_11, 767}) {
            Client c = new Client(protocol);
            c.snap(ON_TARGET);
            c.snap(ON_TARGET);
            assertEquals(0, c.failures(CheckType.KILLAURA_F), protocol + ": " + c.raised);
            // Judged: only the turns away (passes); the snaps are one frame (its other tick did not turn).
            assertEquals(2, c.checks.judged(CheckType.KILLAURA_F), protocol + ": " + c.raised);
            // The same snap whose next tick turns a little: an aura re-aiming, judged as on 1.8.9.
            c.snap(ON_TARGET + 0.05F);
            c.snap(ON_TARGET + 0.05F);
            assertEquals(2, c.failures(CheckType.KILLAURA_F), protocol + ": " + c.raised);
        }
    }

    @Test
    void oneFrameSnapOfA18ClientIsJudged() {
        // 1.8.9 and 1.9-1.10 pick with the yaw of the tick before: the click in the snap tick cannot hit by hand.
        for (int protocol : new int[]{Protocols.V1_8, Protocols.V1_9}) {
            Client c = new Client(protocol);
            c.snap(ON_TARGET);
            c.snap(ON_TARGET);
            assertEquals(2, c.failures(CheckType.KILLAURA_F), protocol + ": " + c.raised);
        }
    }

    @Test
    void silentAimHeldExactlyForAFrameOfA111ClientIsNotJudged() {
        Client c = new Client(767);
        c.silent(ON_TARGET + 3.0F);
        c.silent(ON_TARGET + 3.0F, ON_TARGET + 3.0F);
        assertEquals(0, c.failures(CheckType.KILLAURA_G), c.raised.toString());
        // Back the next tick, or held with a turn: judged as on 1.8.9.
        c.silent();
        c.silent(ON_TARGET + 3.5F);
        assertEquals(2, c.failures(CheckType.KILLAURA_G), c.raised.toString());
    }

    @Test
    void silentAimHeldExactlyByA18ClientFails() {
        Client c = new Client(Protocols.V1_8);
        c.silent(ON_TARGET + 3.0F);
        c.silent(ON_TARGET + 3.0F, ON_TARGET + 3.0F);
        assertEquals(2, c.failures(CheckType.KILLAURA_G), c.raised.toString());
    }

    @Test
    void repeatedTurnsOfACursorEventClientNeedOneMore() {
        // 1.13-1.20.4 turn on every cursor event: a turn of the same count is the same float whatever the frames.
        Client event = new Client(763);
        event.repeatedTurns(AimHeuristics.REPEAT_LIMIT);
        assertEquals(0, event.failures(CheckType.AIM_D), event.raised.toString());
        event.repeatedTurns(AimHeuristics.REPEAT_LIMIT_EVENTS);
        assertTrue(event.failures(CheckType.AIM_D) >= 1, event.raised.toString());
        for (int protocol : new int[]{Protocols.V1_8, 340, 767}) {
            Client frame = new Client(protocol);
            frame.repeatedTurns(AimHeuristics.REPEAT_LIMIT);
            assertTrue(frame.failures(CheckType.AIM_D) >= 1, protocol + ": " + frame.raised);
        }
    }
}
