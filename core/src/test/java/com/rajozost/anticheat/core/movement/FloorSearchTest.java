package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.sim.ModernClientSimulation;
import com.rajozost.anticheat.core.sim.ModernClientSimulation.Cheat;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MovementPredictor} stops at the first input that explains a tick on open flat ground. Every verdict must be
 * the one the full search gives, for legit clients and cheats of each release, with fewer simulations.
 */
class FloorSearchTest {

    private static final int[] PROTOCOLS = {47, 340, 754, 763, 769};
    private static final int TICKS = 700;
    private static final int SEEDS = 3;

    @Test
    void sameVerdictsAsEveryInput() {
        for (int protocol : PROTOCOLS) {
            for (Cheat cheat : Cheat.values()) {
                for (int features : new int[] {0, ModernClientSimulation.SURFACES | ModernClientSimulation.JOINS
                        | ModernClientSimulation.SHAPES}) {
                    long[] sims = new long[2];
                    for (long seed = 1; seed <= SEEDS; seed++) {
                        MovementPredictor fast = new MovementPredictor();
                        MovementPredictor full = new MovementPredictor();
                        full.everyInput = true;
                        long s = seed;
                        ModernClientSimulation.run(protocol, seed, TICKS, cheat, false, features, 3, (n, t, world, player) -> {
                            fast.tick(world, t);
                            full.tick(world, t);
                            assertEquals(verdict(full, t), verdict(fast, t),
                                    () -> protocol + " " + cheat + " seed " + s + " tick " + n);
                            assertEquals(full.offset(), fast.offset(), 2.0E-8D,
                                    () -> protocol + " " + cheat + " seed " + s + " tick " + n);
                        });
                        sims[0] += fast.simulations();
                        sims[1] += full.simulations();
                    }
                    if (cheat == Cheat.NONE) {
                        assertTrue(sims[0] < sims[1], protocol + ": " + sims[0] + " of " + sims[1]);
                    }
                }
            }
        }
    }

    /** A player running over an open floor, whose item state is not known (1.9+), costs one or two simulations a tick. */
    @Test
    void openFloorIsCheap() {
        for (int protocol : PROTOCOLS) {
            BlockStates flat = new BlockStates() {
                @Override
                public int state(int x, int y, int z) {
                    return y < 4 ? 1 << 4 : 0;
                }

                @Override
                public int protocol() {
                    return protocol;
                }
            };
            PlayerPhysics client = new PlayerPhysics();
            client.x = 0.5D;
            client.y = 4.0D;
            client.z = 0.5D;
            client.onGround = true;
            client.sprinting = true;
            client.moveSpeed = 0.13F;
            client.fallDistance = 0.0F;
            MovementPredictor p = new MovementPredictor();
            MovementPredictor.Tick t = new MovementPredictor.Tick();
            t.protocol = protocol;
            t.exact = true;
            t.sprinting = true;
            t.itemUse = protocol == 47 ? 0 : 2;
            long before = 0L;
            for (int i = 0; i < 200; i++) {
                if (i == 100) {
                    before = p.simulations();
                }
                client.airSprinting = true;
                client.tick(flat, 1, 0, false, false);
                t.x = client.x;
                t.y = client.y;
                t.z = client.z;
                t.onGround = client.onGround;
                p.tick(flat, t);
                if (i > 5) {
                    assertTrue(p.judged() && p.offset() <= p.tolerance(), protocol + " tick " + i);
                }
            }
            // The search's one and the followed tick's.
            assertEquals(200L, p.simulations() - before, "protocol " + protocol);
        }
    }

    /** Everything a check reads as a verdict of the tick. */
    private static String verdict(MovementPredictor p, MovementPredictor.Tick t) {
        return "judged " + p.judged() + " strict " + p.strict() + " fails " + (p.offset() > p.tolerance())
                + " ground " + p.groundMismatch() + " velocity " + p.usedVelocity() + " " + p.velocityTies() + " "
                + p.usedCandidate() + " kb " + p.knockbackFound() + " omni " + p.omniSprint() + " wall "
                + p.wallSprint() + " free " + p.wallFree() + " sneak " + p.sneakSprintChecked() + p.sneakSprint()
                + " noSlow " + p.noSlow() + " inv " + p.invWalk() + " stop " + p.stopChecked() + p.forwardStop()
                + " keys " + p.certainKeys() + " jump " + p.jumped() + p.groundJump() + " idle " + p.idleBound();
    }
}
