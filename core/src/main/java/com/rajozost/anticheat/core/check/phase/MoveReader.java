package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.latency.SyncedValue;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.PutBacks;

/** Network thread: which of the client's positions are moves, and what the main thread must know of them. */
final class MoveReader {
    /** Longer than a client leaves out its position (20 ticks), with some of its lag. */
    static final long HIDES_NANOS = 2_000_000_000L;

    private final MoveQueue queue;
    private long lastTeleportAnswers;
    private boolean resetSent = true;
    private boolean prevExact;
    /** The last flying packet's on-ground, or true when not known (a teleport answer always says false). */
    private boolean groundBefore = true;
    private double lastX;
    private double lastY;
    private double lastZ;
    /** The last position sent as a move (NaN before the first), which a teleport answer does not change. */
    private double sentX = Double.NaN;
    private double sentY;
    private double sentZ;
    /** The transaction answered, and the time, at the last flying packet with a position ({@link #answeredBefore}). */
    private volatile long sentAcked;
    private volatile long sentNanos;
    /** A teleport answered since then, and a position left out since that. */
    private boolean answered;
    private boolean leftOut;
    /** The client's scale and step height in the last tick. */
    private float scale = 1.0F;
    private float step = 0.6F;

    MoveReader(MoveQueue queue) {
        this.queue = queue;
    }

    /**
     * Main thread: what the client had answered at the last position it sent, {@code Long.MAX_VALUE} if that is longer ago
     * than a client leaves out positions.
     */
    long answeredBefore(long now) {
        return now - sentNanos > HIDES_NANOS ? Long.MAX_VALUE : sentAcked;
    }

    void onClientTick(PlayerContext player, long nanos) {
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        boolean teleported = player.teleportAnswers() != lastTeleportAnswers;
        lastTeleportAnswers = player.teleportAnswers();
        boolean steady = self.hasPosition() && player.selfEntityId() != -1 && player.pendingTeleports() == 0
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !player.riding().possiblyRiding(player.selfEntityId(), acked)
                && !player.possiblyDead(acked) && sameBody(player.modernSelf());
        boolean step = groundBefore || self.onGround();
        groundBefore = !steady || teleported || self.onGround();
        boolean exact = self.positionExact();
        if (!steady) {
            if (!resetSent) {
                push(0, 0, 0, acked, nanos, SentMove.RESET);
                resetSent = true;
            }
            prevExact = false;
            sent(self, exact, acked, nanos);
            return;
        }
        if (teleported) {
            answered = true;
            leftOut = false;
            // The teleport answer is the server's own position: the new reference, and this tick moved from there.
            boolean moved = player.teleportAnswerKeeps() != 0 && movedTo(player);
            lastX = player.teleportAnswerX();
            lastY = player.teleportAnswerY();
            lastZ = player.teleportAnswerZ();
            push(lastX, lastY, lastZ, acked, nanos, SentMove.START | SentMove.ANSWER
                    | (moved ? SentMove.RELATIVE : 0));
            resetSent = false;
            prevExact = true;
        }
        PutBacks back = teleported || resetSent ? null : player.putBack();
        if (!exact) {
            prevExact = false;
            leftOut |= answered;
            return;
        }
        double x = self.x();
        double y = self.y();
        double z = self.z();
        if (resetSent) {
            // No reference (first position, or after riding, death or spectator): this one becomes it.
            push(x, y, z, acked, nanos, SentMove.START);
            resetSent = false;
        } else if (x != lastX || y != lastY || z != lastZ) {
            // A client that skips idle ticks may have run some since its last packet: each stayed within the move
            // threshold of the last position sent, as a left-out one does.
            int flags = (prevExact && player.spans().maySkipBeforeTick() == 0 ? SentMove.CONSECUTIVE
                    : SentMove.AFTER_OMITTED) | (step ? SentMove.STEP : 0);
            if (back != null) {
                push(x, y, z, acked, nanos, flags | SentMove.BACK, back.x(), back.y(), back.z());
            } else if (leftOut && !Double.isNaN(sentX)) {
                push(x, y, z, acked, nanos, flags | SentMove.SENT, sentX, sentY, sentZ);
            } else {
                push(x, y, z, acked, nanos, flags);
            }
        }
        sent(self, true, acked, nanos);
        lastX = x;
        lastY = y;
        lastZ = z;
        prevExact = true;
    }

    /** The teleport moved the client farther than it can have moved itself without telling. */
    private boolean movedTo(PlayerContext player) {
        double dx = player.teleportAnswerX() - lastX;
        double dy = player.teleportAnswerY() - lastY;
        double dz = player.teleportAnswerZ() - lastZ;
        double far = 2.0D * SelfState.OMITTED_POSITION_RADIUS;
        return dx * dx + dy * dy + dz * dz > far * far;
    }

    /** A flying packet of the client's own, with a position if {@code exact}. */
    private void sent(SelfState self, boolean exact, long acked, long nanos) {
        if (exact) {
            sentAcked = acked;
            sentNanos = nanos;
            sentX = self.x();
            sentY = self.y();
            sentZ = self.z();
            answered = false;
            leftOut = false;
        }
    }

    /**
     * False in the ticks around a new scale or step height, in which the box grows, also into a block, without a move;
     * and in a bed or dead, when it is smaller than any pose's.
     */
    private boolean sameBody(ModernSelf self) {
        if (self == null) {
            return true;
        }
        SyncedValue scales = self.scale();
        SyncedValue steps = self.stepHeight();
        float s = (float) scales.applied();
        float h = (float) steps.applied();
        boolean same = !self.tinyPossible() && s == scale && h == step && s == (float) scales.latest()
                && h == (float) steps.latest();
        scale = s;
        step = h;
        return same;
    }

    private void push(double x, double y, double z, long acked, long nanos, int flags) {
        push(x, y, z, acked, nanos, flags, 0.0D, 0.0D, 0.0D);
    }

    private void push(double x, double y, double z, long acked, long nanos, int flags, double backX, double backY,
                      double backZ) {
        queue.push(x, y, z, acked, nanos, sentAcked, sentNanos, flags, backX, backY, backZ, scale, step);
    }
}
