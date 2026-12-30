package com.rajozost.anticheat.core.movement;

/**
 * What {@link MovementPredictor} found out about the last tick, for the checks: how far the client was from every tick
 * it can make, which one came closest, and what it says of a knockback, the keys and the ground.
 */
public abstract class PredictedTick {

    /** The world the inputs are played in, with every two-state block as one of its states. */
    final DigView dig = new DigView();
    /** Piston moves the client may be playing ({@link PistonHypotheses}). */
    final PistonHypotheses pistons = new PistonHypotheses();
    final Verdict verdict = new Verdict();
    final Choice chosen = new Choice();
    final ClientState client = new ClientState(dig);
    final TickStart from = new TickStart();
    final InputSearch search = new InputSearch(dig, pistons, chosen, client);
    final EitherBlocks blocks = new EitherBlocks(dig, search);
    final WebHold webs = new WebHold(dig, blocks);
    final ShiftedStart shifts = new ShiftedStart(dig, chosen, client, search, verdict, from);
    final InputJudge inputs = new InputJudge(dig, blocks, chosen, client, search, verdict, from);
    final KnockbackShare knockback = new KnockbackShare(chosen, client, search, verdict, from.options);
    final TickFollower follower =
            new TickFollower(dig, blocks, webs, chosen, client, search, shifts, verdict, from);

    PredictedTick() {
    }

    public boolean judged() {
        return verdict.judged;
    }

    /** Distance (blocks) between the sent position and the closest legit prediction. */
    public double offset() {
        return verdict.offset;
    }

    /** The offset a legit tick can have here: rounding plus the slack of positions the client did not send. */
    public double tolerance() {
        return verdict.tolerance;
    }

    /**
     * The velocity choices of the last tick that ended where the chosen one did, the chosen one's included
     * ({@code 1 << v}: v 0 none, 1 the newest, from 2 {@code ClientTick.alt*[v - 2]}): the client may have taken any of
     * them. 0 if no tick was found.
     */
    public int velocityTies() {
        return search.runs.found ? chosen.tieMask : 0;
    }

    /**
     * True if the chosen prediction, or an idle tick before it, applied one of the tick's velocities (the caller drops
     * it from its queue).
     */
    public boolean usedVelocity() {
        return chosen.usedVelocity || chosen.idleTook;
    }

    /** Whether the last tick's pose slowed the keys of a 1.14+ client, or that is not known. */
    public boolean maybeSlowed() {
        return !client.known || !search.runs.found || chosen.startSlow || (client.state.body & Body.UNSURE) != 0;
    }

    /** States kept for the next tick besides the followed one (a tie that left different states), for tests. */
    int keptStarts() {
        return client.altStartCount;
    }

    /**
     * With {@link Choice#usedVelocity}: which one, 0 the newest ({@code ClientTick.vel*}), from 1 {@code
     * ClientTick.alt*[k - 1]}.
     */
    public int usedCandidate() {
        return chosen.usedCand;
    }

    /**
     * The last tick failed strictly, and the same inputs with only a share of the knockback explain it
     * (see {@link KnockbackShare#find}).
     */
    public boolean knockbackFound() {
        return knockback.found;
    }

    /** The share found was of an explosion's push ({@code S27}, added to the motion), not of an S12. */
    public boolean knockbackExplosion() {
        return knockback.explosion;
    }

    /** The found tick ignored the velocity altogether (shares 0). */
    public boolean knockbackIgnored() {
        return knockback.ignored;
    }

    /** Horizontal share of the knockback the found tick kept (1 if its move does not tell). */
    public double knockbackH() {
        return knockback.horizontal;
    }

    /** Vertical share of the knockback the found tick kept (1 if its move does not tell, as with a jump). */
    public double knockbackV() {
        return knockback.vertical;
    }

    /** 0 if the found tick is the one the velocity arrived in, else how many ticks after it the motion was cut. */
    public int knockbackTick() {
        return knockback.tick;
    }

    /** The client's on-ground differs from the closest prediction's (NoFall, or a ground spoof). */
    public boolean groundMismatch() {
        return verdict.groundMismatch;
    }

    /**
     * For a sent position: how far from it the closest tried tick ends that has the client's on-ground
     * ({@link Double#MAX_VALUE} if none). Every input is tried when the closest one's on-ground differs (a tick with
     * the other on-ground never ends the search), so this is the whole search's answer.
     */
    public double groundOffset() {
        return search.groundOffset;
    }

    public double predictedX() {
        return verdict.predictedX;
    }

    /** True if the last tick was predicted (the state is followed); the predicted values below are this tick's. */
    public boolean followed() {
        return client.known;
    }

    /** The closest prediction ends in water, lava, cobweb or on a ladder: 1.8.9 clears (or caps) the fall there. */
    public boolean predictedFallReset() {
        return chosen.end.inWater || chosen.end.inLava || chosen.end.inWeb || chosen.end.onLadder;
    }

    /** Vertical motion after the closest prediction's move. */
    public double predictedMotionY() {
        return chosen.end.motionY;
    }

    /** Motion along x after the closest prediction's move (what the client holds going into the next tick). */
    public double predictedMotionX() {
        return chosen.end.motionX;
    }

    /** Motion along z after the closest prediction's move. */
    public double predictedMotionZ() {
        return chosen.end.motionZ;
    }

    public double predictedY() {
        return verdict.predictedY;
    }

    public double predictedZ() {
        return verdict.predictedZ;
    }

    /**
     * The rule the last tick broke, null if none: strictly judged and within the tolerance, but no input that keeps
     * the rules it was held to ends there. {@link InputRule#WALL}: reported sprinting after a tick against a wall.
     */
    public InputRule broken() {
        return inputs.broken;
    }

    /**
     * With {@link InputJudge#broken}: how far the closest input that keeps every rule ends from the sent position, at
     * most 1 (also if there is none); for {@link InputRule#WALL} how much of the wanted move the wall took.
     */
    public double brokenBy() {
        return inputs.brokenBy;
    }

    /** Whether the last tick was held to {@code rule} (one that is judged by where the tick ends). */
    public boolean heldTo(InputRule rule) {
        return (inputs.rules & rule.bit()) != 0;
    }

    /**
     * With {@link InputJudge#broken}: copies the closest tick that keeps every rule into {@code out} (a setback
     * target).
     */
    public void copyAllowed(PlayerPhysics out) {
        out.copyFrom(inputs.allowed);
    }

    /** {@link InputRule#STOP}: the last tick was asked for ({@link ClientTick#nextStop}) and certainly hit no wall. */
    public boolean wallFree() {
        return inputs.wallFree;
    }

    /**
     * KillAuraH: the index of the last tick's keys when only they explain it (strict, landed, no block touched, no
     * tie, not in a liquid or on a ladder), else -1.
     */
    public int certainKeys() {
        return inputs.keysCertain ? chosen.keys : -1;
    }

    /** The chosen keys: forward (-1..1). */
    public int forward() {
        return InputRun.FORWARD[chosen.keys];
    }

    /** The chosen keys: strafe (-1..1). */
    public int strafe() {
        return InputRun.STRAFE[chosen.keys];
    }

    /**
     * The last tick was a jump off the ground that ended exactly on the sent position ({@link Margins#JUMP_LANDED}),
     * with no block it could not know: no input without the jump key ends there.
     */
    public boolean groundJump() {
        return follower.groundJump;
    }

    /**
     * What the last tick's miss looks like, for staff (PredictionA's alert names it; the verdict is the same): in a
     * web, in a liquid, on a ladder, against a wall, up, down, faster or slower than every legit move. Only for a
     * tick with an exact position; computed on demand, no allocation.
     */
    public String missKind(ClientTick t) {
        double dy = t.y - verdict.predictedY;
        double sentH = Math.hypot(t.x - search.start.x, t.z - search.start.z);
        double predH = Math.hypot(verdict.predictedX - search.start.x, verdict.predictedZ - search.start.z);
        double dh = sentH - predH;
        boolean up = dy > 0.0D && dy >= Math.abs(dh);
        if (search.start.inWeb || chosen.end.inWeb) {
            return "NoWeb";
        }
        if (chosen.end.flying) {
            // Allowed flight (/fly, double jump) moved faster or higher than its fly speed lets it.
            return up ? "FlyUp" : dh > 0.0D ? "FlySpeed" : "FlyMove";
        }
        if (chosen.end.glided) {
            return "ElytraFly";
        }
        if (search.start.inWater || search.start.inLava || chosen.end.inWater || chosen.end.inLava) {
            return up ? "Jesus" : dh > 0.0D ? "WaterSpeed" : "Liquid";
        }
        if ((search.start.onLadder || chosen.end.onLadder) && dy > 0.0D) {
            return "FastLadder";
        }
        if ((search.start.collidedHorizontally || chosen.end.collidedHorizontally) && up && !t.onGround) {
            return "Spider";
        }
        boolean arc = follower.jumpArc >= 0 && follower.jumpArc <= TickFollower.JUMP_ARC_TICKS;
        if (up) {
            return t.onGround ? "Step" : arc && follower.jumpArc == 0 ? "HighJump" : "Fly";
        }
        if (dy < 0.0D && -dy >= Math.abs(dh)) {
            // Within a jump: a lower or shorter hop than vanilla (LowHop, Y-port speed).
            return arc ? "LowHop" : "FastFall";
        }
        if (dh > 0.0D) {
            // Faster than the jump allows while hopping: Bhop/Strafe speed (holding space alone is vanilla).
            return arc || chosen.jump ? "Bhop" : "Speed";
        }
        return chosen.usedVelocity ? "Velocity" : "Slow";
    }

    public boolean jumped() {
        return chosen.jump;
    }

    /** The sine table the client uses as far as its ticks tell: a {@code PlayerPhysics.TRIG_*} value. */
    public int trig() {
        return client.preferTrig;
    }

    /** The predicted on-ground state after the last tick. */
    public boolean predictedOnGround() {
        return chosen.end.onGround;
    }

    /** Copies the closest prediction's whole state after the last tick into {@code out} (a setback target run on). */
    public void copyPredicted(PlayerPhysics out) {
        out.copyFrom(chosen.end);
    }

    /** The followed client state (tests). */
    PlayerPhysics state() {
        return client.state;
    }

    public long judgedTicks() {
        return verdict.judgedTicks;
    }

    /** Judged ticks with the state fully known (tolerance {@link Margins#EPSILON}). */
    public long strictTicks() {
        return verdict.strictTicks;
    }

    /** True if the last tick was judged with the state fully known. */
    public boolean strict() {
        return verdict.strict;
    }

    /** One-tick simulations run so far (cost). */
    public long simulations() {
        return search.runs.simulations;
    }
}
