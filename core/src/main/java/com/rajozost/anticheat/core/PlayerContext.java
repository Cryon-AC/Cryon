package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.EntityTracker;
import com.rajozost.anticheat.core.tracking.RidingTracker;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Everything the anti-cheat knows about one connection. Single writer: every {@link ConnectionEvents} method must be
 * called on the connection's network thread, in wire order. Other threads may only read values documented as safe.
 *
 * <h2>Attack timing</h2>
 * An attack ({@code C02}) is sent during client tick k, before the flying packet that ends tick k. Its geometry needs
 * the rotation from that flying packet, so attacks are queued and resolved when it arrives, before the tracked
 * entities are advanced by that tick.
 */
public final class PlayerContext implements ConnectionEvents {

    private static final int MAX_PENDING_ATTACKS = 16;
    private static final int TELEPORT_CAPACITY = 16;
    /** X, Y and Z bits of the S08 relative-flags field. */
    private static final int RELATIVE_POSITION_FLAGS = 0x07;

    private final UUID uuid;
    private final String name;
    private final LatencyTracker latency = new LatencyTracker();
    private final SelfState self = new SelfState();
    private final EntityTracker entities = new EntityTracker();
    private final GameModeTracker gameMode = new GameModeTracker();
    private final RidingTracker riding = new RidingTracker();
    private int selfEntityId = -1;
    private double lastAttackPointExcess = Double.NaN;
    private final AttackGeometry geometry = new AttackGeometry();
    private final AttackResult attackResult = new AttackResult();
    private final CopyOnWriteArrayList<AttackListener> attackListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<TickListener> tickListeners = new CopyOnWriteArrayList<>();

    // Attacks waiting for the end of their tick.
    private final int[] pendingTargets = new int[MAX_PENDING_ATTACKS];
    private final long[] pendingNanos = new long[MAX_PENDING_ATTACKS];
    private int pendingCount;
    private long droppedAttacks;

    // Teleports (S08) the client has not confirmed yet, as transaction sequence written before each.
    private final long[] teleportSeqs = new long[TELEPORT_CAPACITY];
    private final double[] teleportX = new double[TELEPORT_CAPACITY];
    private final double[] teleportY = new double[TELEPORT_CAPACITY];
    private final double[] teleportZ = new double[TELEPORT_CAPACITY];
    private int teleportCount;

    private long unansweredTeleports;
    private int swingsThisTick;
    private long attacksWithoutSwing;

    public PlayerContext(UUID uuid, String name) {
        this.uuid = uuid;
        this.name = name;
    }

    /** Receives a callback at the end of every client tick (after attacks of that tick were resolved). */
    public interface TickListener {
        void onClientTick(PlayerContext player, long nanos);
    }

    public void addAttackListener(AttackListener listener) {
        attackListeners.add(listener);
    }

    public void addTickListener(TickListener listener) {
        tickListeners.add(listener);
    }

    // ---- inbound -----------------------------------------------------------------------------------------------

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z,
                             boolean hasLook, float yaw, float pitch, boolean onGround) {
        boolean teleportAnswer = false;
        if (teleportCount > 0 && hasPos && hasLook && !onGround) {
            // The client answers a processed teleport immediately from the packet handler with a C06 at exactly the
            // teleport position and onGround=false (NetHandlerPlayClient.handlePlayerPosLook). It can only do so after
            // processing the transaction written before the teleport; the one written after it is answered later.
            if (latency.ackedSequence() >= teleportSeqs[0]
                    && x == teleportX[0] && y == teleportY[0] && z == teleportZ[0]) {
                teleportAnswer = true;
                removeFirstTeleport();
            }
        }

        if (!teleportAnswer) {
            resolveAttacks(hasLook ? yaw : self.yaw(), hasLook ? pitch : self.pitch());
            entities.tick(latency.ackedSequence());
        }
        // A teleport answer is sent from the packet handler, not from a tick, so it does not end a tick.
        self.onFlying(nanos, hasPos, x, y, z, hasLook, yaw, pitch, onGround);
        swingsThisTick = 0;
        if (!teleportAnswer) {
            for (TickListener listener : tickListeners) {
                listener.onClientTick(this, nanos);
            }
        }
    }

    @Override
    public void clientAttack(long nanos, int entityId) {
        lastAttackPointExcess = pointExcessNow(entityId);
        if (swingsThisTick == 0) {
            // 1.8.9 clickMouse() swings before attacking. Recorded as a fact for KillAura checks.
            attacksWithoutSwing++;
        }
        if (pendingCount == MAX_PENDING_ATTACKS) {
            droppedAttacks++;
            return;
        }
        pendingTargets[pendingCount] = entityId;
        pendingNanos[pendingCount] = nanos;
        pendingCount++;
    }

    @Override
    public void clientSwing(long nanos) {
        swingsThisTick++;
    }

    @Override
    public void clientEntityAction(long nanos, int action) {
        self.onEntityAction(action, ACTION_START_SNEAKING, ACTION_STOP_SNEAKING,
                ACTION_START_SPRINTING, ACTION_STOP_SPRINTING);
    }

    @Override
    public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        if (LatencyTracker.isOwnTransaction(windowId, actionId, accepted)) {
            latency.onTransactionAck(actionId, nanos);
            gameMode.onAcked(latency.ackedSequence());
            // A transaction written after a teleport is answered after the teleport answer (TCP keeps the order).
            // If that answer never matched, the client did not answer as vanilla does; stop waiting for it.
            while (teleportCount > 0 && latency.ackedSequence() > teleportSeqs[0]) {
                removeFirstTeleport();
                unansweredTeleports++;
            }
        }
    }

    @Override
    public void clientKeepAlive(long nanos, long id) {
        latency.onKeepAliveAck(id, nanos);
    }

    // ---- outbound ----------------------------------------------------------------------------------------------

    @Override
    public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        if (LatencyTracker.isOwnTransaction(windowId, actionId, accepted)) {
            latency.onTransactionSent(actionId, nanos);
        }
    }

    @Override
    public void serverKeepAlive(long nanos, long id) {
        latency.onKeepAliveSent(id, nanos);
    }

    @Override
    public void serverSpawnPlayer(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
        entities.onSpawn(entityId, fixedX, fixedY, fixedZ, latency.sentSequence());
    }

    @Override
    public void serverEntityRelativeMove(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        entities.onRelativeMove(entityId, deltaX, deltaY, deltaZ, latency.sentSequence());
    }

    @Override
    public void serverEntityTeleport(long nanos, int entityId, int fixedX, int fixedY, int fixedZ, boolean onGround) {
        entities.onTeleport(entityId, fixedX, fixedY, fixedZ, latency.sentSequence());
    }

    @Override
    public void serverDestroyEntities(long nanos, int[] entityIds) {
        long seq = latency.sentSequence();
        for (int id : entityIds) {
            entities.onDestroy(id, seq);
        }
    }

    @Override
    public void serverPlayerPosLook(long nanos, double x, double y, double z, float yaw, float pitch, int relativeFlags) {
        if ((relativeFlags & RELATIVE_POSITION_FLAGS) != 0) {
            // Relative positions cannot be matched to an exact answer; treat the attacker state as unknown until the
            // next full position. Relative rotation flags do not matter: the position is still absolute.
            self.reset();
            return;
        }
        if (teleportCount == TELEPORT_CAPACITY) {
            removeFirstTeleport();
        }
        teleportSeqs[teleportCount] = latency.sentSequence();
        teleportX[teleportCount] = x;
        teleportY[teleportCount] = y;
        teleportZ[teleportCount] = z;
        teleportCount++;
    }

    @Override
    public void serverRespawn(long nanos) {
        entities.clear();
        riding.clear();
        self.reset();
        pendingCount = 0;
    }

    @Override
    public void serverJoinGame(long nanos, int entityId) {
        selfEntityId = entityId;
    }

    @Override
    public void serverAttachEntity(long nanos, int entityId, int vehicleId) {
        riding.onAttach(entityId, vehicleId != -1, latency.sentSequence());
    }

    @Override
    public void serverGameMode(long nanos, int mode) {
        gameMode.onServerGameMode(mode, latency.sentSequence());
    }

    // ---- attack resolution -------------------------------------------------------------------------------------

    private void resolveAttacks(float curYaw, float curPitch) {
        for (int i = 0; i < pendingCount; i++) {
            AttackResult r = attackResult;
            r.targetId = pendingTargets[i];
            r.arrivalNanos = pendingNanos[i];
            r.clientTick = self.tick();
            TrackedPlayer target = entities.get(pendingTargets[i]);
            if (target == null) {
                r.status = AttackResult.Status.UNKNOWN_TARGET;
            } else if (!target.spawnedOnClient(latency.ackedSequence())) {
                r.status = AttackResult.Status.NOT_ON_CLIENT;
            } else if (!self.hasPosition() || !self.hasLook() || teleportCount > 0) {
                r.status = AttackResult.Status.NO_ATTACKER_STATE;
            } else if (target.degraded()) {
                r.status = AttackResult.Status.DEGRADED;
            } else if (anyRiding(pendingTargets[i])) {
                r.status = AttackResult.Status.VEHICLE;
            } else {
                geometry.evaluate(self.x(), self.y(), self.z(), self.positionExact(),
                        self.sneaking(), self.sneakChangedWithin(1),
                        self.yaw(), self.pitch(), curYaw, curPitch, target, r);
                r.targetId = pendingTargets[i];
                r.arrivalNanos = pendingNanos[i];
                r.clientTick = self.tick();
            }
            // 1.8.9 getMouseOver: 6.0 in creative (PlayerControllerMP.extendedReach), otherwise 3.0.
            r.reachLimit = gameMode.possibly(GameModeTracker.CREATIVE)
                    ? AttackResult.CREATIVE_REACH : AttackResult.SURVIVAL_REACH;
            r.spectatorPossible = gameMode.possibly(GameModeTracker.SPECTATOR);
            for (AttackListener listener : attackListeners) {
                listener.onAttack(this, r);
            }
        }
        pendingCount = 0;
    }

    private boolean anyRiding(int targetId) {
        long acked = latency.ackedSequence();
        return riding.possiblyRiding(targetId, acked) || (selfEntityId != -1 && riding.possiblyRiding(selfEntityId, acked));
    }

    /**
     * How far the target is beyond reach from the attacker's eye in any direction, judged when the attack arrives,
     * or NaN when that cannot be judged. Uses only state that is final at arrival (the eye of the previous tick, the
     * client's view of the target before this tick), both eye heights and the most lenient game mode, so a positive
     * value is impossible for a legitimate client. This is what lets an impossible hit be cancelled before the
     * server processes it.
     */
    private double pointExcessNow(int entityId) {
        TrackedPlayer target = entities.get(entityId);
        long acked = latency.ackedSequence();
        if (target == null || !target.spawnedOnClient(acked) || !self.hasPosition() || teleportCount > 0
                || target.degraded() || anyRiding(entityId) || gameMode.possibly(GameModeTracker.SPECTATOR)) {
            return Double.NaN;
        }
        double limit = gameMode.possibly(GameModeTracker.CREATIVE)
                ? AttackResult.CREATIVE_REACH : AttackResult.SURVIVAL_REACH;
        return geometry.minPointDistance(self.x(), self.y(), self.z(), self.positionExact(), target) - limit;
    }

    private void removeFirstTeleport() {
        System.arraycopy(teleportSeqs, 1, teleportSeqs, 0, teleportCount - 1);
        System.arraycopy(teleportX, 1, teleportX, 0, teleportCount - 1);
        System.arraycopy(teleportY, 1, teleportY, 0, teleportCount - 1);
        System.arraycopy(teleportZ, 1, teleportZ, 0, teleportCount - 1);
        teleportCount--;
    }

    // ---- accessors ---------------------------------------------------------------------------------------------

    public UUID uuid() {
        return uuid;
    }

    public String name() {
        return name;
    }

    public LatencyTracker latency() {
        return latency;
    }

    public SelfState self() {
        return self;
    }

    public EntityTracker entities() {
        return entities;
    }

    public GameModeTracker gameMode() {
        return gameMode;
    }

    public RidingTracker riding() {
        return riding;
    }

    /** This player's own entity id, or -1 before {@code S01 JoinGame}. */
    public int selfEntityId() {
        return selfEntityId;
    }

    /**
     * For the attack just received ({@link #clientAttack}): blocks by which even the nearest point of the target's
     * hitbox is beyond reach, or NaN if it cannot be judged. Positive means no legitimate client could have hit.
     */
    public double lastAttackPointExcess() {
        return lastAttackPointExcess;
    }

    /** Attacks dropped because more than {@value #MAX_PENDING_ATTACKS} arrived in one client tick. */
    public long droppedAttacks() {
        return droppedAttacks;
    }

    /** Attacks that arrived without a swing earlier in the same client tick. */
    public long attacksWithoutSwing() {
        return attacksWithoutSwing;
    }

    /** Teleports the client processed without the exact vanilla answer (a protocol anomaly). */
    public long unansweredTeleports() {
        return unansweredTeleports;
    }

    /** Teleports sent but not yet answered by the client. */
    public int pendingTeleports() {
        return teleportCount;
    }
}
