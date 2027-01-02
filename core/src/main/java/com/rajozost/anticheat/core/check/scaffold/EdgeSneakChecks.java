package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;

import java.util.function.Supplier;

/**
 * ScaffoldJ: the sneak key pressed by a module at the edge of a bridge (Eagle, bridge assist). No allocation.
 *
 * <p>Such a module sneaks exactly while the cell under the player's feet is air: the sneak starts in the first tick
 * after the feet left the last block of the bridge, and ends within a tick of the click that puts the next block
 * under them. A hand presses the key ahead of the edge, because one tick later is a fall, and lets go in its own
 * rhythm. The rule needs no world: the click names the block that was walked off (the clicked one) and the cell that
 * was air until then (the one its face points at).
 *
 * <p>Judged per bridge block: a click, sneaking and from the ground, on a side face of the block the feet stand level
 * with. It is timed by a module when the sneak began at walking speed in the tick after the first position over the
 * air cell and ended in the click's tick or the next; any other such block takes {@code decay} off.
 */
public final class EdgeSneakChecks extends CheckFamily
        implements PlayerContext.PlaceListener, PlayerContext.TickListener {

    /** Ticks remembered; a sneak that began longer ago is a hand's. */
    private static final int RING = 32;
    /** Blocks per tick off the edge in the tick before the sneak: below this a hand has several safe ticks to press in. */
    static final double WALKING = 0.1D;

    private static final int SNEAK = 1;
    private static final int GROUND = 2;
    private static final int EXACT = 4;

    private final SubCheck check = sub(CheckType.SCAFFOLD_J);
    private final double[] xs = new double[RING];
    private final double[] zs = new double[RING];
    private final byte[] flags = new byte[RING];
    private long tick;
    /** Ticks since the last teleport, respawn, camera or vehicle. */
    private int known;

    private int pendingFace = -1;
    /** The bridge block clicked last, the tick that click belongs to, and whether one waits for its sneak to end. */
    private boolean waiting;
    private long clickTick;
    private int face;
    private int blockX;
    private int blockZ;

    /** Ticks from the click to the sneak's end on the last block timed like a module's (-1: none yet). */
    private int endsAfter = -1;

    /** Bridge blocks judged, and of those timed like a module. */
    private long judged;
    private long timed;

    public EdgeSneakChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.SCAFFOLD_J);
    }

    public long judged() {
        return judged;
    }

    public long timed() {
        return timed;
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        pendingFace = face;
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cx, int cy, int cz) {
        int f = pendingFace;
        pendingFace = -1;
        SelfState self = player.self();
        if (f < 2 || f > 5 || !self.hasPosition() || !self.sneaking() || !self.onGround()
                || self.y() != y + 1.0D) {
            return;
        }
        if (waiting && clickTick == tick + 1L && (x != blockX || z != blockZ || f != face)) {
            waiting = false; // two bridge blocks in one tick: not one edge
            return;
        }
        waiting = true;
        clickTick = tick + 1L;
        face = f;
        blockX = x;
        blockZ = z;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        SelfState self = player.self();
        tick++;
        boolean blind = player.rotationForcedThisTick() || player.camera().cameraAwayThisTick()
                || player.selfPossiblyRiding() || player.skipsTicks() || self.sneakLate() || self.keysUnsure();
        known = blind ? 0 : Math.min(known + 1, RING);
        int i = (int) (tick & (RING - 1));
        xs[i] = self.x();
        zs[i] = self.z();
        flags[i] = (byte) ((self.sneaking() ? SNEAK : 0) | (self.onGround() ? GROUND : 0)
                | (self.hasPosition() && self.positionExact() ? EXACT : 0));
        pendingFace = -1;
        if (!waiting) {
            return;
        }
        if (blind) {
            waiting = false;
            return;
        }
        boolean ended = !self.sneaking();
        if (!ended && tick - clickTick < 1L) {
            return;
        }
        waiting = false;
        judged++;
        // Still sneaking a tick after the click: the hand's own rhythm (or a bridge built sneaking all the way).
        boolean module = ended && timedByModule();
        if (module) {
            // A module lets go in the same tick after every click; the first such block only sets which.
            int after = (int) (tick - clickTick);
            module = after == endsAfter;
            endsAfter = after;
        }
        CheckSettings s = check.settings();
        if (!module) {
            check.pass(s);
            return;
        }
        timed++;
        if (!s.enabled) {
            return;
        }
        // One such block is a hand's luck: only the blocks from the threshold on are reported.
        if (check.buffer() + 1.0D < s.threshold) {
            check.failQuietly(s, 1.0D);
            return;
        }
        check.failWeighted(player, 1.0D, 0.0D, String.format("began to sneak in the first tick over the gap and "
                + "stopped %d tick(s) after the block under it was placed, block after block", tick - clickTick));
    }

    /** The sneak that ended in this tick began in the tick after the first position past the clicked block's edge. */
    private boolean timedByModule() {
        // The sneak's first tick: back from the tick before this one.
        long s = tick;
        while (s > tick - RING + 3 && (flag(s - 1L) & SNEAK) != 0) {
            s--;
        }
        if (s == tick || s <= tick - RING + 3 || tick - s + 3 > known) {
            return false;
        }
        int over = flag(s - 1L);
        int before = flag(s - 2L);
        if ((over & before & GROUND) == 0 || (over & before & EXACT) == 0) {
            return false;
        }
        int a = slot(s - 1L);
        int b = slot(s - 2L);
        // Along the face's outward normal: north -z, south +z, west -x, east +x.
        int dx = face == 4 ? -1 : face == 5 ? 1 : 0;
        int dz = face == 2 ? -1 : face == 3 ? 1 : 0;
        double step = (xs[a] - xs[b]) * dx + (zs[a] - zs[b]) * dz;
        return step >= WALKING + check.settings().margin
                && floor(xs[a]) == blockX + dx && floor(zs[a]) == blockZ + dz
                && floor(xs[b]) == blockX && floor(zs[b]) == blockZ;
    }

    private int flag(long t) {
        return flags[slot(t)];
    }

    private static int slot(long t) {
        return (int) (t & (RING - 1));
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
