package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.movement.OwnTraits;
import com.rajozost.anticheat.core.movement.PredictionWorld;

/**
 * The client's ticks on their way from the network thread to the main thread: a fixed ring, and what each tick's flags
 * mean.
 */
final class TickQueue {

    static final int MAX_QUEUED = 256;
    static final int LOOKAHEAD = 3;

    // Tick flags.
    static final int UNKNOWN = 1;
    static final int RESET = 1 << 1;
    static final int EXACT = 1 << 2;
    static final int GROUND = 1 << 3;
    static final int SPRINT = 1 << 4;
    static final int SNEAK = 1 << 5;
    /** A hit of this tick certainly slowed the client ({@link InputRule#HIT}). */
    static final int HIT_SURE = 1 << 6;
    /** The client may or may not have processed a change of its movement speed attribute or Jump Boost. */
    static final int EFFECT_UNSURE = 1 << 8;
    static final int SPEED_EITHER = 1 << 9;
    /** The client certainly has food 6 or less: it cannot sprint ({@link InputRule#HUNGER}). */
    static final int HUNGRY = 1 << 10;
    /** The sprint started in this tick while the client certainly had Blindness ({@link InputRule#BLIND}). */
    static final int BLIND_START = 1 << 11;
    /** The client may fly in this tick and may hold either of two fly speeds (an S39 maybe processed). */
    static final int FLY_SPEED_UNSURE = 1 << 12;
    /** One other attribute or Jump Boost may hold in this tick: both are tried (ClientTick#effectAlt). */
    static final int EFFECT_ALT = 1 << 13;
    /** {@link ClientTick#maybeAnswer}. */
    static final int MAYBE_ANSWER = 1 << 21;
    /** {@link ClientTick#startsGlide}, if it wears something to glide with ({@link PredictionWorld#glider}). */
    static final int STARTS_GLIDE = 1 << 28;
    /** On a modern server: an entity may have pushed the client's player in this tick, or stood in its way. */
    static final int MET = 1 << 30;
    /** {@link ClientTick#passed}. */
    static final int PASSED = 1 << 29;
    /** {@link ClientTick#resetDoubt}, two bits. */
    static final int RESET_DOUBT = 22;
    /** {@link ClientTick#back}, and {@link ClientTick#backLikely}. */
    static final int PUT_BACK = 1 << 24;
    static final int PUT_BACK_LIKELY = 1 << 25;
    /**
     * With {@link #PUT_BACK}: out of a block it only clicked; and it may have moved since the position it sent last.
     */
    static final int PUT_BACK_CLICKED = 1 << 26;
    static final int PUT_BACK_LOOSE = 1 << 27;
    /** With EFFECT_ALT: the attribute and Jump Boost are each unsure, the 4 combinations are tried (Tick#effectMix). */
    static final int EFFECT_MIX = 1 << 18;
    /** {@link ClientTick#pending}. */
    static final int TELEPORT_PENDING = 1 << 19;
    /**
     * What was known of the client before this tick is void: a new player entity, a teleport without its answer, or a
     * proxy that has named its version since: until then its idle packets counted as ticks of a 1.8 client, also those
     * of one that still loads the world and takes no knockback yet.
     */
    static final int FORGET = 1 << 20;
    /** The first tick after that naming: the rules judged those before it as another release's ({@link SubCheck}). */
    static final int NAMED = 1 << 7;
    /** The client surely uses its item in this tick (see {@link HeldUse#tick}). */
    static final int ITEM_SURE = 1 << 14;
    /** A proven window was on the client's screen for the whole tick (as InventoryWalkB decides it). */
    static final int WINDOW_SURE = 1 << 15;
    /**
     * KillAuraH: the player attacked within the last {@link TickWriter#FIGHT_TICKS} client ticks (a silent aura
     * rotates then).
     */
    static final int FIGHT = 1 << 16;
    /**
     * The client sent {@code STOP_SPRINTING} in this tick and nothing outside the move explains it: no hit (its own
     * {@code attackTargetEntityWithCurrentItem} stops the sprint), food certainly above 6, no echo of the server's
     * flags maybe processed, the sprint younger than {@link SprintFacts#SPRINT_TICKS}, a native 1.8 client, the
     * player entity known.
     */
    static final int STOP_FREE = 1 << 17;
    /** The sprint started in this tick, and none of the reported keys starts one ({@link InputRule#START}). */
    static final int KEYLESS_START = 1 << 31;

    final Object lock = new Object();
    /** The boats near the client in each tick. */
    final BoatTicks boats = new BoatTicks();
    final int[] flags = new int[MAX_QUEUED];
    final double[] x = new double[MAX_QUEUED];
    final double[] y = new double[MAX_QUEUED];
    final double[] z = new double[MAX_QUEUED];
    final double[] resetX = new double[MAX_QUEUED];
    final double[] resetY = new double[MAX_QUEUED];
    final double[] resetZ = new double[MAX_QUEUED];
    final double[] resetSlackX = new double[MAX_QUEUED];
    final double[] resetSlackY = new double[MAX_QUEUED];
    final double[] resetSlackZ = new double[MAX_QUEUED];
    /** {@code PlayerContext.teleportAnswerKeeps} of a tick after a teleport answer. */
    final int[] keeps = new int[MAX_QUEUED];
    /**
     * Of a tick after a teleport answer: the serial ({@link VelocityQueue#sentSerial}) of the first velocity written
     * after the teleport, and per axis of the first one whose motion no answered teleport has cleared.
     */
    final long[] handled = new long[MAX_QUEUED];
    /** The serial of the first velocity written after an S08 the client has not answered: not handled in the tick. */
    final long[] later = new long[MAX_QUEUED];
    final long[] clearedX = new long[MAX_QUEUED];
    final long[] clearedY = new long[MAX_QUEUED];
    final long[] clearedZ = new long[MAX_QUEUED];
    final float[] yaw = new float[MAX_QUEUED];
    final float[] pitch = new float[MAX_QUEUED];
    final long[] acked = new long[MAX_QUEUED];
    /** {@link com.rajozost.anticheat.core.WindowState#proofs} at the tick. */
    final long[] proofs = new long[MAX_QUEUED];
    final long[] nanos = new long[MAX_QUEUED];
    final int[] item = new int[MAX_QUEUED];
    /** {@link ClientTick#keys}. */
    final int[] keys = new int[MAX_QUEUED];
    final int[] attacks = new int[MAX_QUEUED];
    final float[] walk = new float[MAX_QUEUED];
    final float[] sprint = new float[MAX_QUEUED];
    final int[] jump = new int[MAX_QUEUED];
    final float[] altWalk = new float[MAX_QUEUED];
    final float[] altSprint = new float[MAX_QUEUED];
    final int[] altJump = new int[MAX_QUEUED];
    final int[] fly = new int[MAX_QUEUED];
    final float[] flySpeed = new float[MAX_QUEUED];
    final int[] flyToggle = new int[MAX_QUEUED];
    /** The highest Haste level (amplifier + 1, 0 none) the client may hold in the tick. */
    final int[] haste = new int[MAX_QUEUED];
    /** {@link ClientTick#own}; null for a client that has none. */
    OwnTraits[] own;
    /** {@link ClientTick#resetMotionX}, Y and Z of each queued tick; null as {@link #own}. */
    double[] resetMotion;
    /** How far others may have pushed the client before each tick, {@link Pushers}' four; null as {@link #own}. */
    double[] push;
    /** {@link ClientTick#word} of each queued tick; null until a server has said one. */
    long[] word;
    /** The client began to use an item in the tick, or let go of one it had drawn, which throws it with Riptide; null as {@link #own}. */
    int[] draws;
    static final int DRAWN_STARTS = 1;
    static final int DRAWN_ENDS = 2;
    /** {@link ClientTick#rockets} and {@link ClientTick#sureRockets} of each queued tick; null as {@link #own}. */
    int[] rockets;
    int[] sureRockets;
    /** {@link ClientTick#ghosts} of each queued tick. */
    final int[] ghosts = new int[MAX_QUEUED];
    /** Ticks written so far (the index the next one gets). */
    long written;
    /**
     * The index of the next tick to load. Only the main thread moves it, so {@code read - 1} is the tick it is judging
     * for as long as it does, however many arrive meanwhile.
     */
    long read;
    /** Ticks that found no room. */
    long lost;
    /** {@link #ghosts}: the ticks that may have been skipped, and these flags. */
    static final int GHOST_SNEAK_EITHER = 1 << 8;
    static final int GHOST_SPRINT_EITHER = 1 << 9;
    static final int GHOST_SNEAK_LATE = 1 << 10;

    /** Before the first tick of a modern server's client. */
    void makeOwn() {
        OwnTraits[] traits = new OwnTraits[MAX_QUEUED];
        for (int i = 0; i < MAX_QUEUED; i++) {
            traits[i] = new OwnTraits();
        }
        resetMotion = new double[3 * MAX_QUEUED];
        push = new double[4 * MAX_QUEUED];
        word = new long[MAX_QUEUED];
        rockets = new int[MAX_QUEUED];
        draws = new int[MAX_QUEUED];
        sureRockets = new int[MAX_QUEUED];
        own = traits;
    }

    /** Under the lock: no room but the place of the tick being judged, which is still read. */
    boolean full() {
        return written - read >= MAX_QUEUED - 1;
    }
}
