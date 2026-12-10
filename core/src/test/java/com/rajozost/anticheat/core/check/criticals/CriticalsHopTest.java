package com.rajozost.anticheat.core.check.criticals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import org.junit.jupiter.api.Test;

/**
 * CriticalsE on a 1.8.9 client walking over a stone floor and hitting a target whenever it falls. Legit: full jumps
 * (held space, also with a 2-block ceiling that cuts the jump short) never fail. Mini jumps (motionY 0.1 / 0.2 set on
 * the ground), packet hops inserted before the hit (0.0625 / 0.01, NCP 0.11 / 0.1100013579 / 0.0000013579) and low
 * hops (a jump cut down to 0 after two ticks) fail on every hop with a hit.
 */
class CriticalsHopTest {

    /** Stone floor with its top at y=0; optionally a stone ceiling at y=2 (a 2-block gap). */
    static final class Floor implements PredictionWorld {
        final boolean ceiling;

        Floor(boolean ceiling) {
            this.ceiling = ceiling;
        }

        @Override
        public int state(int x, int y, int z) {
            return y < 0 || ceiling && y == 2 ? 1 << 4 : 0;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean mayFly() {
            return false;
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        @Override
        public int depthStrider() {
            return 0;
        }
    }

    enum Mode { JUMP, JUMP_CEILING, WALK, MINI_01, MINI_02, PACKET, NCP, LOW_HOP }

    static final class Run {
        final List<Violation> violations = new ArrayList<>();
        PredictionChecks checks;
        int hits;

        long count(CheckType type) {
            return violations.stream().filter(v -> v.check == type).count();
        }
    }

    private static final int TICKS = 1200;

    static Run run(Mode mode) {
        Floor w = new Floor(mode == Mode.JUMP_CEILING);
        Run r = new Run();
        PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, r.violations::add);
        r.checks = checks;
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addTickListener((p, nanos) -> checks.drain(w));
        ctx.serverJoinGame(0L, 1);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 0.5;
        client.y = 0.0;
        client.z = 0.5;
        client.onGround = true;
        client.moveSpeed = 0.1F;
        long[] nanos = {1_000_000_000L};
        int groundTicks = 0;
        int airTicks = 0;
        for (int i = 0; i < TICKS; i++) {
            // Walk back and forth along z so the floor never ends.
            client.yaw = (i / 100) % 2 == 0 ? 0.0F : 180.0F;
            client.airSprinting = false;
            client.sprinting = false;
            client.sneaking = false;
            boolean ground = client.onGround;
            groundTicks = ground ? groundTicks + 1 : 0;
            airTicks = ground ? 0 : airTicks + 1;
            boolean jump = false;
            boolean start = ground && groundTicks >= 3 && i > 20;
            if (start) {
                switch (mode) {
                    case JUMP:
                    case JUMP_CEILING:
                    case LOW_HOP:
                        jump = true;
                        break;
                    case MINI_01:
                        client.motionY = 0.1D;
                        break;
                    case MINI_02:
                        client.motionY = 0.2D;
                        break;
                    case PACKET:
                        if (i % 10 == 0) {
                            fly(ctx, nanos, client.x, client.y + 0.0625D, client.z, false);
                            fly(ctx, nanos, client.x, client.y + 0.01D, client.z, false);
                            ctx.clientAttack(nanos[0], 2);
                            r.hits++;
                        }
                        break;
                    case NCP:
                        if (i % 10 == 0) {
                            fly(ctx, nanos, client.x, client.y + 0.11D, client.z, false);
                            fly(ctx, nanos, client.x, client.y + 0.1100013579D, client.z, false);
                            fly(ctx, nanos, client.x, client.y + 0.0000013579D, client.z, false);
                            ctx.clientAttack(nanos[0], 2);
                            r.hits++;
                        }
                        break;
                    default:
                        break;
                }
            }
            if (mode == Mode.LOW_HOP && !ground && airTicks == 2) {
                client.motionY = 0.0D;
            }
            boolean falling = !ground && client.motionY < 0.0D;
            if (falling && mode != Mode.PACKET && mode != Mode.NCP && mode != Mode.WALK) {
                ctx.clientAttack(nanos[0], 2);
                r.hits++;
            }
            client.tick(w, 1, 0, jump, false);
            fly(ctx, nanos, client.x, client.y, client.z, client.onGround);
        }
        return r;
    }

    private static void fly(PlayerContext ctx, long[] nanos, double x, double y, double z, boolean onGround) {
        ctx.clientFlying(nanos[0], true, x, y, z, true, 0.0F, 0.0F, onGround);
        nanos[0] += 50_000_000L;
    }

    @Test
    void legitJumpsNeverFail() {
        for (Mode mode : new Mode[]{Mode.JUMP, Mode.JUMP_CEILING, Mode.WALK}) {
            Run r = run(mode);
            assertEquals(0, r.checks.criticalsHop().failures(), mode + " " + r.violations);
            assertEquals(0, r.checks.criticalsHop().missedHops(), mode.toString());
            if (mode != Mode.WALK) {
                assertTrue(r.checks.criticalsHop().criticals() > 50, mode + " criticals "
                        + r.checks.criticalsHop().criticals());
            }
        }
    }

    @Test
    void miniJumpsFail() {
        for (Mode mode : new Mode[]{Mode.MINI_01, Mode.MINI_02, Mode.PACKET, Mode.NCP, Mode.LOW_HOP}) {
            Run r = run(mode);
            long hops = r.checks.criticalsHop().criticals() == 0 ? 0 : r.checks.criticalsHop().failures();
            assertTrue(hops > 20, mode + " failed " + hops + " of " + r.checks.criticalsHop().hops() + " hops, "
                    + r.checks.criticalsHop().criticals() + " criticals");
            assertTrue(r.count(CheckType.CRITICALS_E) == r.checks.criticalsHop().failures());
            assertTrue(r.checks.criticalsHop().violations() > 0, mode.toString());
        }
    }
}
