package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.geometry.LookVector;

/**
 * The block pick of the client's release, for the checks that replay it at a block click or dig (Scaffold, Interact):
 * the eye heights it may have picked from, the slack on the eye's position, the look formula and the rotations of the
 * pick. The pick runs at the start of the tick ({@code getMouseOver(1.0F)} up to 1.8.9, {@code GameRenderer.pick(1.0F)}
 * from 1.9) from the position at the end of the previous tick, up to the block reach (4.5, 5.0 creative, in every
 * release: 1.20.5+ {@code blockInteractionRange}). Facts per release: {@link Protocols}, {@code docs/CLIENT-1.9.md}.
 *
 * <ul>
 *   <li>Eye: standing 1.62; sneaking 1.54, or the 1.14+ crouching pose's 1.27 (both while the sneak state may have
 *       changed since the pick, or while a 1.14+ player may fly: shift then keeps the standing pose); 1.13+ swims with
 *       the eye at 0.4 while it may sprint (the server does not know whether it is in water); 1.14+ without room for
 *       its pose crouches or lies by itself, and 1.9-1.13.2 stays as low as it was ({@link #lowerEye}).</li>
 *   <li>Position: exact after a flying packet with a position; within the release's move threshold (0.03, 2.0E-4 from
 *       1.18.2) when the last one omitted it, and always for a client that skips idle ticks (the pick's tick may have
 *       followed ticks that moved less than that without a packet).</li>
 *   <li>Rotation: up to 1.10 the head yaw of the previous tick with the live pitch (every combination of the previous
 *       tick's, this tick's and the last tick-ending packet's); from 1.11 the tick's own rotation, which its flying
 *       packet carries (the mouse turns between ticks), and the previous packet's whole rotation when the tick may have
 *       been an idle one without a packet of its own. From 1.21.11 also the head yaw of the previous tick with the live
 *       pitch: with an item in its hand that has an attack range (every item on a 1.8 server,
 *       {@link Protocols#picksWithItemRange}) the client first picks along {@code getHeadLookAngle}, 3 blocks and its
 *       own motion far, and takes the block it finds there.</li>
 * </ul>
 * One instance per check, network thread; {@link #follow} reads the context's release, so a version learnt late (from
 * the proxy) applies from the next click. No allocation.
 */
public final class BlockPick {

    /** Most eye heights one pick may have used: swimming (1.7.10: getting up), sneaking, standing. */
    public static final int MAX_EYES = 3;
    /** Most rotations one pick may have used (up to 1.10: three yaws by three pitches). */
    public static final int MAX_ROTATIONS = 9;
    /** The 1.13+ swimming pose's eye height. */
    public static final double SWIM_EYE_HEIGHT = (double) 0.4F;

    private int protocol = Integer.MIN_VALUE;
    private boolean tickEnd;
    private boolean modern;
    private boolean legacy;
    private double sneakEye = SelfState.EYE_HEIGHT_SNEAKING;
    private boolean swims;
    private boolean crouches;
    private boolean flyingShiftStands;
    private int lookFormula = LookVector.FORMULA_LEGACY;
    private boolean headYaw = true;
    private boolean itemPick;
    private boolean skipsTicks;
    private boolean insideHits;
    private double threshold = SelfState.OMITTED_POSITION_RADIUS;

    /** Takes the facts of the context's release (and whether its ticks end with a flying packet). */
    public void follow(PlayerContext player) {
        follow(player.protocol(), player.tickEndReported());
    }

    /** Takes the facts of {@code protocol}; {@code tickEnd}: every tick ends with a flying packet. */
    public void follow(int protocol, boolean tickEnd) {
        if (protocol == this.protocol && tickEnd == this.tickEnd) {
            return;
        }
        this.protocol = protocol;
        this.tickEnd = tickEnd;
        modern = Protocols.newerThan18(protocol);
        legacy = Protocols.legacy(protocol);
        sneakEye = modern ? Protocols.sneakEyeHeight(protocol) : SelfState.EYE_HEIGHT_SNEAKING;
        swims = Protocols.swims(protocol);
        crouches = Protocols.crouchesUnderBlocks(protocol);
        flyingShiftStands = Protocols.flyingShiftStands(protocol);
        lookFormula = Protocols.lookFormula(protocol);
        headYaw = !modern || Protocols.picksWithHeadYaw(protocol);
        itemPick = Protocols.picksWithItemRange(protocol);
        skipsTicks = Protocols.skipsTicks(protocol, tickEnd);
        insideHits = Protocols.insideHits(protocol);
        threshold = modern ? Protocols.movementThreshold(protocol) : SelfState.OMITTED_POSITION_RADIUS;
    }

    /** A 1.9+ client (ViaVersion). */
    public boolean modern() {
        return modern;
    }

    /** 1.14+: a pick from inside the block hits it at the eye, on no face ({@link Protocols#insideHits}). */
    public boolean insideHits() {
        return insideHits;
    }

    /** Up to 1.10: the pick uses the previous tick's head yaw ({@link Protocols#picksWithHeadYaw}). */
    public boolean headYaw() {
        return headYaw;
    }

    /** From 1.21.11: the client first picks with the previous tick's head yaw, 3 blocks far. */
    public boolean itemPick() {
        return itemPick;
    }

    /** The {@link LookVector} formula of the release's look vector. */
    public int lookFormula() {
        return lookFormula;
    }

    /** The release's sneaking eye height: 1.54 up to 1.13.2, 1.27 from 1.14. */
    public double sneakEye() {
        return sneakEye;
    }

    /** The release's move threshold: how far the eye may lie from the last reported position when it was omitted. */
    public double threshold() {
        return threshold;
    }

    /**
     * Writes the eye heights the pick may have used, lowest first, into {@code out} from {@code offset}; returns how
     * many (1 to {@link #MAX_EYES}). Up to 1.8.9 exactly as before the version branches: the sneak state's, or 1.54 and
     * 1.62 while it is uncertain.
     */
    public int eyes(PlayerContext player, double[] out, int offset) {
        if (!maySwim(player)) {
            return uprightEyes(player, out, offset);
        }
        out[offset] = SWIM_EYE_HEIGHT;
        return 1 + uprightEyes(player, out, offset + 1);
    }

    /** Whether the client may swim as far as its packets tell: 1.13+ and it may sprint. */
    public boolean maySwim(PlayerContext player) {
        SelfState self = player.self();
        return swims && (self.sprinting() || !self.sprintKnown() || self.sprintChangedWithin(1));
    }

    /**
     * The eye heights of the poses the client's packets say, as {@link #eyes} without the swimming one: at most 2. A click
     * only a lower one ({@link #lowerEye}) explains is for the blocks around the player to judge ({@link SwimPose}).
     */
    public int uprightEyes(PlayerContext player, double[] out, int offset) {
        SelfState self = player.self();
        int n = 0;
        boolean sneaking = self.sneaking();
        if (self.eyeHeightUncertain() || sneaking && flyingShiftStands && player.abilities().possiblyMayFly()) {
            out[offset + n++] = sneakEye;
            if (legacy && !sneaking) {
                out[offset + n++] = risingEye(self);
            }
            out[offset + n++] = SelfState.EYE_HEIGHT;
        } else {
            out[offset + n++] = sneaking ? sneakEye : SelfState.EYE_HEIGHT;
        }
        return n;
    }

    /**
     * 1.7.10's eye in the ticks after the sneak key was let go: what is left of {@code ySize} (0.2) lowers it, 0.4 times
     * as much with every move.
     */
    private static double risingEye(SelfState self) {
        double low = SelfState.EYE_HEIGHT - SelfState.EYE_HEIGHT_SNEAKING;
        int ticks = 1;
        while (!self.sneakChangedWithin(ticks)) {
            ticks++;
        }
        return SelfState.EYE_HEIGHT - low * Math.pow(0.4D, ticks);
    }

    /**
     * The eye height of a pose below the ones the client's packets say: {@link SwimPose#CROUCHED} (1.9+) or
     * {@link SwimPose#LYING} (1.13+); NaN if the release has no such pose.
     */
    public double lowerEye(int pose) {
        if (pose == SwimPose.CROUCHED) {
            return modern ? sneakEye : Double.NaN;
        }
        return swims ? SWIM_EYE_HEIGHT : Double.NaN;
    }

    /** The lowest eye height of a client whose world allows down to {@code pose}; NaN up to 1.8.9. */
    public double lowestEye(int pose) {
        return lowerEye(swims && pose >= poseNeeded(SwimPose.LYING) ? SwimPose.LYING : SwimPose.CROUCHED);
    }

    /**
     * The pose the world must allow for the client's eye to have been the one of {@code pose}. Up to 1.13.2 a client that
     * sneaked or swam into a gap stays as low as it was until its standing box fits.
     */
    public int poseNeeded(int pose) {
        return crouches ? pose : SwimPose.CROUCHED;
    }

    /**
     * How far the pick's eye may lie from the last reported position: 0 when it is that position, else the release's
     * move threshold.
     */
    public double positionSlack(SelfState self) {
        return self.positionExact() && !skipsTicks ? 0.0D : threshold;
    }

    /**
     * The rotations the pick may have used, as pairs into {@code yawOut}/{@code pitchOut}; returns how many (1 to
     * {@link #MAX_ROTATIONS}). {@code prev*}: the rotation when the click arrived (the last packet's), {@code cur*}: the
     * rotation of the flying packet that ended the click's tick, {@code tick*}: the last tick-ending packet's before
     * the click (differs from {@code prev*} after a teleport answer). {@code idlePossible}: the click's tick may have
     * been one without a flying packet ({@code PlayerContext.tickGap() > 0}), whose rotation is the previous packet's.
     * Up to 1.10 (and 1.7, 1.8) the yaws {@code prev, cur, tick} by the pitches {@code cur, prev, tick}, repeats left
     * out, in that order. From 1.21.11 also the yaws {@code prev} and {@code tick} with the pitch {@code cur}.
     */
    public int rotations(float prevYaw, float prevPitch, float curYaw, float curPitch, float tickYaw, float tickPitch,
                         boolean idlePossible, float[] yawOut, float[] pitchOut) {
        if (headYaw) {
            int n = 0;
            for (int a = 0; a < 3; a++) {
                float yaw = a == 0 ? prevYaw : a == 1 ? curYaw : tickYaw;
                if (a > 0 && (yaw == prevYaw || (a == 2 && tickYaw == curYaw))) {
                    continue;
                }
                for (int b = 0; b < 3; b++) {
                    float pitch = b == 0 ? curPitch : b == 1 ? prevPitch : tickPitch;
                    if (b > 0 && (pitch == curPitch || (b == 2 && tickPitch == prevPitch))) {
                        continue;
                    }
                    yawOut[n] = yaw;
                    pitchOut[n] = pitch;
                    n++;
                }
            }
            return n;
        }
        yawOut[0] = curYaw;
        pitchOut[0] = curPitch;
        int n = 1;
        if (itemPick && prevYaw != curYaw) {
            yawOut[n] = prevYaw;
            pitchOut[n++] = curPitch;
        }
        if (itemPick && tickYaw != curYaw && tickYaw != prevYaw) {
            yawOut[n] = tickYaw;
            pitchOut[n++] = curPitch;
        }
        if (idlePossible && (prevYaw != curYaw || prevPitch != curPitch) && !(itemPick && prevPitch == curPitch)) {
            yawOut[n] = prevYaw;
            pitchOut[n++] = prevPitch;
        }
        return n;
    }
}
