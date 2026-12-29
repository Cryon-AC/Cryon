package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** A tick that landed, but by an input the client's own code does not allow in it ({@link InputRule}). */
final class InputJudge {

    private final DigView dig;
    private final EitherBlocks blocks;
    private final Choice chosen;
    private final ClientState client;
    private final InputSearch search;
    private final Verdict verdict;
    private final TickStart from;

    /** {@link InputSearch#start} of the chosen tick while {@link #judgeInput} tries the others. */
    private final PlayerPhysics chosenStart = new PlayerPhysics();
    /** What the other start being tried leaves open. */
    private final StartOptions otherOptions = new StartOptions();
    /** 1.18+, InputRule.WALL: the other keys tried for a minor wall ({@link #minorWallPossible}). */
    private final PlayerPhysics minorTrial = new PlayerPhysics();
    /** The {@link InputRule}s the last tick was held to by where it ended, as bits. Cleared first in every tick. */
    int rules;
    /** The rule the last tick broke, null none, and how far the closest input that keeps every rule ends from it. */
    InputRule broken;
    double brokenBy;
    /** With {@link #broken}: the closest tick that keeps every rule. */
    final PlayerPhysics allowed = new PlayerPhysics();
    /** The tick's {@link ClientTick#keys}, with {@link InputRule#KEYS}. */
    private int reported;
    /** 1.13+ in water, or the tick that leaves it: the sprint follows a swim's rules, not the walk's. */
    private boolean swimRules;
    // InputRule.WALL: the last judged tick certainly ended against a wall (no input that did not hit one lands there).
    private boolean wallCertain;
    private double wallCertainClip;
    private boolean wallBefore;
    private double clipBefore;
    private boolean freeBefore;
    // KillAuraH: the last tick's keys are the only ones that explain it.
    boolean keysCertain;
    // InputRule.STOP: the last tick (asked for with Tick#nextStop) certainly hit no wall: strict, landed, and no block
    // anywhere along the box it swept, so isCollidedHorizontally was false for every input that ends there.
    boolean wallFree;
    /**
     * InputRule.STOP: how far beyond the swept box a block still counts as a wall that may have been touched (the sent
     * position is exact; this covers rounding of the client's box and the tolerance of the inputs that end there).
     */
    private static final double WALL_MARGIN = 1.0E-4D;
    /**
     * A clip this small is not judged: the 1.8.9 test is {@code x != wanted}, and a clip near rounding could fall
     * either way between the model and the client.
     */
    private static final double WALL_CLIP = 1.0E-6D;

    InputJudge(DigView dig, EitherBlocks blocks, Choice chosen, ClientState client, InputSearch search,
            Verdict verdict, TickStart from) {
        this.dig = dig;
        this.blocks = blocks;
        this.chosen = chosen;
        this.client = client;
        this.search = search;
        this.verdict = verdict;
        this.from = from;
    }

    /** Before a tick: nothing broken, and what the last one proved about its wall kept for this one. */
    void begin() {
        wallBefore = wallCertain;
        clipBefore = wallCertainClip;
        freeBefore = wallFree;
        wallCertain = false;
        wallFree = false;
        keysCertain = false;
        rules = 0;
        broken = null;
        brokenBy = 0.0D;
    }

    /** After a tick whose inputs were not all tried: nothing was proved. */
    void giveUp() {
        broken = null;
        rules = 0;
        wallCertain = false;
        keysCertain = false;
        wallFree = false;
    }

    /**
     * A tick that landed, but by an input the client's own code does not allow in it ({@link InputRule}): the closest
     * input that keeps every rule it was held to is looked for, over every start, velocity and attack {@link
     * InputSearch#search} tries. If none ends within the tolerance, the tick broke the rule.
     */
    void judgeInput(BlockStates w, ClientTick t) {
        // 1.13+ in water the sprint follows other rules (a swim keeps it without the forward key, and against a wall),
        // and so it does in the tick that leaves it (the client goes by the eyes of the tick before).
        swimRules = Protocols.modernCollision(t.protocol)
                && (chosen.end.inWater || (chosen.startBody & (Body.SWIMS | Body.EYES_WET)) != 0);
        if (from.idleSeen || from.pistons != 0 || chosen.end.glided || search.ties.edged) {
            // After idle ticks that may have run, their unknown keys and this tick's can make up for each other. Beside
            // a moving piston only the chosen of its places would be tried again. Maybe held at an edge, no key shows.
            return;
        }
        if (!verdict.judged || !verdict.strict || !t.exact || !(verdict.score <= verdict.tolerance)) {
            return;
        }
        boolean mayFly = t.mayFly();
        boolean forward = InputRun.FORWARD[chosen.keys] == 1;
        InputRule first = null;
        if (t.itemSure && !mayFly) {
            // EntityPlayerSP.onLivingUpdate multiplies both inputs by 0.2 while the item is in use.
            rules |= InputRule.ITEM.bit();
            first = chosen.item ? null : InputRule.ITEM;
        }
        if (t.windowSure && !mayFly) {
            // With a screen open the client reads no movement key and no jump.
            rules |= InputRule.WINDOW.bit();
            first = first == null && (chosen.keys != 0 || chosen.jump) ? InputRule.WINDOW : first;
        }
        if (t.sprinting && !swimRules && !t.speedEither) {
            // EntityPlayerSP.onLivingUpdate stops the sprint before the move when moveForward < 0.8: with the forward
            // key up, or sneaking (MovementInputFromOptions scales the input by 0.3; a tick reported sprinting and
            // sneaking moved at walk speed).
            if (!t.sneaking) {
                rules |= InputRule.FORWARD.bit();
                first = first == null && !forward ? InputRule.FORWARD : first;
            } else if (t.sneakStops && chosen.startSlow && !mayFly && !from.mixedBlocks) {
                // Two dug blocks of which one may be broken were only tried all-or-nothing: no proof then (as STOP).
                rules |= InputRule.SNEAK.bit();
                first = first == null ? InputRule.SNEAK : first;
            }
        }
        if (t.hitSure && t.attacks > 0) {
            // EntityPlayer.attackTargetEntityWithCurrentItem: motionX and motionZ x0.6, then setSprinting(false).
            rules |= InputRule.HIT.bit();
            first = first == null && chosen.slowdowns == 0 ? InputRule.HIT : first;
        }
        // 1.9+ ticks always try both item states; the caller asks only where the client surely uses none.
        if (t.stopJudged && freeBefore && (t.itemUse == 0 || Protocols.newerThan18(t.protocol) && !chosen.item)
                && !t.sneaking && !mayFly && !swimRules
                && !(t.protocol == Protocols.V1_21_4 && Body.slow(chosen.startBody))
                        && !chosen.end.uncertain
                && !chosen.end.inWater && !chosen.end.inLava && !chosen.end.onLadder && !from.mixedBlocks) {
            // The sprint stops only when moveForward < 0.8, the last move hit a wall, or the food is 6 or less. With
            // the tick before wall-free and the rest excluded by the caller, the forward key must have been up. A swim
            // has its own stops, and 1.21.4 stops one whose pose crouches or crawls (LocalPlayer.isMovingSlowly).
            rules |= InputRule.STOP.bit();
            first = first == null && forward ? InputRule.STOP : first;
        }
        if (t.keys >= 0 && !mayFly) {
            first = reportedKeys(t.keys, first);
        }
        if (first != null) {
            judgeAllowed(w, t, first);
        }
    }

    /** {@link InputRule#KEYS}: LocalPlayer.tick sends the keys its move read. Returns the first broken rule. */
    private InputRule reportedKeys(int keys, InputRule first) {
        boolean others = first == null && chosen.keys != keys;
        if (others && !keysAllowed(keys)) {
            // Keys that break the sprint's rules as well: the report alone decides.
            rules &= ~(InputRule.FORWARD.bit() | InputRule.STOP.bit());
        }
        reported = keys;
        rules |= keysAllowed(keys) ? InputRule.KEYS.bit() : 0;
        return others ? InputRule.KEYS : first;
    }

    /** The chosen input breaks {@code first}: whether another that keeps every rule of the tick ends there as well. */
    private void judgeAllowed(BlockStates w, ClientTick t, InputRule first) {
        double closest = allowedFromAny(w, t);
        if (closest > verdict.tolerance && dig.touched > 0) {
            // An allowed input may land with the blocks as their other state. In a mix of them: not played, no proof.
            if (dig.groups > 1) {
                return;
            }
            dig.air = !dig.air;
            closest = Math.min(closest, allowedFromAny(w, t));
            dig.air = !dig.air;
        }
        if (closest > verdict.tolerance) {
            broken = first;
            brokenBy = Math.min(closest, 1.0D);
        }
    }

    /** {@link #allowedOnly} from every start the tick may have; {@link InputSearch#start} is left as it was. */
    private double allowedFromAny(BlockStates w, ClientTick t) {
        double closest = allowedOnly(w, t, from.options);
        if (from.others > 0 && closest > verdict.tolerance) {
            chosenStart.copyFrom(search.start);
            for (int si = 0; si <= from.others && closest > verdict.tolerance; si++) {
                if (si == chosen.startIndex) {
                    continue;
                }
                search.prepareStart(client.start(si), t);
                otherOptions.fill(search.start, client, w, t, blocks.nearLiquid(search.start), false);
                closest = Math.min(closest, allowedOnly(w, t, otherOptions));
            }
            search.start.copyFrom(chosenStart);
        }
        return closest;
    }

    /**
     * How close any input that keeps every one of the tick's {@link #rules} ends to the sent position, over every start
     * {@link InputSearch#search} tries (Depth Strider, on-ground, velocity, attack slowdowns, sine tables, attribute
     * and effect alternatives); the closest tick is left in {@link #allowed}. {@link InputSearch#start} is left as the
     * chosen tick set it. Runs only on a tick whose chosen input breaks a rule (hardly ever for legit play).
     */
    private double allowedOnly(BlockStates w, ClientTick t, StartOptions open) {
        double min = Double.MAX_VALUE;
        boolean still = (rules & InputRule.WINDOW.bit()) != 0;
        boolean walk = (rules & InputRule.SNEAK.bit()) != 0;
        boolean used = (rules & InputRule.ITEM.bit()) != 0;
        int slowed = (rules & InputRule.HIT.bit()) != 0 ? 1 : 0;
        boolean ground = search.start.onGround;
        int strider = search.start.depthStrider;
        int eff = search.runs.effCombo;
        boolean sprinting = search.start.sprinting;
        boolean airSprinting = search.start.airSprinting;
        search.start.sprinting = sprinting && !walk;
        search.trial.around.recall();
        search:
        for (int ds = open.striderFrom; ds <= open.striderTo; ds++) {
            if (t.otherStrider(ds)) {
                continue;
            }
            search.start.depthStrider = ds;
            for (int g = 0; g <= (open.eitherGround ? 1 : 0); g++) {
                search.start.onGround = open.ground == (g == 0);
                for (int v = 0; v <= 1 + t.velAlts; v++) {
                    boolean vel = v >= 1;
                    if (vel ? t.velocity == 0 : t.velocity == 2) {
                        continue;
                    }
                    search.runs.velCand = vel ? v - 1 : 0;
                    for (int k = slowed; k <= Math.min(t.attacks, InputRun.MAX_SLOWDOWNS); k++) {
                        for (int m = 0; m <= 2; m++) {
                            // Two speeds: the attribute's either (speedEither), or walking after either sprint state.
                            for (int sp = 0; sp <= (walk || t.speedEither ? 1 : 0); sp++) {
                                search.start.airSprinting = walk && sp == 1 ? !airSprinting : airSprinting;
                                boolean sprintSpeed = !walk && (sp == 0 ? t.sprinting : !t.sprinting);
                                for (int u = 0; u <= (t.itemUse == 2 && !used ? 1 : 0); u++) {
                                    boolean item = used || (t.itemUse == 2 ? u == 0 : t.itemUse == 1);
                                    for (int e = 0; e < t.effects(); e++) {
                                        search.runs.effCombo = e;
                                        for (int j = 0; j <= (still ? InputRun.NO_JUMP : open.jumpKeys()); j++) {
                                            if (j == InputRun.NO_JUMP && e != 0 && t.jumpOnly(e)) {
                                                continue;
                                            }
                                            for (int keys = 0; keys < 9; keys++) {
                                                if (!keysAllowed(keys)) {
                                                    continue;
                                                }
                                                search.runs.run(w, t, search.trial, vel, k, m, sprintSpeed, item, j,
                                                        keys);
                                                // Where a block not known may have stopped it, it is no proof.
                                                double score = search.trial.uncertain ? 0.0D
                                                        : search.reach.leastFrom(search.trial, t.x, t.y, t.z, search.faces);
                                                if (score < min) {
                                                    min = score;
                                                    allowed.copyFrom(search.trial);
                                                    if (min <= verdict.tolerance) {
                                                        // Explained by an allowed input: nothing to judge.
                                                        break search;
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        search.trial.around.forget();
        search.start.onGround = ground;
        search.start.depthStrider = strider;
        search.start.sprinting = sprinting;
        search.start.airSprinting = airSprinting;
        search.runs.effCombo = eff;
        search.runs.velCand = 0;
        return min;
    }

    /**
     * What the tick, now followed, proved of its keys and its wall. {@link InputRule#WALL}: {@code
     * EntityPlayerSP.onLivingUpdate} stops the sprint before the move when the last move hit a wall ({@code
     * isCollidedHorizontally}), after any start, so a tick reported sprinting had no wall clip the tick before. "Hit a
     * wall" only when the last tick was strict, landed exactly, and no input that missed every wall ends there
     * (pressing into a wall and walking along it can end in the same place). 1.9+: not after idle ticks the client may
     * have run without a packet (the last of them sets the collision the stop reads), nor one that fell into water.
     */
    void close(BlockStates w, ClientTick t) {
        if (!verdict.judged || !verdict.strict || !t.exact || !(verdict.offset <= verdict.tolerance)) {
            return;
        }
        PlayerPhysics end = chosen.end;
        boolean alone = verdict.spread == 0.0D && dig.touched == 0;
        keysCertain = alone && !end.bumped && !end.inWater && !end.inLava && !end.onLadder;
        if (wallBefore && broken == null && t.ghosts == 0 && t.sprinting && !swimRules) {
            broken = InputRule.WALL;
            brokenBy = clipBefore;
        }
        if (alone && !end.uncertain && !swimRules && client.state.collidedHorizontally
                && client.state.clipH > WALL_CLIP && search.minFreeScore > verdict.tolerance
                && !(Protocols.minorWallKeepsSprint(t.protocol) && minorWallPossible(w, t))) {
            wallCertain = true;
            wallCertainClip = client.state.clipH;
        }
        if (t.nextStop && !end.uncertain && !from.mixedBlocks) {
            // InputRule.STOP: isCollidedHorizontally for the next tick's stop test comes from this move. A clipped
            // input ends flush against a block inside the box swept from the start to where it ends (y, then x, then
            // z, each monotone; a step is only tried after a clip), so with no block there no input that ends here hit
            // one. But a step up around a block below another may end clear of both: not where the chosen input was
            // clipped.
            wallFree = !end.collidedHorizontally
                    && search.start.walls.sweepFree(w, t.x, t.y, t.z, WALL_MARGIN + from.posSlack + verdict.tolerance)
                    && dig.touched == 0;
        }
    }

    /** Whether the tick's {@link #rules} allow these movement keys. */
    private boolean keysAllowed(int keys) {
        boolean forward = InputRun.FORWARD[keys] == 1;
        return !((rules & InputRule.WINDOW.bit()) != 0 && keys != 0
                || (rules & InputRule.KEYS.bit()) != 0 && keys != reported
                || (rules & InputRule.FORWARD.bit()) != 0 && !forward
                || (rules & InputRule.STOP.bit()) != 0 && forward);
    }

    /** Half a degree past {@code isHorizontalCollisionMinor}'s 8 (the sine table, the move's rounding). */
    private static final double MINOR_WALL = (double) 0.13962634F + 0.0087D;
    /** Keys whose direction is this much farther from the chosen move are not tried for a minor wall (2 degrees). */
    private static final double MINOR_NEAR = MINOR_WALL + 0.035D;

    /**
     * 1.18+: the chosen tick may have left a minor wall ({@link #minorWall}) with the keys of any input that ends
     * within the tolerance (a wall can take what tells keys apart: in a corner they all end alike, and the search stops
     * at the first). Only keys pointing within {@link #MINOR_NEAR} of the move are run (at most two of the eight), with
     * each knockback, item, jump, speed and hit choice the search had; only on a tick that would prove a wall
     * otherwise.
     */
    private boolean minorWallPossible(BlockStates w, ClientTick t) {
        double mx = client.state.x - search.start.x;
        double mz = client.state.z - search.start.z;
        for (int keys = 1; keys < 9; keys++) {
            if (!minorWall(t.yaw, keys, mx, mz, MINOR_NEAR)) {
                continue;
            }
            if (keys == chosen.keys && minorWall(t.yaw, keys, mx, mz, MINOR_WALL)) {
                return true;
            }
            for (int v = 0; v <= 1; v++) {
                boolean vel = v == 1;
                if (vel ? t.velocity == 0 : t.velocity == 2) {
                    continue;
                }
                for (int k = 0; k <= Math.min(t.attacks, InputRun.MAX_SLOWDOWNS); k++) {
                    for (int s = 0; s <= (t.speedEither ? 1 : 0); s++) {
                        boolean sprintSpeed = s == 0 ? t.sprinting : !t.sprinting;
                        for (int u = 0; u <= (t.itemUse == 2 ? 1 : 0); u++) {
                            boolean item = t.itemUse == 2 ? u == 0 : t.itemUse == 1;
                            for (int j = 0; j <= (from.options.jumpHeld ? InputRun.HELD : InputRun.JUMP); j++) {
                                search.runs.velCand = vel && chosen.usedVelocity ? chosen.usedCand : 0;
                                search.runs.effCombo = chosen.effects;
                                search.runs.run(w, t, minorTrial, vel, k, chosen.end.trig, sprintSpeed, item, j, keys);
                                search.runs.velCand = 0;
                                if (minorTrial.collidedHorizontally && search.score(t, minorTrial) <= verdict.tolerance
                                        && minorWall(t.yaw, keys, minorTrial.x - search.start.x, minorTrial.z
                                                - search.start.z,
                                        MINOR_WALL)) {
                                    return true;
                                }
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * 1.18+ {@code LocalPlayer.isHorizontalCollisionMinor}: the move a wall left (x, z) is within {@code limit} radians
     * of the direction of {@code keys} at {@code yaw} (8 degrees, so the wall keeps the sprint; with
     * {@link #MINOR_WALL}'s half-degree margin near the bound counts as minor, no proof). No keys or a move under
     * {@code 1.0E-5F} squared is never minor.
     */
    private static boolean minorWall(float yaw, int keys, double mx, double mz, double limit) {
        double rad = (double) (yaw * 0.017453292F);
        double sin = Math.sin(rad);
        double cos = Math.cos(rad);
        double strafe = InputRun.STRAFE[keys];
        double forward = InputRun.FORWARD[keys];
        double ix = strafe * cos - forward * sin;
        double iz = forward * cos + strafe * sin;
        double inputSq = ix * ix + iz * iz;
        double moveSq = mx * mx + mz * mz;
        if (inputSq < (double) 1.0E-5F || moveSq < (double) 1.0E-5F) {
            return false;
        }
        double cosAngle = (ix * mx + iz * mz) / Math.sqrt(inputSq * moveSq);
        return Math.acos(Math.max(-1.0D, Math.min(1.0D, cosAngle))) < limit;
    }
}
