package com.rajozost.anticheat.core.movement;

/**
 * Whether the 1.8.9 client flies ({@code capabilities.isFlying}) in each tick, and its fly speed, from the packets
 * alone.
 *
 * <p>{@code isFlying} changes only where the server sees it:
 * <ul>
 *   <li>{@code S39} sets it and the fly speed when the client processes it
 *       ({@code NetHandlerPlayClient.handlePlayerAbilities}): certainly once it answered the transaction after it
 *       ({@code acked > seq}), maybe when it answered the one before ({@code acked == seq}).</li>
 *   <li>A new player entity ({@code S01}/{@code S07}) starts from the game mode: survival does not fly, fly speed
 *       0.05 ({@code WorldSettings.GameType.configurePlayerCapabilities}, a new {@code PlayerCapabilities}).</li>
 *   <li>The client itself: a double jump ({@code EntityPlayerSP.onLivingUpdate}, before the move) and a landing while
 *       flying (after the move) both send {@code C13} before the tick's flying packet. A {@code C13} that starts the
 *       flight means the tick moved flying; one that stops it was a double jump (moved walking) or a landing (moved
 *       flying): either.</li>
 * </ul>
 * A Fly module that sets {@code isFlying} without a {@code C13} is predicted as walking, and fails. So is one that
 * sends the {@code C13} without being allowed to: {@code EntityPlayerSP.onLivingUpdate} toggles the flight only
 * {@code if (this.capabilities.allowFlying)}, and stops it (double jump, landing) only while {@code isFlying}. A
 * {@code C13} that starts the flight while no {@code S39} the client may have processed allowed it, or stops a flight
 * the client cannot be in, changes nothing here (BadPacketsO flags the packet itself).
 *
 * <p>{@code allowFlying} ({@code S39} flag 4) is tracked the same way: {@link InputRule#HUNGER} holds only without it
 * ({@code (float) foodLevel > 6.0F || capabilities.allowFlying}).
 *
 * <p>Network thread. No allocation.
 */
public final class ClientFlight {

    /** Bits of {@link #mask()}: the tick may have moved walking, flying. */
    public static final int WALKING = 1;
    public static final int FLYING = 2;
    /** The tick may have moved flying only if that move ended on the ground (a C13 that stops the flight). */
    public static final int LANDING = 4;
    public static final float DEFAULT_SPEED = 0.05F;
    private static final int CAPACITY = 16;

    // What the client certainly holds if none of the pending changes is processed.
    private int base = WALKING;
    private float speed = DEFAULT_SPEED;
    /**
     * {@code allowFlying} the client certainly holds if none of the pending changes is processed; true until the first
     * {@code S39} or new entity (a trace started mid-session does not know it).
     */
    private boolean allow = true;
    /** An {@code S39} or a new entity was seen: before, a {@code C13} is taken as it comes (as {@code allow}). */
    private boolean seen;

    private final long[] pSeq = new long[CAPACITY];
    /**
     * More changes on their way than are kept (a plugin that sends one every tick, behind a frozen line): the oldest is
     * folded into the next ({@link #fold}), which then holds from its {@code pFrom} on, with what each may leave.
     */
    private final long[] pFrom = new long[CAPACITY];
    private final int[] pMask = new int[CAPACITY];
    private final boolean[] pMayAllow = new boolean[CAPACITY];
    private final boolean[] pSpeeds = new boolean[CAPACITY];
    private final boolean[] pFly = new boolean[CAPACITY];
    private final float[] pSpeed = new float[CAPACITY];
    private final boolean[] pAllow = new boolean[CAPACITY];
    /** A C13 came while the change may have been processed: after it the client holds either. */
    private final boolean[] pTouched = new boolean[CAPACITY];
    private int head;
    private int size;

    // C13s since the last tick: the first and the last flag byte, -1 none.
    private int firstC13 = -1;
    private int lastC13 = -1;

    // This tick (after tick()).
    private int mask = WALKING;
    private int toggle;
    private float tickSpeed = DEFAULT_SPEED;
    private boolean speedUnsure;
    private boolean mayAllow;

    /** {@code S39} written after transaction {@code seq}: flag 2 is {@code isFlying}, flag 4 {@code allowFlying}. */
    public void server(long seq, int flags, float flySpeed) {
        if (size == CAPACITY) {
            fold();
        }
        seen = true;
        int i = (head + size) % CAPACITY;
        pSeq[i] = seq;
        pFly[i] = (flags & 2) != 0;
        pAllow[i] = (flags & 4) != 0;
        pSpeed[i] = flySpeed;
        pTouched[i] = false;
        pFrom[i] = seq;
        pMask[i] = pFly[i] ? FLYING : WALKING;
        pMayAllow[i] = pAllow[i];
        pSpeeds[i] = false;
        size++;
    }

    private void fold() {
        int next = (head + 1) % CAPACITY;
        pFrom[next] = pFrom[head];
        pMask[next] |= pMask[head];
        pMayAllow[next] |= pMayAllow[head];
        pSpeeds[next] |= pSpeeds[head] || pSpeed[head] != pSpeed[next];
        pTouched[next] |= pTouched[head];
        head = next;
        size--;
    }

    /** The client may be processing the change at {@code i}, which it has not certainly processed. */
    private boolean maybe(int i, long acked) {
        return acked >= pFrom[i] && acked <= pSeq[i];
    }

    /** A new player entity after transaction {@code seq} (respawn, world change): walking, default fly speed. */
    public void newEntity(long seq) {
        server(seq, 0, DEFAULT_SPEED);
    }

    /**
     * {@code C13} from the client, before the flying packet of the tick it belongs to; {@code acked} the last answered
     * transaction when it arrived. A change sent before it that the client may have processed before the toggle
     * leaves either state once it is processed (the toggle may have come before or after it).
     */
    public void client(int flags, long acked) {
        // What the client may hold when it sent this: the changes it certainly processed (acked > seq), and either value
        // of the one it may be processing (acked == seq).
        int flying = base;
        boolean allowed = allow;
        int maybeFlying = 0;
        boolean maybeAllowed = false;
        for (int k = 0; k < size; k++) {
            int i = (head + k) % CAPACITY;
            if (acked > pSeq[i]) {
                flying = pTouched[i] ? flying | (pFly[i] ? FLYING : WALKING) : pFly[i] ? FLYING : WALKING;
                allowed = pAllow[i];
            } else if (maybe(i, acked)) {
                maybeFlying |= pMask[i];
                maybeAllowed |= pMayAllow[i];
            }
        }
        if (lastC13 >= 0) {
            // An earlier toggle in the same span decides what this one starts from.
            flying = (lastC13 & 2) != 0 ? FLYING : WALKING;
        }
        boolean start = (flags & 2) != 0;
        if (seen && (start ? !allowed && !maybeAllowed : ((flying | maybeFlying) & FLYING) == 0)) {
            // A start without allowFlying, or a stop of a flight the client cannot be in: not a 1.8.9 toggle.
            return;
        }
        for (int k = 0; k < size; k++) {
            int i = (head + k) % CAPACITY;
            if (maybe(i, acked)) {
                pTouched[i] = true;
            }
        }
        if (firstC13 < 0) {
            firstC13 = flags;
        }
        lastC13 = flags;
    }

    /** The tick whose flying packet arrived, with {@code acked} the last answered transaction. */
    public void tick(long acked) {
        while (size > 0 && acked > pSeq[head]) {
            int value = pFly[head] ? FLYING : WALKING;
            base = pTouched[head] ? base | value : value;
            speed = pSpeed[head];
            allow = pAllow[head];
            head = (head + 1) % CAPACITY;
            size--;
        }
        int m = base;
        speedUnsure = false;
        mayAllow = allow;
        for (int k = 0; k < size; k++) {
            int i = (head + k) % CAPACITY;
            if (maybe(i, acked)) {
                m |= pMask[i];
                mayAllow |= pMayAllow[i];
                if (pSpeeds[i] || pSpeed[i] != speed) {
                    speedUnsure = true;
                }
            }
        }
        tickSpeed = speed;
        if (firstC13 >= 0) {
            // A start is a double jump before the move; a stop is a double jump (walked) or a landing (flew).
            mask = (firstC13 & 2) != 0 ? FLYING : m | WALKING | LANDING;
            toggle = (firstC13 & 2) != 0 ? PlayerPhysics.TOGGLE_START : PlayerPhysics.TOGGLE_STOP;
            base = (lastC13 & 2) != 0 ? FLYING : WALKING;
            firstC13 = -1;
            lastC13 = -1;
        } else {
            mask = m;
            toggle = 0;
        }
    }

    /**
     * The flight the last tick began with, where its first {@code C13} changed it: {@link PlayerPhysics#TOGGLE_START}
     * (it began walking), {@link PlayerPhysics#TOGGLE_STOP} (it began flying: a double tap stopped it before the move or
     * a landing after it), 0 no {@code C13} (it began with the flight it moved with). The water test at the start of
     * the tick reads it ({@code isPushedByWater}).
     */
    public int toggle() {
        return toggle;
    }

    /** {@link #WALKING}, {@link #FLYING} and/or {@link #LANDING}: how the client may have moved in the last tick. */
    public int mask() {
        return mask;
    }

    /** The fly speed the client certainly held in the last tick. */
    public float speed() {
        return tickSpeed;
    }

    /** The client may have held another fly speed in the last tick (an S39 maybe processed). */
    public boolean speedUnsure() {
        return speedUnsure;
    }

    /** The client may have held {@code allowFlying} in the last tick ({@code S39} flag 4, maybe processed). */
    public boolean mayAllow() {
        return mayAllow;
    }

    /** {@link #mask()} lets the last tick have moved flying ({@link #FLYING} or {@link #LANDING}). */
    public static boolean mayFly(int mask) {
        return (mask & (FLYING | LANDING)) != 0;
    }
}
