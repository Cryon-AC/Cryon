// Copyright (C) GrimAC contributors (https://github.com/GrimAnticheat/Grim), GPL-3.0
package com.rajozost.anticheat.replay.grim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.replay.NoOpConnectionEvents;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A reference model of GrimAC (GPL-3.0) for the benchmark against it ({@code GrimBenchmarkTest},
 * {@code docs/GRIM-BENCHMARK.md}): the decision rules of the Grim checks that judge what our simulators and traces
 * hold, ported from Grim's source to the trace's {@link ConnectionEvents}, with Grim's default config and the alert
 * thresholds of its default {@code punishments.yml}. Test code only; nothing of it ships in the plugin.
 * <p>
 * Ported: transaction handling ({@code GrimPlayer.addTransactionResponse}, {@code LatencyUtils} real-time tasks,
 * {@code getPlayerClockAtLeast}), entity replication for players and tracked mobs ({@code PacketEntityReplication},
 * {@code LegacyEntityInterpolation}, {@code ReachInterpolationData}), {@code Reach}, {@code Hitboxes}, {@code Timer},
 * {@code TimerLimit}, {@code NegativeTimer} (experimental), {@code TransactionOrder}, {@code BadPacketsO} and
 * {@code max-transaction-time} (a kick, counted as an alert).
 * <p>
 * Where the replay knows less than Grim does, the port gives Grim the benefit: its own transactions are the trace's
 * (Grim adds one when two moves of one entity would share a transaction; the port hangs both on the same answer and
 * counts it in {@link #sharedTransactions}), teleport answers are matched by position, gamemode and vehicle changes
 * apply when the server sends them. Only 1.7 and 1.8 clients are modelled ({@link #modelled}), unless
 * {@link #modelModern}: then a 1.9+ client is judged by {@code Reach} and {@code Hitboxes} with Grim's
 * {@code canSkipTicks} branches (on a 1.8.8 server always true for 1.9+, tick end or not): every interpolation's high
 * bound at its last step, the box grown by the move threshold (0.03, 0.0002 from 1.18.2) and no 0.1 border, three looks
 * and the release's three eye heights.
 */
public final class GrimReference extends NoOpConnectionEvents {

    /** One raised flag. */
    public static final class Flag {
        public final String check;
        public final long nanos;
        public final String detail;
        /** True if this flag made its punishment group reach the alert threshold for the first time. */
        public boolean alert;

        Flag(String check, long nanos, String detail) {
            this.check = check;
            this.nanos = nanos;
            this.detail = detail;
        }
    }

    /** A punishment group of the default {@code punishments.yml}: its alert command {@code threshold:interval}. */
    static final class Group {
        final String name;
        final int threshold;
        final ArrayDeque<Long> violations = new ArrayDeque<>();
        boolean alerted;

        Group(String name, int threshold) {
            this.name = name;
            this.threshold = threshold;
        }
    }

    /** {@code remove-violations-after: 300}. */
    static final long REMOVE_VIOLATIONS_AFTER = 300_000_000_000L;
    /** {@code max-transaction-time: 60}. */
    static final long MAX_TRANSACTION_TIME = 60_000_000_000L;

    /** Grim's punishment group of a check, as {@code PunishmentManager} matches names (case-insensitive substring). */
    static String group(String check) {
        switch (check) {
            case "Reach":
                return "Reach";
            case "Hitboxes":
                return "Hitboxes";
            case "Timer":
            case "TimerLimit":
            case "NegativeTimer":
                return "Simulation";
            case "TransactionOrder":
                return "Misc";
            case "BadPacketsO":
                return "BadPackets";
            default:
                return "Kick";
        }
    }

    /** First number of the group's {@code [alert]} command. */
    static int alertThreshold(String group) {
        switch (group) {
            case "Reach":
                return 1;
            case "Hitboxes":
                return 5;
            case "Simulation":
                return 100;
            case "Misc":
                return 10;
            case "BadPackets":
                return 20;
            default:
                return 1;
        }
    }

    /** Checks Grim marks {@code experimental}: they only flag with {@code experimental-checks: true}. */
    static boolean experimental(String check) {
        return check.equals("NegativeTimer");
    }

    private final boolean experimentalChecks;
    /** Every flag, in order. */
    public final List<Flag> flags = new ArrayList<>();
    /** Flags per check. */
    public final TreeMap<String, Integer> counts = new TreeMap<>();
    private final Map<String, Group> groups = new HashMap<>();
    /** The first alert (any group), -1 before one. */
    public long firstAlertNanos = -1;
    public long firstFlagNanos = -1;
    public long firstNanos = -1;
    public long lastNanos = -1;
    /** False for a client newer than 1.8 unless {@link #modelModern}: nothing is judged. */
    public boolean modelled = true;
    /** Judge 1.9+ clients with Reach and Hitboxes only (the timers' 1.9+ branches are not ported). */
    public boolean modelModern;
    /** The client's protocol ({@link Protocols}); 1.8 until told. */
    int protocol = Protocols.V1_8;
    /** Entity moves that shared a transaction with an earlier move of the same entity (Grim would add one). */
    public int sharedTransactions;
    private boolean legacy;
    private boolean disconnected;

    // GrimPlayer state.
    double x;
    double y;
    double z;
    float yaw;
    float pitch;
    float lastYaw;
    float lastPitch;
    boolean didLastMovementIncludePosition;
    boolean didLastLastMovementIncludePosition;
    private int gameMode;
    private boolean selfInVehicle;
    private int selfId = Integer.MIN_VALUE;
    private int ticksSincePointThree = Integer.MAX_VALUE / 2;

    // Transactions.
    private final ArrayDeque<long[]> transactionsSent = new ArrayDeque<>();
    private int lastTransactionSent;
    private int lastTransactionReceived;
    private long playerClockAtLeast;
    private final ArrayDeque<Object[]> realTimeTasks = new ArrayDeque<>();
    private final ArrayDeque<Long> keepAlives = new ArrayDeque<>();
    private boolean keepAliveSeen;

    // Entities: the client's view, and the server's ({@code serverPositionsMap}).
    private final Map<Integer, GrimEntity> entities = new LinkedHashMap<>();
    private final Map<Integer, int[]> serverPositions = new HashMap<>();
    private final Map<Integer, Integer> lastTransactionHung = new HashMap<>();

    // Teleports the client has not answered: {x, y, z}.
    private final ArrayDeque<double[]> teleports = new ArrayDeque<>();

    private final GrimReach reach = new GrimReach(this);
    private final GrimTimer timer = new GrimTimer(this, GrimTimer.Kind.TIMER);
    private final GrimTimer timerLimit = new GrimTimer(this, GrimTimer.Kind.LIMIT);
    private final GrimTimer negativeTimer = new GrimTimer(this, GrimTimer.Kind.NEGATIVE);

    /** Grim with its default config ({@code experimental-checks: false}). */
    public GrimReference() {
        this(false);
    }

    public GrimReference(boolean experimentalChecks) {
        this.experimentalChecks = experimentalChecks;
    }

    // ---- Helpers for the checks.

    GrimEntity entity(int id) {
        return entities.get(id);
    }

    boolean creativeOrSpectator() {
        return gameMode == 1 || gameMode == 3;
    }

    boolean inVehicle() {
        return selfInVehicle;
    }

    boolean legacyClient() {
        return legacy;
    }

    /** {@code canSkipTicks}: 1.9+ ({@code supportsEndTick} needs a 1.21.2+ server). */
    boolean canSkipTicks() {
        return protocol >= Protocols.V1_9;
    }

    /** {@code getMovementThreshold}. */
    double movementThreshold() {
        return protocol < Protocols.V1_18_2 ? 0.03D : 0.0002D;
    }

    /** {@code isTickingReliablyFor(3)}. */
    private boolean tickingReliably() {
        return !canSkipTicks() || selfInVehicle || !pointThreeSince(3);
    }

    /** {@code uncertaintyHandler.lastPointThree.hasOccurredSince(ticks)}. */
    boolean pointThreeSince(int ticks) {
        return ticksSincePointThree <= ticks;
    }

    /** {@code getPlayerClockAtLeast}. */
    long playerClockAtLeast(long now) {
        if (lastTransactionSent == 0) {
            playerClockAtLeast = now;
        }
        return playerClockAtLeast;
    }

    /** {@code Check.flag}: counts the violation in its group and alerts at the group's threshold. */
    void flag(long nanos, String check, String detail) {
        if (experimental(check) && !experimentalChecks) {
            return;
        }
        Flag f = new Flag(check, nanos, detail);
        flags.add(f);
        counts.merge(check, 1, Integer::sum);
        if (firstFlagNanos < 0) {
            firstFlagNanos = nanos;
        }
        String name = group(check);
        Group g = groups.computeIfAbsent(name, n -> new Group(n, alertThreshold(n)));
        g.violations.addLast(nanos);
        while (!g.violations.isEmpty() && nanos - g.violations.peekFirst() > REMOVE_VIOLATIONS_AFTER) {
            g.violations.removeFirst();
        }
        if (!g.alerted && g.violations.size() >= g.threshold) {
            g.alerted = true;
            f.alert = true;
            if (firstAlertNanos < 0) {
                firstAlertNanos = nanos;
            }
        }
    }

    /** Number of alerts raised (first alert per group). */
    public int alerts() {
        int n = 0;
        for (Flag f : flags) {
            n += f.alert ? 1 : 0;
        }
        return n;
    }

    /** Checks whose group alerted, as "Check" names of the alerting flags. */
    public TreeMap<String, Integer> alertingChecks() {
        TreeMap<String, Integer> out = new TreeMap<>();
        for (Flag f : flags) {
            if (f.alert) {
                out.merge(f.check, 1, Integer::sum);
            }
        }
        return out;
    }

    /** The largest reach measured on any hit (NaN without a measured hit). */
    public double maxReach() {
        return reach.maxMeasured;
    }

    private boolean active(long nanos) {
        if (firstNanos < 0) {
            firstNanos = nanos;
            playerClockAtLeast = nanos; // GrimPlayer starts its clock when the player joins
        }
        lastNanos = nanos;
        if (!modelled || disconnected) {
            return false;
        }
        if (lastTransactionSent > 0 && nanos - playerClockAtLeast > MAX_TRANSACTION_TIME) {
            flag(nanos, "TransactionTimeout", "timed out");
            disconnected = true;
            return false;
        }
        return true;
    }

    // ---- Transactions.

    private void addRealTimeTask(int transaction, Runnable task) {
        if (lastTransactionReceived >= transaction) {
            task.run();
            return;
        }
        realTimeTasks.addLast(new Object[]{transaction, task});
    }

    private void handleNettySyncTransaction(int transaction) {
        List<Runnable> run = new ArrayList<>();
        Iterator<Object[]> it = realTimeTasks.iterator();
        while (it.hasNext()) {
            Object[] pair = it.next();
            int first = (Integer) pair[0];
            if (transaction + 1 < first) {
                break;
            }
            if (transaction == first - 1) {
                continue;
            }
            run.add((Runnable) pair[1]);
            it.remove();
        }
        for (Runnable r : run) {
            r.run();
        }
    }

    @Override
    public void clientVersion(long nanos, int protocol) {
        active(nanos);
        legacy = protocol != Protocols.UNKNOWN && protocol < Protocols.V1_8;
        modelled = protocol == Protocols.UNKNOWN || protocol <= Protocols.V1_8 || modelModern;
        this.protocol = protocol == Protocols.UNKNOWN ? Protocols.V1_8 : protocol;
    }

    @Override
    public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        if (!active(nanos) || !LatencyTracker.isOwnTransaction(windowId, actionId, accepted) || accepted) {
            return;
        }
        lastTransactionSent++;
        transactionsSent.addLast(new long[]{actionId, nanos});
    }

    @Override
    public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        if (!active(nanos)) {
            return;
        }
        // PacketPingListener -> addTransactionResponse, before the check listeners see the packet.
        int skipped = 0;
        boolean has = false;
        for (long[] t : transactionsSent) {
            if (t[0] == actionId) {
                has = true;
                break;
            }
            skipped++;
        }
        if (has) {
            if (skipped > 0 && nanos - firstNanos > 5_000_000_000L) {
                flag(nanos, "TransactionOrder", "skipped=" + skipped);
            }
            long[] data;
            do {
                data = transactionsSent.pollFirst();
                if (data == null) {
                    break;
                }
                lastTransactionReceived++;
                playerClockAtLeast = data[1];
            } while (data[0] != actionId);
            handleNettySyncTransaction(lastTransactionReceived);
        }
        if (!canSkipTicks()) {
            timer.onTransaction(nanos);
            timerLimit.onTransaction(nanos);
            negativeTimer.onTransaction(nanos);
        }
        reach.onUpdate(nanos);
    }

    @Override
    public void serverKeepAlive(long nanos, long id) {
        if (active(nanos)) {
            keepAlives.addLast(id);
            keepAliveSeen = true;
        }
    }

    @Override
    public void clientKeepAlive(long nanos, long id) {
        if (!active(nanos)) {
            return;
        }
        if (!keepAliveSeen) {
            return; // the trace began mid-session: an answer to a keep-alive sent before it (Grim knows that one)
        }
        for (Long k : keepAlives) {
            if (k == id) {
                Long d;
                do {
                    d = keepAlives.pollFirst();
                } while (d != null && d != id);
                return;
            }
        }
        flag(nanos, "BadPacketsO", "id=" + id);
    }

    // ---- The player's own movement.

    @Override
    public void serverPlayerPosLook(long nanos, double px, double py, double pz, float pyaw, float ppitch,
                                    int relativeFlags) {
        if (!active(nanos)) {
            return;
        }
        double tx = (relativeFlags & 0x01) != 0 ? x + px : px;
        double ty = (relativeFlags & 0x02) != 0 ? y + py : py;
        double tz = (relativeFlags & 0x04) != 0 ? z + pz : pz;
        teleports.addLast(new double[]{tx, ty, tz});
        if (teleports.size() > 64) {
            teleports.removeFirst();
        }
    }

    private boolean teleportAnswer(double fx, double fy, double fz) {
        int i = 0;
        for (Iterator<double[]> it = teleports.iterator(); it.hasNext() && i < 4; i++) {
            double[] t = it.next();
            if (Math.abs(t[0] - fx) < 1e-4 && Math.abs(t[1] - fy) < 1e-4 && Math.abs(t[2] - fz) < 1e-4) {
                for (int k = 0; k <= i; k++) {
                    teleports.pollFirst();
                }
                return true;
            }
        }
        return false;
    }

    /**
     * A trace started mid-session: the position and look the player last reported, which Grim, connected from the
     * join, already knows (without them its first rays run along yaw 0, pitch 0 and miss: false Hitboxes alerts).
     */
    @Override
    public void traceSelfState(long nanos, double sx, double sy, double sz, float syaw, float spitch, boolean onGround) {
        if (!active(nanos)) {
            return;
        }
        x = sx;
        y = sy;
        z = sz;
        yaw = lastYaw = syaw;
        pitch = lastPitch = Math.max(-90.0F, Math.min(90.0F, spitch));
    }

    @Override
    public void clientFlying(long nanos, boolean hasPos, double fx, double fy, double fz, boolean hasLook,
                             float fyaw, float fpitch, boolean onGround) {
        if (!active(nanos)) {
            return;
        }
        boolean teleport = hasPos && hasLook && teleportAnswer(fx, fy, fz);
        // Pre-prediction listeners: TimerA cancels the packet it flags, and Grim then drops it unhandled.
        if (!teleport && !canSkipTicks()) {
            boolean cancelled = timer.onTick(nanos, false);
            timerLimit.onTick(nanos, cancelled);
            if (cancelled) {
                return;
            }
        }
        // handleFlying.
        if (!hasPos) {
            ticksSincePointThree = 0;
        } else if (!teleport) {
            ticksSincePointThree++;
        }
        if (hasLook) {
            lastYaw = yaw;
            lastPitch = pitch;
            yaw = fyaw;
            pitch = Math.max(-90.0F, Math.min(90.0F, fpitch));
        }
        if (hasPos) {
            x = fx;
            y = fy;
            z = fz;
            if (!canSkipTicks()) {
                negativeTimer.onPredictionComplete(nanos, !teleport && !selfInVehicle);
            }
        }
        didLastLastMovementIncludePosition = didLastMovementIncludePosition;
        didLastMovementIncludePosition = hasPos;
        // Packet listeners in CheckManager order: Reach, PacketEntityReplication, NegativeTimer.
        reach.onUpdate(nanos);
        if (!teleport) {
            boolean reliable = tickingReliably();
            for (GrimEntity e : entities.values()) {
                e.tick(reliable);
            }
            if (!canSkipTicks()) {
                negativeTimer.onTick(nanos, false);
            }
        }
    }

    @Override
    public void clientAttack(long nanos, int entityId) {
        if (active(nanos)) {
            reach.onInteract(entityId);
        }
    }

    @Override
    public void clientInteractEntity(long nanos, int entityId, boolean at, float hx, float hy, float hz) {
        if (active(nanos)) {
            reach.onInteract(entityId);
        }
    }

    // ---- Server state.

    @Override
    public void serverJoinGame(long nanos, int selfEntityId) {
        active(nanos);
        selfId = selfEntityId;
    }

    @Override
    public void serverGameMode(long nanos, int mode) {
        if (active(nanos)) {
            gameMode = mode;
        }
    }

    @Override
    public void serverRespawn(long nanos) {
        if (active(nanos)) {
            entities.clear();
            serverPositions.clear();
            reach.reset();
        }
    }

    @Override
    public void serverAttachEntity(long nanos, int entityId, int vehicleId) {
        if (!active(nanos)) {
            return;
        }
        if (entityId == selfId) {
            selfInVehicle = vehicleId >= 0;
        } else {
            GrimEntity e = entities.get(entityId);
            if (e != null) {
                e.riding = vehicleId >= 0;
            }
        }
    }

    @Override
    public void serverSpawnPlayer(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
        spawn(nanos, entityId, fixedX, fixedY, fixedZ, Aabb.PLAYER_HALF_WIDTH, Aabb.PLAYER_HEIGHT);
    }

    @Override
    public void serverSpawnMob(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ) {
        if (MobSizes.tracked(type)) {
            spawn(nanos, entityId, fixedX, fixedY, fixedZ, MobSizes.halfWidth(type), MobSizes.height(type));
        }
    }

    private void spawn(long nanos, int id, int fx, int fy, int fz, double halfWidth, double height) {
        if (!active(nanos)) {
            return;
        }
        serverPositions.put(id, new int[]{fx, fy, fz});
        addRealTimeTask(lastTransactionSent, () -> entities.put(id, new GrimEntity(id, fx, fy, fz, halfWidth, height)));
    }

    @Override
    public void serverEntityRelativeMove(long nanos, int entityId, int dx, int dy, int dz, boolean onGround) {
        move(nanos, entityId, true, dx, dy, dz);
    }

    @Override
    public void serverEntityTeleport(long nanos, int entityId, int fixedX, int fixedY, int fixedZ, boolean onGround) {
        move(nanos, entityId, false, fixedX, fixedY, fixedZ);
    }

    private void move(long nanos, int id, boolean relative, int px, int py, int pz) {
        if (!active(nanos) || !serverPositions.containsKey(id)) {
            return;
        }
        Integer hung = lastTransactionHung.get(id);
        if (hung != null && hung == lastTransactionSent) {
            sharedTransactions++;
        }
        lastTransactionHung.put(id, lastTransactionSent);
        int lastTrans = lastTransactionSent;
        boolean[] started = new boolean[1];
        Runnable task = () -> {
            GrimEntity e = entities.get(id);
            if (started[0]) {
                if (e != null) {
                    e.confirm();
                }
                return;
            }
            started[0] = true;
            if (e != null) {
                e.begin(relative, px, py, pz, canSkipTicks() && !selfInVehicle);
            }
        };
        addRealTimeTask(lastTrans, task);
        addRealTimeTask(lastTrans + 1, task);
    }

    @Override
    public void serverDestroyEntities(long nanos, int[] entityIds) {
        if (!active(nanos)) {
            return;
        }
        int[] ids = entityIds.clone();
        for (int id : ids) {
            serverPositions.remove(id);
        }
        addRealTimeTask(lastTransactionSent + 1, () -> {
            for (int id : ids) {
                entities.remove(id);
            }
        });
    }

    @Override
    public void clientSwing(long nanos) {
        active(nanos);
    }

    @Override
    public void clientEntityAction(long nanos, int action) {
        active(nanos);
    }

    @Override
    public void clientBlockPlace(long nanos, int face) {
        active(nanos);
    }

    @Override
    public void clientDigging(long nanos, int action) {
        active(nanos);
    }
}
