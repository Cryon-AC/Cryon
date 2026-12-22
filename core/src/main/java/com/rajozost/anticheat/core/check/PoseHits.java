package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.latency.SyncedValue;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.tracking.PickTarget;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * Hits on a modern server that the eye of the player's keys, where its last packet left it, does not explain. Three
 * things its packets do not tell may: it lay or crouched because it had no room to stand, it swam, or its own client had
 * put it back to where it stood when it broke or placed a block that the server refused. The blocks tell, so such a hit
 * waits here until the main thread has looked at them as the client saw them ({@link BlockView#pose},
 * {@link BlockView#putBack}), at most a tick, and is then measured again from every eye that is left.
 *
 * <p>One writer (the network thread: {@link #add}, {@link #take}) and one answering thread ({@link #answer}); a slot is
 * the main thread's while it is {@link #ASKED}, and the state's volatile writes hand its values over. No allocation
 * once the target's boxes have found room.
 */
final class PoseHits {

    /** Hits waiting at once; one more is judged as measured. */
    static final int SIZE = 16;
    private static final int FREE = 0;
    private static final int ASKED = 1;
    private static final int ANSWERED = 2;
    /** Positions that {@link BlockView#putBack} may give. */
    private static final int BACKS = 8;

    private static final class Slot {
        final AttackResult hit = new AttackResult();
        final Boxes target = new Boxes();
        final double[] scales = new double[SyncedValue.MAX_VALUES];
        int scaleCount;
        /** The most its box may be scaled by. */
        double scale;
        /** The server says that it is in a pose with the low eye. */
        boolean low;
        /** The tick before the attack. */
        long lastAcked;
        long lastNanos;
        // The answer.
        int pose;
        final double[] backs = new double[3 * BACKS];
        int backCount;
    }

    /** The boxes the client may have shown the target with, as {@code AttackGeometry} measured them. */
    private static final class Boxes implements PickTarget {
        /** Of each: min x, y, z, max x, y, z and radius. */
        private double[] boxes = new double[7];
        private int count;
        private boolean lowResolution;
        private final Aabb box = new Aabb();

        void copyFrom(PickTarget target) {
            count = target.branchCount();
            lowResolution = target.lowResolution();
            if (boxes.length < 7 * count) {
                boxes = new double[7 * count];
            }
            for (int i = 0; i < count; i++) {
                target.branchBox(i, box);
                int b = 7 * i;
                boxes[b] = box.minX;
                boxes[b + 1] = box.minY;
                boxes[b + 2] = box.minZ;
                boxes[b + 3] = box.maxX;
                boxes[b + 4] = box.maxY;
                boxes[b + 5] = box.maxZ;
                boxes[b + 6] = target.branchRadius(i);
            }
        }

        @Override
        public int branchCount() {
            return count;
        }

        @Override
        public Aabb branchBox(int index, Aabb out) {
            int b = 7 * index;
            return out.set(boxes[b], boxes[b + 1], boxes[b + 2], boxes[b + 3], boxes[b + 4], boxes[b + 5]);
        }

        @Override
        public double branchRadius(int index) {
            return boxes[7 * index + 6];
        }

        @Override
        public boolean lowResolution() {
            return lowResolution;
        }
    }

    private final Slot[] slots = new Slot[SIZE];
    private final AtomicIntegerArray states = new AtomicIntegerArray(SIZE);
    private final AtomicInteger asked = new AtomicInteger();
    private int first;
    private int count;
    private final AttackGeometry geometry = new AttackGeometry();
    private final AttackResult again = new AttackResult();

    PoseHits(PlayerContext player) {
        geometry.setVersion(player.protocol(), !player.skipsTicks());
        if (player.serverProtocol() != Protocols.V1_8) {
            geometry.nativeItems();
        }
        // Room to stand is not what its keys say: every upright eye it may have.
        geometry.setOtherEyes(true, true);
        for (int i = 0; i < SIZE; i++) {
            slots[i] = new Slot();
        }
    }

    /**
     * Whether the hit's evidence rests on the pose or the place of its player: it fails, or only the swimming eye that
     * every sprinter may have explains it.
     */
    static boolean doubtful(PlayerContext player, AttackResult hit) {
        if (hit.spectatorPossible) {
            return false;
        }
        if (hit.status == AttackResult.Status.DEGRADED || hit.status == AttackResult.Status.UNAIMED) {
            return hit.minPointDistance > hit.reachLimit;
        }
        return hit.status == AttackResult.Status.OK && (hit.minRayDistance > hit.reachLimit
                || hit.swimEye && !player.modernSelf().lowPosePossible(player.latency().sentSequence()));
    }

    /**
     * Network thread, while {@code hit} is delivered: keeps it and what it was measured on. {@code lastAcked} and
     * {@code lastNanos}: the client's last tick before it. False when {@link #SIZE} already wait.
     */
    boolean add(PlayerContext player, AttackResult hit, PickTarget target, long lastAcked, long lastNanos) {
        if (count == SIZE) {
            return false;
        }
        int i = (first + count++) % SIZE;
        Slot s = slots[i];
        ModernSelf self = player.modernSelf();
        s.hit.copyFrom(hit);
        s.target.copyFrom(target);
        s.scaleCount = self.scale().values(s.scales);
        s.scale = self.scale().high();
        s.low = self.lowPosePossible(player.latency().sentSequence());
        s.lastAcked = lastAcked;
        s.lastNanos = lastNanos;
        states.set(i, ASKED);
        asked.incrementAndGet();
        return true;
    }

    /** Any thread: whether some hit waits for {@link #answer}. */
    boolean waiting() {
        return asked.get() > 0;
    }

    /** Main thread: answers every waiting hit. */
    void answer(BlockView blocks) {
        for (int i = 0; i < SIZE; i++) {
            if (states.get(i) != ASKED) {
                continue;
            }
            Slot s = slots[i];
            AttackResult hit = s.hit;
            s.pose = BlockView.LYING;
            s.backCount = 0;
            try {
                blocks.asOf(hit.ackedSequenceAtArrival, hit.arrivalNanos);
                s.pose = blocks.pose(hit.eyeX, hit.eyeY - hit.eyeSlack, hit.eyeZ, s.scale,
                        hit.eyeLow < hit.eyeLowUpright, hit.ackedSequenceAtArrival, s.lastAcked, s.lastNanos);
                s.backCount = blocks.putBack(s.lastAcked, s.backs);
            } finally {
                asked.decrementAndGet();
                states.set(i, ANSWERED);
            }
        }
    }

    /**
     * Network thread: the oldest hit once it is answered, measured from every eye its player may have had, or null.
     * One of a target known only by a box round all its positions is {@link AttackResult.Status#NO_ATTACKER_STATE}
     * unless the eye is certain. Valid until the next {@link #add}.
     */
    AttackResult take() {
        if (count == 0 || states.get(first) != ANSWERED) {
            return null;
        }
        Slot s = slots[first];
        states.set(first, FREE);
        first = (first + 1) % SIZE;
        count--;
        measure(s);
        return s.hit;
    }

    private void measure(Slot s) {
        AttackResult hit = s.hit;
        boolean sure = s.pose == BlockView.UPRIGHT && s.backCount == 0;
        if (hit.status != AttackResult.Status.OK) {
            if (!sure) {
                hit.status = AttackResult.Status.NO_ATTACKER_STATE;
            }
            return;
        }
        if (!s.low) {
            hit.standUp();
        }
        if (sure) {
            return;
        }
        geometry.setScale(s.scales, s.scaleCount);
        geometry.setSpan(hit.oneLook);
        geometry.setPose(s.low || s.pose == BlockView.LYING, false);
        measure(s, hit.eyeX, hit.eyeY, hit.eyeZ, hit.eyeSlack == 0.0D);
        for (int b = 0; b < 3 * s.backCount; b += 3) {
            measure(s, s.backs[b], s.backs[b + 1], s.backs[b + 2], false);
        }
        if (hit.minRayDistance <= hit.reachLimit) {
            // No eye of these was tried on the fresh view.
            hit.freshAsShown();
        }
    }

    private void measure(Slot s, double x, double y, double z, boolean exact) {
        AttackResult hit = s.hit;
        geometry.evaluate(x, y, z, exact, false, false, hit.prevYaw, hit.prevPitch, hit.curYaw, hit.curPitch,
                hit.tickYaw, hit.tickPitch, s.target, geometry.border(), hit.reachLimit, again);
        hit.alsoFrom(again);
    }
}
