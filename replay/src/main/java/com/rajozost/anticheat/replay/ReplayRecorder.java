package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.InputKeys;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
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
 * {@code afterNanos} or when it holds {@code SEGMENTS * maxSegmentBytes}. The buffers' chunks ({@link ChunkBytes}) are reused: after warm-up
 * recording allocates nothing (the {@code S20} movement speed record, sent rarely, copies its arrays).
 */
public final class ReplayRecorder implements ConnectionEvents {

    /** {@link #writeView} scratch: min x, y, z, max x, y, z. */
    private final double[] viewScratch = new double[6];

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
    private static final int EFFECTS = 48;
    private static final int MAX_LABEL = 64;

    private static final class Segment {
        final ChunkBytes bytes;
        final TraceWriter writer;
        int keyframeEnd;
        long startNanos;
        boolean used;

        Segment(ArrayDeque<byte[]> pool) {
            bytes = new ChunkBytes(pool);
            writer = TraceWriter.body(bytes);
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
    private TraceWriter writer;
    private volatile boolean capturing;
    private long captureStart;
    private long captureUntil;
    private volatile long cooldownUntil;
    private boolean cooldownSet;
    private final StringBuilder label = new StringBuilder();
    private volatile String lastTrigger;
    private volatile boolean blocksReset;
    private boolean closed;

    // Keyframe state the context does not keep.
    private final int[] effects = new int[EFFECTS];
    private boolean hasAbilities;
    private int abilityFlags;
    private float abilityFlySpeed;
    private float abilityWalkSpeed;
    private double speedBase = Double.NaN;
    private long[] speedUuidMost;
    private long[] speedUuidLeast;
    private double[] speedAmounts;
    private int[] speedOperations;
    /** The client's world border since the last INITIALIZE after a join (written again as one at a keyframe). */
    private boolean borderSeen;
    private double borderCenterX;
    private double borderCenterZ;
    private double borderFrom;
    private double borderTo;
    private long borderMillis;
    private long borderNanos;
    private int borderSize;

    /**
     * @param segmentNanos   length of one segment (the window before a trigger is 2-3 of them)
     * @param afterNanos     how long recording goes on after a trigger
     * @param cooldownNanos  no new trigger this long after a capture ended
     * @param maxSegmentBytes a segment is started over early when it grows past this
     */
    /** Records a segment's keyframe needs from outside the context (the platform's chunk columns). */
    public interface KeyframeExtra {
        /** Netty thread; allocates nothing. */
        void write(ConnectionEvents w, long nanos);
    }

    private volatile KeyframeExtra keyframeExtra;

    /** Written into every keyframe from now on, after the context's own records. */
    public void keyframeExtra(KeyframeExtra extra) {
        keyframeExtra = extra;
    }

    public ReplayRecorder(PlayerContext context, Output output, long segmentNanos, long afterNanos,
                          long cooldownNanos, int maxSegmentBytes) {
        this(context, output, "auto-replay", segmentNanos, afterNanos, cooldownNanos, maxSegmentBytes);
    }

    /** As above, with {@code kind} as the first word of the trace's header comment. */
    public ReplayRecorder(PlayerContext context, Output output, String kind, long segmentNanos, long afterNanos,
                          long cooldownNanos, int maxSegmentBytes) {
        this.context = context;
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
        if (closed || writer == null) {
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
        if (closed || writer == null || capturing) {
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
        closed = true;
    }

    /** Before every event: false once closed; otherwise starts a new segment when the current one is full. */
    private boolean begin(long nanos) {
        if (closed) {
            return false;
        }
        if (writer == null) {
            rotate(nanos);
        } else if (!capturing) {
            Segment s = ring[current];
            if (nanos - s.startNanos >= segmentNanos || s.bytes.size() > maxSegmentBytes) {
                rotate(nanos);
            }
        }
        return true;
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
        writer = s.writer;
        keyframe(writer, nanos);
        s.keyframeEnd = s.bytes.size();
        blocksReset = true;
    }

    /**
     * After an entity's spawn in a keyframe: the box the client may show it in, since the spawn carries only the server
     * position ({@code traceEntityView}).
     */
    private void writeView(ConnectionEvents w, long now, com.rajozost.anticheat.core.tracking.TrackedPlayer p) {
        double[] b = viewScratch;
        p.viewBounds(b);
        w.traceEntityView(now, p.entityId(), b[0], b[1], b[2], b[3], b[4], b[5]);
    }

    /** The records a trace started now needs to know the state the client is in (see {@code Diagnostics}). */
    private void keyframe(ConnectionEvents w, long now) {
        PlayerContext ctx = context;
        if (ctx.serverProtocol() != 47) {
            w.serverVersion(now, ctx.serverProtocol());
        }
        if (ctx.protocol() != 47) {
            w.clientVersion(now, ctx.protocol());
        }
        if (ctx.tickEndReported()) {
            w.clientTickEnd(now);
        }
        if (ctx.tickRate() != null) {
            w.serverTickRate(now, ctx.tickRate().rate(), ctx.tickRate().frozen());
        }
        if (ctx.viaSettingsReported()) {
            w.clientViaSettings(now, ctx.viaSettings());
        }
        if (ctx.inputReported()) {
            w.clientInput(now, InputKeys.STATE | ctx.inputKeys());
        }
        if (ctx.attackCharge().viaSpeed() > 0.0F) {
            w.serverViaAttackSpeed(now, ctx.attackCharge().viaSpeed());
        }
        if (ctx.selfFlagsReported()) {
            w.serverSelfFlags(now, -1);
        }
        if (ctx.self().hasPosition() && ctx.self().hasLook()) {
            w.traceSelfState(now, ctx.self().x(), ctx.self().y(), ctx.self().z(), ctx.self().yaw(),
                    ctx.self().pitch(), ctx.self().onGround());
        }
        if (ctx.heldSlot() >= 0) {
            w.serverHeldItemChange(now, ctx.heldSlot());
        }
        int self = ctx.selfEntityId();
        if (self != -1) {
            w.serverJoinGame(now, self);
            for (int id = 1; id < EFFECTS; id++) {
                if (effects[id] > 0) {
                    w.serverEntityEffect(now, self, id, effects[id] - 1);
                }
            }
            if (ctx.riding().riding(self)) {
                w.serverAttachEntity(now, self, 0);
            }
        }
        if (borderSeen) {
            // The border as it stands now: what is left of a lerp from the size it has reached.
            long elapsed = (now - borderNanos) / 1_000_000L;
            boolean lerping = borderMillis > 0L && elapsed < borderMillis;
            double size = lerping
                    ? borderFrom + (borderTo - borderFrom) * ((double) elapsed / (double) borderMillis) : borderTo;
            w.serverWorldBorder(now, 3, borderCenterX, borderCenterZ, size, borderTo,
                    lerping ? borderMillis - elapsed : 0L, borderSize);
        }
        if (hasAbilities) {
            w.serverAbilities(now, abilityFlags, abilityFlySpeed, abilityWalkSpeed);
        }
        KeyframeExtra extra = keyframeExtra;
        if (extra != null) {
            extra.write(w, now);
        }
        if (!Double.isNaN(speedBase)) {
            w.serverMovementSpeed(now, speedBase, speedUuidMost, speedUuidLeast, speedAmounts, speedOperations);
        }
        // A modern server sends positions in blocks and tells the client its reach, scale and pose.
        boolean blocks = ctx.modernSelf() != null;
        if (blocks) {
            ctx.modernSelf().write(w, now, self);
        }
        ctx.entities().forEach(p -> {
            p.writeSpawn(w, now, blocks);
            writeView(w, now, p);
            p.writeSize(w, now);
            if (ctx.riding().riding(p.entityId())) {
                w.serverAttachEntity(now, p.entityId(), 0);
            }
        });
        ctx.mobs().forEach(m -> {
            m.writeSpawn(w, now, blocks);
            writeView(w, now, m);
            if (ctx.riding().riding(m.entityId())) {
                w.serverAttachEntity(now, m.entityId(), 0);
            }
        });
        if (ctx.bodies() != null) {
            ctx.bodies().write(w, now, ctx.entities());
        }
        if (ctx.cameraEntityId() != -1 && ctx.cameraEntityId() != self) {
            w.serverCamera(now, ctx.cameraEntityId());
        }
        w.serverGameMode(now, ctx.gameMode().applied());
        if (ctx.gameMode().latest() != ctx.gameMode().applied()) {
            w.serverGameMode(now, ctx.gameMode().latest());
        }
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
        writer = null;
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

    // ---- events ------------------------------------------------------------------------------------------------

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook, float yaw, float pitch, boolean onGround) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientFlying(nanos, hasPos, x, y, z, hasLook, yaw, pitch, onGround);
        end(nanos);
    }

    @Override
    public void clientAttack(long nanos, int entityId) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientAttack(nanos, entityId);
        end(nanos);
    }

    @Override
    public void clientSwing(long nanos) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientSwing(nanos);
        end(nanos);
    }

    @Override
    public void clientDigging(long nanos, int action) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientDigging(nanos, action);
        end(nanos);
    }

    @Override
    public void clientBlockPlace(long nanos, int face) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientBlockPlace(nanos, face);
        end(nanos);
    }

    @Override
    public void clientEntityAction(long nanos, int action) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientEntityAction(nanos, action);
        end(nanos);
    }

    @Override
    public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientTransaction(nanos, windowId, actionId, accepted);
        end(nanos);
    }

    @Override
    public void clientKeepAlive(long nanos, long id) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientKeepAlive(nanos, id);
        end(nanos);
    }

    @Override
    public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverTransaction(nanos, windowId, actionId, accepted);
        end(nanos);
    }

    @Override
    public void serverKeepAlive(long nanos, long id) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverKeepAlive(nanos, id);
        end(nanos);
    }

    @Override
    public void serverSpawnPlayer(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverSpawnPlayer(nanos, entityId, fixedX, fixedY, fixedZ);
        end(nanos);
    }

    @Override
    public void serverEntityRelativeMove(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverEntityRelativeMove(nanos, entityId, deltaX, deltaY, deltaZ, onGround);
        end(nanos);
    }

    @Override
    public void serverEntityRotation(long nanos, int entityId, boolean onGround) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverEntityRotation(nanos, entityId, onGround);
        end(nanos);
    }

    @Override
    public void serverEntityTeleport(long nanos, int entityId, int fixedX, int fixedY, int fixedZ, boolean onGround) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverEntityTeleport(nanos, entityId, fixedX, fixedY, fixedZ, onGround);
        end(nanos);
    }

    @Override
    public void serverEntitySpawn(long nanos, int entityId, int type, double x, double y, double z) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverEntitySpawn(nanos, entityId, type, x, y, z);
        end(nanos);
    }

    @Override
    public void serverEntityBody(long nanos, int entityId, double x, double y, double z, double halfWidth,
                                 double height) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverEntityBody(nanos, entityId, x, y, z, halfWidth, height);
        end(nanos);
    }

    @Override
    public void serverEntityDelta(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverEntityDelta(nanos, entityId, deltaX, deltaY, deltaZ, onGround);
        end(nanos);
    }

    @Override
    public void serverEntityPosition(long nanos, int entityId, double x, double y, double z, boolean base,
                                     boolean onGround) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverEntityPosition(nanos, entityId, x, y, z, base, onGround);
        end(nanos);
    }

    @Override
    public void serverEntityPose(long nanos, int entityId, int pose) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverEntityPose(nanos, entityId, pose);
        end(nanos);
    }

    @Override
    public void serverEntityAttribute(long nanos, int entityId, int attribute, double value) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverEntityAttribute(nanos, entityId, attribute, value);
        end(nanos);
    }

    @Override
    public void serverDestroyEntities(long nanos, int[] entityIds) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverDestroyEntities(nanos, entityIds);
        end(nanos);
    }

    @Override
    public void serverPlayerPosLook(long nanos, double x, double y, double z, float yaw, float pitch, int relativeFlags) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverPlayerPosLook(nanos, x, y, z, yaw, pitch, relativeFlags);
        end(nanos);
    }

    @Override
    public void serverTeleport(long nanos, int id, double x, double y, double z, double vx, double vy, double vz,
                               float yaw, float pitch, int relativeFlags) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverTeleport(nanos, id, x, y, z, vx, vy, vz, yaw, pitch, relativeFlags);
        end(nanos);
    }

    @Override
    public void serverRotation(long nanos, float yaw, float pitch, int flags) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverRotation(nanos, yaw, pitch, flags);
        end(nanos);
    }

    @Override
    public void clientTeleportConfirm(long nanos, int id) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientTeleportConfirm(nanos, id);
        end(nanos);
    }

    @Override
    public void serverTickRate(long nanos, float rate, boolean frozen) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverTickRate(nanos, rate, frozen);
        end(nanos);
    }

    @Override
    public void serverTickSteps(long nanos, int steps) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverTickSteps(nanos, steps);
        end(nanos);
    }

    @Override
    public void serverRespawnKeeps(long nanos, int kept) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverRespawnKeeps(nanos, kept);
        end(nanos);
    }

    @Override
    public void serverRespawn(long nanos) {
        if (!begin(nanos)) {
            return;
        }
        java.util.Arrays.fill(effects, 0);
        writer.serverRespawn(nanos);
        end(nanos);
    }

    @Override
    public void serverSelfDeath(long nanos) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverSelfDeath(nanos);
        end(nanos);
    }

    @Override
    public void serverFishBite(long nanos) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverFishBite(nanos);
        end(nanos);
    }

    @Override
    public void clientRidingJump(long nanos, int boost) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientRidingJump(nanos, boost);
        end(nanos);
    }

    @Override
    public void serverVehicle(long nanos, int entityId, int kind, float width, float height, float speed,
                              double gravity) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverVehicle(nanos, entityId, kind, width, height, speed, gravity);
        end(nanos);
    }

    @Override
    public void clientVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientVehicleMove(nanos, x, y, z, yaw, pitch);
        end(nanos);
    }

    @Override
    public void serverVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverVehicleMove(nanos, x, y, z, yaw, pitch);
        end(nanos);
    }

    @Override
    public void serverVehicleMotion(long nanos, int entityId, double x, double y, double z) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverVehicleMotion(nanos, entityId, x, y, z);
        end(nanos);
    }

    @Override
    public void clientSteerVehicle(long nanos, float strafe, float forward, boolean jump, boolean unmount) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientSteerVehicle(nanos, strafe, forward, jump, unmount);
        end(nanos);
    }

    @Override
    public void joinPing(long nanos, long rttNanos) {
        if (!begin(nanos)) {
            return;
        }
        writer.joinPing(nanos, rttNanos);
        end(nanos);
    }

    @Override
    public void statusPing(long nanos, long rttNanos, long ageNanos) {
        if (!begin(nanos)) {
            return;
        }
        writer.statusPing(nanos, rttNanos, ageNanos);
        end(nanos);
    }

    @Override
    public void clientAbilities(long nanos, int flags) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientAbilities(nanos, flags);
        end(nanos);
    }

    @Override
    public void clientInteractEntity(long nanos, int entityId, boolean at, float x, float y, float z) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientInteractEntity(nanos, entityId, at, x, y, z);
        end(nanos);
    }

    @Override
    public void serverHealth(long nanos, float health, int food) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverHealth(nanos, health, food);
        end(nanos);
    }

    @Override
    public void serverGameMode(long nanos, int gameMode) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverGameMode(nanos, gameMode);
        end(nanos);
    }

    @Override
    public void serverJoinGame(long nanos, int selfEntityId) {
        if (!begin(nanos)) {
            return;
        }
        java.util.Arrays.fill(effects, 0);
        borderSeen = false;
        writer.serverJoinGame(nanos, selfEntityId);
        end(nanos);
    }

    @Override
    public void serverWorldBorder(long nanos, int action, double centerX, double centerZ, double oldDiameter,
            double newDiameter, long lerpMillis, int worldSize) {
        if (!begin(nanos)) {
            return;
        }
        if (action == 2 || action == 3) {
            borderCenterX = centerX;
            borderCenterZ = centerZ;
        }
        if (action == 3) {
            borderSeen = true;
            borderSize = worldSize;
        }
        if (action != 2) {
            borderFrom = action == 0 ? newDiameter : oldDiameter;
            borderTo = newDiameter;
            borderMillis = action == 0 ? 0L : lerpMillis;
            borderNanos = nanos;
        }
        writer.serverWorldBorder(nanos, action, centerX, centerZ, oldDiameter, newDiameter, lerpMillis, worldSize);
        end(nanos);
    }

    @Override
    public void serverAttachEntity(long nanos, int entityId, int vehicleId) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverAttachEntity(nanos, entityId, vehicleId);
        end(nanos);
    }

    @Override
    public void serverCamera(long nanos, int entityId) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverCamera(nanos, entityId);
        end(nanos);
    }

    @Override
    public void serverEntityVelocity(long nanos, int entityId, int velX, int velY, int velZ) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverEntityVelocity(nanos, entityId, velX, velY, velZ);
        end(nanos);
    }

    @Override
    public void serverExplosion(long nanos, float motionX, float motionY, float motionZ) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverExplosion(nanos, motionX, motionY, motionZ);
        end(nanos);
    }

    @Override
    public void serverEntityEffect(long nanos, int entityId, int effectId, int amplifier) {
        if (!begin(nanos)) {
            return;
        }
        if (entityId == context.selfEntityId() && effectId > 0 && effectId < EFFECTS) {
            effects[effectId] = amplifier + 1;
        }
        writer.serverEntityEffect(nanos, entityId, effectId, amplifier);
        end(nanos);
    }

    @Override
    public void serverRemoveEntityEffect(long nanos, int entityId, int effectId) {
        if (!begin(nanos)) {
            return;
        }
        if (entityId == context.selfEntityId() && effectId > 0 && effectId < EFFECTS) {
            effects[effectId] = 0;
        }
        writer.serverRemoveEntityEffect(nanos, entityId, effectId);
        end(nanos);
    }

    @Override
    public void clientHeldItemChange(long nanos, int slot) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientHeldItemChange(nanos, slot);
        end(nanos);
    }

    @Override
    public void serverSpawnMob(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverSpawnMob(nanos, entityId, type, fixedX, fixedY, fixedZ);
        end(nanos);
    }

    @Override
    public void serverSpawnObject(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ, int speedX,
                                  int speedY, int speedZ) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverSpawnObject(nanos, entityId, type, fixedX, fixedY, fixedZ, speedX, speedY, speedZ);
        end(nanos);
    }

    @Override
    public void traceFlag(long nanos, String check, boolean confirmed, int count, float magnitude, int pingMillis,
                          String detail) {
        if (!begin(nanos)) {
            return;
        }
        writer.traceFlag(nanos, check, confirmed, count, magnitude, pingMillis, detail);
        end(nanos);
    }

    @Override
    public void clientClickPoint(long nanos, boolean offHand, int x, int y, int z, int face, float cursorX,
                                 float cursorY, float cursorZ) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientClickPoint(nanos, offHand, x, y, z, face, cursorX, cursorY, cursorZ);
        end(nanos);
    }

    @Override
    public void clientBlockSequence(long nanos, int sequence) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientBlockSequence(nanos, sequence);
        end(nanos);
    }

    @Override
    public void serverTotemPop(long nanos) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverTotemPop(nanos);
        end(nanos);
    }

    @Override
    public void clientOffhand(long nanos, int kind, int item, int use, int x, int y, int z, int face) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientOffhand(nanos, kind, item, use, x, y, z, face);
        end(nanos);
    }

    @Override
    public void traceUsedItem(long nanos, int itemId, int data) {
        if (!begin(nanos)) {
            return;
        }
        writer.traceUsedItem(nanos, itemId, data);
        end(nanos);
    }

    @Override
    public void clientHiddenAttack(long nanos, int entityId) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientHiddenAttack(nanos, entityId);
        end(nanos);
    }

    @Override
    public void serverSelfFlags(long nanos, int flags) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverSelfFlags(nanos, flags);
        end(nanos);
    }

    @Override
    public void serverSelfUse(long nanos, int flags) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverSelfUse(nanos, flags);
        end(nanos);
    }

    @Override
    public void serverOwnMotion(long nanos, boolean adds, double x, double y, double z) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverOwnMotion(nanos, adds, x, y, z);
        end(nanos);
    }

    @Override
    public void clientUseRotation(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientUseRotation(nanos, x, y, z, yaw, pitch, onGround);
        end(nanos);
    }

    @Override
    public void serverVersion(long nanos, int protocol) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverVersion(nanos, protocol);
        end(nanos);
    }

    /** Also a moment after the join, when the proxy names the client's version ({@code ClientVersions}). */
    @Override
    public void clientVersion(long nanos, int protocol) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientVersion(nanos, protocol);
        end(nanos);
    }

    @Override
    public void clientTickEnd(long nanos) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientTickEnd(nanos);
        end(nanos);
    }

    @Override
    public void clientInput(long nanos, int flags) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientInput(nanos, flags);
        end(nanos);
    }

    @Override
    public void clientViaSettings(long nanos, int settings) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientViaSettings(nanos, settings);
        end(nanos);
    }

    @Override
    public void serverEntityFlags(long nanos, int entityId, int flags) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverEntityFlags(nanos, entityId, flags);
        end(nanos);
    }

    @Override
    public void serverFishSignal(long nanos, int kind, int hookId, int b, int c, int d) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverFishSignal(nanos, kind, hookId, b, c, d);
        end(nanos);
    }

    @Override
    public void clientRawFields(long nanos, int kind, int a, int b, int c, int d, int e) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientRawFields(nanos, kind, a, b, c, d, e);
        end(nanos);
    }

    @Override
    public void clientClickAction(long nanos, int actionNumber) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientClickAction(nanos, actionNumber);
        end(nanos);
    }

    @Override
    public void clientClickedItem(long nanos, int itemId) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientClickedItem(nanos, itemId);
        end(nanos);
    }

    @Override
    public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientWindowClick(nanos, windowId, slot, button, mode);
        end(nanos);
    }

    @Override
    public void clientCloseWindow(long nanos, int windowId) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientCloseWindow(nanos, windowId);
        end(nanos);
    }

    @Override
    public void clientStatus(long nanos, int action) {
        if (!begin(nanos)) {
            return;
        }
        writer.clientStatus(nanos, action);
        end(nanos);
    }

    @Override
    public void serverOpenWindow(long nanos, int windowId) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverOpenWindow(nanos, windowId);
        end(nanos);
    }

    @Override
    public void serverCloseWindow(long nanos, int windowId) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverCloseWindow(nanos, windowId);
        end(nanos);
    }

    @Override
    public void serverHeldItemChange(long nanos, int slot) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverHeldItemChange(nanos, slot);
        end(nanos);
    }

    @Override
    public void traceItemUse(long nanos, int kind) {
        if (!begin(nanos)) {
            return;
        }
        writer.traceItemUse(nanos, kind);
        end(nanos);
    }

    @Override
    public void serverSetSlot(long nanos, int windowId, int slot) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverSetSlot(nanos, windowId, slot);
        end(nanos);
    }

    @Override
    public void serverWindowItems(long nanos, int windowId) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverWindowItems(nanos, windowId);
        end(nanos);
    }

    @Override
    public void serverSlotItem(long nanos, int windowId, int slot, int item) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverSlotItem(nanos, windowId, slot, item);
        end(nanos);
    }

    @Override
    public void serverViaAttackSpeed(long nanos, float speed) {
        if (!begin(nanos)) {
            return;
        }
        writer.serverViaAttackSpeed(nanos, speed);
        end(nanos);
    }

    @Override
    public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (!begin(nanos)) {
            return;
        }
        writer.digTarget(nanos, x, y, z, blockId, itemId, efficiency);
        end(nanos);
    }

    @Override
    public void placeTarget(long nanos, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        if (!begin(nanos)) {
            return;
        }
        writer.placeTarget(nanos, x, y, z, cursorX, cursorY, cursorZ);
        end(nanos);
    }

    @Override
    public void traceBlock(long nanos, int x, int y, int z, int state) {
        if (!begin(nanos)) {
            return;
        }
        writer.traceBlock(nanos, x, y, z, state);
        end(nanos);
    }

    @Override
    public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
        if (!begin(nanos)) {
            return;
        }
        writer.traceChunk(nanos, kind, chunkX, chunkZ);
        end(nanos);
    }

    @Override
    public void traceEntityView(long nanos, int entityId, double minX, double minY, double minZ, double maxX,
                                double maxY, double maxZ) {
        if (!begin(nanos)) {
            return;
        }
        writer.traceEntityView(nanos, entityId, minX, minY, minZ, maxX, maxY, maxZ);
        end(nanos);
    }

    @Override
    public void traceScan(long nanos, boolean reset, int x0, int y0, int z0, int x1, int y1, int z1) {
        if (!begin(nanos)) {
            return;
        }
        writer.traceScan(nanos, reset, x0, y0, z0, x1, y1, z1);
        end(nanos);
    }

    @Override
    public void serverAbilities(long nanos, int flags, float flySpeed, float walkSpeed) {
        if (!begin(nanos)) {
            return;
        }
        hasAbilities = true;
        abilityFlags = flags;
        abilityFlySpeed = flySpeed;
        abilityWalkSpeed = walkSpeed;
        writer.serverAbilities(nanos, flags, flySpeed, walkSpeed);
        end(nanos);
    }

    @Override
    public void serverMovementSpeed(long nanos, double base, long[] uuidMost, long[] uuidLeast, double[] amounts, int[] operations) {
        if (!begin(nanos)) {
            return;
        }
        speedBase = base;
        speedUuidMost = uuidMost.clone();
        speedUuidLeast = uuidLeast.clone();
        speedAmounts = amounts.clone();
        speedOperations = operations.clone();
        writer.serverMovementSpeed(nanos, base, uuidMost, uuidLeast, amounts, operations);
        end(nanos);
    }

    @Override
    public void traceSelfState(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        if (!begin(nanos)) {
            return;
        }
        writer.traceSelfState(nanos, x, y, z, yaw, pitch, onGround);
        end(nanos);
    }
}
