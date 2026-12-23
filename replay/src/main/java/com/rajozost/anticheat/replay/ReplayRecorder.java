package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.ArrayDeque;

/**
 * Auto-replay: records one connection's events into a bounded rolling buffer, and on {@link #trigger} keeps recording
 * for a while and hands out a complete {@link TraceFormat} trace covering the time before and after the trigger.
 * Not thread-safe: every call on the connection's network thread, in front of the player's context (so a violation
 * raised by an event sees that event already recorded).
 *
 * <h2>Segments</h2>
 * The buffer is {@link #SEGMENTS} segments of {@code segmentNanos} each, written in turn. Every segment starts with a
 * keyframe: the synthetic records a trace started mid-session needs (own position and look, held slot, own entity,
 * own effects, abilities and movement speed, riding, the players the client sees, camera, game mode; the same as
 * {@code /ac trace} writes). A replay is the oldest kept segment whole, then the records of the newer ones without
 * their keyframes, so it replays exactly as one trace started at that segment. The window before a trigger is
 * therefore between {@code (SEGMENTS - 1) * segmentNanos} and {@code SEGMENTS * segmentNanos}.
 *
 * <h2>Bounds</h2>
 * A segment that grows past {@code maxSegmentBytes} is started over early (one more segment boundary, so the window
 * shrinks instead of the memory growing). While capturing, segments are not rotated; the capture ends after
 * {@code afterNanos} or when it holds {@code SEGMENTS * maxSegmentBytes}. The buffers' chunks
 * ({@link ChunkBytes}) are reused: after warm-up recording allocates nothing (the {@code S20} movement speed record, sent rarely, copies its arrays).
 */
public final class ReplayRecorder extends TraceRecords {

    /** A finished replay: the complete trace bytes, and when it was triggered and by what. */
    public static final class Capture {
        public final byte[] trace;
        public final String label;
        public final long triggerNanos;
        public final long beforeNanos;
        public final long afterNanos;

        Capture(byte[] trace, String label, long triggerNanos, long beforeNanos, long afterNanos) {
            this.trace = trace;
            this.label = label;
            this.triggerNanos = triggerNanos;
            this.beforeNanos = beforeNanos;
            this.afterNanos = afterNanos;
        }
    }

    /** Receives finished replays (network thread; must not block). */
    public interface Output {
        void accept(Capture capture);
    }

    public static final int SEGMENTS = 3;
    private static final int MAX_LABEL = 64;

    private final class Segment {
        final ChunkBytes bytes;
        /** The keyframe's records. */
        final TraceWriter writer;
        /** The events' records: each may end the capture. */
        final TraceRecord record;
        int keyframeEnd;
        long startNanos;
        boolean used;

        Segment(ArrayDeque<byte[]> pool) {
            bytes = new ChunkBytes(pool);
            writer = TraceWriter.body(bytes);
            record = new TraceRecord(new DataOutputStream(bytes)) {
                @Override
                void end() {
                    ReplayRecorder.this.end(eventNanos);
                }
            };
        }
    }

    private final PlayerContext context;
    private final Output output;
    /** First word of the header comment ({@code auto-replay}, {@code report}). */
    private final String kind;
    private final long segmentNanos;
    private final long afterNanos;
    private volatile long cooldownNanos;
    private final int maxSegmentBytes;
    private final Segment[] ring = new Segment[SEGMENTS];
    private int current = -1;
    /** When the event being recorded came. */
    private long eventNanos;
    private volatile boolean capturing;
    private long captureStart;
    private long captureUntil;
    private volatile long cooldownUntil;
    private boolean cooldownSet;
    private final StringBuilder label = new StringBuilder();
    private volatile String lastTrigger;
    private volatile boolean blocksReset;
    /** Takes the events once the recorder is closed; null until then. */
    private TraceRecord closed;
    private final Keyframe keyframe;

    /** Records a segment's keyframe needs from outside the context (the platform's chunk columns). */
    public interface KeyframeExtra {
        /** Netty thread; allocates nothing. */
        void write(ConnectionEvents w, long nanos);
    }

    /** Written into every keyframe from now on, after the context's own records. */
    public void keyframeExtra(KeyframeExtra extra) {
        keyframe.extra = extra;
    }

    /**
     * @param segmentNanos   length of one segment (the window before a trigger is 2-3 of them)
     * @param afterNanos     how long recording goes on after a trigger
     * @param cooldownNanos  no new trigger this long after a capture ended
     * @param maxSegmentBytes a segment is started over early when it grows past this
     */
    public ReplayRecorder(PlayerContext context, Output output, long segmentNanos, long afterNanos,
                          long cooldownNanos, int maxSegmentBytes) {
        this(context, output, "auto-replay", segmentNanos, afterNanos, cooldownNanos, maxSegmentBytes);
    }

    /** As above, with {@code kind} as the first word of the trace's header comment. */
    public ReplayRecorder(PlayerContext context, Output output, String kind, long segmentNanos, long afterNanos,
                          long cooldownNanos, int maxSegmentBytes) {
        this.context = context;
        this.keyframe = new Keyframe(context);
        this.kind = kind;
        this.output = output;
        this.segmentNanos = Math.max(1L, segmentNanos);
        this.afterNanos = Math.max(0L, afterNanos);
        this.cooldownNanos = Math.max(0L, cooldownNanos);
        this.maxSegmentBytes = Math.max(4096, maxSegmentBytes);
        ArrayDeque<byte[]> pool = new ArrayDeque<>();
        for (int i = 0; i < SEGMENTS; i++) {
            ring[i] = new Segment(pool);
        }
    }

    /**
     * Network thread: the cooldown after a capture (test mode switches it without a new buffer); a running cooldown
     * longer than the new one ends now.
     */
    public void setCooldown(long cooldown, long nanos) {
        cooldownNanos = Math.max(0L, cooldown);
        if (cooldownSet && cooldownUntil - nanos > cooldownNanos) {
            cooldownSet = false;
        }
    }

    /** Any thread: a capture is running (a trigger now only adds its label). */
    public boolean capturing() {
        return capturing;
    }

    /** Any thread: what the last {@link #trigger} named (lets callers skip posting the same check again). */
    public String lastTrigger() {
        return lastTrigger;
    }

    /** Any thread: a new trigger would be ignored (capture running or cooldown). */
    public boolean busy(long nanos) {
        return capturing || cooldownSet && nanos - cooldownUntil < 0;
    }

    /**
     * Any thread: true (once) after a new segment started, so the block sampler writes the whole surroundings again
     * ({@code traceBlock} holds only new or changed cells).
     */
    public boolean takeBlocksReset() {
        if (!blocksReset) {
            return false;
        }
        blocksReset = false;
        return true;
    }

    /**
     * Starts a capture, or adds {@code what} to the running one. Returns false if ignored (cooldown, closed or nothing
     * recorded yet).
     */
    public boolean trigger(long nanos, String what) {
        if (closed != null || current < 0) {
            return false;
        }
        lastTrigger = what;
        if (capturing) {
            addLabel(what);
            return true;
        }
        if (cooldownSet && nanos - cooldownUntil < 0) {
            return false;
        }
        capturing = true;
        captureStart = nanos;
        captureUntil = nanos + afterNanos;
        label.setLength(0);
        addLabel(what);
        return true;
    }

    /**
     * Network thread: hands out what the buffer holds now as a finished capture (no time after), then starts over.
     * For {@code /cryon report}: the window is the last 2-3 segments. False if closed, nothing recorded yet, or a
     * capture is running.
     */
    public boolean snapshot(long nanos, String what) {
        if (closed != null || current < 0 || capturing) {
            return false;
        }
        lastTrigger = what;
        capturing = true;
        captureStart = nanos;
        captureUntil = nanos;
        label.setLength(0);
        addLabel(what);
        finish(nanos);
        return true;
    }

    private void addLabel(String what) {
        if (what == null || what.isEmpty()) {
            return;
        }
        for (int at = 0; (at = label.indexOf(what, at)) >= 0; at++) {
            boolean startOk = at == 0 || label.charAt(at - 1) == ',';
            int end = at + what.length();
            if (startOk && (end == label.length() || label.charAt(end) == ',')) {
                return;
            }
        }
        if (label.length() + what.length() + 1 > MAX_LABEL) {
            return;
        }
        if (label.length() > 0) {
            label.append(',');
        }
        label.append(what);
    }

    /** Network thread, from a timer: ends a capture whose time is up although no event came (player idle). */
    public void poll(long nanos) {
        if (capturing && nanos - captureUntil >= 0) {
            finish(nanos);
        }
    }

    /** Network thread, when the connection ends: hands out a running capture as it is and stops recording. */
    public void close(long nanos) {
        if (capturing) {
            finish(nanos);
        }
        closed = new TraceRecord(new DataOutputStream(new OutputStream() {
            @Override
            public void write(int b) {
            }

            @Override
            public void write(byte[] b, int off, int len) {
            }
        }));
    }

    /** Every event starts here: in a new segment when the current one is full. */
    @Override
    TraceRecord record(byte type, long nanos) {
        if (closed != null) {
            return closed;
        }
        eventNanos = nanos;
        if (current < 0) {
            rotate(nanos);
        } else if (!capturing) {
            Segment s = ring[current];
            if (nanos - s.startNanos >= segmentNanos || s.bytes.size() > maxSegmentBytes) {
                rotate(nanos);
            }
        }
        return ring[current].record.start(type, nanos);
    }

    private void end(long nanos) {
        if (capturing && (nanos - captureUntil >= 0 || capturedBytes() > (long) SEGMENTS * maxSegmentBytes)) {
            finish(nanos);
        }
    }

    private long capturedBytes() {
        long n = 0;
        for (Segment s : ring) {
            if (s.used) {
                n += s.bytes.size();
            }
        }
        return n;
    }

    private void rotate(long nanos) {
        current = (current + 1) % SEGMENTS;
        Segment s = ring[current];
        s.bytes.reset();
        s.used = true;
        s.startNanos = nanos;
        keyframe.write(s.writer, nanos);
        s.keyframeEnd = s.bytes.size();
        blocksReset = true;
    }

    private void finish(long nanos) {
        capturing = false;
        cooldownUntil = nanos + cooldownNanos;
        cooldownSet = true;
        // Oldest used segment first: the one after the current, going round.
        int first = -1;
        int total = 0;
        for (int k = 1; k <= SEGMENTS; k++) {
            int i = (current + k) % SEGMENTS;
            Segment s = ring[i];
            if (!s.used) {
                continue;
            }
            if (first < 0) {
                first = i;
                total += s.bytes.size();
            } else {
                total += s.bytes.size() - s.keyframeEnd;
            }
        }
        byte[] head = header();
        byte[] trace = new byte[head.length + total + 1];
        System.arraycopy(head, 0, trace, 0, head.length);
        int at = head.length;
        long startNanos = 0;
        for (int k = 1; k <= SEGMENTS; k++) {
            int i = (current + k) % SEGMENTS;
            Segment s = ring[i];
            if (!s.used) {
                continue;
            }
            int from = i == first ? 0 : s.keyframeEnd;
            if (i == first) {
                startNanos = s.startNanos;
            }
            s.bytes.copyTo(from, trace, at);
            at += s.bytes.size() - from;
        }
        trace[at] = TraceFormat.TYPE_END;
        String what = label.toString();
        // Start over: the next event begins a fresh segment with a keyframe.
        for (Segment s : ring) {
            s.used = false;
            s.bytes.reset();
        }
        current = -1;
        output.accept(new Capture(trace, what, captureStart, captureStart - startNanos, nanos - captureStart));
    }

    private byte[] header() {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream(128);
            DataOutputStream out = new DataOutputStream(b);
            TraceWriter.writeHeader(out, context.name(), context.uuid(), kind + " " + label);
            out.flush();
            return b.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---- events the next keyframe repeats, after their own record ----------------------------------------------

    @Override
    public void serverRespawn(long nanos) {
        super.serverRespawn(nanos);
        keyframe.onRespawn();
    }

    @Override
    public void serverJoinGame(long nanos, int selfEntityId) {
        super.serverJoinGame(nanos, selfEntityId);
        keyframe.onJoin();
    }

    @Override
    public void serverWorldBorder(long nanos, int action, double centerX, double centerZ, double oldDiameter,
                                  double newDiameter, long lerpMillis, int worldSize) {
        super.serverWorldBorder(nanos, action, centerX, centerZ, oldDiameter, newDiameter, lerpMillis, worldSize);
        keyframe.onWorldBorder(nanos, action, centerX, centerZ, oldDiameter, newDiameter, lerpMillis, worldSize);
    }

    @Override
    public void serverEntityEffect(long nanos, int entityId, int effectId, int amplifier) {
        super.serverEntityEffect(nanos, entityId, effectId, amplifier);
        keyframe.onEffect(entityId, effectId, amplifier + 1);
    }

    @Override
    public void serverRemoveEntityEffect(long nanos, int entityId, int effectId) {
        super.serverRemoveEntityEffect(nanos, entityId, effectId);
        keyframe.onEffect(entityId, effectId, 0);
    }

    @Override
    public void serverAbilities(long nanos, int flags, float flySpeed, float walkSpeed) {
        super.serverAbilities(nanos, flags, flySpeed, walkSpeed);
        keyframe.onAbilities(flags, flySpeed, walkSpeed);
    }

    @Override
    public void serverMovementSpeed(long nanos, double base, long[] uuidMost, long[] uuidLeast, double[] amounts,
                                    int[] operations) {
        super.serverMovementSpeed(nanos, base, uuidMost, uuidLeast, amounts, operations);
        keyframe.onMovementSpeed(base, uuidMost, uuidLeast, amounts, operations);
    }
}
