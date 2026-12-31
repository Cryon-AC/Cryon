package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A client among cobwebs, berry bushes and powder snow that something pushes unseen: what holds its next move is what it
 * touched on its own way there, from 1.21.2 also a block it only passed, and a teleport takes it along.
 */
class PassedHoldTest {

    private static final int TICKS = 3000;
    private static final int[] RELEASES = {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_5,
            Protocols.V1_21_11, Protocols.V26_4};
    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};
    private static final double[] NONE = {};
    private static final BlockTable TABLE;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        b.add(CUBE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION | BlockTable.STURDY * 15);
        b.add(NONE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION | BlockTable.Builder.kind(BlockTable.COBWEB));
        b.add(NONE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.Builder.kind(BlockTable.BERRY_BUSH));
        b.add(NONE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.Builder.kind(BlockTable.POWDER_SNOW));
        b.add(NONE, NONE, 0.6F, 1.0F, 1.0F, 8, 0);
        b.add(NONE, NONE, 0.6F, 1.0F, 1.0F, 8, BlockTable.Builder.kind(BlockTable.BUBBLES_DOWN));
        TABLE = b.build();
    }

    /** Some of them here and there on stone. */
    private static BlockStates world(int protocol, long seed) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                long at = (x * 73_856_093L ^ y * 19_349_663L ^ z * 83_492_791L ^ seed) * 0x9E3779B97F4A7C15L >>> 48;
                return y < 0 ? BlockTable.FIRST : y < 3 && at % 5 == 0 ? BlockTable.FIRST + 1 + (int) (at / 5 % 3) : 0;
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

    /** Ticks judged and failed; {@code backs}: the client may often have been put back, and never was. */
    private static int[] run(int protocol, long seed, boolean backs) {
        BlockStates w = world(protocol, seed);
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 8.5D;
        client.y = 4.0D;
        client.z = 8.5D;
        client.own = new OwnTraits();
        client.own.leatherBoots = seed % 2 == 0 && !backs;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.own = client.own;
        t.protocol = protocol;
        t.exact = true;
        t.resetKeeps = 7;
        boolean jump = false;
        int judged = 0;
        int failed = 0;
        for (int i = 0; i < TICKS; i++) {
            t.noJudge = i > 20 && r.nextInt(6) == 0;
            if (t.noJudge) {
                client.motionX += r.nextGaussian() * 0.2D;
                client.motionZ += r.nextGaussian() * 0.2D;
            }
            t.reset = i > 20 && r.nextInt(25) == 0;
            if (t.reset) {
                predictor.forget();
                client.place(client.x + r.nextGaussian(), 3.0D + r.nextInt(3), client.z + r.nextGaussian());
                client.motionX = r.nextGaussian() * 0.3D;
                client.motionZ = r.nextGaussian() * 0.3D;
                t.resetX = client.x;
                t.resetY = client.y;
                t.resetZ = client.z;
            }
            t.back = backs && i > 20 && !t.reset && r.nextInt(3) == 0;
            t.backX = client.x + r.nextGaussian() * 0.2D;
            t.backY = client.y + r.nextDouble() * 0.5D;
            t.backZ = client.z + r.nextGaussian() * 0.2D;
            client.yaw += (float) (r.nextGaussian() * 20.0D);
            jump ^= r.nextInt(8) == 0;
            client.tick(w, 1, 0, jump, false);
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = client.yaw;
            t.onGround = client.onGround;
            predictor.tick(w, t);
            if (i > 20 && predictor.judged()) {
                judged++;
                failed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
        return new int[] {judged, failed};
    }

    private static void check(boolean backs) {
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 6; seed++) {
                int[] o = run(protocol, seed, backs);
                String name = protocol + " seed " + seed;
                assertEquals(0, o[1], name + ": failed of " + o[0]);
                assertTrue(o[0] > TICKS * 0.5D, name + ": judged " + o[0]);
            }
        }
    }

    @Test
    void whatItPassedHoldsItOn() {
        check(false);
    }

    /** {@link ClientTick#back} explains a push as well, and leaves another motion. */
    @Test
    void whoWasNotPutBackIsNotTakenForIt() {
        check(true);
    }

    /**
     * It falls to just over the box powder snow catches a long fall with, so it is not in it, and slides into a cobweb,
     * which ends the fall: the client looks at the snow once more and is held by that. The real 26.4.1 client with an
     * elytra.
     */
    @Test
    void aWebBesideItLetsTheSnowHoldWhoItCaught() {
        BlockTable.Builder b = new BlockTable.Builder();
        b.add(CUBE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION | BlockTable.STURDY * 15);
        b.add(NONE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION | BlockTable.Builder.kind(BlockTable.COBWEB));
        b.add(NONE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.UNSURE | BlockTable.Builder.kind(BlockTable.POWDER_SNOW));
        BlockTable table = b.build();
        for (int protocol : new int[] {Protocols.V1_21_5, Protocols.V1_21_11, Protocols.V26_4}) {
            BlockStates w = new BlockStates() {
                @Override
                public int state(int x, int y, int z) {
                    return y < 0 ? BlockTable.FIRST : y > 0 ? 0 : BlockTable.FIRST + (x > 0 ? 1 : 2);
                }

                @Override
                public BlockTable table() {
                    return table;
                }

                @Override
                public int protocol() {
                    return protocol;
                }
            };
            PlayerPhysics client = new PlayerPhysics();
            client.place(0.5D, 1.3D, 0.5D);
            client.motionX = 0.4D;
            client.motionZ = 0.1D;
            client.motionY = -0.35D;
            client.fallDistance = 5.0D;
            client.tick(w, 0, 0, false, false);
            assertEquals(0.95D, client.y, 1.0E-9D, protocol + ": over it");
            assertTrue(client.inWeb && client.stuckIn == BlockTable.POWDER_SNOW, protocol + ": held by " + client.stuckIn);
        }
    }

    /** A trident throws it off the ground, up along a bush and away from it: that lift is a move of its own. */
    @Test
    void whatAThrowLiftedItAlong() {
        for (int protocol : RELEASES) {
            BlockStates bush = new BlockStates() {
                @Override
                public int state(int x, int y, int z) {
                    return y < 0 ? BlockTable.FIRST : x > 0 ? BlockTable.FIRST + 2 : 0;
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
            PlayerPhysics p = new PlayerPhysics();
            p.protocol = protocol;
            p.place(0.75D, 0.0D, 0.5D);
            p.onGround = true;
            p.yaw = 90.0F; // to -x
            p.riptide(bush, SpecialMotion.riptideStrength(protocol, 1));
            p.tick(bush, 0, 0, false, false);
            assertTrue(p.x < 0.7D && p.y > 1.0D, protocol + ": at " + p.x + " " + p.y);
            assertEquals(protocol >= Protocols.V1_21_5, p.inWeb, "" + protocol); // Entity.move tells its way since then
        }
    }

    /** Thrown off the ground through bubbles that pull down: the lift and the move after it meet each block once. */
    @Test
    void bubblesAThrowLiftedItThroughPullOnce() {
        for (int protocol : new int[] {Protocols.V1_21_5, Protocols.V1_21_11, Protocols.V26_4}) {
            double pulled = thrownThrough(protocol, BlockTable.FIRST + 4) - thrownThrough(protocol, BlockTable.FIRST + 5);
            // From 1.21.9 on also the block the move began in.
            assertEquals(protocol >= Protocols.V1_21_9 ? 0.06D : 0.03D, pulled, 1.0E-9D, "" + protocol);
        }
    }

    /** Its vertical motion after a throw through two blocks of {@code state}, one above the other. */
    private static double thrownThrough(int protocol, int state) {
        BlockStates w = new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return y < 0 ? BlockTable.FIRST : y < 2 && x == 0 ? state : 0;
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
        PlayerPhysics p = new PlayerPhysics();
        p.protocol = protocol;
        p.place(0.5D, 0.0D, 0.5D);
        p.onGround = true;
        p.pitch = -89.0F;
        p.riptide(w, SpecialMotion.riptideStrength(protocol, 1));
        p.tick(w, 0, 0, false, false);
        assertTrue(p.y > 2.0D && p.y < 4.0D, protocol + ": at " + p.y);
        return p.motionY;
    }
}
