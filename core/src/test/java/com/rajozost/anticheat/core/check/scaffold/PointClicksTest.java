package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.BlockPick;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ScaffoldE by the exact points of 1.11+ clicks: a bridge along +z over the void, blocks at y 63. */
class PointClicksTest {

    private static final int[] VERSIONS = {Protocols.V1_12, Protocols.V1_16_2, Protocols.V1_20, Protocols.V1_21,
            Protocols.V1_21_2, Protocols.V1_21_11};
    private static final int SOUTH = 3;
    private static final int BLOCKS = 40;

    @Test
    void theMiddleOfEveryBlockIsCaught() {
        for (int version : VERSIONS) {
            for (double eye : new double[] {1.62F, version >= Protocols.V1_14 ? 1.27F : 1.54F}) {
                Bridge t = new Bridge(version, version);
                t.eyeHeight = eye;
                t.build(0.0D, 0.0D);
                assertTrue(t.checks.violations(CheckType.SCAFFOLD_E) > 0, version + " with its eye at " + eye + ": "
                        + t.checks.failures(CheckType.SCAFFOLD_E) + " of " + t.checks.judged(CheckType.SCAFFOLD_E));
            }
        }
    }

    /** A fifth of a degree is about one step of a mouse. */
    @Test
    void handsThatAimAtTheMiddlePass() {
        long judged = 0L;
        long failed = 0L;
        for (int seed = 0; seed < 300; seed++) {
            SilentClickChecks c = new Bridge(seed, VERSIONS[seed % VERSIONS.length]).build(0.2D, 0.0D).checks;
            judged += c.judged(CheckType.SCAFFOLD_E);
            failed += c.failures(CheckType.SCAFFOLD_E);
            assertEquals(0L, c.violations(CheckType.SCAFFOLD_E), "seed " + seed);
        }
        assertTrue(judged > 1_000L && failed < judged / 500L, failed + " of " + judged + " by chance");
    }

    /** Its point is on no ray of its look: InteractF's. */
    @Test
    void pointsBesideTheLookAreNotJudged() {
        for (int version : VERSIONS) {
            assertEquals(0L, new Bridge(1L, version).build(0.0D, 0.1D).checks.judged(CheckType.SCAFFOLD_E));
        }
    }

    /** Up to 1.10 a click names a sixteenth of a block: a hand lands on the same one often. */
    @Test
    void olderClientsNameNoPoint() {
        assertEquals(0L, new Bridge(1L, Protocols.V1_10).build(0.0D, 0.0D).checks.judged(CheckType.SCAFFOLD_E));
    }

    private static final class Bridge {

        private final Random random;
        private final int protocol;
        private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
        private final SilentClickChecks checks = new SilentClickChecks(CheckConfig::defaults, v -> { });
        private final BlockPick pick = new BlockPick();
        private double eyeHeight = 1.62F;
        private double x = 0.4D;
        private double z = 0.9D;
        private float yaw;
        private float pitch;
        private long nanos = 1_000_000_000L;

        private Bridge(long seed, int protocol) {
            random = new Random(seed);
            this.protocol = protocol;
            player.clientVersion(nanos, protocol);
            player.addListeners(checks);
            pick.follow(player);
            tick();
        }

        private void tick() {
            nanos += 50_000_000L;
            player.clientFlying(nanos, true, x, 64.0D, z, true, yaw, pitch, true);
            if (Protocols.sendsTickEnd(protocol)) {
                player.clientTickEnd(nanos);
            }
        }

        /** Turns to a point of the south face of block {@code (0, 63, bz)}, {@code noise} degrees off. */
        private void aim(int bz, double px, double py, double noise) {
            double dx = px - x;
            double dy = 63.0D + py - (64.0D + eyeHeight);
            double dz = bz + 1.0D - z;
            yaw = (float) (Math.toDegrees(Math.atan2(-dx, dz)) + random.nextGaussian() * noise);
            pitch = (float) (Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)))
                    + random.nextGaussian() * noise);
        }

        /** The click where the client's look meets that face, {@code off} beside it. */
        private void click(int bz, double off) {
            Vec3 look = LookVector.variant(pick.lookFormula(), 0, yaw, pitch, new Vec3());
            double way = (bz + 1.0D - z) / look.z;
            player.clientClickPoint(nanos + 1L, false, 0, 63, bz, SOUTH, (float) (x + look.x * way + off),
                    (float) (64.0D + eyeHeight + look.y * way - 63.0D), 1.0F);
        }

        /** Backwards, a block at a time, by steps that are never quite a block long. */
        private Bridge build(double noise, double off) {
            for (int bz = 0; bz < BLOCKS; bz++) {
                z = bz + 1.35D + 0.25D * random.nextDouble();
                x = 0.3D + 0.4D * random.nextDouble();
                tick();
                aim(bz, 0.5D, 0.5D, noise);
                tick();
                click(bz, off);
                tick();
                tick();
            }
            return this;
        }
    }
}
