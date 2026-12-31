package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** What the engine knows of the client between two ticks: its state, how exactly, and the other states it may be in. */
final class ClientState {


    private final DigView dig;

    boolean lastSneaking;
    /** The radius around the last sent position a left-out position may have strayed by (this tick's client). */
    double omit = Margins.OMIT_RADIUS;

    final PlayerPhysics state = new PlayerPhysics();
    boolean known;
    /** Consecutive sent positions the prediction landed on exactly: from {@link Margins#SETTLED} on, all is known. */
    int settle;
    /** This tick starts from a teleport answer with an on-ground and a cobweb not exactly known. */
    boolean resetUnsure;
    /** This tick starts from a teleport answer, and what the client's last tick sprinted is not known. */
    boolean sprintUnsure;
    /** Since the client was last known it played ticks that were not followed: it is no new player entity. */
    boolean lost;
    /** The last tick ended in a cobweb the client may not have had ({@link BlockStates#twoStates}). */
    boolean webUnsure;
    /**
     * The last tick ended with another on-ground than the client's, and an input that touched a block not known may
     * have ended there with its (a jump under a ceiling steps back down, in the air). So may another than the one
     * followed from a start that was not exact.
     */
    boolean groundUnsure;
    /** Some of the starts of this tick glide and others do not. */
    boolean eitherGlide;
    /** The server's word on the glide may have come between the idle ticks before this one and its own keys. */
    boolean glideTurns;
    /** Such a tick was followed by nearness alone, so whether the client glides since is not known. */
    boolean glideUnsure;
    /**
     * What else the last tick may have left where the client stands against a wall, from a start only known to within
     * the slack or a wall that is not known: no motion into it along x (bit 0) or z (bit 1), and {@link #OTHER_LIFT}.
     * The position does not show it, so the next tick is tried from each of them too.
     */
    int otherStart;
    /** The vertical motion {@link #liftedY}: in a liquid or on a ladder a move against the wall is lifted after it. */
    static final int OTHER_LIFT = 4;
    double liftedY;
    double posSlack;
    double motionSlack;
    double sentX;
    double sentY;
    double sentZ;
    /**
     * How far from {@link #sentX} the tick's teleport put the client, when the packet taken for its answer may have
     * been a tick's instead ({@link ClientTick#resetDoubt}): that one reported the place, so a position left out after
     * it is within the threshold of there. 0: only {@link #sentX}.
     */
    double answerGap;
    /** {@link InputSearch#score} of a tick near the teleport's place alone: less than any other difference. */
    static final double ANSWER_TIE = 1.0E-9D;
    double answerX;
    double answerY;
    double answerZ;
    boolean lastReportedGround;
    boolean lastSprinting;
    private float lastWalkSpeed;
    private float lastSprintSpeed;
    /** The speed of the idle ticks before a tick: that of the tick, {@link #LAST_SPEED} or {@link #OTHER_SPEED}. */
    int idleSpeed;
    /** The speed of the tick before: the server changed it after the idle ones. */
    static final int LAST_SPEED = 1;
    /** {@link ClientTick#altWalkSpeed}: the server's change may have come with the idle ones. */
    static final int OTHER_SPEED = 2;
    /** The last tick's chosen flight: tried first when the client may have moved either way. */
    boolean lastFlying;
    int lastKeys;
    /** The last tick with a movement key was explained by an item in use: tried first where either may be. */
    boolean lastItem;
    int preferTrig;
    /** Most other states a tick that ended alike with several inputs keeps as the next tick's starts. */
    static final int MAX_TIE_STARTS = 2;
    /** As {@link #MAX_TIE_STARTS} where the Depth Strider level is not known (two levels of three states). */
    static final int MAX_LEVEL_STARTS = 5;
    /**
     * The other states the last tick may have left (it ended alike with inputs that leave different states, from an
     * exact start): the next tick is searched from each of them besides {@link #state}, and judged as strictly.
     */
    final PlayerPhysics[] altStarts = new PlayerPhysics[KnockbackStates.MAX - 1];
    int altStartCount;
    /** {@link #altStarts} are the other Depth Strider levels of a motion still being learned: judged as loosely. */
    boolean altLearning;
    /**
     * In water with the Depth Strider level not known, a tick left more states than were kept, of different poses: not
     * learned from the moves, so nothing is until a tick lands exactly.
     */
    boolean poseLost;
    /**
     * Ticks since the last tick that applied an S12 (0 = this one); above {@link MovementPredictor#KNOCKBACK_TICKS} =
     * none.
     */
    int sinceVelocity = Integer.MAX_VALUE;
    /**
     * After a tick on the ground whose position the client left out: the longest its move can have been, for the first
     * sent position after it (the floor is only looked at then, not in every tick of a player who stands); else -1.
     */
    double leftOutMove = -1.0D;
    /** {@link MoveReach#edgeHidesAll}: how many ticks edges have hidden a motion of which nothing is known. */
    int hiddenTicks;

    ClientState(DigView dig) {
        this.dig = dig;
    }

    /** Whether the last tick ended, for all that is known, in a cobweb or a liquid or on slime: the next one shows it. */
    boolean mayBeHeld() {
        for (int i = 0; i <= altStartCount; i++) {
            PlayerPhysics p = start(i);
            if (p.inWeb || p.bounced || p.inWater || p.inLava) {
                return true;
            }
        }
        return webUnsure;
    }

    /** The start {@code i} of a tick: 0 {@link #state}, from 1 {@link #altStarts}. */
    PlayerPhysics start(int i) {
        return i == 0 ? state : altStarts[i - 1];
    }

    /** The square of the distance to where {@link #answerGap} says the client may have reported itself. */
    double toAnswer(double x, double y, double z) {
        double dx = x - answerX;
        double dy = y - answerY;
        double dz = z - answerZ;
        return dx * dx + dy * dy + dz * dz;
    }

    /** The square of the distance to the nearest position the client may have reported last. */
    double fromSent(double x, double y, double z) {
        double dx = x - sentX;
        double dy = y - sentY;
        double dz = z - sentZ;
        double d = dx * dx + dy * dy + dz * dz;
        return answerGap > 0.0D ? Math.min(d, toAnswer(x, y, z)) : d;
    }

    /**
     * The pose the tick leaves {@code p} in. Where that hangs on a block the client may hold either way (its own dig),
     * the pose with the other one is another start; of two that do not change together ({@link DigView#groups}) with
     * either of them alone as well.
     */
    void endPose(BlockStates w, PlayerPhysics p) {
        int before = p.body;
        int touched = dig.touched;
        int groups = dig.groups;
        boolean air = dig.air;
        dig.touched = 0;
        dig.groups = 0;
        p.poses.endPose(w);
        int body = p.body;
        int added = body;
        for (int i = 1; i < (dig.touched == 0 ? 1 : dig.groups < 2 ? 2 : 4); i++) {
            p.body = before;
            dig.air = air != ((i & 1) != 0);
            dig.split = i > 1;
            p.poses.endPose(w);
            int other = p.body;
            p.body = body;
            if (!Body.same(body, other) && !Body.same(added, other)) {
                added = other;
                body = addPose(p, other);
            }
        }
        if (dig.groups > 2) {
            p.body |= Body.UNSURE;
        }
        dig.split = false;
        dig.air = air;
        dig.touched = touched;
        dig.groups = groups;
    }

    /** {@code p} may also be in {@code other}'s pose: another start, if there is room. Returns its own. */
    private int addPose(PlayerPhysics p, int other) {
        boolean exact = exact();
        if (!exact && settle == 0 || altStartCount == altStarts.length) {
            p.body |= Body.UNSURE;
        } else {
            addStart(p).body = other;
            opened(altStartCount - 1, exact);
        }
        return p.body;
    }

    /** Whether the other starts are not all in {@link #state}'s pose. */
    boolean eitherBody() {
        boolean differ = false;
        for (int i = 0; i < altStartCount; i++) {
            differ |= !Body.same(state.body, altStarts[i].body);
        }
        return differ;
    }

    /**
     * Goes on from {@link #state} alone. The slack then stands for the motion of the others, not for their pose: a
     * crouching client jumps where a standing one meets the ceiling.
     */
    void dropStarts() {
        state.body |= eitherBody() ? Body.UNSURE : 0;
        altStartCount = 0;
    }

    /** {@code altStarts[i]}, made at its first use. */
    PlayerPhysics altStart(int i) {
        if (altStarts[i] == null) {
            altStarts[i] = new PlayerPhysics();
        }
        return altStarts[i];
    }

    /** {@code from} once more as the last of {@link #altStarts}, null if there is no room. */
    PlayerPhysics addStart(PlayerPhysics from) {
        if (altStartCount == altStarts.length) {
            return null;
        }
        PlayerPhysics a = altStart(altStartCount++);
        a.copyFrom(from);
        return a;
    }

    /** The client is in one of the starts to rounding. */
    boolean exact() {
        return settle >= Margins.SETTLED || altStartCount > 0 && !altLearning;
    }

    /** Starts were added to the first {@code n} of {@link #altStarts}, which were {@link #exact} or not. */
    void opened(int n, boolean exact) {
        if (altStartCount > n) {
            if (exact) {
                settle = 0;
            } else {
                altLearning = true;
            }
        }
    }

    /** The client may glide or spin, which the rules for a walk do not cover. */
    boolean flies() {
        if (glideUnsure) {
            return true;
        }
        for (int i = 0; i <= altStartCount; i++) {
            if ((start(i).body & Body.GLIDES) != 0 || start(i).spin > 0) {
                return true;
            }
        }
        return false;
    }

    /** Others pushed the client since its last tick ({@link InputSearch#prepareStart}): its motion is less known. */
    void pushed(ClientTick t) {
        altLearning = altStartCount > 0;
        settle = 0;
        motionSlack = Math.min(Margins.MAX_SLACK, motionSlack + t.pushSlack);
    }

    /** {@code p} at the sent position as {@code altStarts[i]}. */
    void setStart(int i, PlayerPhysics p, ClientTick t) {
        PlayerPhysics a = altStart(i);
        a.copyFrom(p);
        a.x = t.x;
        a.y = t.y;
        a.z = t.z;
        a.corrX = 0.0D;
        a.corrY = 0.0D;
        a.corrZ = 0.0D;
    }

    /** In the air: the client may have fallen up to {@code by} more or less than {@link #state} did. */
    void addFallSlack(double by) {
        if (!state.onGround) {
            state.fallSlack += by;
        }
    }

    /** A new start: the position is the client's, the motion is learned from the next tick. */
    void begin(BlockStates w, ClientTick t) {
        state.x = t.x;
        state.y = t.y;
        state.z = t.z;
        state.motionX = 0.0D;
        state.motionY = 0.0D;
        state.motionZ = 0.0D;
        state.onGround = t.onGround;
        state.inWeb = false;
        state.inWater = false;
        state.inLava = false;
        // 1.7.10's ySize after this tick's move: 0.2 x 0.4 while sneaking, at most 0.032 (taken as 0) otherwise.
        state.ySize = t.sneaking ? 0.2F * 0.4F : 0.0F;
        state.sneaking = t.sneaking;
        state.fallDistance = t.onGround ? 0.0D : Double.NaN;
        sentX = t.x;
        sentY = t.y;
        sentZ = t.z;
        posSlack = 0.0D;
        motionSlack = Margins.MAX_SLACK;
        hiddenTicks = 0;
        settle = 0;
        known = true;
        if (Protocols.newerThan18(t.protocol)) {
            // The pose it may have, the cobweb or lava it touched, a swim that may have begun.
            state.poses.skipped(w, t.x, t.y, t.z, t.sneaking, t.sprinting);
        }
        ran(t);
    }

    /** What the next tick takes for this one's: on-ground, the sprint and shift keys, the speed. */
    void ran(ClientTick t) {
        lastReportedGround = t.onGround;
        lastSprinting = t.sprinting;
        lastSneaking = t.sneaking;
        lastWalkSpeed = t.walkSpeed;
        lastSprintSpeed = t.sprintSpeed;
    }

    /** The speed of an idle tick before {@code t}, as {@link #idleSpeed} says. */
    float idleSpeed(ClientTick t, boolean sprint) {
        switch (idleSpeed) {
            case LAST_SPEED:
                return sprint ? lastSprintSpeed : lastWalkSpeed;
            case OTHER_SPEED:
                return sprint ? t.altSprintSpeed : t.altWalkSpeed;
            default:
                return sprint ? t.sprintSpeed : t.walkSpeed;
        }
    }

    /** Whether the idle ticks before {@code t} may have run at the speed {@link #idleSpeed} says, and not at its own. */
    boolean otherIdleSpeed(ClientTick t) {
        return (idleSpeed == LAST_SPEED || t.effectAlt)
                && (idleSpeed(t, false) != t.walkSpeed || idleSpeed(t, true) != t.sprintSpeed);
    }

    /**
     * Whether the client, whose positions were left out before this tick, stood the whole time: on open flat ground it
     * is exactly where it last sent, and any motion it had left would have moved it from there. It has none, then,
     * whatever was not known before (a 1.8 client sends its position every 20 ticks while it stands).
     */
    boolean stood(BlockStates w, ClientTick t) {
        return t.x == sentX && t.y == sentY && t.z == sentZ && t.onGround && lastReportedGround && t.velocity == 0
                && t.ghosts == 0 && !t.reset && !t.mayFly() && !Protocols.newerThan18(t.protocol) && plainFloorUnder(w);
    }

    /** What the last tick was is not known: neither is the motion it left. */
    void loseMotion() {
        settle = 0;
        motionSlack = Margins.MAX_SLACK;
        altStartCount = 0;
    }

    /** Whether {@code p} is where the client sends nothing: within the threshold of the last sent position. */
    boolean idles(PlayerPhysics p) {
        return !p.uncertain && fromSent(p.x, p.y, p.z) <= omit * omit && p.onGround == lastReportedGround;
    }

    /**
     * Flat open ground (see {@link ShiftedStart#openFloor}) under {@link #state} and every place within {@link
     * #posSlack} of it.
     */
    boolean plainFloorUnder(BlockStates w) {
        double r = PlayerPhysics.HALF_WIDTH + posSlack;
        int floorY = PlayerPhysics.floor(state.y) - 1;
        return state.y == floorY + 1 && Surroundings.openGround(w, floorY, PlayerPhysics.floor(state.x - r),
                PlayerPhysics.floor(state.x + r), PlayerPhysics.floor(state.z - r), PlayerPhysics.floor(state.z + r),
                PlayerPhysics.floor(state.y + posSlack + PlayerPhysics.HEIGHT));
    }

    /**
     * A ladder or vine at the feet, or slime under them, within {@code margin} of the last sent position: a client that
     * reached it climbs or bounces, and the closest tick, which did not, does not show that motion.
     */
    boolean liftsNear(BlockStates w, double margin) {
        int x1 = PlayerPhysics.floor(sentX + margin);
        int y1 = PlayerPhysics.floor(sentY + margin);
        int z1 = PlayerPhysics.floor(sentZ + margin);
        for (int x = PlayerPhysics.floor(sentX - margin); x <= x1; x++) {
            for (int z = PlayerPhysics.floor(sentZ - margin); z <= z1; z++) {
                for (int y = PlayerPhysics.floor(sentY - 0.2D - margin); y <= y1; y++) {
                    int s = w.state(x, y, z);
                    // Also a block the client may not have, or have as another one.
                    if (!BlockEffects.one(s) || BlockEffects.lifts(w, s)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
