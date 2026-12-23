package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import java.util.UUID;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;

import org.junit.jupiter.api.Test;

/**
 * Set back to where it stands against a wall, a client up to 1.12.2 now and then walks into it: the box the teleport
 * builds from the position ends a rounding error inside, which its collision ignores. Phase allows that and no more.
 */
class TeleportAtWallTest {

    private static final int RUNS = 4000;

    /** A floor below 0 and a wall three high at one x. */
    private static final class Wall implements BlockStates {
        final int protocol;
        final int at;

        Wall(int protocol, int at) {
            this.protocol = protocol;
            this.at = at;
        }

        @Override
        public int state(int x, int y, int z) {
            return y < 0 || x == at && y < 3 ? 1 << 4 : 0;
        }

        @Override
        public int protocol() {
            return protocol;
        }
    }

    private static final class Walks {
        int in;
        long failures;
    }

    /** Clients that hold forward against the wall after a teleport {@code hair} into it, or to where they stand. */
    private static Walks walk(int protocol, double hair) {
        Walks out = new Walks();
        Random r = new Random(5);
        for (int n = 0; n < RUNS; n++) {
            Wall wall = new Wall(protocol, r.nextInt(4000) - 2000);
            // Up to the wall step by step, as Entity.moveEntity moves the box and reads the position from it.
            double x = wall.at - 6.0D - r.nextDouble();
            double min = x - PlayerPhysics.HALF_WIDTH;
            double max = x + PlayerPhysics.HALF_WIDTH;
            for (boolean there = false; !there; ) {
                double step = 0.05D + r.nextDouble() * 0.22D;
                there = max + step >= wall.at;
                step = there ? wall.at - max : step;
                min += step;
                max += step;
            }
            x = (min + max) / 2.0D + hair;
            double z = 0.5D + r.nextDouble();
            PlayerPhysics p = new PlayerPhysics();
            p.moveSpeed = 0.1F;
            p.yaw = -90.0F + r.nextFloat() * 40.0F - 20.0F;
            p.onGround = true;
            p.place(x, 0.0D, z);
            PhaseChecks phase = new PhaseChecks(CheckConfig::defaults, v -> { });
            PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
            player.addTickListener(phase);
            player.clientVersion(0L, protocol);
            player.serverJoinGame(0L, 1);
            long nanos = 1_000_000_000L;
            player.serverPlayerPosLook(nanos, x, 0.0D, z, 0.0F, 0.0F, 0);
            player.clientFlying(nanos, true, x, 0.0D, z, true, 0.0F, 0.0F, false);
            for (int i = 0; i < 12; i++) {
                p.tick(wall, 1, 0, false, false);
                nanos += 50_000_000L;
                player.clientFlying(nanos, true, p.x, p.y, p.z, false, 0.0F, 0.0F, p.onGround);
                phase.drain((bx, by, bz, acked) -> wall.state(bx, by, bz) != 0, false);
            }
            if (p.x + PlayerPhysics.HALF_WIDTH - wall.at > 1.0E-6D) {
                out.in++;
            }
            out.failures += phase.failures(CheckType.PHASE_A);
        }
        return out;
    }

    @Test
    void walksInUpTo1122AndPhaseAllowsIt() {
        for (int protocol : new int[] {47, 340}) {
            Walks w = walk(protocol, 0.0D);
            assertTrue(w.in > 0, protocol + ": none walked in");
            assertEquals(0L, w.failures, protocol + ": " + w.in + " walked in");
        }
    }

    @Test
    void aNewerClientIsStopped() {
        for (int protocol : new int[] {498, 754, 767, 774}) {
            Walks w = walk(protocol, 0.0D);
            assertEquals(0, w.in, protocol + "");
            assertEquals(0L, w.failures, protocol + "");
        }
    }

    /** A place it chose itself, further in than rounding: no reason to be let through. */
    @Test
    void aHairOfItsOwnIsJudged() {
        Walks w = walk(47, 1.0E-8D);
        assertEquals(RUNS, w.in);
        assertTrue(w.failures >= RUNS, "only " + w.failures);
    }
}
