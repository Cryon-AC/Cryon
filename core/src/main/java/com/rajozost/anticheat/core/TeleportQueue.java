package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.PlayerContext.TeleportAnswerListener;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * Teleports ({@code S08}) of one {@link PlayerContext} the client has not confirmed yet, as the transaction sequence
 * written before each, and the matching of the client's {@code C06} answers to them. A 1.8.8 server's teleports have
 * no id, so an answer is told by its position and rotation; a modern server's have one ({@link #addWithId}), and the
 * position right after its confirmation ({@link #onConfirm}) is the answer, if it is where the teleport put the client.
 */
final class TeleportQueue {

    /** A server that catches up on 1.5 s of ticks can write a setback in each of 30, all before the first answer. */
    private static final int CAPACITY = 64;
    private static final int ROTATIONS = 4;
    private static final int NO_ID = -1;
    /** Of {@link #addWithId}: the motion the teleport leaves is none of the client's axes and not 0 either. */
    static final int UNKNOWN_MOTION = -1;
    /** At most this many teleports before the session, so that invented confirmations cannot hide more ticks. */
    private static final int JOIN_TELEPORTS = 4;
    /** Unanswered teleports to one place that make a lost setback burst ({@link #burstLost}). */
    private static final int BURST = 5;
    private static final int RELATIVE_ROTATION = PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH;

    private final PlayerContext owner;
    private final LatencyTracker latency;
    private final SelfState self;
    private final ContextListeners listeners;

    private final long[] seqs = new long[CAPACITY];
    // The transaction before the last teleport folded into an entry: seqs' own, unless the queue was full.
    private final long[] lastSeqs = new long[CAPACITY];
    private final double[] xs = new double[CAPACITY];
    private final double[] ys = new double[CAPACITY];
    private final double[] zs = new double[CAPACITY];
    // Further identical teleports (same position, no transaction between unless the queue is full) folded into an
    // entry; each gets an answer.
    private final int[] repeats = new int[CAPACITY];
    // The rotations an S08 (and its merged repeats) set: up to ROTATIONS distinct ones, -1 when more or when the
    // repeats' relative flags differ. Flags are the S08's relative rotation bits.
    private final float[] yaws = new float[CAPACITY * ROTATIONS];
    private final float[] pitches = new float[CAPACITY * ROTATIONS];
    private final int[] rotations = new int[CAPACITY];
    private final int[] rotationFlags = new int[CAPACITY];
    /** The S08's relative axes ({@link PlayerContext#RELATIVE_POSITION} bits): xs, ys, zs are added to the client's. */
    private final int[] relative = new int[CAPACITY];
    // The own velocities (S12, S27) written before the entry's first S08 and before its last repeat.
    private final long[] motionsFirst = new long[CAPACITY];
    private final long[] motionsLast = new long[CAPACITY];
    /** With an id: the axes whose motion the teleport leaves alone, or {@link #UNKNOWN_MOTION}. */
    private final int[] keeps = new int[CAPACITY];
    /** The teleport's id, {@link #NO_ID} from a 1.8.8 server. */
    private final int[] ids = new int[CAPACITY];
    private int count;
    /** The first of the head's repeats was answered. */
    private boolean headAnswered;

    /** The head's id was confirmed: the next flying packet is its answer. */
    private boolean confirmed;
    /**
     * A teleport written before the session existed was confirmed (a modern server writes the join's one before the join
     * event): its answer follows as any other. The server numbers each join's teleports 1, 2, 3, ...
     * ({@code ServerGamePacketListenerImpl.awaitingTeleport}), so those are the ids below {@link #firstId}, in order.
     */
    private boolean joinConfirmed;
    private int joinConfirms;
    private int firstId = Integer.MAX_VALUE;
    private long unknownConfirms;

    private long unanswered;
    /** S08s given up without an answer matched to them: where the client was put, and when, is not known. */
    private long lost;
    /** Of {@link #unanswered}: in a lost setback burst ({@link #burstLost}), with skipped transactions. */
    private long unansweredAfterSkip;
    /** A C06 at the first pending teleport's position, in another rotation: a tick, or a wrong answer. */
    private boolean answerDeferred;
    /**
     * The last teleport matched to an answer, until the transaction written after it is answered: its sequence (-1
     * none), position, the answer's rotation and which axes the S08 left alone ({@link #lateAnswer}).
     */
    private long answeredSeq = -1;
    private int answeredFlags;
    private double answeredX;
    private double answeredY;
    private double answeredZ;
    private float answeredYaw;
    private float answeredPitch;
    private long deferredAnswerNanos;
    private float deferredAnswerYaw;
    private float deferredAnswerPitch;
    /**
     * Answers matched since the client last answered the transaction after a teleport: as many of its own may still come,
     * each after a tick that ended at the teleport's place and was taken for it ({@link #maybeAnswer}).
     */
    private int laterAnswers;
    private boolean maybeAnswer;
    /** Answers matched since the last tick, and whether the last two of them came from one place. */
    private int answersInTick;
    private boolean answeredTwice;
    /** Position of the last teleport answer (the server's own position, where the client stood after it). */
    private double answerX;
    private double answerY;
    private double answerZ;
    private long answers;
    /** Axes every S08 answered since the last tick left the motion of (relative ones). */
    private int answerKeeps = PlayerContext.RELATIVE_POSITION;
    /** A teleport answered since the last tick left a motion that is not known. */
    private boolean answerMotionUnknown;
    /** Own velocities written before the S08 answered last, and before the last one absolute on each axis. */
    private long answerMotions;
    private long clearedX;
    private long clearedY;
    private long clearedZ;
    /** Entries ever added and ever removed: the head's serial is {@code removedEntries}. */
    private long addedEntries;
    private long removedEntries;
    /** Serial of the first entry written after the last unprocessed respawn (S07), -1 none; it never merges back. */
    private long respawnEntry = -1;
    private boolean respawnAnswered;

    TeleportQueue(PlayerContext owner, LatencyTracker latency, SelfState self, ContextListeners listeners) {
        this.owner = owner;
        this.latency = latency;
        this.self = self;
        this.listeners = listeners;
    }

    /**
     * A flying packet arrived (before {@code self} saw it): true if it answers a teleport, which then counts in
     * {@link #answers()}. {@code acted}: the client sent an action since the last flying packet, in a tick that
     * certainly ends with one, so this is that one (answers go out at the start of a frame, before its ticks). Not
     * certain for a client that skips idle ticks, nor for a 1.21.2+ one after an answer, which stands for the tick's.
     */
    boolean onFlying(long nanos, boolean hasPos, double x, double y, double z,
                     boolean hasLook, float yaw, float pitch, boolean onGround, boolean acted) {
        maybeAnswer = false;
        if (confirmed || joinConfirmed) {
            return onConfirmedFlying(nanos, hasPos, x, y, z, hasLook, yaw, pitch, onGround);
        }
        boolean teleportAnswer = false;
        // The client answers a processed teleport immediately from the packet handler with a C06 at exactly the
        // teleport position and onGround=false (NetHandlerPlayClient.handlePlayerPosLook). It can only do so after
        // processing the transaction written before the teleport; the one written after it is answered later. 1.7.10
        // echoes the S08's onGround instead, which ViaRewind fills with the last one the client sent.
        // A 1.21.2+ client riding something answers at its seat; ViaVersion 5.13.1+ confirms the target for it with a
        // position packet (onGround false) and drops that answer (Protocols.ridingTeleportConfirmedByTranslator).
        boolean seatConfirmed = hasPos && !hasLook && !onGround && ridingModern();
        boolean answerShape = hasPos && (hasLook || seatConfirmed) && (!onGround || owner.legacyClient());
        boolean atHead = answerShape && count > 0 && ids[0] == NO_ID && latency.ackedSequence() >= seqs[0]
                && headAt(x, y, z);
        // The pending teleport comes first when this C06 is also exactly its answer: at join a plugin's teleport and the
        // join S08 go to the same place within one server tick (no transaction between), the client answers the first
        // and falls in its unloaded chunk before the second arrives; that answer is not a late one to the first.
        if (answerShape && !seatConfirmed && answeredSeq >= 0 && lateAnswer(x, y, z, yaw, pitch)
                && !(atHead && rotationMatches(yaw, pitch))) {
            teleportAnswer = true;
            answeredSeq = -1;
            answerKeeps = 0;
        } else if (atHead && !(acted && self.hasPosition() && self.x() == x && self.y() == y && self.z() == z)) {
            if (!seatConfirmed && !rotationMatches(yaw, pitch)) {
                // A tick may end at the teleport's place by itself, in the client's own rotation, between the frame
                // that processed the transaction before the S08 and the frame that processes the S08: one with no
                // movement and no ground (the first tick after its chunk loads at join), or a jump on the spot, which
                // passes the same heights every time, set back to one of them. The answer follows; judge this one
                // only if none does before the next transaction.
                if (!answerDeferred) {
                    answerDeferred = true;
                    deferredAnswerNanos = nanos;
                    deferredAnswerYaw = yaw;
                    deferredAnswerPitch = pitch;
                }
            } else {
                teleportAnswer = true;
            }
            if (teleportAnswer) {
                answerDeferred = false;
                if (respawnEntry >= 0 && removedEntries >= respawnEntry) {
                    // Written after the respawn: the client handled the S07 first and answers with its new entity.
                    respawnAnswered = true;
                }
                answerRotation(nanos, !seatConfirmed, yaw, pitch);
                answerMotion(relative[0], repeats[0] > 0 ? motionsFirst[0] : motionsLast[0]);
                if (repeats[0] > 0) {
                    repeats[0]--;
                    headAnswered = true;
                } else {
                    // Relative to where the client was: no second answer can be told from a move.
                    answeredSeq = relative[0] != 0 ? -1L : lastSeqs[0];
                    answeredFlags = rotationFlags[0];
                    answeredX = x;
                    answeredY = y;
                    answeredZ = z;
                    answeredYaw = yaw;
                    answeredPitch = pitch;
                    removeFirst();
                }
            }
        }

        if (teleportAnswer) {
            answeredTwice = answersInTick > 0 && answerX == x && answerY == y && answerZ == z;
            answersInTick++;
            answers++;
            answerX = x;
            answerY = y;
            answerZ = z;
            laterAnswers++;
        } else if (answerShape && !seatConfirmed && !acted && laterAnswers > 0 && atAnswered(x, y, z)
                && ((answeredFlags & PlayerContext.RELATIVE_YAW) != 0 || yaw == answeredYaw)
                && ((answeredFlags & PlayerContext.RELATIVE_PITCH) != 0 || pitch == answeredPitch)) {
            maybeAnswer = true;
            laterAnswers--;
        }
        return teleportAnswer;
    }

    /** The flying packet right after a confirmation: the teleport's answer, if it has the shape of one. */
    private boolean onConfirmedFlying(long nanos, boolean hasPos, double x, double y, double z,
                                      boolean hasLook, float yaw, float pitch, boolean onGround) {
        boolean answer = hasPos && hasLook && !onGround;
        if (answer && !joinConfirmed && !ridingModern() && !headAt(x, y, z)) {
            // Confirmed and then somewhere else: a move, which starts where the client was before the teleport.
            answer = false;
        }
        if (joinConfirmed) {
            joinConfirmed = false;
        } else {
            if (answer) {
                if (respawnEntry >= 0 && removedEntries >= respawnEntry) {
                    respawnAnswered = true;
                }
                answerRotation(nanos, true, yaw, pitch);
                if (keeps[0] == UNKNOWN_MOTION) {
                    answerMotionUnknown = true;
                    answerMotion(0, motionsLast[0]);
                } else {
                    answerMotion(keeps[0], motionsLast[0]);
                    answerMotionUnknown &= keeps[0] != 0;
                }
                answersInTick = 0;
            } else {
                unanswered++;
            }
            removeFirst();
        }
        if (answer) {
            answers++;
            answerX = x;
            answerY = y;
            answerZ = z;
        }
        return answer;
    }

    /** The client confirmed the teleport with this id: it handles teleports in order, so earlier ones were skipped. */
    void onConfirm(int id) {
        joinConfirmed = false;
        if (confirmed) {
            // Two confirmations with no position between: the first teleport was never answered.
            unanswered++;
            removeFirst();
        }
        for (int i = 0; i < count; i++) {
            if (ids[i] == id) {
                for (; i > 0; i--) {
                    unanswered++;
                    removeFirst();
                }
                confirmed = true;
                return;
            }
        }
        if (id == joinConfirms + 1 && id < firstId && id <= JOIN_TELEPORTS) {
            joinConfirms++;
            joinConfirmed = true;
        } else {
            // Never sent, or given up on: what follows is an ordinary movement packet, so no tick can hide behind it.
            unknownConfirms++;
        }
    }

    /**
     * Whether a client that handled the first pending S08 answers from here: at its position, a relative axis added to
     * the client's own ({@code handlePlayerPosLook}: {@code d0 += posX}), which is the last reported one or, omitted,
     * within its radius of it.
     */
    private boolean headAt(double x, double y, double z) {
        int rel = relative[0];
        if (rel == 0) {
            return x == xs[0] && z == zs[0] && (y == ys[0] || owner.legacyClient() && y == legacyAnswerY(ys[0]));
        }
        if (!self.hasPosition() || ids[0] != NO_ID && respawnEntry >= 0) {
            // Relative to a new player entity's place, which it has not reported.
            return ((rel & 1) != 0 || x == xs[0]) && ((rel & 2) != 0 || y == ys[0]) && ((rel & 4) != 0 || z == zs[0]);
        }
        double slack = self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS + 1.0E-9D;
        return axisAt(x, xs[0], (rel & 1) != 0, self.baseX(), slack)
                && axisAt(y, ys[0], (rel & 2) != 0, self.baseY(), slack)
                && axisAt(z, zs[0], (rel & 4) != 0, self.baseZ(), slack);
    }

    private static boolean axisAt(double v, double sent, boolean relative, double own, double slack) {
        return relative ? v == sent + own || Math.abs(v - (sent + own)) <= slack : v == sent;
    }

    /** {@code handlePlayerPosLook}: an absolute axis clears the motion, whatever the velocities before it set. */
    private void answerMotion(int rel, long motions) {
        answerKeeps &= rel;
        answerMotions = motions;
        if ((rel & 1) == 0) {
            clearedX = motions;
        }
        if ((rel & 2) == 0) {
            clearedY = motions;
        }
        if ((rel & 4) == 0) {
            clearedZ = motions;
        }
    }

    /** The tick that starts from the answers since the last one has begun: {@link #answerKeeps} starts over. */
    void endTick() {
        answerKeeps = PlayerContext.RELATIVE_POSITION;
        answerMotionUnknown = false;
        answersInTick = 0;
    }

    /**
     * An own transaction was answered: {@code acked} is the new acknowledged sequence; {@code skipped} if that answer
     * skipped older pending transactions (BadPacketsA). Only a lost setback burst ({@link #burstLost}) is set apart then:
     * a client that drops a teleport and a transaction answer with it ignored the teleport.
     */
    void onAcked(long acked, boolean skipped) {
        long before = unanswered;
        boolean burst = skipped && burstLost(acked);
        if (answeredSeq >= 0 && acked > answeredSeq) {
            answeredSeq = -1;
            laterAnswers = 0;
        }
        // A transaction written after a teleport is answered after the teleport answer (TCP keeps the order).
        // If that answer never matched, the client did not answer as vanilla does; stop waiting for it.
        while (count > 0 && acked > lastSeqs[0]) {
            if (answerDeferred) {
                // No answer in the teleport's rotation followed: that C06 was the answer, in the client's own.
                answerRotation(deferredAnswerNanos, true, deferredAnswerYaw, deferredAnswerPitch);
                unanswered += repeats[0];
            } else if (!ridingModern() && (relative[0] == 0 || ids[0] != NO_ID)) {
                unanswered += 1 + repeats[0];
            }
            // A relative one is answered from the client's own position, which a rider does not send.
            // A 1.21.2+ client riding answers at its seat, which only ViaVersion 5.13.1+ turns into the target:
            // with an older translator nothing matches, so such a teleport is not counted as ignored.
            lost++;
            removeFirst();
        }
        if (burst) {
            unansweredAfterSkip += unanswered - before;
        }
    }

    /**
     * True if an answer up to {@code acked} leaves a burst of setbacks unanswered: {@value #BURST} or more teleports, all
     * to the place of the last teleport answer. The client was already told to stand there and took it.
     */
    boolean burstLost(long acked) {
        int left = 0;
        for (int i = 0; i < count && acked > seqs[i]; i++) {
            if (answers == 0 || relative[i] != 0 || xs[i] != answerX || ys[i] != answerY || zs[i] != answerZ) {
                return false;
            }
            left += 1 + repeats[i];
        }
        return left >= BURST;
    }

    /**
     * An {@code S08} written after transaction {@code seq} and after {@code motions} own velocities; the position bits of
     * {@code relativeFlags} mark coordinates added to the client's own.
     */
    void add(long seq, double x, double y, double z, float yaw, float pitch, int relativeFlags, long motions) {
        int last = count - 1;
        int axes = relativeFlags & PlayerContext.RELATIVE_POSITION;
        if (last >= 0 && (lastSeqs[last] == seq || count == CAPACITY) && respawnEntry != addedEntries
                && relative[last] == axes && xs[last] == x && ys[last] == y && zs[last] == z) {
            // A plugin that keeps setting the player back can send dozens in one burst (a player stuck in a block);
            // the client answers every one, and none of those answers may count as a tick. Spigot does so by itself, over
            // many transactions: it repeats a teleport for each packet that reaches it 20 ticks later still unanswered,
            // so a client on a slow line owes more answers than the queue holds entries.
            repeats[last]++;
            motionsLast[last] = motions;
            lastSeqs[last] = seq;
            addRotation(last, yaw, pitch, relativeFlags);
            return;
        }
        if (count == CAPACITY) {
            lost++;
            removeFirst();
        }
        ids[count] = NO_ID;
        repeats[count] = 0;
        relative[count] = axes;
        motionsFirst[count] = motions;
        motionsLast[count] = motions;
        rotations[count] = 0;
        rotationFlags[count] = relativeFlags & RELATIVE_ROTATION;
        addRotation(count, yaw, pitch, relativeFlags);
        seqs[count] = seq;
        lastSeqs[count] = seq;
        xs[count] = x;
        ys[count] = y;
        zs[count] = z;
        count++;
        addedEntries++;
    }

    /**
     * A modern server's teleport, written after transaction {@code seq}: {@code axes} mark coordinates added to the
     * client's own, {@code motionAxes} the ones whose motion it keeps ({@link #UNKNOWN_MOTION}: none, and it is not 0).
     * Its rotation is not judged yet: what the client answers with depends on its release.
     */
    void addWithId(long seq, int id, double x, double y, double z, int axes, int motionAxes, long motions) {
        if (count == CAPACITY) {
            removeFirst();
        }
        if (firstId == Integer.MAX_VALUE) {
            firstId = id;
        }
        ids[count] = id;
        xs[count] = x;
        ys[count] = y;
        zs[count] = z;
        relative[count] = axes;
        keeps[count] = motionAxes;
        motionsFirst[count] = motions;
        motionsLast[count] = motions;
        repeats[count] = 0;
        rotations[count] = -1;
        rotationFlags[count] = 0;
        seqs[count] = seq;
        lastSeqs[count] = seq;
        count++;
        addedEntries++;
    }

    /** A respawn ({@code S07}) was written: the next S08 is the first the client answers with its new player entity. */
    void markRespawn() {
        respawnEntry = addedEntries;
        respawnAnswered = false;
    }

    /** True once since the last call: an S08 written after the marked respawn was answered (see {@link #onFlying}). */
    boolean takeRespawnAnswer() {
        boolean answered = respawnAnswered;
        respawnAnswered = false;
        return answered;
    }

    /** The client certainly processed the marked respawn. */
    void respawnProcessed() {
        respawnEntry = -1;
        respawnAnswered = false;
    }

    private void removeFirst() {
        answerDeferred = false;
        headAnswered = false;
        confirmed = false;
        removedEntries++;
        System.arraycopy(seqs, 1, seqs, 0, count - 1);
        System.arraycopy(lastSeqs, 1, lastSeqs, 0, count - 1);
        System.arraycopy(xs, 1, xs, 0, count - 1);
        System.arraycopy(ys, 1, ys, 0, count - 1);
        System.arraycopy(zs, 1, zs, 0, count - 1);
        System.arraycopy(ids, 1, ids, 0, count - 1);
        System.arraycopy(keeps, 1, keeps, 0, count - 1);
        System.arraycopy(repeats, 1, repeats, 0, count - 1);
        System.arraycopy(relative, 1, relative, 0, count - 1);
        System.arraycopy(motionsFirst, 1, motionsFirst, 0, count - 1);
        System.arraycopy(motionsLast, 1, motionsLast, 0, count - 1);
        System.arraycopy(rotations, 1, rotations, 0, count - 1);
        System.arraycopy(rotationFlags, 1, rotationFlags, 0, count - 1);
        System.arraycopy(yaws, ROTATIONS, yaws, 0, (count - 1) * ROTATIONS);
        System.arraycopy(pitches, ROTATIONS, pitches, 0, (count - 1) * ROTATIONS);
        count--;
    }

    /**
     * The feet y a 1.7 client answers a teleport to {@code y} with: ViaRewind writes the eye height {@code y + 1.62F},
     * and 1.7.10's {@code Entity.setPosition} puts the box at {@code posY - yOffset (1.62F) + ySize (0)}. Not always
     * {@code y} to the bit.
     */
    static double legacyAnswerY(double y) {
        return y + (double) 1.62F - (double) 1.62F + 0.0D;
    }

    /**
     * Records the rotation the client will answer this S08 with: 1.8.9's {@code Entity.setPositionAndRotation} stores
     * {@code yaw % 360} and {@code pitch % 360} and the C06 sends those; 1.7.10's C06 sends the S08's own values
     * (absolute axes; a relative axis adds the client's own rotation, which the server cannot know to the bit).
     */
    private void addRotation(int index, float yaw, float pitch, int relativeFlags) {
        int protocol = owner.protocol();
        int n = rotations[index];
        if (n < 0) {
            return;
        }
        if ((relativeFlags & RELATIVE_ROTATION) != rotationFlags[index]) {
            rotations[index] = -1;
            return;
        }
        // Per release (Protocols.teleportYaw/teleportPitch): 1.8.9 % 360, 1.9-1.19.2 also clamps the pitch, 1.19.3+
        // keeps the values as sent, 1.21.2+ clamps the pitch again; 1.7.10 answers with the S08's own.
        float y = Protocols.teleportYaw(protocol, yaw);
        float p = Protocols.teleportPitch(protocol, pitch);
        int base = index * ROTATIONS;
        for (int i = 0; i < n; i++) {
            if (yaws[base + i] == y && pitches[base + i] == p) {
                return;
            }
        }
        if (n == ROTATIONS) {
            rotations[index] = -1;
            return;
        }
        yaws[base + n] = y;
        pitches[base + n] = p;
        rotations[index] = n + 1;
    }

    /**
     * A C06 at the last answered teleport's position, in its rotation, after the client moved away from it or in the
     * rotation its last tick reported (a tick sends one only when it turned since), before the transaction written
     * after that teleport: the real answer to it, late. The C06 matched before was the client's
     * first tick after the answer to an earlier teleport to the same place (the S08 zeroed the motion, so that tick
     * does not move, and the handler's C06 left lastReportedPos behind, so it is sent; replay #26 on mc-test). An axis
     * the S08 leaves alone (a setback) keeps what the client last reported, however it turned since that tick.
     */
    private boolean lateAnswer(double x, double y, double z, float yaw, float pitch) {
        return atAnswered(x, y, z)
                && yaw == ((answeredFlags & PlayerContext.RELATIVE_YAW) != 0 ? self.yaw() : answeredYaw)
                && pitch == ((answeredFlags & PlayerContext.RELATIVE_PITCH) != 0 ? self.pitch() : answeredPitch)
                && self.hasPosition() && (self.x() != x || self.y() != y || self.z() != z
                || self.reported(yaw, pitch));
    }

    /** At the last answered teleport's place, before the transaction written after that teleport. */
    private boolean atAnswered(double x, double y, double z) {
        return answeredSeq >= 0 && latency.ackedSequence() <= answeredSeq
                && x == answeredX && y == answeredY && z == answeredZ;
    }

    /** True if the first pending teleport cannot be judged by rotation, or this rotation is one it set. */
    private boolean rotationMatches(float yaw, float pitch) {
        int n = rotations[0];
        int flags = rotationFlags[0];
        boolean matched = n <= 0 || flags == RELATIVE_ROTATION;
        for (int i = 0; i < n && !matched; i++) {
            matched = ((flags & PlayerContext.RELATIVE_YAW) != 0 || yaws[i] == yaw)
                    && ((flags & PlayerContext.RELATIVE_PITCH) != 0 || pitches[i] == pitch);
        }
        return matched;
    }

    /**
     * The first pending teleport is answered with this rotation: tells the listeners whether it is one it set. An answer
     * without a rotation ({@code hasLook} false: the translator's confirmation for a riding 1.21.2+ client) is not judged.
     */
    private void answerRotation(long nanos, boolean hasLook, float yaw, float pitch) {
        if (listeners.teleportAnswer.isEmpty()) {
            return;
        }
        int n = rotations[0];
        int flags = rotationFlags[0];
        boolean judged = hasLook && n > 0 && flags != RELATIVE_ROTATION;
        boolean matched = rotationMatches(yaw, pitch);
        float expectedYaw = n > 0 ? yaws[0] : Float.NaN;
        float expectedPitch = n > 0 ? pitches[0] : Float.NaN;
        for (TeleportAnswerListener listener : listeners.teleportAnswer) {
            try {
                listener.onTeleportAnswer(owner, nanos, judged, matched, yaw, pitch, expectedYaw, expectedPitch, flags);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    int pending() {
        return count;
    }

    /** A 1.21.2+ client that may be riding: it does not take a teleport and answers at its seat. */
    private boolean ridingModern() {
        return Protocols.ridingTeleportConfirmedByTranslator(owner.protocol()) && owner.selfPossiblyRiding();
    }

    /** The own transaction written before the oldest pending teleport, -1 when none is pending. */
    long oldestSeq() {
        return count > 0 ? seqs[0] : -1L;
    }

    long unanswered() {
        return unanswered;
    }

    long unknownConfirms() {
        return unknownConfirms;
    }

    long unansweredAfterSkip() {
        return unansweredAfterSkip;
    }

    long answers() {
        return answers;
    }

    int answerKeeps() {
        return answerKeeps;
    }

    boolean answerMotionUnknown() {
        return answerMotionUnknown;
    }

    /** Whether the last flying packet, a tick's, may have been the answer to the last teleport instead. */
    boolean maybeAnswer() {
        return maybeAnswer;
    }

    /**
     * Whether the last answer may have been a tick that ended at the teleport's place, before the answer
     * ({@link MovementPredictor.Tick#resetDoubt}).
     */
    int answerDoubt() {
        return answersInTick == 0 ? MovementPredictor.ANSWER_SURE
                : answeredTwice ? MovementPredictor.ANSWER_OR_NEXT_TICK : MovementPredictor.ANSWER_OR_TICK;
    }

    long answerMotions() {
        return answerMotions;
    }

    long clearedX() {
        return clearedX;
    }

    long clearedY() {
        return clearedY;
    }

    long clearedZ() {
        return clearedZ;
    }

    /** Own velocities written before the first S08 not answered yet (none: {@link Long#MAX_VALUE}). */
    long pendingMotions() {
        return count == 0 ? Long.MAX_VALUE : headAnswered ? motionsLast[0] : motionsFirst[0];
    }

    long lost() {
        return lost;
    }

    double answerX() {
        return answerX;
    }

    double answerY() {
        return answerY;
    }

    double answerZ() {
        return answerZ;
    }
}
