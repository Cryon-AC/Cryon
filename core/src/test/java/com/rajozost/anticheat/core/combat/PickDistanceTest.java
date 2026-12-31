package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.tracking.PickTarget;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The reach of a hit is the client's own: {@code getMouseOver} compares {@code vec3.distanceTo(hitVec)}, blocks from eye
 * to hit point, with 3.0. A sine table's look vector is up to 0.12 % shorter or longer than 1, so counting how many
 * looks fit in between instead was up to 0.004 blocks off.
 */
class PickDistanceTest {

    private static final double EYE = (double) 1.62F;
    /** Wider than {@link AttackGeometry#REACH_SLACK} moves an entry through a face met at up to 60 degrees. */
    private static final double CLOSE = 1.0e-5D;

    private final AttackGeometry geometry = new AttackGeometry();
    private final AttackResult out = new AttackResult();
    private final Vec3 look = new Vec3();

    /**
     * A Lunar player's hit (2026-12-25): 2.9999 blocks by its own sine table, but 3.0002 of its look vectors, which
     * MisplaceB flagged.
     */
    @Test
    void lunarHitJustWithinReach() {
        Aabb target = new Aabb().set(-1408.9259421432344D, 111.68146237846792D, 18.681927079304924D,
                -1408.3259421193942D, 113.4814623307512D, 19.281927103146414D);
        geometry.evaluate(new PickView().at(-1410.9060915431596D, 111.0D, 21.084121371831973D, true)
                .looking(217.05579F, 6.357742F, 218.9488F, 4.2281294F, 217.05579F, 6.357742F), new Still(target),
                geometry.border(), AttackResult.SURVIVAL_REACH, out);
        assertEquals(2.99987D, out.interpretationRayDistance[LookVector.TRIG_VARIANTS + PickLooks.TRIG_MODERN], CLOSE);
    }

    @Test
    void reachIsMeasuredInBlocksWithEverySineTable() {
        edgeHits(Protocols.V1_8, false);
        edgeHits(340, false);
        edgeHits(774, false);
    }

    /** 1.7.10 has no such comparison: its ray ends 3.0 look vectors from the eye. */
    @Test
    void reachOf17IsMeasuredInLooks() {
        edgeHits(Protocols.V1_7_6, true);
    }

    /** Hits 3.0 -+ 0.0001 from the eye, in blocks or in {@code looks}: within reach and beyond it, by the own table. */
    private void edgeHits(int protocol, boolean looks) {
        geometry.setVersion(protocol, true);
        geometry.eyeSlack().setSpan(true);
        geometry.nativeItems();
        Random random = new Random(protocol);
        Aabb target = new Aabb().setPlayer(0.0D, 64.0D, 0.0D);
        double front = target.minZ - geometry.border();
        for (int i = 0; i < 20_000; i++) {
            int trig = random.nextInt(LookVector.TRIG_VARIANTS);
            float yaw = random.nextFloat() * 80.0F - 40.0F + 360.0F * (random.nextInt(7) - 3);
            float pitch = random.nextFloat() * 80.0F - 40.0F;
            LookVector.variant(Protocols.lookFormula(protocol), trig, yaw, pitch, look);
            double reach = 3.0D + (i % 2 == 0 ? -1.0e-4D : 1.0e-4D);
            double t = looks ? reach : reach / look.length();
            double x = random.nextDouble() * 0.5D - 0.25D - look.x * t;
            double y = 65.0D + random.nextDouble() * 0.5D - look.y * t;
            double z = front - look.z * t;
            geometry.evaluate(new PickView().at(x, y - EYE, z, true).looking(yaw, pitch, yaw, pitch, yaw, pitch),
                    new Still(target), geometry.border(), AttackResult.SURVIVAL_REACH, out);
            assertEquals(reach, out.interpretationRayDistance[LookVector.TRIG_VARIANTS + trig], CLOSE,
                    () -> "table " + trig + " at " + yaw + "/" + pitch + " of " + protocol);
            assertEquals(i % 2 == 0, (out.reachInterpretations >> LookVector.TRIG_VARIANTS + trig & 1) != 0);
        }
    }

    /** A target whose position is known exactly. */
    private static final class Still implements PickTarget {
        private final Aabb box;

        Still(Aabb box) {
            this.box = box;
        }

        @Override
        public int branchCount() {
            return 1;
        }

        @Override
        public Aabb branchBox(int index, Aabb out) {
            return out.copyFrom(box);
        }

        @Override
        public double branchRadius(int index) {
            return 0.0D;
        }

        @Override
        public boolean lowResolution() {
            return false;
        }
    }
}
