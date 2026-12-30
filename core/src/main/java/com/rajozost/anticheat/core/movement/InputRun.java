package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** Plays one input from {@link #start}, and counts what a tick's inputs cost. */
final class InputRun {

    /**
     * Hits in one tick that may each have cut the motion: every hit with knockback (sprint or a Knockback sword) runs
     * {@code motion *= 0.6}, and the client handles all clicks counted since the last tick before it moves. The last
     * number stands for every hit of the tick, however many: after eight of them a knockback is still as fast as what
     * the client takes for standing still, so one more may stop it.
     */
    private static final int MAX_SLOWDOWNS = 9;
    /** More of them leave no speed at all. */
    private static final int MOST_HITS = 64;

    static final int[] FORWARD = {0, 1, 1, 1, 0, 0, -1, -1, -1};
    static final int[] STRAFE = {0, 0, 1, -1, 1, -1, 0, 1, -1};
    static final int NO_JUMP = 0;
    static final int JUMP = 1;
    /** The jump key down within 10 ticks of the last jump: no jump, but 1.14+ still climbs with it. */
    static final int HELD = 2;

    private final DigView dig;
    final PlayerPhysics start = new PlayerPhysics();
    /** The velocity the trial being run applies, as {@link Choice#usedCand}. */
    int velCand;
    /**
     * The combination of attribute and Jump Boost the trial being run uses ({@link ClientTick#effects}, 0 the certain
     * ones).
     */
    int effCombo;
    long simulations;
    // Knockback share: run() scales the applied velocity, or with scaleStart the start's motion.
    double scaleH = 1.0D;
    double scaleV = 1.0D;
    boolean scaleStart;
    /** The blocks {@link PlayerPhysics#start} was made with ({@link DigView#mix}): its liquids and pose are theirs. */
    private int begunIn;
    /** An input was played to its end and kept in this tick: the first one is played whatever the tick cost. */
    boolean found;

    /** The most slowdowns to try in the tick; {@link #run} takes each number from 0 to it. */
    static int slowdowns(ClientTick t) {
        return Math.min(t.attacks, MAX_SLOWDOWNS);
    }

    InputRun(DigView dig) {
        this.dig = dig;
    }

    /**
     * Most blocks the inputs of one tick may read (about 2 ms): each input is a move among the blocks around the
     * player, and every start, pending knockback, unsure item and unsure speed multiplies them. An ordinary tick reads
     * some hundreds; a crowd's knockbacks beside stairs, or a client that asks for it, tens of thousands.
     */
    static final int MAX_READS = 40_000;
    /** {@link #MAX_READS}; tests play every input with more. */
    int readCap = MAX_READS;
    /**
     * Most inputs one tick may play (about 2 ms), where they read hardly a block: in open water, after ticks the client
     * may have left out, each of them with every Depth Strider level and every one of eight hits. A legit fight there
     * plays some thousands.
     */
    static final int MAX_RUNS = 20_000;
    /** {@link #MAX_RUNS}; tests play every input with more. */
    int runCap = MAX_RUNS;
    /** {@link #simulations} before this tick. */
    long ranBefore;
    /** The tick reached {@link #MAX_READS} or {@link #MAX_RUNS}: the likeliest inputs were tried, not all. */
    boolean capped;

    /** Whether no more inputs are played in this tick; the first one always is, and the chosen one's follow-up. */
    boolean spent() {
        if (dig.reads < readCap && simulations - ranBefore < runCap || !found) {
            return false;
        }
        capped = true;
        return true;
    }

    /** Where an input ends that was not played ({@link #spent}): outside of every world. */
    private static final double FAR = 1.0E9D;

    void runChosen(BlockStates w, ClientTick t, Choice chosen, PlayerPhysics p) {
        velCand = chosen.usedCand;
        effCombo = chosen.effects;
        run(w, t, p, chosen.usedVelocity, chosen.slowdowns, chosen.end.trig, chosen.sprintSpeed, chosen.playedItem,
                chosen.jumpKey, chosen.keys, p.corrX, p.corrY, p.corrZ);
        velCand = 0;
    }

    /** NetHandlerPlayClient runs before the tick: S12 sets the motion, S27 adds to it. */
    static void push(PlayerPhysics p, ClientTick t, int cand, double scaleH, double scaleV) {
        double vx = scaleH * (cand == 0 ? t.velX : t.altX[cand - 1]);
        double vy = scaleV * (cand == 0 ? t.velY : t.altY[cand - 1]);
        double vz = scaleH * (cand == 0 ? t.velZ : t.altZ[cand - 1]);
        // A knockback share scales an explosion's push the same way: motion before + share x push.
        boolean adds = cand == 0 ? t.velocityAdds : t.altAdds[cand - 1];
        p.motionX = adds ? p.motionX + vx : vx;
        p.motionY = adds ? p.motionY + vy : vy;
        p.motionZ = adds ? p.motionZ + vz : vz;
    }

    /** Plays {@code in}, whatever the tick has cost. */
    void play(BlockStates w, ClientTick t, PlayerPhysics p, Input in) {
        run(w, t, p, in.velocity, in.slowdowns, in.trig, in.sprintSpeed, in.item, in.jump, in.keys, 0.0D, 0.0D, 0.0D);
    }

    void run(BlockStates w, ClientTick t, PlayerPhysics p, Input in) {
        run(w, t, p, in.velocity, in.slowdowns, in.trig, in.sprintSpeed, in.item, in.jump, in.keys);
    }

    void run(BlockStates w, ClientTick t, PlayerPhysics p, boolean vel, int slowdowns, int trig,
             boolean sprintSpeed, boolean item, int jump, int keys) {
        if (spent()) {
            // Ends nowhere near the client: no input is closer by it, and none lands.
            p.copyFrom(start);
            p.x = FAR;
            p.uncertain = false;
            p.limit.cut = false;
            return;
        }
        run(w, t, p, vel, slowdowns, trig, sprintSpeed, item, jump, keys, 0.0D, 0.0D, 0.0D);
    }

    void run(BlockStates w, ClientTick t, PlayerPhysics p, boolean vel, int slowdowns, int trig,
             boolean sprintSpeed, boolean item, int jump, int keys, double cx, double cy, double cz) {
        if (start.struck != slowdowns > 0 || begunIn != dig.mix()) {
            start.struck = slowdowns > 0;
            begunIn = dig.mix();
            start.start = null;
        }
        if (start.start == null && Protocols.modernCollision(t.protocol)) {
            start.fluids.begin(w);
        }
        p.copyFrom(start);
        p.trig = trig;
        p.toldGround = t.onGround ? 1 : -1;
        int e = effCombo;
        if (e != 0 && (!t.effectMix || (e & 1) != 0)) {
            p.moveSpeed = sprintSpeed ? t.altSprintSpeed : t.altWalkSpeed;
        } else {
            p.moveSpeed = sprintSpeed ? t.sprintSpeed : t.walkSpeed;
        }
        if (e != 0 && (!t.effectMix || (e & 2) != 0)) {
            p.jumpBoost = t.altJumpBoost;
        }
        p.corrX = cx;
        p.corrY = cy;
        p.corrZ = cz;
        if (vel) {
            push(p, t, velCand, scaleH, scaleV);
        } else if (scaleStart) {
            p.motionX *= scaleH;
            p.motionY *= scaleV;
            p.motionZ *= scaleH;
        }
        int hits = slowdowns == MAX_SLOWDOWNS ? Math.min(t.attacks, MOST_HITS) : slowdowns;
        for (int i = 0; i < hits; i++) {
            p.motionX *= KnockbackShare.HIT_SLOWDOWN;
            p.motionZ *= KnockbackShare.HIT_SLOWDOWN;
        }
        if (jump == HELD) {
            p.jumpTicks = 2;
        }
        p.tick(w, FORWARD[keys], STRAFE[keys], jump != NO_JUMP, item);
        simulations++;
    }
}
