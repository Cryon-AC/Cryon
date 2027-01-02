package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import org.junit.jupiter.api.Test;

/** The 1.9+ special mechanics against values worked out by hand from the decompiled clients' code. */
class SpecialMotionTest {

    private static final int[] RELEASES = {
            Protocols.V1_9, Protocols.V1_12, Protocols.V1_13, Protocols.V1_14, Protocols.V1_16, Protocols.V1_18,
            Protocols.V1_18_2, Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_5,
            Protocols.V1_21_11};

    private final SpecialMotion m = new SpecialMotion();

    @Test
    void gravityPerRelease() {
        assertEquals(0.08D, SpecialMotion.gravity(Protocols.V1_12, 0.5D, true, -1.0D));
        assertEquals(0.01D, SpecialMotion.gravity(Protocols.V1_13, 0.5D, true, -1.0D));
        assertEquals(0.08D, SpecialMotion.gravity(Protocols.V1_13, 0.5D, true, 0.1D), "rising: no slow falling");
        assertEquals(0.01D, SpecialMotion.gravity(Protocols.V1_20_2, 0.005D, true, 0.0D), "constant before 1.20.5");
        assertEquals(0.005D, SpecialMotion.gravity(Protocols.V1_20_5, 0.005D, true, 0.0D), "min with the attribute");
        assertEquals(0.04D, SpecialMotion.gravity(Protocols.V1_21_4, 0.04D, false, 0.0D));
    }

    @Test
    void levitationApproachesItsSpeed() {
        assertEquals(0.01D, SpecialMotion.levitation(0.0D, 0), 1E-17);
        assertEquals(-0.5D + (0.1D + 0.5D) * 0.2D, SpecialMotion.levitation(-0.5D, 1), 1E-17);
        double y = 0.0D;
        for (int i = 0; i < 200; i++) {
            y = SpecialMotion.levitation(y, 0) * SpecialMotion.DRAG_Y;
        }
        // Fixed point of y = (y + (0.05 - y) * 0.2) * 0.98.
        assertEquals(0.05D * 0.2D * SpecialMotion.DRAG_Y / (1.0D - 0.8D * SpecialMotion.DRAG_Y), y, 1E-12);
    }

    /** A rocket pulls along the look, a trident throws that way: both by the table that {@link PlayerPhysics} counts. */
    @Test
    void theNewerFastMathTable() {
        Vec3 look = new Vec3();
        for (int protocol : RELEASES) {
            int formula = Protocols.lookFormula(protocol);
            for (float yaw = -400.0F; yaw < 400.0F; yaw += 7.3F) {
                LookVector.variant(formula, 3, yaw, 33.0F, look);
                m.set(0.0D, 0.0D, 0.0D).firework(protocol, PlayerPhysics.TRIG_MODERN, yaw, 33.0F);
                assertEquals(look.x * 0.1D + look.x * 1.5D * 0.5D, m.motionX);
                assertEquals(look.z * 0.1D + look.z * 1.5D * 0.5D, m.motionZ);
                m.set(0.0D, 0.0D, 0.0D).riptide(protocol, PlayerPhysics.TRIG_MODERN, yaw, 0.0F, 1.0F);
                float turn = yaw * (float) (Math.PI / 180.0D);
                assertEquals(-LookVector.sin(formula, 3, turn) / LookVector.cos(formula, 3, turn),
                        m.motionX / m.motionZ, 1.0E-6D * Math.max(1.0D, 1.0D / (m.motionZ * m.motionZ)));
            }
        }
    }

    @Test
    void glideFromRestLookingAhead() {
        for (int protocol : RELEASES) {
            m.set(0.0D, 0.0D, 0.0D).glide(protocol, 0, 0.0F, 0.0F, SpecialMotion.GRAVITY);
            // look (0, 0, 1), lift 1: y = -0.02, then a tenth of the fall turns forward, then 0.1 of the gap to 0.
            double y = protocol >= Protocols.V1_13 ? 0.08D * (-1.0D + 0.75D) : -0.08D + 0.06D;
            double d = y * -0.1D;
            double z = d + (0.0D - d) * 0.1D;
            // The 1.9-1.12 look vector is off the axis by the table's sin(-PI), so allow its rounding.
            assertEquals(0.0D, m.motionX, 1E-15, "x " + protocol);
            assertEquals((y + d) * (double) 0.98F, m.motionY, 1E-15, "y " + protocol);
            assertEquals(z * (double) 0.99F, m.motionZ, 1E-15, "z " + protocol);
        }
    }

    @Test
    void divingTurnsFallIntoSpeed() {
        m.set(0.0D, -1.0D, 0.0D).glide(Protocols.V1_21_4, 0, 0.0F, 30.0F, SpecialMotion.GRAVITY);
        assertTrue(m.motionZ > 0.0D, "a dive pushes forward");
        double before = 1.2D;
        m.set(0.0D, 0.0D, before).glide(Protocols.V1_21_4, 0, 0.0F, -30.0F, SpecialMotion.GRAVITY);
        assertTrue(m.motionY > 0.0D, "pulling up lifts");
        assertTrue(m.motionZ < before, "and costs speed");
    }

    @Test
    void cosineTableUntil1181() {
        // 1.18.1 and older square the float table cosine; 1.18.2 the double Math.cos: they part in the last bits.
        float pitch = 37.3F;
        m.set(0.3D, -0.4D, 0.9D).glide(Protocols.V1_18, 0, 12.0F, pitch, SpecialMotion.GRAVITY);
        double oldY = m.motionY;
        m.set(0.3D, -0.4D, 0.9D).glide(Protocols.V1_18_2, 0, 12.0F, pitch, SpecialMotion.GRAVITY);
        assertNotEquals(oldY, m.motionY);
        assertEquals(oldY, m.motionY, 1E-5D);
    }

    @Test
    void slowFallingGlidesWithLessGravity() {
        double g = SpecialMotion.gravity(Protocols.V1_16, 0.08D, true, -0.1D);
        m.set(0.0D, -0.1D, 1.0D).glide(Protocols.V1_16, 0, 0.0F, 0.0F, g);
        double slow = m.motionY;
        m.set(0.0D, -0.1D, 1.0D).glide(Protocols.V1_16, 0, 0.0F, 0.0F, SpecialMotion.GRAVITY);
        assertTrue(slow > m.motionY);
    }

    @Test
    void fireworkBoostsAlongTheLook() {
        m.set(0.0D, 0.0D, 0.0D).firework(Protocols.V1_21_4, 0, 0.0F, 0.0F);
        assertEquals(0.0D, m.motionX, 0.0D);
        assertEquals(0.0D, m.motionY, 0.0D);
        assertEquals(0.1D + 1.5D * 0.5D, m.motionZ, 0.0D);
        // Repeated boosts settle where m = m + 0.1 + (1.5 - m) * 0.5, at 1.7 blocks a tick.
        for (int i = 0; i < 60; i++) {
            m.firework(Protocols.V1_21_4, 0, 0.0F, 0.0F);
        }
        assertEquals(1.7D, m.motionZ, 1E-12);
        // Straight up: the boost is along y.
        m.set(0.0D, 0.0D, 0.0D).firework(Protocols.V1_21_4, 0, 0.0F, -90.0F);
        assertEquals(0.85D, m.motionY, 1E-6);
    }

    @Test
    void riptideStrengthPerLevel() {
        for (int protocol : new int[] {Protocols.V1_13, Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_11}) {
            assertEquals(0.0F, SpecialMotion.riptideStrength(protocol, 0));
            assertEquals(1.5F, SpecialMotion.riptideStrength(protocol, 1));
            assertEquals(2.25F, SpecialMotion.riptideStrength(protocol, 2));
            assertEquals(3.0F, SpecialMotion.riptideStrength(protocol, 3));
        }
    }

    @Test
    void riptidePushesAlongTheLookByItsStrength() {
        float strength = SpecialMotion.riptideStrength(Protocols.V1_16, 3);
        m.set(0.0D, 0.0D, 0.0D).riptide(Protocols.V1_16, 0, 90.0F, -45.0F, strength);
        double len = Math.sqrt(m.motionX * m.motionX + m.motionY * m.motionY + m.motionZ * m.motionZ);
        assertEquals(strength, len, 1E-5);
        assertTrue(m.motionX < 0.0D, "yaw 90 faces -x");
        assertTrue(m.motionY > 0.0D, "pitch -45 looks up");
        assertEquals(0.0D, m.motionZ, 1E-3);
        m.spinHit();
        assertTrue(m.motionX > 0.0D && m.motionY < 0.0D);
    }

    @Test
    void bubbleColumns() {
        assertEquals(0.1D, SpecialMotion.bubbleAbove(0.0D, false), 0.0D);
        assertEquals(1.8D, SpecialMotion.bubbleAbove(1.75D, false), 0.0D);
        assertEquals(-0.9D, SpecialMotion.bubbleAbove(-0.89D, true), 0.0D);
        assertEquals(0.06D, SpecialMotion.bubbleInside(0.0D, false), 0.0D);
        assertEquals(0.7D, SpecialMotion.bubbleInside(0.69D, false), 0.0D);
        assertEquals(-0.3D, SpecialMotion.bubbleInside(-0.29D, true), 0.0D);
        assertTrue(SpecialMotion.bubbleColumnTop(Protocols.V1_21_4, true, false));
        assertFalse(SpecialMotion.bubbleColumnTop(Protocols.V1_21_4, false, true), "a sign above: not air before 1.21.5");
        assertTrue(SpecialMotion.bubbleColumnTop(Protocols.V1_21_5, false, true));
        assertFalse(SpecialMotion.blockEffectsAfterTravel(Protocols.V1_21));
        assertTrue(SpecialMotion.blockEffectsAfterTravel(Protocols.V1_21_2));
    }

    @Test
    void honeySlide() {
        // Beside a honey block at (0, 64, 0), feet at 64.5, sticking out over the +x side.
        assertTrue(SpecialMotion.honeySliding(Protocols.V1_16, false, 1.25D, 64.5D, 0.5D, -0.2D, 0, 64, 0, 0.6F));
        assertFalse(SpecialMotion.honeySliding(Protocols.V1_16, true, 1.25D, 64.5D, 0.5D, -0.2D, 0, 64, 0, 0.6F));
        assertFalse(SpecialMotion.honeySliding(Protocols.V1_16, false, 1.25D, 64.95D, 0.5D, -0.2D, 0, 64, 0, 0.6F),
                "above the top");
        assertFalse(SpecialMotion.honeySliding(Protocols.V1_16, false, 0.5D, 64.5D, 0.5D, -0.2D, 0, 64, 0, 0.6F),
                "not over a side");
        assertFalse(SpecialMotion.honeySliding(Protocols.V1_16, false, 1.25D, 64.5D, 0.5D, -0.05D, 0, 64, 0, 0.6F),
                "too slow");

        m.set(0.2D, -0.4D, 0.0D).honeySlide(Protocols.V1_16);
        assertEquals(-0.05D, m.motionY, 0.0D);
        assertEquals(0.2D * (-0.05D / -0.4D), m.motionX, 0.0D);
        m.set(0.2D, -0.1D, 0.0D).honeySlide(Protocols.V1_16);
        assertEquals(0.2D, m.motionX, 0.0D, "slow falls keep their sideways motion");

        // From 1.21.2 the slide runs after gravity and drag and undoes them: the same slide one step later.
        double after = (-0.4D - 0.08D) * (double) 0.98F;
        m.set(0.2D, after, 0.0D).honeySlide(Protocols.V1_21_2);
        assertEquals((-0.05D - 0.08D) * (double) 0.98F, m.motionY, 1E-15);
        assertEquals(0.2D * (-0.05D / -0.4D), m.motionX, 1E-15);
    }
}
