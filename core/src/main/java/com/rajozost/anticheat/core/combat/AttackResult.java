package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.version.SwimPose;

/**
 * Geometry of one resolved attack: the most favourable legitimate interpretation of where the attacker looked from,
 * where it looked, and where its client showed the target. Reused by {@link AttackGeometry}; listeners must copy what
 * they keep. {@link #status} is set per listener for a mob attack ({@link AttackListener#acceptsMobs}), so it is only
 * the listener's own during its {@code onAttack} call.
 */
public final class AttackResult {

    /** Why an attack could not be evaluated, or {@link #OK}. */
    public enum Status {
        OK,
        /** The target is not a player this viewer's client knows (mob, NPC not spawned as a player, or unknown id). */
        UNKNOWN_TARGET,
        /** The client had not yet processed the target's spawn, or had already processed its removal. */
        NOT_ON_CLIENT,
        /**
         * The attacker's own position or rotation is not known yet (just joined, a relative teleport, a 1.7 client's
         * teleport between its pick and its click).
         */
        NO_ATTACKER_STATE,
        /** The client may have been looking through another entity (S43) during the attack's span. */
        CAMERA,
        /**
         * The target's reconstructed state lost updates because the client fell far behind. Only
         * {@link #minPointDistance} is set: the nearest point of the box holding every position the client can show
         * (NaN while a vehicle or another camera may be involved). ReachB judges it, nothing else.
         */
        DEGRADED,
        /**
         * The attacker or the target may be riding a vehicle: its position comes from the vehicle. Only
         * {@link #minPointDistance} is set (since 2026-12-21): the gap between every eye and every box the vehicles'
         * tracked positions allow ({@code RidingReach}), NaN when a vehicle is not tracked. ReachB judges it, nothing else.
         */
        VEHICLE,
        /**
         * Beyond the attacks one span holds, from a client that skips idle ticks: judged when it arrives, before the
         * rotation of its tick is known. Only {@link #minPointDistance} is set (the nearest point in any direction):
         * ReachB judges it, nothing else.
         */
        UNAIMED,
        /**
         * The client acts on server packets it has not acknowledged although a client answering within the fresh view's
         * window would have (since 2026-12-20, review): it attacks a target whose spawn it has not answered, or while an
         * S08 it has not answered waits. Its acknowledgements say nothing about its view, so only the fresh view
         * ({@link #freshRayDistance}, the branches when it has no points of its own) judges the hit: BacktrackE.
         */
        HELD
    }

    /** {@code EntityRenderer.getMouseOver}: entities farther than this along the ray are not hit. */
    public static final double SURVIVAL_REACH = 3.0D;
    public static final double CREATIVE_REACH = 6.0D;

    public Status status = Status.OK;
    public int targetId;
    /**
     * True if the target is a mob ({@code MobSizes}), not a player. Only listeners that accept mobs
     * ({@link AttackListener#acceptsMobs}) see such an attack with {@link Status#OK}; the others get
     * {@link Status#UNKNOWN_TARGET}, as for any entity that is not tracked.
     */
    public boolean mob;
    /** Number of this attack among the player's attacks ({@code PlayerContext.attackSerial()} when it arrived). */
    public long serial;
    public long arrivalNanos;
    /** Client tick (attacker's {@code SelfState.tick()} at the time of the attack, i.e. the tick before it). */
    public long clientTick;

    /** Smallest ray entry distance over every legitimate eye, rotation and target candidate. Infinite if all miss. */
    public double minRayDistance;
    /** Ray entry distance under the strict vanilla interpretation only (yaw from the previous tick, current pitch). */
    public double vanillaRayDistance;
    /** Smallest eye-to-box distance, independent of rotation. A hard lower bound for any reach. */
    public double minPointDistance;
    /** Smallest uniform box expansion that would let some legitimate ray hit; 0 if one already does. */
    public double requiredExpansion;
    /**
     * Smallest uniform box expansion that would let some legitimate ray enter the box within {@link #reachLimit}; 0 if
     * one already does. At least {@link #requiredExpansion}. This is what a Hitboxes cheat adds: the client ray-traces
     * the grown box against the unchanged reach, so a hit with this above 0 is explained by a box that much larger.
     */
    public double reachExpansion;
    /**
     * Interpretations (bit {@code PickLooks.mask}) whose ray enters some legitimate box
     * within {@link #reachLimit}. A client aims with one fixed interpretation, so a legitimate client's hits share a bit.
     */
    public int reachInterpretations;
    /**
     * Per interpretation (index {@code PickLooks.mask}): the shortest ray entry
     * distance any of its rays has to a legitimate box, infinite if they all miss. The strict reach of a client that
     * aims with that interpretation only.
     */
    public final double[] interpretationRayDistance = new double[PickLooks.INTERPRETATIONS];

    /** The client's entity reach: {@link #CREATIVE_REACH} if the client may be in creative, else {@link #SURVIVAL_REACH}. */
    public double reachLimit = SURVIVAL_REACH;
    /** As {@link #reachLimit}, of a client that answers within its window: what {@link #freshRayDistance} is held to. */
    public double freshReachLimit = SURVIVAL_REACH;
    /** True if the client may be in spectator mode (attacks are not real hits there). */
    public boolean spectatorPossible;

    /**
     * The rotations {@link AttackGeometry#evaluate} tried (see its parameters): yaw and pitch of the previous tick, of
     * the attack's own tick, and of the previous tick-ending packet. Set only when {@link #status} is {@link Status#OK}.
     */
    public float prevYaw;
    public float prevPitch;
    public float curYaw;
    public float curPitch;
    public float tickYaw;
    public float tickPitch;

    /**
     * Where the client's eye was and how its release picks, as {@link AttackGeometry#evaluate} took them: the centre of
     * the feet positions, how far the eye may be from it (0, or the release's movement threshold), the lowest and
     * highest eye height above it, the border around entity boxes and the look formula
     * ({@code LookVector.FORMULA_LEGACY} and on). {@code eyeLowUpright} is the lowest one without the swimming pose, and
     * {@code eyeLowest} the one of the lowest pose a client of the release can have without its packets telling (NaN up to
     * 1.8.9), {@code eyeHighest} the one a modern server's client has where it is stuck in a block: whether it could be in
     * them depends on the blocks around it. For proofs about the same attack (WallA to WallE). Set with the rotations
     * above.
     */
    public double eyeX;
    public double eyeY;
    public double eyeZ;
    public double eyeSlack;
    public double eyeLow;
    public double eyeLowUpright;
    public double eyeLowest = Double.NaN;
    public double eyeHigh;
    public double eyeHighest;
    public double pickBorder;
    public int lookFormula;
    /** The most the client's box may be scaled by, and whether a modern server has it in a pose with the low eye. */
    public double scale = 1.0D;
    public boolean lying;
    /** A modern server's client certainly aimed with {@link #curYaw} and {@link #curPitch} and nothing else. */
    public boolean oneLook;
    /** What the client had answered at the end of its last tick before the attack, and when that came. */
    public long tickAcked;
    public long tickNanos;
    /**
     * Feet its client may have put it back to since that tick, without a word in its packets ({@code
     * ClientBlocks.returns}): three numbers each, {@link #returnCount} of them. The distances count them; null on 1.8.8.
     */
    public double[] returns;
    public int returnCount;
    /** The client may have picked with an item's attack range ({@code AttackGeometry.itemPick}, 1.21.11+). */
    public boolean itemPick;

    /** How far beyond the target's box a look may enter and still have picked it: the item pick's margin or the border. */
    public double targetBorder() {
        return itemPick ? ItemPick.BORDER : pickBorder;
    }

    /**
     * The longest a look may run before it enters the box grown by {@link #targetBorder}: {@link #reachLimit}, or for
     * an item pick, whose hit point lies {@code ItemPick.DEPTH} or less from there, its own limit and that.
     */
    public double lookLimit() {
        return itemPick ? reachLimit + ItemPick.MARGIN + ItemPick.DEPTH : reachLimit;
    }

    /** Number of (eye, rotation, box) combinations evaluated. */
    public int combinations;
    /** Number of candidate target positions (branches). */
    public int targetCandidates;
    /** True if some target candidate stands for a spread of positions (lower precision, still favourable). */
    public boolean lowResolution;
    /** True if the attacker's last movement packet omitted its position (adds {@code 0.03} uncertainty). */
    public boolean attackerPositionApproximate;

    /**
     * True if the eye of a lower pose than the packets say ({@link EyeHeights#lowPossible}) explains the hit better than
     * the client's other eye heights, which do not explain it as a legitimate one. The distances and expansions of this
     * result count it; {@link #standUp} replaces them with those of the eyes the client can have had, once the blocks
     * around it are known.
     */
    public boolean swimEye;
    /** The client may have been sprinting, so swimming: water around it counts, not only a block over it. */
    public boolean maySwim;
    /** Without the lower poses' eyes, and with only the crouching one's of a client without room to stand. */
    private final Distances upright = new Distances();
    private final Distances crouched = new Distances();

    // Packet-order facts recorded when the attack arrived (set by PlayerContext, not by the geometry).

    /**
     * True if an arm swing arrived after the previous attack and after the latest flying or sneak/sprint packet: the
     * order vanilla's {@code clickMouse} always produces (client reference T3).
     */
    public boolean swung;
    /**
     * True if a sneak or sprint change (entity action), or a 1.21.2+ client's keys, arrived earlier in the same client
     * tick.
     */
    public boolean afterEntityAction;
    /** True if its tick had already sent its movement packet ({@code TickEnds.moved}: the client's tick ends are read). */
    public boolean afterMovement;
    /**
     * A 1.9+ client's attack charge when it arrived: {@link AttackCharge#FULL} (surely above 0.9),
     * {@link AttackCharge#LOW} or {@link AttackCharge#UNKNOWN}. Meaningless for 1.8 and 1.7 clients.
     */
    public byte charge = AttackCharge.UNKNOWN;
    /** {@code LatencyTracker.ackedSequence()} when the attack arrived. */
    public long ackedSequenceAtArrival;
    /** The client answered the server between the attack and the flying packet after it, as it does between two ticks. */
    public boolean answeredSince;
    /** {@code PlayerContext.teleportAnswers()} when the attack arrived. */
    public long teleportAnswersAtArrival;

    /**
     * How much longer than the connection's floor round trip (plus one tick) the oldest own transaction the client had
     * not answered when the attack arrived had waited: how far the client's view of the world was held back. 0 when
     * it was not behind, -1 without a floor. An attack in an uplink burst counts from when it would have arrived
     * without the stall ({@code UplinkClock}), as does the fresh view's cutoff and {@link #answersStalled}.
     */
    public long heldNanos = -1;
    /** {@code PlayerContext.answersStalled} when the attack arrived: own transactions unanswered 1 s beyond the floor. */
    public boolean answersStalled;
    /**
     * Whether the client's ticks came as late as its answers, one after the other: a full upload holds both. BacktrackE
     * then reports nothing, but the hit is refused all the same: a client could leave out a few ticks to get there.
     */
    public boolean uploadFull;
    /**
     * Shortest legitimate ray distance to the target as a client whose downlink is not held would have shown it (every
     * update written more than floor + one tick + tolerance before the attack applied), or NaN when that view is the
     * same as the client's own (not held back, or nothing new to show) or could not be built. Together with
     * {@link #minRayDistance} it tells whether the held view gave the hit an advantage.
     */
    public double freshRayDistance = Double.NaN;
    /** Nearest point of the target in the fresh view (see {@link #freshRayDistance}), NaN likewise. */
    public double freshPointDistance = Double.NaN;
    /** Which stretch of ticks held beyond the window came last, counted from 1 (0: none yet). */
    public long heldSerial;
    /** Whether those begin more often in fights than this client's line explains (BacktrackE's weight; {@code HoldRate}). */
    public boolean heldOften;
    /**
     * Whether an answer was held beyond the window when the attack arrived; false with a fresh view to judge
     * ({@link #freshRayDistance}): the client answered everything first, but still showed the old view.
     */
    public boolean answersHeld;
    /** The connection's floor round trip when the attack arrived, -1 without one. */
    public long floorNanos = -1;
    /**
     * How far beyond {@link #floorNanos} the fresh view's cutoff lay: the downlink jitter this player is allowed (its
     * own calm jitter, at least a fixed tolerance). -1 when no fresh view was built.
     */
    public long windowNanos = -1;

    /**
     * Shortest ray entry distance over the interpretations in {@code mask} (all of them if none is left), or
     * {@link #minRayDistance} when every ray of those interpretations misses.
     */
    public double rayDistanceWithin(int mask) {
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < interpretationRayDistance.length; i++) {
            if ((mask & (1 << i)) != 0 && interpretationRayDistance[i] < best) {
                best = interpretationRayDistance[i];
            }
        }
        return best == Double.POSITIVE_INFINITY ? minRayDistance : best;
    }

    /** True if the hit is legitimate on the client's held view but not on the fresh one: Backtrack's advantage. */
    public boolean heldAdvantage() {
        return status == Status.OK && minRayDistance <= reachLimit && freshRayDistance == freshRayDistance
                && freshRayDistance > freshReachLimit;
    }

    /** The eyes measured so far are the ones the client's packets say: kept for {@link #standUp}. */
    void keepUpright() {
        upright.keep(this);
        crouched.keep(this);
    }

    /** After {@link #keepUpright}: the crouching eye of a client without room to stand has been measured too. */
    void keepCrouched() {
        crouched.keep(this);
    }

    /** After {@link #keepUpright} and the lower eyes' measurements: whether they explain more than the others. */
    void markSwimEye() {
        swimEye = minRayDistance < upright.ray || minPointDistance < upright.point
                || requiredExpansion < upright.expansion || reachExpansion < upright.reachExpansion;
    }

    /**
     * Sets the fresh view's distances: {@code uprightRay} and {@code uprightPoint} without the lower eyes, {@code
     * crouchedRay} and {@code crouchedPoint} with the crouching one, {@code ray} and {@code point} with all of them (the
     * same values where they were not asked for).
     */
    public void setFresh(double uprightRay, double uprightPoint, double crouchedRay, double crouchedPoint, double ray,
                         double point) {
        if (!swimEye) {
            if (!(ray < uprightRay || point < uprightPoint)) {
                freshRayDistance = ray;
                freshPointDistance = point;
                return;
            }
            // Only the fresh view needs the lower eyes: the client's own view was explained without.
            keepUpright();
            swimEye = true;
        }
        upright.fresh(uprightRay, uprightPoint);
        crouched.fresh(crouchedRay, crouchedPoint);
        freshRayDistance = ray;
        freshPointDistance = point;
    }

    /** Sets the fresh view's distances to those {@code within}, the attack evaluated on that view, has. */
    public void setFresh(AttackResult within) {
        double ray = within.minRayDistance;
        double point = within.minPointDistance;
        if (within.swimEye) {
            setFresh(within.upright.ray, within.upright.point, within.crouched.ray, within.crouched.point, ray, point);
        } else {
            setFresh(ray, point, ray, point, ray, point);
        }
    }

    /** The fresh view shows what the client's own does. */
    public void freshAsShown() {
        freshRayDistance = minRayDistance;
        freshPointDistance = minPointDistance;
        upright.fresh(upright.ray, upright.point);
        crouched.fresh(crouched.ray, crouched.point);
    }

    /**
     * The blocks around the client say how low it can have been ({@code SwimPose.lowest}): only the eyes of that pose and
     * the higher ones explain the hit ({@link #swimEye}). The yaw interpretations keep what they have: only 1.8.9 clients,
     * which cannot swim, are judged on them.
     */
    public void standUp(int lowest) {
        if (!swimEye || lowest == SwimPose.LYING) {
            return;
        }
        swimEye = false;
        (lowest == SwimPose.CROUCHED ? crouched : upright).restore(this);
    }

    /**
     * The same attack measured from another place the client may have stood at ({@link #returns}), in any pose: the
     * nearest of both, on the fresh view too.
     */
    public void alsoFrom(AttackResult other) {
        Distances all = new Distances();
        all.keep(this);
        all.fresh(freshRayDistance, freshPointDistance);
        all.nearer(other);
        all.restore(this);
        upright.nearer(other);
        crouched.nearer(other);
        reachInterpretations |= other.reachInterpretations;
        for (int i = 0; i < interpretationRayDistance.length; i++) {
            interpretationRayDistance[i] = Math.min(interpretationRayDistance[i], other.interpretationRayDistance[i]);
        }
    }

    /** Takes every value of {@code a}: a listener that judges an attack later keeps a copy ({@link AttackListener}). */
    public void copyFrom(AttackResult a) {
        status = a.status;
        targetId = a.targetId;
        mob = a.mob;
        serial = a.serial;
        arrivalNanos = a.arrivalNanos;
        clientTick = a.clientTick;
        minRayDistance = a.minRayDistance;
        vanillaRayDistance = a.vanillaRayDistance;
        minPointDistance = a.minPointDistance;
        requiredExpansion = a.requiredExpansion;
        reachExpansion = a.reachExpansion;
        reachInterpretations = a.reachInterpretations;
        System.arraycopy(a.interpretationRayDistance, 0, interpretationRayDistance, 0, interpretationRayDistance.length);
        reachLimit = a.reachLimit;
        freshReachLimit = a.freshReachLimit;
        spectatorPossible = a.spectatorPossible;
        prevYaw = a.prevYaw;
        prevPitch = a.prevPitch;
        curYaw = a.curYaw;
        curPitch = a.curPitch;
        tickYaw = a.tickYaw;
        tickPitch = a.tickPitch;
        combinations = a.combinations;
        targetCandidates = a.targetCandidates;
        lowResolution = a.lowResolution;
        attackerPositionApproximate = a.attackerPositionApproximate;
        copyEye(a);
        swimEye = a.swimEye;
        upright.copyFrom(a.upright);
        crouched.copyFrom(a.crouched);
        swung = a.swung;
        afterEntityAction = a.afterEntityAction;
        afterMovement = a.afterMovement;
        charge = a.charge;
        ackedSequenceAtArrival = a.ackedSequenceAtArrival;
        answeredSince = a.answeredSince;
        teleportAnswersAtArrival = a.teleportAnswersAtArrival;
        heldNanos = a.heldNanos;
        answersStalled = a.answersStalled;
        uploadFull = a.uploadFull;
        heldSerial = a.heldSerial;
        heldOften = a.heldOften;
        answersHeld = a.answersHeld;
        freshRayDistance = a.freshRayDistance;
        freshPointDistance = a.freshPointDistance;
        floorNanos = a.floorNanos;
        windowNanos = a.windowNanos;
    }

    /** Where it stood and how it picks. */
    private void copyEye(AttackResult a) {
        eyeX = a.eyeX;
        eyeY = a.eyeY;
        eyeZ = a.eyeZ;
        eyeSlack = a.eyeSlack;
        eyeLow = a.eyeLow;
        eyeLowUpright = a.eyeLowUpright;
        maySwim = a.maySwim;
        eyeLowest = a.eyeLowest;
        eyeHigh = a.eyeHigh;
        eyeHighest = a.eyeHighest;
        pickBorder = a.pickBorder;
        lookFormula = a.lookFormula;
        itemPick = a.itemPick;
        scale = a.scale;
        lying = a.lying;
        oneLook = a.oneLook;
        tickAcked = a.tickAcked;
        tickNanos = a.tickNanos;
        returnCount = a.returnCount;
        if (returnCount > 0) {
            if (returns == null || returns.length < 3 * returnCount) {
                returns = new double[a.returns.length];
            }
            System.arraycopy(a.returns, 0, returns, 0, 3 * returnCount);
        }
    }

    /** Back to an attack not yet evaluated: {@link Status#OK}, no geometry, no fresh view. */
    public void reset() {
        status = Status.OK;
        minRayDistance = Double.POSITIVE_INFINITY;
        vanillaRayDistance = Double.POSITIVE_INFINITY;
        minPointDistance = Double.POSITIVE_INFINITY;
        requiredExpansion = 0.0D;
        reachExpansion = 0.0D;
        reachInterpretations = 0;
        java.util.Arrays.fill(interpretationRayDistance, Double.POSITIVE_INFINITY);
        combinations = 0;
        targetCandidates = 0;
        lowResolution = false;
        attackerPositionApproximate = false;
        swimEye = false;
        reachLimit = SURVIVAL_REACH;
        freshReachLimit = SURVIVAL_REACH;
        spectatorPossible = false;
        heldNanos = -1;
        answersStalled = false;
        uploadFull = false;
        answersHeld = false;
        freshRayDistance = Double.NaN;
        freshPointDistance = Double.NaN;
        floorNanos = -1;
        windowNanos = -1;
        charge = AttackCharge.UNKNOWN;
    }

    @Override
    public String toString() {
        return String.format("Attack[target=%d status=%s ray=%.4f vanillaRay=%.4f point=%.4f expand=%.4f reachExpand=%.4f cand=%d lowRes=%s approxPos=%s]",
                targetId, status, minRayDistance, vanillaRayDistance, minPointDistance, requiredExpansion, reachExpansion,
                targetCandidates, lowResolution, attackerPositionApproximate);
    }
}
