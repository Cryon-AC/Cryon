package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** How each release counts its fall ({@link FallCount}); the client oracle holds the rest to the real clients. */
class FallCountTest {

    private static final int WEB = 30 << 4;
    private static final int WATER = 9 << 4;

    /** Falls {@code ticks} ticks from {@code y} 100 in the middle of a column that has {@code block} at {@code at}. */
    private static PlayerPhysics fall(int protocol, int ticks, int block, int at) {
        BlockStates world = new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return y == at ? block : 0;
            }

            @Override
            public int protocol() {
                return protocol;
            }
        };
        PlayerPhysics p = new PlayerPhysics();
        p.protocol = protocol;
        p.x = 0.5D;
        p.y = 100.0D;
        p.z = 0.5D;
        p.fallDistance = 0.0D;
        p.placed();
        for (int t = 0; t < ticks; t++) {
            p.tick(world, 0, 0, false, false);
            p.endPose(world);
        }
        return p;
    }

    @Test
    void everyReleaseButOneCountsItsFall() {
        for (int protocol : new int[] {Protocols.V1_14, Protocols.V1_18_2, Protocols.V1_21, Protocols.V1_21_2,
            Protocols.V1_21_5, Protocols.V1_21_11, Protocols.V26_1, Protocols.V26_4}) {
            PlayerPhysics p = fall(protocol, 10, 0, 0);
            assertEquals(100.0D - p.y, p.fallDistance, 1.0E-5D, "protocol " + protocol);
        }
        assertEquals(0.0D, fall(Protocols.V1_21_4, 10, 0, 0).fallDistance, "1.21.4 leaves it to the server");
    }

    /** A thin sheet of water that a fast fall crosses in one tick: only the tick that crosses it knows. */
    @Test
    void waterOnTheWayStartsTheCountAgain() {
        for (int protocol : new int[] {Protocols.V1_18_2, Protocols.V1_21_11, Protocols.V26_1}) {
            PlayerPhysics free = fall(protocol, 29, 0, 0);
            PlayerPhysics p = new PlayerPhysics();
            p.copyFrom(free);
            int sheet = (int) Math.floor(free.y) - 1;
            FallCount falls = p.falls;
            falls.along((x, y, z) -> y == sheet ? WATER : 0, 0.0D, -2.5D, 0.0D);
            assertEquals(0.0D, p.fallDistance, "protocol " + protocol);
            p.copyFrom(free);
            falls.along((x, y, z) -> y == sheet ? WATER : 0, 0.0D, -0.9D, 0.0D);
            assertEquals(free.fallDistance, p.fallDistance, "a move below a block does not look, protocol " + protocol);
        }
    }

    /** Until 1.19.4 Slow Falling ends a fall on the way down alone, and Levitation only where it lifts the player. */
    @Test
    void effectsEndTheFall() {
        for (int protocol : new int[] {Protocols.V1_18_2, Protocols.V1_19_4, Protocols.V1_20, Protocols.V1_21_11}) {
            boolean always = protocol >= Protocols.V1_20;
            PlayerPhysics p = fall(protocol, 5, 0, 0);
            double fallen = p.fallDistance;
            p.own = new OwnTraits();
            p.own.slowFalling = true;
            p.motionY = 0.1D;
            p.falls.held();
            assertEquals(always ? 0.0D : fallen, p.fallDistance, "rising, protocol " + protocol);
            p.fallDistance = fallen;
            p.motionY = 0.0D;
            p.falls.held();
            assertEquals(0.0D, p.fallDistance, "not rising, protocol " + protocol);
            p.own.slowFalling = false;
            p.own.levitation = 1;
            p.fallDistance = fallen;
            p.falls.held();
            assertEquals(always ? 0.0D : fallen, p.fallDistance, "before the move, protocol " + protocol);
            p.fallDistance = fallen;
            p.falls.lifted();
            assertEquals(always ? fallen : 0.0D, p.fallDistance, "after it, protocol " + protocol);
        }
    }

    /** Until 1.19.2 a glide that hardly sinks has fallen a block, later no more than one. */
    @Test
    void aGlideHasFallenABlock() {
        for (int protocol : new int[] {Protocols.V1_19, Protocols.V1_19_3}) {
            PlayerPhysics p = fall(protocol, 1, 0, 0);
            double fallen = p.fallDistance;
            p.motionY = -0.4D;
            p.falls.glides();
            assertEquals(protocol < Protocols.V1_19_3 ? 1.0D : fallen, p.fallDistance, "protocol " + protocol);
            p.fallDistance = 5.0D;
            p.falls.glides();
            assertEquals(1.0D, p.fallDistance, "protocol " + protocol);
        }
    }

    /** From 1.18.2 on a long move looks for what ends the fall on its way. */
    @Test
    void anOlderClientLooksForNothingOnTheWay() {
        PlayerPhysics p = fall(Protocols.V1_17_1, 29, 0, 0);
        double fallen = p.fallDistance;
        int sheet = (int) Math.floor(p.y) - 1;
        p.falls.along((x, y, z) -> y == sheet ? WATER : 0, 0.0D, -2.5D, 0.0D);
        assertEquals(fallen, p.fallDistance);
    }

    /** Jump Boost comes to a jump as a double from 1.17 to 1.19.4, as a float before and after. */
    @Test
    void jumpBoostPerRelease() {
        for (int protocol : new int[] {Protocols.V1_16_4, Protocols.V1_17, Protocols.V1_19_4, Protocols.V1_20}) {
            PlayerPhysics p = fall(protocol, 0, 0, 0);
            p.jumpBoost = 2;
            p.jump((x, y, z) -> 0);
            boolean doubles = protocol == Protocols.V1_17 || protocol == Protocols.V1_19_4;
            assertEquals(doubles ? (double) 0.42F + (double) 0.2F : (double) (0.42F + 0.2F), p.motionY, "protocol " + protocol);
        }
    }

    @Test
    void aCobwebEndsTheFall() {
        for (int protocol : new int[] {Protocols.V1_21, Protocols.V1_21_5, Protocols.V26_4}) {
            PlayerPhysics p = fall(protocol, 12, WEB, 96);
            assertEquals(true, p.fallDistance < 1.0D, "protocol " + protocol + ": " + p.fallDistance);
        }
    }
}
