package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.BlockPick;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

/**
 * The dig a held attack button may go on with after its ABORT. When the crosshair leaves the block with the button down,
 * {@code PlayerControllerMP.resetBlockRemoving} sends the ABORT but keeps the block; back on it,
 * {@code onPlayerDamageBlock} asks {@code isHittingPosition}, digs on from zero and swings every tick without a new
 * START (every release). Those swings are not clicks.
 *
 * <p>Only a START or the FINISH ends it. An attack or a miss in between does not: a player who hits the opponent in front
 * of the block and keeps the button down digs on once the crosshair is back ({@code sendClickBlockToController} runs
 * every tick the button is held). A new click on this block sends a START, so a swing that is no attack while the look
 * is on it, one a tick, is always the held button's: a clicker is excused for nothing. One per {@link PlayerContext},
 * network thread, no allocation.
 */
final class ResumedDig {

    /** Longest block reach (creative) with room for the eye's unreported move. */
    private static final double REACH = 5.2D;
    /** How much the block is grown: the unreported move, a changing eye height, Fast Math. */
    private static final double SLACK = 0.1D;

    private final BlockPick pick = new BlockPick();
    private final double[] eyes = new double[BlockPick.MAX_EYES];
    private final float[] yaws = new float[BlockPick.MAX_ROTATIONS];
    private final float[] pitches = new float[BlockPick.MAX_ROTATIONS];
    private final Vec3 look = new Vec3();
    private final Aabb block = new Aabb();
    private boolean blockKnown;
    private boolean possible;
    /** No attack or miss since the ABORT: the button may never have come up. */
    private boolean held;
    private boolean swungThisTick;
    /** No packet ended the last dig: the client may still have it, behind a screen. */
    private boolean open;

    /** A START: the client digs, or broke the block at once. Its block follows in {@link #target}, if it is known. */
    void started() {
        open = false;
        possible = false;
        blockKnown = false;
    }

    /** The block of the last START. */
    void target(int x, int y, int z) {
        block.set(x, y, z, x + 1.0D, y + 1.0D, z + 1.0D).expand(SLACK);
        blockKnown = true;
    }

    /** An ABORT, or a FINISH after which the client keeps the block. */
    void stopped() {
        open = false;
        possible = blockKnown;
        held = possible;
    }

    /** The client stopped swinging at the block, but no packet ended the dig: a screen may have opened. */
    void leftOpen() {
        stopped();
        open = possible;
    }

    /** The client can no longer go on with the block. */
    void ended() {
        open = false;
        possible = false;
    }

    /** The button may still be down since the ABORT, or swung at the block in the tick that just ended. */
    boolean mayHold() {
        return possible && held || swungThisTick;
    }

    /**
     * At a tick-ending flying packet, before the position moves: the clicks among {@code swings} (outside digs, places
     * and uses) of the span it ends, given its attacks and its look.
     */
    int clicks(PlayerContext player, int swings, int attacks, float yaw, float pitch) {
        swungThisTick = false;
        open &= attacks == 0; // the tick of an attack sends the ABORT
        if (!possible || swings == 0 && attacks == 0) {
            return swings;
        }
        int gap = player.spans().tickGap();
        if (attacks == 0 && swings > 1 + gap) {
            if (open && onBlock(player, yaw, pitch)) {
                held = true; // a click at the block it still digs sends no START, and the button digs on behind it
                swungThisTick = true;
                return swings - 1 - gap;
            }
            possible = false; // no client swings twice a tick at a block without a START
            return swings;
        }
        int dug = held(player, swings, attacks, yaw, pitch);
        held &= dug > 0 && attacks == 0;
        swungThisTick = dug > 0;
        return swings - dug;
    }

    /**
     * Those of {@code swings}, which came without a dig packet, that the held button may have made at the block. Changes
     * nothing.
     */
    int held(PlayerContext player, int swings, int attacks, float yaw, float pitch) {
        // An attack's tick picked the entity: only the span's other ticks (1.9+) may have dug.
        int ticks = attacks > 0 ? player.spans().tickGap() : 1 + player.spans().tickGap();
        if (!possible || swings == 0 || ticks == 0 || attacks == 0 && swings > ticks || !onBlock(player, yaw, pitch)) {
            return 0;
        }
        return Math.min(swings, ticks);
    }

    private boolean onBlock(PlayerContext player, float yaw, float pitch) {
        SelfState self = player.self();
        if (!self.hasPosition() || player.selfPossiblyRiding()) {
            return true; // the eye is not known
        }
        double scale = 1.0D;
        double reach = REACH;
        ModernSelf modern = player.modernSelf();
        if (modern != null) {
            scale = modern.eyeScale(self.sneaking(), player.latency());
            if (scale != scale) {
                return true;
            }
            reach = Double.MAX_VALUE; // the server sets it (block_interaction_range, not read)
        }
        pick.follow(player);
        int eyeCount = pick.eyes(player, eyes, 0);
        int looks = pick.rotations(self.yaw(), self.pitch(), yaw, pitch, self.yaw(), self.pitch(),
                player.spans().tickGap() > 0,
                yaws, pitches);
        for (int l = 0; l < looks; l++) {
            LookVector.variant(pick.lookFormula(), 0, yaws[l], pitches[l], look);
            for (int e = 0; e < eyeCount; e++) {
                if (Intersections.rayEntryDistance(self.x(), self.y() + eyes[e] * scale, self.z(), look.x, look.y,
                        look.z, block) <= reach) {
                    return true;
                }
            }
        }
        return false;
    }
}
