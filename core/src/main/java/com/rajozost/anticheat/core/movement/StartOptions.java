package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** What a tick tries both ways from one start: the jump key, the on-ground it starts with, the Depth Strider level. */
final class StartOptions {

    /** The jump key may do something from here. */
    boolean mayJump;
    /** {@link InputRun#HELD} is tried as well. */
    boolean jumpHeld;
    /** The start's on-ground, and whether the other one is tried as well. */
    boolean ground;
    boolean eitherGround;
    /** Depth Strider only matters in water; not knowing the boots, every level is tried there. */
    int striderFrom;
    int striderTo;

    /** The last jump key to try, from {@link InputRun#NO_JUMP}. */
    int jumpKeys() {
        return !mayJump ? InputRun.NO_JUMP : jumpHeld ? InputRun.HELD : InputRun.JUMP;
    }

    boolean anyStrider() {
        return striderTo > striderFrom;
    }

    /**
     * What {@code start} leaves open. {@code nearLiquid}: it, or the start of the idle ticks that led there, has
     * a liquid that near ({@link Surroundings#nearLiquid}); {@code groundOpen}: {@link TickStart#groundOpen}.
     */
    void fill(PlayerPhysics start, ClientState client, BlockStates w, ClientTick t, boolean nearLiquid,
              boolean groundOpen) {
        // The jump key only matters on the ground or in a liquid, which this tick's start decides (the water test
        // runs at its beginning): tried unless the player is clearly in the air. Flying, it lifts the player anywhere.
        boolean liquid = start.inWater || start.inLava || nearLiquid;
        start.dry = !liquid;
        boolean groundSetback = t.setbackGround == ClientTick.SETBACK_GROUND;
        boolean airSetback = t.setbackGround == ClientTick.SETBACK_AIR;
        mayJump = start.onGround || liquid || groundOpen && client.lastReportedGround && !airSetback
                || groundSetback || t.mayFly() || Surroundings.climbJump(w, start, t);
        jumpHeld = heldClimbs(start, client, w);
        // While not settled the start's on-ground may be wrong: the client's report is tried as well.
        ground = start.onGround;
        eitherGround = (groundOpen || airSetback) && client.lastReportedGround != start.onGround || groundSetback;
        boolean anyStrider = t.depthStrider < 0 && liquid;
        striderFrom = anyStrider ? 0 : Math.max(0, t.depthStrider);
        striderTo = anyStrider ? 3 : striderFrom;
    }

    /**
     * 1.14+ on the ground beside or on a ladder or vine: the jump key held within 10 ticks of the last jump (a low
     * ceiling) does not jump, but climbs. In the air the jump key never jumps, so there it is the same as {@link
     * InputRun#JUMP}.
     */
    private static boolean heldClimbs(PlayerPhysics start, ClientState client, BlockStates w) {
        return w.protocol() >= Protocols.V1_14 && (start.onGround || client.lastReportedGround)
                && Surroundings.climbNear(w, start.x, start.y, start.z);
    }
}
