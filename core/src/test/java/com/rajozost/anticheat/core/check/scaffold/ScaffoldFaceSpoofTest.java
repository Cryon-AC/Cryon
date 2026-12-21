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
 * <p>ScaffoldH closes it: on the main thread, for a full cube the client held, the cursor byte along the face's axis
 * must be the face's. The test feeds it as the platform's drain does: the first block is settled
 * ({@code clickedBlock}), every later one is the client's own placement ({@code ownBlockClicked}).
 * {@link #honestCursorForTheSameFaceFailsScaffoldA} shows that only the cursor hid it from ScaffoldA.
 */
class ScaffoldFaceSpoofTest {

    private static final long MS = 1_000_000L;
    private static final int FACE_EAST = 5;
    private static final double EYE = (double) 1.62F;
    private static final int WOOL = 35 << 4;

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
                int bz = (int) Math.floor(hz);
                player.placeTarget(t, next, 63, bz, cx, cy, cz);
                // The main thread's drain, next server tick: the block the client held, with face and cursor.
                int info = FACE_EAST << 24 | cx << 16 | cy << 8 | cz;
                if (next == 0) {
                    scaffold.clickedBlock(player, next, 63, bz, WOOL, info);
                } else {
                    scaffold.ownBlockClicked(player, next, 63, bz, WOOL | 14, info);
                }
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
    void spoofedFaceBridgeFailsScaffoldH() {
        // Looking almost straight down at the block under the feet; the cursor is on its top face.
        int clicks = bridge(false);
        assertEquals(40, clicks);
        assertEquals(clicks, scaffold.judged());
        assertEquals(clicks, scaffold.facesJudged());
        // A, B and C still pass (they build the face from the cursor); H fails every click and confirms at the second.
        assertEquals(0, scaffold.failures(CheckType.SCAFFOLD_A));
        assertEquals(0, scaffold.failures(CheckType.SCAFFOLD_B));
        assertEquals(0, scaffold.failures(CheckType.SCAFFOLD_C));
        assertEquals(clicks, scaffold.failures(CheckType.SCAFFOLD_H));
        assertTrue(scaffold.violations(CheckType.SCAFFOLD_H) > 0);
        violations.removeIf(v -> !v.confirmed || v.check == CheckType.SCAFFOLD_H);
        assertTrue(violations.isEmpty(), violations.toString());
    }

    @Test
    void honestCursorForTheSameFaceFailsScaffoldA() {
        // Same clicks with the hit point where the east face really is (x + 1): the eye is 0.4 behind it.
        int clicks = bridge(true);
        assertEquals(clicks, scaffold.failures(CheckType.SCAFFOLD_A));
        assertTrue(scaffold.violations(CheckType.SCAFFOLD_A) > 0);
        // The hit point is on the east face: ScaffoldH passes it.
        assertEquals(clicks, scaffold.facesJudged());
        assertEquals(0, scaffold.failures(CheckType.SCAFFOLD_H));
    }

    @Test
    void hitPointsOnEveryFaceOfAFullCubePassScaffoldH() {
        // Every face, with the other two bytes at 0, 8 and 16 (edges, corners, centre): what the 1.8.9 pick sends.
        int[] edge = {0, 8, 16};
        int n = 0;
        for (int face = 0; face < 6; face++) {
            int want = (face & 1) == 0 ? 0 : 16;
            for (int a : edge) {
                for (int b : edge) {
                    int cx = face >= 4 ? want : a;
                    int cy = face < 2 ? want : face >= 4 ? a : b;
                    int cz = face < 2 ? b : face < 4 ? want : b;
                    scaffold.clickedBlock(player, 0, 63, 0, 1 << 4, face << 24 | cx << 16 | cy << 8 | cz);
                    scaffold.ownBlockClicked(player, 1, 63, 0, WOOL | 3, face << 24 | cx << 16 | cy << 8 | cz);
                    n += 2;
                }
            }
        }
        assertEquals(n, scaffold.facesJudged());
        assertEquals(0, scaffold.failures(CheckType.SCAFFOLD_H));
        assertTrue(violations.isEmpty(), violations.toString());
    }

    @Test
    void offFaceHitPointsFailScaffoldHOnlyOnKnownBoxes() {
        // Up face of stone with the hit 1/16 inside the block, and a cursor past the block.
        scaffold.clickedBlock(player, 0, 63, 0, 1 << 4, 1 << 24 | 8 << 16 | 15 << 8 | 8);
        scaffold.clickedBlock(player, 0, 63, 0, 1 << 4, 2 << 24 | 17 << 16 | 8 << 8 | 0);
        assertEquals(2, scaffold.failures(CheckType.SCAFFOLD_H));
        // Not judged: a chest, an own snow layer (the client may predict another layer count), no cursor.
        scaffold.ownBlockClicked(player, 0, 63, 0, 54 << 4, 1 << 24 | 8 << 16 | 14 << 8 | 8);
        scaffold.ownBlockClicked(player, 0, 63, 0, 78 << 4, 1 << 24 | 8 << 16 | 2 << 8 | 8);
        scaffold.clickedBlock(player, 0, 63, 0, 1 << 4, -1);
        assertEquals(2, scaffold.facesJudged());
        assertEquals(2, scaffold.failures(CheckType.SCAFFOLD_H));
    }

    @Test
    void slabLikeBoxesAreJudgedOnTheirOwnFaces() {
        int[][] passing = {
            {44 << 4, 1, 8, 8, 8}, // bottom slab: top face at 8
            {44 << 4, 0, 8, 0, 8}, // bottom slab: bottom face at 0
            {44 << 4, 2, 3, 5, 0}, // bottom slab: north face, y 0-8
            {44 << 4 | 8, 0, 8, 8, 8}, // top slab: bottom face at 8
            {126 << 4 | 8, 5, 16, 12, 3}, // top wooden slab: east face, y 8-16
            {182 << 4, 1, 0, 8, 16}, // red sandstone slab
            {60 << 4, 1, 8, 15, 8}, // farmland: 15/16
            {78 << 4 | 2, 1, 8, 6, 8}, // snow, 3 layers: 6/16
            {171 << 4, 1, 8, 1, 8}, // carpet
            {26 << 4, 1, 8, 9, 8}, // bed
            {116 << 4, 1, 8, 12, 8}, // enchantment table
            {151 << 4, 1, 8, 6, 8}, // daylight sensor
        };
        for (int[] c : passing) {
            scaffold.clickedBlock(player, 0, 63, 0, c[0], c[1] << 24 | c[2] << 16 | c[3] << 8 | c[4]);
        }
        // The client's own slab, with the state the server placed.
        scaffold.ownBlockClicked(player, 1, 63, 0, 44 << 4 | 8, 4 << 24 | 0 << 16 | 12 << 8 | 7);
        assertEquals(passing.length + 1, scaffold.facesJudged());
        assertEquals(0, scaffold.failures(CheckType.SCAFFOLD_H));
        int[][] failing = {
            {44 << 4, 1, 8, 16, 8}, // bottom slab named as a full cube's top
            {44 << 4, 2, 3, 12, 0}, // bottom slab: north face hit above the slab
            {44 << 4 | 8, 4, 0, 4, 8}, // top slab: west face hit below the slab
            {60 << 4, 1, 8, 16, 8}, // farmland named at a full cube's top
            {78 << 4, 1, 8, 16, 8}, // one snow layer named at a full cube's top
        };
        for (int[] c : failing) {
            scaffold.clickedBlock(player, 0, 63, 0, c[0], c[1] << 24 | c[2] << 16 | c[3] << 8 | c[4]);
        }
        scaffold.ownBlockClicked(player, 1, 63, 0, 44 << 4, 1 << 24 | 8 << 16 | 16 << 8 | 8);
        assertEquals(failing.length + 1, scaffold.failures(CheckType.SCAFFOLD_H));
    }
}
