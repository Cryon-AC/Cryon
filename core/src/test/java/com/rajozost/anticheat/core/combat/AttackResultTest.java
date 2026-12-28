package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.version.SwimPose;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AttackResultTest {

    /** A hit judged later is a copy: a field added to the class without its line in {@code copyFrom} fails here. */
    @Test
    void copyTakesEveryField() throws IllegalAccessException {
        AttackResult from = new AttackResult();
        int value = 1;
        for (Field f : AttackResult.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            f.setAccessible(true);
            value++;
            if (f.getType().getSimpleName().equals("Distances")) {
                for (Field d : f.getType().getDeclaredFields()) {
                    if (Modifier.isStatic(d.getModifiers())) {
                        continue;
                    }
                    d.setAccessible(true);
                    d.setDouble(f.get(from), ++value);
                }
            } else if (f.getType() == double.class) {
                f.setDouble(from, value);
            } else if (f.getType() == float.class) {
                f.setFloat(from, value);
            } else if (f.getType() == long.class) {
                f.setLong(from, value);
            } else if (f.getType() == int.class) {
                f.setInt(from, value);
            } else if (f.getType() == byte.class) {
                f.setByte(from, (byte) value);
            } else if (f.getType() == boolean.class) {
                f.setBoolean(from, true);
            } else if (f.getName().equals("returns")) {
                from.returns = new double[3 * (value + 1)]; // returnCount, the next field, counts in threes
                java.util.Arrays.fill(from.returns, value);
            } else if (f.getType() == double[].class) {
                java.util.Arrays.fill((double[]) f.get(from), value);
            } else {
                assertEquals(AttackResult.Status.class, f.getType(), f.getName());
                f.set(from, AttackResult.Status.HELD);
            }
        }
        AttackResult to = new AttackResult();
        to.copyFrom(from);
        for (Field f : AttackResult.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            f.setAccessible(true);
            if (f.getType() == double[].class) {
                assertArrayEquals((double[]) f.get(from), (double[]) f.get(to), f.getName());
            } else if (f.getType().getSimpleName().equals("Distances")) {
                for (Field d : f.getType().getDeclaredFields()) {
                    if (Modifier.isStatic(d.getModifiers())) {
                        continue;
                    }
                    d.setAccessible(true);
                    assertEquals(d.get(f.get(from)), d.get(f.get(to)), f.getName() + "." + d.getName());
                }
            } else {
                assertEquals(f.get(from), f.get(to), f.getName());
            }
        }
    }

    /** Without the swimming eye the hit has what the other eyes measured; a hit that never needed it stays as it is. */
    @Test
    void standingUpGivesTheOtherEyesMeasurements() {
        AttackResult r = new AttackResult();
        r.reset();
        r.minRayDistance = Double.POSITIVE_INFINITY;
        r.minPointDistance = 2.6D;
        r.requiredExpansion = 0.4D;
        r.reachExpansion = 0.4D;
        r.keepUpright();
        r.minRayDistance = 3.2D;
        r.minPointDistance = 2.5D;
        r.requiredExpansion = 0.1D;
        r.keepCrouched();
        r.minRayDistance = 2.4D;
        r.minPointDistance = 2.2D;
        r.requiredExpansion = 0.0D;
        r.reachExpansion = 0.0D;
        r.markSwimEye();
        r.setFresh(Double.POSITIVE_INFINITY, 2.7D, 3.3D, 2.6D, 2.5D, 2.3D);
        assertTrue(r.swimEye);
        assertEquals(2.4D, r.minRayDistance);
        assertEquals(2.5D, r.freshRayDistance);
        AttackResult crouched = new AttackResult();
        crouched.copyFrom(r);

        r.standUp(SwimPose.LYING);
        assertTrue(r.swimEye, "it lay");
        assertEquals(2.4D, r.minRayDistance);

        crouched.standUp(SwimPose.CROUCHED);
        assertFalse(crouched.swimEye);
        assertEquals(3.2D, crouched.minRayDistance);
        assertEquals(2.5D, crouched.minPointDistance);
        assertEquals(0.1D, crouched.requiredExpansion);
        assertEquals(3.3D, crouched.freshRayDistance);
        assertEquals(2.6D, crouched.freshPointDistance);

        r.standUp(SwimPose.OWN);
        assertFalse(r.swimEye);
        assertEquals(Double.POSITIVE_INFINITY, r.minRayDistance);
        assertEquals(2.6D, r.minPointDistance);
        assertEquals(0.4D, r.requiredExpansion);
        assertEquals(0.4D, r.reachExpansion);
        assertEquals(Double.POSITIVE_INFINITY, r.freshRayDistance);
        assertEquals(2.7D, r.freshPointDistance);

        r.standUp(SwimPose.OWN);
        assertEquals(2.6D, r.minPointDistance, "nothing left to take back");
    }

    /** The client's own view needed no swimming eye, but the fresh one did: only that part is taken back. */
    @Test
    void onlyTheFreshViewMayNeedTheSwimmingEye() {
        AttackResult r = new AttackResult();
        r.reset();
        r.minRayDistance = 2.8D;
        r.minPointDistance = 2.7D;
        r.setFresh(3.4D, 3.3D, 3.4D, 3.3D, 2.9D, 2.8D);
        assertTrue(r.swimEye);
        assertFalse(r.heldAdvantage());
        r.standUp(SwimPose.OWN);
        assertEquals(2.8D, r.minRayDistance);
        assertEquals(3.4D, r.freshRayDistance);
        assertTrue(r.heldAdvantage());

        r.reset();
        r.minRayDistance = 2.8D;
        r.setFresh(2.9D, 2.8D, 2.9D, 2.8D, 2.9D, 2.8D);
        assertFalse(r.swimEye);
        assertEquals(2.9D, r.freshRayDistance);
    }
}
