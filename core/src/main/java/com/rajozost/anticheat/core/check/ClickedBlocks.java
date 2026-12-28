package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.BlockPick;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Block clicks against the block the client held there, which the platform looks up: ScaffoldF, a block no look ray
 * stops at, and ScaffoldH, a hit point that is not on the face it names. Main thread, but for {@link #insideOf}.
 */
public final class ClickedBlocks {

    private static final String[] FACES = {"down", "up", "north", "south", "west", "east"};
    /** A failure of either weighs this much (exact: the second within the decay is confirmed). */
    private static final double WEIGHT = 2.0D;
    /** Farmland: a full cell for collision, but its pick box is 15/16 high. */
    private static final int FARMLAND = 60;
    private static final int FIRE = 51;
    /** The last 1.14+ clicks whose pick may have started inside the clicked block (written on the network thread). */
    private static final int INSIDE_KEPT = 4;

    private final SubCheck unpickable;
    private final SubCheck offFace;
    private final AtomicLongArray insideClicks = new AtomicLongArray(INSIDE_KEPT);
    private int insideNext;
    /** Clicks on a block that was certain on the client (F), and on a full cube or a slab-like box (H). */
    public volatile long clicksJudged;
    public volatile long facesJudged;

    public ClickedBlocks(SubCheck unpickable, SubCheck offFace) {
        this.unpickable = unpickable;
        this.offFace = offFace;
        for (int k = 0; k < INSIDE_KEPT; k++) {
            insideClicks.set(k, Long.MIN_VALUE);
        }
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) z & 0x3FFFFFFL) << 12 | (long) y & 0xFFFL;
    }

    /** Network thread: a 1.14+ click on this block may have been picked from inside it ({@link BlockPick#insideHits}). */
    public void insideOf(int x, int y, int z) {
        insideClicks.set(insideNext, key(x, y, z));
        insideNext = (insideNext + 1) & (INSIDE_KEPT - 1);
    }

    private boolean pickedInside(int x, int y, int z) {
        long key = key(x, y, z);
        for (int k = 0; k < INSIDE_KEPT; k++) {
            if (insideClicks.get(k) == key) {
                return true;
            }
        }
        return false;
    }

    /**
     * True if the 1.8.9 look ray can never stop at a block with this id ({@code World.rayTraceBlocks} with
     * {@code stopOnLiquid} false: {@code canCollideCheck} is false for air, fire and every liquid).
     */
    public static boolean unpickable(int blockId) {
        return blockId == 0 || blockId == 8 || blockId == 9 || blockId == 10 || blockId == 11
                || blockId == FIRE;
    }

    /**
     * {@link #unpickable(int)} for the client's release: from 1.16 fire has an outline ({@code BaseFireBlock}: a
     * 1/16 layer on the floor or the faces it burns on), so the pick stops at it ({@link Protocols#picksFire}). Air and
     * liquids are never picked ({@code ClipContext.Fluid.NONE}).
     */
    public static boolean unpickable(int blockId, int protocol) {
        return blockId == FIRE ? !Protocols.picksFire(protocol) : unpickable(blockId);
    }

    /** ScaffoldF and H ({@code ScaffoldChecks.clickedBlock}). */
    public void clicked(PlayerContext player, int x, int y, int z, int state, int info) {
        if (player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        judgeHit(player, x, y, z, state, info, true);
        clicksJudged++;
        int id = state >>> 4;
        if (!unpickable.settings().enabled) {
            return;
        }
        if (!unpickable(id, player.protocol())) {
            unpickable.pass();
            return;
        }
        unpickable.failWeighted(player, WEIGHT, 0.0D, "clicked " + (id == 0 ? "air" : id == FIRE ? "fire"
                : id <= 9 ? "water" : "lava") + " at " + x + " " + y + " " + z + " (the look ray cannot stop there)");
    }

    /** ScaffoldH alone ({@code ScaffoldChecks.ownBlockClicked}). */
    public void ownClicked(PlayerContext player, int x, int y, int z, int state, int info) {
        if (!player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            judgeHit(player, x, y, z, state, info, false);
        }
    }

    /** True if the 1.8.9 pick box ({@code Block} bounds) of the block is the whole cell in every state. */
    public static boolean pickFullCube(int blockId) {
        return BlockShapes.fullCube(blockId) && blockId != FARMLAND;
    }

    /**
     * The 1.8.9 pick box of a block whose box spans the whole cell in x and z and whose height the state fixes
     * ({@code setBlockBounds}, {@code setBlockBoundsBasedOnState} from the state alone): {@code bottom << 8 | top} in
     * sixteenths, or -1 for any other block. Full cubes ({@link #pickFullCube}) give 0..16. {@code own}: the client's
     * own fresh placement, whose data the client may still predict differently (snow layers, carpet stacking): only
     * full cubes and slabs, whose data is fixed at placement (a second slab changes the id).
     */
    static int slabBox(int state, boolean own) {
        int id = state >>> 4;
        int data = state & 15;
        if (pickFullCube(id)) {
            return 16;
        }
        switch (id) {
            case 44: case 126: case 182: // single slabs (BlockSlab: top half with data bit 8)
                return (data & 8) != 0 ? 8 << 8 | 16 : 8;
            default:
                break;
        }
        if (own) {
            return -1;
        }
        switch (id) {
            case 26: // bed, 0.5625
                return 9;
            case 60: // farmland, 0.9375
                return 15;
            case 78: // snow layer: layers / 8 with layers = data + 1
                return ((data & 7) + 1) * 2;
            case 116: // enchantment table, 0.75
                return 12;
            case 151: case 178: // daylight sensors, 0.375
                return 6;
            case 171: // carpet, 1/16
                return 1;
            default:
                return -1;
        }
    }

    /**
     * ScaffoldH: {@code Block.collisionRayTrace} returns the face the ray entered and a hit point on that face of the
     * block's box; {@code (int) ((float) (hit - block) * 16)} of a full cube's face is exactly 0 (down, north, west)
     * or 16 (up, south, east) along its axis, and 0-16 along the other two. The same holds for the boxes of
     * {@link #slabBox} (faces on whole sixteenths: down at the bottom, up at the top, the y byte of a side face between
     * them). Exact, no margin; other shapes are not judged.
     */
    private void judgeHit(PlayerContext player, int x, int y, int z, int state, int info, boolean settled) {
        int box = info < 0 ? -1 : slabBox(state, !settled);
        if (box < 0 || pickedInside(x, y, z)) {
            // 1.14+ from inside the block: the hit point is the eye (plus 0.001 of the ray), on no face.
            return;
        }
        int face = info >>> 24;
        if (face > 5) {
            return;
        }
        facesJudged++;
        if (!offFace.settings().enabled) {
            return;
        }
        int cx = info >>> 16 & 0xFF;
        int cy = info >>> 8 & 0xFF;
        int cz = info & 0xFF;
        int bottom = box >>> 8;
        int top = box & 0xFF;
        int along = face < 2 ? cy : face < 4 ? cz : cx;
        int want = face == 0 ? bottom : face == 1 ? top : (face & 1) == 0 ? 0 : 16;
        if (along == want && cx <= 16 && cy >= bottom && cy <= top && cz <= 16) {
            offFace.pass();
            return;
        }
        offFace.failWeighted(player, WEIGHT, 0.0D, "clicked " + faceName(face) + " face of " + x + " " + y + " " + z
                + " at cursor " + cx + "," + cy + "," + cz + " sixteenths (the block's " + faceName(face)
                + " face lies at " + want + (top - bottom < 16 ? ", its box spans y " + bottom + "-" + top : "")
                + ")");
    }

    /** The name of a clicked face, for alerts. */
    public static String faceName(int face) {
        return FACES[face];
    }
}
