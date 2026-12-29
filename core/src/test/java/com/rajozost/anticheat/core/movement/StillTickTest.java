package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A 1.21.2+ client that walks into walls and ceilings and stands there: a tick that moves it less than 0.0002 sends no
 * position, and the next one is judged as exactly as after a sent one ({@link LeftOutStates}).
 */
class StillTickTest {

    private static final int TICKS = 4000;
    private static final int[] RELEASES = {Protocols.V1_21_2, Protocols.V1_21_4, Protocols.V1_21_5, Protocols.V1_21_11,
            Protocols.V26_4};
    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};
    private static final BlockTable TABLE;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        b.add(CUBE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION | BlockTable.STURDY * 15);
        TABLE = b.build();
    }

    /** A floor with steps and pillars on it, some under a ceiling. */
    private static BlockStates world(int protocol, long seed) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                long at = (x * 73_856_093L ^ z * 83_492_791L ^ seed) * 0x9E3779B97F4A7C15L >>> 48;
                int high = at % 4 == 0 ? (int) (at / 4 % 4) : 0;
                return y < high || y == 4 && at % 3 == 0 ? BlockTable.FIRST : 0;
            }

            @Override
            public BlockTable table() {
                return TABLE;
            }

            @Override
            public int protocol() {
                return protocol;
            }
        };
    }

    /** A client and what the server hears of it. */
    private static final class Play {
        final BlockStates world;
        final PlayerPhysics client = new PlayerPhysics();
        final MovementPredictor predictor = new MovementPredictor();
        final ClientTick t = new ClientTick();
        /** Ticks since the last position it sent. */
        int silent;
        int judged;
        int failed;

        Play(int protocol, BlockStates world) {
            this.world = world;
            client.x = 8.5D;
            client.y = 5.0D;
            client.z = 8.5D;
            client.own = new OwnTraits();
            t.own = client.own;
            t.protocol = protocol;
            t.resetKeeps = 7;
        }

        void tell(boolean counts) {
            double dx = client.x - t.x;
            double dy = client.y - t.y;
            double dz = client.z - t.z;
            t.exact = dx * dx + dy * dy + dz * dz > Protocols.movementThresholdSquared(t.protocol) || ++silent >= 20;
            if (t.exact) {
                silent = 0;
                t.x = client.x;
                t.y = client.y;
                t.z = client.z;
            }
            t.yaw = client.yaw;
            t.onGround = client.onGround;
            predictor.tick(world, t);
            if (counts && predictor.judged()) {
                judged++;
                failed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
    }

    @Test
    void whoStandsAgainstAWallIsJudgedExactly() {
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 6; seed++) {
                Random r = new Random(seed);
                Play p = new Play(protocol, world(protocol, seed));
                int forward = 0;
                int still = 0;
                boolean jump = false;
                for (int i = 0; i < TICKS; i++) {
                    if (r.nextInt(30) == 0) {
                        forward = r.nextInt(3) - 1;
                        jump = r.nextInt(3) == 0;
                        p.client.yaw += (float) (r.nextGaussian() * 90.0D);
                    }
                    p.client.tick(p.world, forward, 0, jump, false);
                    p.tell(i > 20);
                    still += p.t.exact ? 0 : 1;
                }
                String name = protocol + " seed " + seed + ": judged " + p.judged + ", still " + still;
                assertEquals(0, p.failed, name);
                assertTrue(still > TICKS / 10, name);
                assertTrue(p.judged > TICKS * 0.97D, name);
            }
        }
    }

    /** It stands still against a wall, and hangs there when the floor goes. */
    @Test
    void whoHangsOnAWallIsMissed() {
        for (int protocol : RELEASES) {
            int[] floor = {0};
            Play p = new Play(protocol, new BlockStates() {
                @Override
                public int state(int x, int y, int z) {
                    return z >= 10 || y < floor[0] ? BlockTable.FIRST : 0;
                }

                @Override
                public BlockTable table() {
                    return TABLE;
                }

                @Override
                public int protocol() {
                    return protocol;
                }
            });
            for (int i = 0; i < 80; i++) {
                p.client.tick(p.world, 1, 0, false, false);
                p.tell(true);
            }
            assertEquals(0, p.failed, "" + protocol);
            assertEquals(0.0D, p.client.y);
            p.silent = 0;
            floor[0] = -50;
            p.client.onGround = false;
            p.tell(true);
            assertEquals(1, p.failed, protocol + ": " + p.predictor.offset() + " of " + p.predictor.tolerance());
        }
    }
}
