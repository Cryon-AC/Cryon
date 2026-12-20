package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.tower.TowerChecks;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Red team (ai:claude-2, issues #39 and #47): a block click whose face does not match its hit point.
 *
 * <p>The 1.8.9 pick ({@code Block.collisionRayTrace}) returns the face the ray entered and a hit point on that face of
 * the block's box, so on a full cube the cursor byte along the face's axis is 0 (down, north, west) or 16 (up, south,
 * east). The server places at {@code block + face} and only uses the cursor for orientation. ScaffoldA builds the face
 * plane from the cursor, not from the block's box, and ScaffoldB only asks that a ray passes through the cursor cell.
 * A click on the visible top of the block one stands on, sent with a side face, therefore passes both, and the block
 * appears beside it: bridging forward with the look held straight down, before reaching the edge, no sneak.
 *
 * <p>{@link #spoofedFaceBridgePassesEverything} documents the hole as it stands (flip it to expect failures when a
 * shape-aware check lands); {@link #honestCursorForTheSameFaceFailsScaffoldA} shows that only the cursor hides it.
 */
class ScaffoldFaceSpoofTest {

    private static final long MS = 1_000_000L;
    private static final int FACE_EAST = 5;
    private static final double EYE = (double) 1.62F;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final ScaffoldChecks scaffold = new ScaffoldChecks(CheckConfig::defaults, violations::add);
    private final FastPlaceChecks fastPlace = new FastPlaceChecks(CheckConfig::defaults, violations::add);
    private final TowerChecks tower = new TowerChecks(CheckConfig::defaults, violations::add);
    private long t;

    ScaffoldFaceSpoofTest() {
        player.addPlaceListener(scaffold);
        player.addTickListener(scaffold);
        player.addPlaceListener(fastPlace);
        player.addTickListener(fastPlace);
        player.addItemUseListener(fastPlace);
        player.addPlaceListener(tower);
        player.addTickListener(tower);
        player.addMotionListener(tower);
    }

    private void flying(double x, float yaw, float pitch) {
        t += 50 * MS;
        player.clientFlying(t, true, x, 64.0D, 0.5D, true, yaw, pitch, true);
    }

    /**
     * Walks east at 0.2 blocks per tick over a row of blocks at y 63; once the feet are 0.6 into the newest block,
     * clicks it with face east. Spoofed: the look points almost straight down and a little back (a new random one
     * per block, held until its click) and the cursor is the vanilla hit point of that ray on the block's top.
     * Honest: the same eye, the cursor where the east face really is.
     */
    private int bridge(boolean honestCursor) {
        Random random = new Random(7);
        Vec3 d = new Vec3();
        double x = 0.6D;
        int next = 0;
        int clicks = 0;
        float yaw = 90.0F;
        float pitch = 90.0F;
        flying(x, yaw, pitch);
        for (int tick = 0; tick < 200; tick++) {
            if (x >= next + 0.6D) {
                // The click uses the last sent position and its look: the eye is 0.6 into block `next`.
                LookVector.vanilla(yaw, pitch, d);
                double k = (64.0D - (64.0D + EYE)) / d.y;
                double hx = x + d.x * k;
                double hz = 0.5D + d.z * k;
                player.clientBlockPlace(t, FACE_EAST);
                int cx = honestCursor ? 16 : (int) ((float) (hx - next) * 16.0F);
                int cy = honestCursor ? 8 : 16;
                int cz = (int) ((float) (hz - Math.floor(hz)) * 16.0F);
                player.placeTarget(t, next, 63, (int) Math.floor(hz), cx, cy, cz);
                next++;
                clicks++;
                yaw = 90.0F + (random.nextFloat() - 0.5F) * 20.0F;
                pitch = 87.5F + random.nextFloat() * 2.5F;
            }
            x += 0.2D;
            flying(x, yaw, pitch);
        }
        return clicks;
    }

    @Test
    void spoofedFaceBridgePassesEverything() {
        // Looking almost straight down at the block under the feet; the cursor is on its top face.
        int clicks = bridge(false);
        assertEquals(40, clicks);
        assertEquals(clicks, scaffold.judged());
        // The hole: no geometric check fails although every block went beside the clicked one, and nothing confirms
        // (ScaffoldE may fail once by chance on a repeated cell, as for a human).
        assertEquals(0, scaffold.failures(CheckType.SCAFFOLD_A));
        assertEquals(0, scaffold.failures(CheckType.SCAFFOLD_B));
        assertEquals(0, scaffold.failures(CheckType.SCAFFOLD_C));
        violations.removeIf(v -> !v.confirmed);
        assertTrue(violations.isEmpty(), violations.toString());
    }

    @Test
    void honestCursorForTheSameFaceFailsScaffoldA() {
        // Same clicks with the hit point where the east face really is (x + 1): the eye is 0.4 behind it.
        int clicks = bridge(true);
        assertEquals(clicks, scaffold.failures(CheckType.SCAFFOLD_A));
        assertTrue(scaffold.violations(CheckType.SCAFFOLD_A) > 0);
    }
}
