package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.Protocols;

import static com.rajozost.anticheat.core.tracking.Generation.INC_BITS;
import static com.rajozost.anticheat.core.tracking.Generation.R;
import static com.rajozost.anticheat.core.tracking.Generation.STRIDE;
import static com.rajozost.anticheat.core.tracking.Generation.X;
import static com.rajozost.anticheat.core.tracking.Generation.Y;
import static com.rajozost.anticheat.core.tracking.Generation.Z;

/** A tracked entity as a client whose downlink is not held would show it, for the hits only a held view allows. */
final class FreshView {

    private FreshView() {
    }

    /**
     * Writes where this entity could be on a client that had processed every update written before own transaction
     * {@code freshSeq} (but none after it): a client whose downlink is not held. Points are x, y, z, radius in
     * {@code out} from {@code offset}; returns how many points were written, or 0 when that client would see nothing
     * the current branches do not (no update before {@code freshSeq} is still queued).
     *
     * <p>The entity interpolates towards each new target over 3 ticks, so a fresh client may show it anywhere between
     * the targets written in its last ~200 ms. Updates with {@code seqBefore >= oldSeq} are those; the last one before
     * them is the start of the path. With {@code withBranches} (the fresh client may still be interpolating from
     * where this client shows it now), the current branches are points too. Consecutive points are joined by
     * two samples whose radius spans the segment, so a box between them is covered.
     *
     * <p>Never more than {@code max} points, and never fewer than the view needs: when the exact points do not fit,
     * the branches become one ball around them, then each segment one sample at its middle (radius half its length),
     * and at last everything one ball. Coarser only ever means more positions, so a hit is never refused for it, and
     * a view that is too large is still judged (until 2026-12-20 it was not judged at all, review). O(queue), no
     * allocation.
     */
    static int points(TrackedPlayer p, long freshSeq, long oldSeq, boolean withBranches, double[] out, int offset,
                      int max) {
        UpdateQueue queue = p.queue;
        QueueRows steps = p.steps;
        double[] state = p.state;
        int branchCount = p.branchCount;
        long end = queue.head;
        while (end < queue.tail && queue.seqBefore[queue.slot(end)] < freshSeq) {
            end++;
        }
        long minApplied = Long.MAX_VALUE;
        for (int b = 0; b < branchCount; b++) {
            minApplied = Math.min(minApplied, p.key[b] >> INC_BITS);
        }
        if (end <= minApplied || end == queue.head) {
            return 0;
        }
        long start = end - 1;
        while (start > queue.head && queue.seqBefore[queue.slot(start - 1)] >= oldSeq) {
            start--;
        }
        if (start > queue.head) {
            start--; // where the path towards the first recent target began
        }
        boolean branches = withBranches && branchCount > 0;
        // The branches' centre and how far any of them (with its radius) lies from it.
        double cx = 0.0D;
        double cy = 0.0D;
        double cz = 0.0D;
        double spread = 0.0D;
        if (branches) {
            for (int b = 0; b < branchCount; b++) {
                int so = b * STRIDE;
                cx += state[so + X];
                cy += state[so + Y];
                cz += state[so + Z];
            }
            cx /= branchCount;
            cy /= branchCount;
            cz /= branchCount;
            for (int b = 0; b < branchCount; b++) {
                int so = b * STRIDE;
                double dx = state[so + X] - cx;
                double dy = state[so + Y] - cy;
                double dz = state[so + Z] - cz;
                spread = Math.max(spread, Math.sqrt(dx * dx + dy * dy + dz * dz) + state[so + R]);
                for (int i = steps == null ? -1 : steps.stepCount(b) - 1; i >= 0; i--) {
                    // A 26.3 client walks to these first.
                    spread = Math.max(spread, Math.sqrt(TrackedPlayer.squared(steps.stepEnd(b, i, 0) - cx,
                            steps.stepEnd(b, i, 1) - cy, steps.stepEnd(b, i, 2) - cz)));
                }
            }
        }
        // Points each level of detail needs: updates (endpoints), and per move from a known start its samples.
        int updates = (int) (end - start);
        int moves = 0;
        for (long i = start; i < end; i++) {
            if (queue.kinds[queue.slot(i)] == UpdateQueue.KIND_MOVE && (branches || i > start)) {
                moves++;
            }
        }
        boolean ballBranches = branches && branchCount + updates + 2 * moves > max;
        int branchPoints = branches ? (ballBranches ? 1 : branchCount) : 0;
        int samples = branchPoints + updates + 2 * moves <= max ? 2 : 1;
        if (branchPoints + updates + samples * moves > max) {
            return ball(queue, start, end, branches, cx, cy, cz, spread, out, offset);
        }
        int n = 0;
        if (branches) {
            if (ballBranches) {
                int o = offset + 4 * n++;
                out[o] = cx;
                out[o + 1] = cy;
                out[o + 2] = cz;
                out[o + 3] = spread;
            } else {
                for (int b = 0; b < branchCount; b++) {
                    int o = offset + 4 * n++;
                    int so = b * STRIDE;
                    out[o] = state[so + X];
                    out[o + 1] = state[so + Y];
                    out[o + 2] = state[so + Z];
                    out[o + 3] = state[so + R];
                }
            }
        }
        // The path towards the first target starts at whichever branch the fresh client shows: sampled from the
        // branches' centre, each sample grown by how far a branch can be from it. Where a rotation-only packet stops
        // the entity ({@link UpdateRules#rotationOnly}), it may stand anywhere on the path towards the last target, so
        // the next path's samples are grown by how far that path lies from it.
        boolean stops = queue.rules.rotationOnly == Protocols.ROTATION_STOPS;
        double reach = 0.0D;
        double carry = 0.0D;
        double lx = branches ? cx : Double.NaN;
        double ly = cy;
        double lz = cz;
        for (long i = start; i < end; i++) {
            int slot = queue.slot(i);
            byte kind = queue.kinds[slot];
            if (stops && kind == UpdateQueue.KIND_ROTATION) {
                carry = reach;
                continue;
            }
            double x = queue.x[slot];
            double y = queue.shownY(slot);
            double z = queue.z[slot];
            if (lx == lx) {
                double length = Math.sqrt((x - lx) * (x - lx) + (y - ly) * (y - ly) + (z - lz) * (z - lz));
                reach = length + spread + carry;
                if (kind == UpdateQueue.KIND_MOVE) {
                    for (int k = 1; k <= samples; k++) {
                        // Two samples: at a quarter and three quarters, each covering a quarter of the segment either
                        // way. One: the middle, covering half of it either way. Together every point from one end to
                        // the other.
                        double t = samples == 2 ? (2 * k - 1) / 4.0D : 0.5D;
                        int o = offset + 4 * n++;
                        out[o] = lx + (x - lx) * t;
                        out[o + 1] = ly + (y - ly) * t;
                        out[o + 2] = lz + (z - lz) * t;
                        out[o + 3] = length / (2.0D * samples) + spread + carry;
                    }
                }
            }
            int o = offset + 4 * n++;
            out[o] = x;
            out[o + 1] = y;
            out[o + 2] = z;
            out[o + 3] = queue.radius(slot);
            lx = x;
            ly = y;
            lz = z;
            spread = 0.0D;
            carry = 0.0D;
        }
        return n;
    }

    /** {@link #points}'s last resort: one ball around the branches and every target of the path. */
    private static int ball(UpdateQueue queue, long start, long end, boolean branches, double cx, double cy, double cz, double spread,
                     double[] out, int offset) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        if (branches) {
            minX = cx - spread;
            minY = cy - spread;
            minZ = cz - spread;
            maxX = cx + spread;
            maxY = cy + spread;
            maxZ = cz + spread;
        }
        for (long i = start; i < end; i++) {
            int slot = queue.slot(i);
            double x = queue.x[slot];
            double y = queue.shownY(slot);
            double z = queue.z[slot];
            double r = queue.radius(slot);
            minX = Math.min(minX, x - r);
            minY = Math.min(minY, y - r);
            minZ = Math.min(minZ, z - r);
            maxX = Math.max(maxX, x + r);
            maxY = Math.max(maxY, y + r);
            maxZ = Math.max(maxZ, z + r);
        }
        double dx = maxX - minX;
        double dy = maxY - minY;
        double dz = maxZ - minZ;
        out[offset] = (minX + maxX) / 2.0D;
        out[offset + 1] = (minY + maxY) / 2.0D;
        out[offset + 2] = (minZ + maxZ) / 2.0D;
        out[offset + 3] = Math.sqrt(dx * dx + dy * dy + dz * dz) / 2.0D;
        return 1;
    }
}
