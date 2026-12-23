package com.rajozost.anticheat.core.movement;

/**
 * The 1.8.9 client's {@code generic.movementSpeed} attribute, tick by tick, as the client really holds it.
 *
 * <p>The client never applies potion modifiers itself: {@code EntityLivingBase.onNewPotionEffect},
 * {@code onChangedPotionEffect} and {@code onFinishedPotionEffect} only touch the attributes when
 * {@code !worldObj.isRemote}. The attribute changes only when the client processes an {@code S20}
 * ({@code NetHandlerPlayClient.handleEntityProperties}: base, then {@code removeAllModifiers} and the server's list,
 * potion and sprint modifiers included), when it calls {@code setSprinting} itself, and when {@code S07}/{@code S01}
 * give it a new player entity (default base 0.1, no modifiers; {@code Minecraft.setDimensionAndSpawnPlayer} copies the
 * old DataWatcher, so the sprint flag can be set without the sprint modifier). So Speed and Slowness reach the client's
 * movement with the S20, not the S1D, and a world change with Speed leaves the client without it until the next S20.
 *
 * <p>Each S20 and new entity is a snapshot tied to the transaction written before it: the client has processed it once
 * it answered a later one ({@code acked > seq}), may have when it answered that one ({@code acked == seq}), and has not
 * before. Value as {@code ModifiableAttributeInstance.computeValue} clamped to the attribute's minimum 0
 * ({@code RangedAttribute}: Slowness VII and more stops the player, it does not move it backwards).
 *
 * <p>Network thread. No allocation per tick.
 */
public final class ClientSpeed {

    /** {@code EntityPlayer.applyEntityAttributes}: movement speed base. */
    public static final double DEFAULT_BASE = 0.10000000149011612D;
    private static final int CAPACITY = 32;
    private static final int MAX_MODIFIERS = 16;

    // The snapshot the client certainly holds.
    private float walk = value(DEFAULT_BASE, null, 0, null, 0, null, 0, false);
    private float sprint = value(DEFAULT_BASE, null, 0, null, 0, null, 0, true);
    private boolean serverSprint;
    private boolean frost;
    /** The client called setSprinting after it processed the snapshot: its sprint modifier follows its sprint flag. */
    private boolean own;
    private boolean lastSprinting;
    private boolean known;

    // Snapshots sent, not certainly processed, in order.
    private final long[] pSeq = new long[CAPACITY];
    private final float[] pWalk = new float[CAPACITY];
    private final float[] pSprint = new float[CAPACITY];
    private final boolean[] pServerSprint = new boolean[CAPACITY];
    private final boolean[] pEntity = new boolean[CAPACITY];
    private final boolean[] pFrost = new boolean[CAPACITY];
    /**
     * The certain snapshot is a new entity whose first sprint start may only announce the copied flag (sent because
     * the new EntityPlayerSP's serverSprintState is false), not a setSprinting call.
     */
    private boolean entity;
    private int head;
    private int size;

    // This tick (after tick()).
    private long acked = Long.MIN_VALUE;
    private final double[] adds = new double[MAX_MODIFIERS];
    private final double[] mults = new double[MAX_MODIFIERS];
    private final double[] totals = new double[MAX_MODIFIERS];

    /**
     * An {@code S20} for the player (already filtered to the movement speed attribute): every modifier counts, the
     * sprint modifier ({@link MoveSpeed#SPRINT_MOST}) is kept apart because the client adds or removes it itself.
     */
    public void attributes(long seq, double base, long[] most, long[] least, double[] amounts, int[] ops) {
        sawAttributes = true;
        int addCount = 0;
        int multCount = 0;
        int totalCount = 0;
        boolean sprintModifier = false;
        boolean frozen = false;
        for (int i = 0; i < amounts.length; i++) {
            if (most[i] == MoveSpeed.SPRINT_MOST && least[i] == MoveSpeed.SPRINT_LEAST) {
                sprintModifier = true;
                continue;
            }
            frozen |= most[i] == MoveSpeed.FROST_MOST && least[i] == MoveSpeed.FROST_LEAST;
            switch (ops[i]) {
                case 0:
                    if (addCount < MAX_MODIFIERS) {
                        adds[addCount++] = amounts[i];
                    }
                    break;
                case 1:
                    if (multCount < MAX_MODIFIERS) {
                        mults[multCount++] = amounts[i];
                    }
                    break;
                default:
                    if (totalCount < MAX_MODIFIERS) {
                        totals[totalCount++] = amounts[i];
                    }
                    break;
            }
        }
        push(seq, value(base, adds, addCount, mults, multCount, totals, totalCount, false),
                value(base, adds, addCount, mults, multCount, totals, totalCount, true), sprintModifier, false,
                frozen);
    }

    // Speed from S1D, used only while no S20 has been seen (traces recorded before S20 was): an upper bound.
    private boolean sawAttributes;
    private int speedLevel;
    private int pendingSpeed = -1;
    private long pendingSpeedSeq;

    /**
     * An {@code S1D}/{@code S1E} Speed level (amplifier + 1, 0 on removal). The client does not move with it, only with
     * the S20 the server sends after it; it raises {@link #maxSprint()}/{@link #maxWalk()} only on a connection that has
     * never delivered an S20 (old traces).
     */
    public void speedEffect(long seq, int level) {
        if (pendingSpeed >= 0) {
            speedLevel = Math.max(speedLevel, pendingSpeed);
        }
        pendingSpeed = Math.max(0, level);
        pendingSpeedSeq = seq;
    }

    private double legacyFactor() {
        if (sawAttributes) {
            return 1.0D;
        }
        int level = speedLevel;
        if (pendingSpeed >= 0 && pendingSpeedSeq <= acked) {
            level = Math.max(level, pendingSpeed);
        }
        return 1.0D + 0.2D * level;
    }

    private int seenRespawns;
    private int seenRespawnsOnly;

    /**
     * Call before every use with the connection's counters ({@code PlayerContext.respawns()}, {@code respawnsOnly()},
     * {@code lastRespawnSeq()}, the sent sequence now): a new respawn or join becomes a {@link #newEntity} snapshot.
     * True if one was found.
     */
    public boolean respawns(int respawns, int respawnsOnly, long lastRespawnSeq, long sentSeq) {
        if (respawns == seenRespawns) {
            return false;
        }
        seenRespawns = respawns;
        // S07 is tied to the transaction before it; a join resets everything anyway.
        long seq = respawnsOnly != seenRespawnsOnly ? lastRespawnSeq : sentSeq;
        seenRespawnsOnly = respawnsOnly;
        newEntity(seq);
        return true;
    }

    /** The sequence the last {@link #respawns} found tied the new entity to. */
    public long newEntitySeq() {
        return size > 0 ? pSeq[(head + size - 1) % CAPACITY] : acked;
    }

    /** {@code S07} or {@code S01}: a new player entity with the default attribute and no modifiers. */
    public void newEntity(long seq) {
        push(seq, value(DEFAULT_BASE, null, 0, null, 0, null, 0, false), value(DEFAULT_BASE, null, 0, null, 0, null, 0, true),
                false, true, false);
    }

    private void push(long seq, float w, float s, boolean server, boolean newEntity, boolean frozen) {
        if (size == CAPACITY) {
            // More snapshots in flight than kept: the oldest is taken as processed.
            promoteFirst();
        }
        int i = (head + size) % CAPACITY;
        pSeq[i] = seq;
        pWalk[i] = w;
        pSprint[i] = s;
        pServerSprint[i] = server;
        pEntity[i] = newEntity;
        pFrost[i] = frozen;
        size++;
    }

    private void promoteFirst() {
        known |= !pEntity[head];
        walk = pWalk[head];
        sprint = pSprint[head];
        serverSprint = pServerSprint[head];
        entity = pEntity[head];
        frost = pFrost[head];
        own = false;
        head = (head + 1) % CAPACITY;
        size--;
    }

    /**
     * One client tick: {@code acked} is the last transaction it answered before the tick, {@code sprinting} the sprint
     * flag it reported for the tick. Snapshots it certainly processed become the state; a sprint change after one of
     * them puts its own sprint modifier back (setSprinting).
     */
    public void tick(long acked, boolean sprinting) {
        tick(acked, sprinting, false);
    }

    /**
     * As {@link #tick(long, boolean)}; {@code echoMayStop}: the server's echo of the own flag byte ({@code S1C}, sprint
     * bit off) may have been processed in this tick. A stop reported then may be that echo, which clears the sprint
     * flag without {@code setSprinting} (the {@code DataWatcher} byte): the client keeps the modifier
     * the last tick's sprint left until it calls setSprinting again or processes an S20, so both values are possible
     * ({@link #sprintEither}).
     */
    public void tick(long acked, boolean sprinting, boolean echoMayStop) {
        tick(acked, sprinting, echoMayStop, false);
    }

    /**
     * As {@link #tick(long, boolean, boolean)}; {@code echoMayStart}: the server's echo of the own flag byte with the
     * sprint bit on may have been processed in this tick. A start reported then may be that echo, which sets the flag
     * without {@code setSprinting}: the client keeps the modifier the last tick left (none after its own stop, as
     * long as the server's sprint-on S20 has not arrived), so both values are possible ({@link #sprintEither}).
     */
    public void tick(long acked, boolean sprinting, boolean echoMayStop, boolean echoMayStart) {
        this.acked = acked;
        while (size > 0 && pSeq[head] < acked) {
            promoteFirst();
        }
        if (pendingSpeed >= 0 && pendingSpeedSeq < acked) {
            speedLevel = pendingSpeed;
            pendingSpeed = -1;
        }
        if (echoMayStop && lastSprinting && !sprinting) {
            // The modifier the last tick's sprint left, or (a snapshot promoted now but processed after that tick's
            // start, or a flag set by an earlier echo) none.
            own = false;
            serverSprint = true;
        } else if (echoMayStart && !lastSprinting && sprinting) {
            own = false;
            serverSprint = false;
        } else if (!own && sprinting != lastSprinting) {
            if (entity && sprinting) {
                // Maybe the copied flag announced: the next change is the client's own.
                entity = false;
            } else {
                own = true;
            }
        }
        lastSprinting = sprinting;
    }

    /**
     * The client has certainly processed an S20: from then on the values are its own. Before that they are the vanilla
     * default (with the S1D effects as an upper bound), which a session recorded from its middle may exceed.
     */
    public boolean known() {
        return known;
    }

    /** The attribute the client certainly holds, without and with its own sprint modifier. */
    public float walk() {
        return walk;
    }

    public float sprint() {
        return sprint;
    }

    /**
     * The client may hold another attribute value than {@link #walk()}/{@link #sprint()} in this tick: a snapshot with
     * other values may or may not have been processed ({@code acked == seq}).
     */
    public boolean unsure() {
        for (int k = 0; k < size; k++) {
            int i = (head + k) % CAPACITY;
            if (pSeq[i] == acked && (pWalk[i] != walk || pSprint[i] != sprint)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The client may be cold from powder snow (1.17+): it takes its speed down itself in every tick
     * ({@code LivingEntity.tryAddFrost}), a round trip apart from the server's own.
     */
    public boolean frozen() {
        boolean cold = frost;
        for (int k = 0; k < size && !cold; k++) {
            int i = (head + k) % CAPACITY;
            cold = pSeq[i] == acked && pFrost[i];
        }
        return cold;
    }

    /**
     * With {@link #unsure()}: the one other value the client may hold, without ({@code sprint} false) and with the
     * sprint modifier; NaN if several snapshots may each have been the last processed (then not judged).
     */
    public float unsureValue(boolean sprint) {
        float v = Float.NaN;
        int count = 0;
        for (int k = 0; k < size; k++) {
            int i = (head + k) % CAPACITY;
            if (pSeq[i] == acked) {
                count++;
                v = sprint ? pSprint[i] : pWalk[i];
            }
        }
        return count == 1 ? v : Float.NaN;
    }

    /**
     * The sprint modifier may differ from the sprint flag: the client holds the server's (an S20 or a new entity
     * replaced its modifiers) and has not called setSprinting since, so both values are possible.
     */
    public boolean sprintEither(boolean sprinting) {
        if (!own && serverSprint != sprinting) {
            return true;
        }
        for (int k = 0; k < size; k++) {
            int i = (head + k) % CAPACITY;
            if (pSeq[i] == acked && pServerSprint[i] != sprinting) {
                return true;
            }
        }
        return false;
    }

    /** The highest attribute value the client may hold in this tick, with the sprint modifier (an upper bound). */
    public float maxSprint() {
        float m = sprint;
        for (int k = 0; k < size; k++) {
            int i = (head + k) % CAPACITY;
            if (pSeq[i] <= acked) {
                m = Math.max(m, pSprint[i]);
            }
        }
        return (float) (m * legacyFactor());
    }

    /** The highest attribute value the client may hold in this tick, without the sprint modifier. */
    public float maxWalk() {
        float m = walk;
        for (int k = 0; k < size; k++) {
            int i = (head + k) % CAPACITY;
            if (pSeq[i] <= acked) {
                m = Math.max(m, pWalk[i]);
            }
        }
        return (float) (m * legacyFactor());
    }

    /**
     * {@code ModifiableAttributeInstance.computeValue}: add (op 0), multiply the base (op 1), multiply the total
     * (op 2), with the sprint modifier ({@code 0.30000001192092896}, op 2) last; clamped to 0
     * ({@code SharedMonsterAttributes.movementSpeed} has minimum 0); as a float ({@code getAIMoveSpeed}).
     */
    static float value(double base, double[] adds, int addCount, double[] mults, int multCount, double[] totals,
                       int totalCount, boolean sprinting) {
        double d0 = base;
        for (int i = 0; i < addCount; i++) {
            d0 += adds[i];
        }
        double d1 = d0;
        for (int i = 0; i < multCount; i++) {
            d1 += d0 * mults[i];
        }
        for (int i = 0; i < totalCount; i++) {
            d1 *= 1.0D + totals[i];
        }
        if (sprinting) {
            d1 *= 1.0D + MoveSpeed.SPRINT_AMOUNT;
        }
        if (d1 < 0.0D) {
            d1 = 0.0D;
        }
        return (float) d1;
    }
}
