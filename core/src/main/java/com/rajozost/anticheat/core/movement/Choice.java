package com.rajozost.anticheat.core.movement;

/** The input whose tick ends closest to the client, and what it started from. */
final class Choice {

    final PlayerPhysics end = new PlayerPhysics();
    boolean usedVelocity;
    /** An idle tick before the chosen one took the velocity {@link #usedCand} ({@link IdleTicks#idlePush}). */
    boolean idleTook;
    /**
     * The velocity choices ({@code 1 << v}: v 0 none, 1 the newest, 2 and on {@link ClientTick#velAlts}) of the tried
     * ticks that ended where the chosen one did, the chosen one's included ({@link MovementPredictor#velocityTies}).
     */
    int tieMask;
    /**
     * The velocity the chosen tick applied: 0 the newest ({@code ClientTick.vel*}), from 1 {@code ClientTick.alt*[k -
     * 1]}.
     */
    int usedCand;
    int startIndex;
    int variant;
    int keys;
    boolean jump;
    /**
     * The chosen tick's jump key: {@link InputRun#NO_JUMP}, {@link InputRun#JUMP} or {@link InputRun#HELD}.
     */
    int jumpKey;
    boolean item;
    /** {@link #end} was played with the item in use; {@link #item} is also set if the same tick with one ends alike. */
    boolean playedItem;
    int slowdowns;
    boolean sprintSpeed;
    int effects;
    boolean startGround;
    boolean startWeb;
    int startBody;
    boolean startSprint;
    /** It sprinted in the move, which a hit after it may have ended ({@link StartSearch}). */
    boolean startSprinting;
    boolean startCrouched;
    boolean startSneaking;
    /** Its pose slowed the keys, as far as it is known: 1.14+ do not crouch inside a block. */
    boolean startSlow;
    double startMotionX;
    double startMotionY;
    double startMotionZ;
    boolean startPastX;
    boolean startPastZ;
    int startOtherSides;
    int strider;
    boolean air;
    /** {@link DigView#pack} of the chest and anvil bounds the best input used. */
    int shared;

    /** Keeps the keys, the item, the hits and the knockback of {@code in}, the closest input so far. */
    void input(Input in, ClientTick t) {
        usedVelocity = in.velocity;
        idleTook = false;
        tieMask |= 1 << in.choice;
        keys = in.keys;
        jump = in.jump == InputRun.JUMP;
        jumpKey = in.jump;
        // Without keys an item changes nothing: it may have been in use.
        item = in.item || t.itemUse == 2 && in.keys == 0;
        playedItem = item;
        slowdowns = in.slowdowns;
        sprintSpeed = in.sprintSpeed;
    }

    /** This input was played from {@code start}. */
    void keepStart(PlayerPhysics start) {
        startGround = start.onGround;
        startWeb = start.inWeb;
        startBody = start.body;
        startSprint = start.airSprinting;
        startSprinting = start.sprinting;
        startCrouched = start.crouched;
        startSneaking = start.sneaking;
        startSlow = start.start == null || start.start.slow;
        startMotionX = start.motionX;
        startMotionY = start.motionY;
        startMotionZ = start.motionZ;
        startPastX = start.box.pastX;
        startPastZ = start.box.pastZ;
        startOtherSides = start.box.otherSides;
        strider = start.depthStrider;
    }

    /** Makes {@code start} the one this input was played from. */
    void restoreStart(PlayerPhysics start) {
        start.onGround = startGround;
        start.inWeb = startWeb;
        start.body = startBody;
        start.start = null;
        start.airSprinting = startSprint;
        start.sprinting = startSprinting;
        start.crouched = startCrouched;
        start.sneaking = startSneaking;
        start.motionX = startMotionX;
        start.motionY = startMotionY;
        start.motionZ = startMotionZ;
        start.box.pastX = startPastX;
        start.box.pastZ = startPastZ;
        start.box.otherSides = startOtherSides;
        start.depthStrider = strider;
        start.flying = end.flying;
    }
}
