package com.rajozost.anticheat.core.check.knockbackdisplace;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.killaura.MouseStep;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Intersections;

import java.util.function.Supplier;

/**
 * KnockbackDisplaceA: the yaw the server knocks the target back with was turned away for just the hit. See
 * {@code docs/checks/knockback-displace.md}.
 *
 * <h2>Model</h2>
 * {@code EntityHuman.attack} pushes the target along the attacker's yaw for every knockback level (sprinting counts as
 * one): {@code -sin(yaw) * level * 0.5, 0.1, cos(yaw) * level * 0.5}. The server uses the yaw of the last flying packet
 * before the {@code C02}. The 1.8.9 client aims with that same yaw ({@code rotationYawHead}, client reference T6), and
 * clients with a mouse delay fix with the one sent at the end of the attack's tick. Knockback Displace (Slinky: Right,
 * Left, Random, Strafe; Angle 45-180) sends a yaw turned by the angle just before the hit and returns to the real one
 * in the next packet, so the hit still aims where the player looks while the knockback goes sideways.
 *
 * <p>An attack <b>fails</b> when all of these hold:
 * <ul>
 *   <li>the yaw at the attack is a flick: it turned at least {@code margin} degrees from the yaw one tick before, and
 *       at least as far back in the attack's tick;</li>
 *   <li>the flick returned: the net turn over the two ticks is at most {@value #RETURN_SHARE} of the smaller one;</li>
 *   <li>the ray along the flicked yaw misses the target while another legitimate ray (the yaw after the attack) hits
 *       it. A vanilla client aims along the flicked yaw, so it cannot have hit with it.</li>
 * </ul>
 * <h2>KnockbackDisplaceB: a held flick</h2>
 * Vape HitFlick turns the yaw 2-3 ticks before the hit (with a sprint reset in between), holds it and returns in the
 * hit's tick. The yaw before the flick is then the first one further back that is more than
 * {@value #HOLD_TOLERANCE} deg from the hit's yaw, at most {@value #MAX_HOLD_TICKS} ticks back. The same three
 * conditions apply; a flick held for 2+ ticks fails KnockbackDisplaceB, one held for 1 tick KnockbackDisplaceA.
 *
 * <h2>KnockbackDisplaceC: a flick no mouse made</h2>
 * A legit hitflick (looking away, snapping onto the target and clicking in one tick with a mouse delay fix) sends the
 * same yaws as a displacing client, so A and B cannot tell them apart. A mouse can only turn by whole steps of the
 * player's sensitivity ({@link MouseStep}); a client that adds its angle to the real yaw and takes it off again turns
 * by the angle plus mouse movement. KnockbackDisplaceC fails a returned flick (held up to {@value #MAX_HOLD_TICKS_C}
 * ticks, at least {@code margin} degrees, the flicked ray missing) whose jump away or jump back is not whole steps.
 * A smoothed camera (cinematic, OptiFine zoom) or an aim assist is off the steps on small turns too: a flick is judged
 * only when every small turn ({@value #SMALL_TURN} deg or less) in the {@value #ARM_TICKS} ticks before it was whole
 * steps.
 *
 * <p>Ticks in which the server may have set the rotation (S08, respawn) or the camera was on another entity are not
 * judged. Every other evaluated attack on a player passes and removes {@code decay}.
 *
 * <h2>1.9+ clients</h2>
 * The server knocks back with the yaw of the last flying packet before the attack for every client. Up to 1.10 the
 * client also aims with it (the head yaw, MC-67665), so A-C judge as for 1.8.9. From 1.11 it aims with the yaw it sends
 * after the attack ({@code Protocols.picksWithHeadYaw}): a hand that looks away for a tick and snaps back to hit sends
 * the yaws of a displacing client, so A and B (the flicked ray missing) do not judge it, and C judges the added angle
 * without them when the attack's tick is proven to be the one that sent the yaw after it ({@link PlayerContext#oneTick}). C
 * needs whole mouse steps, which every release turns by. 1.13-1.20.4 round once per cursor event and, at one count per
 * event, always the same way: every event a mouse can have sent in the time of the turn may be off by half an ulp
 * ({@link #eventRounding}). Holds are counted in the most ticks they may span (a 1.9-1.21.1
 * client sends nothing in an idle tick), and ViaVersion's idle packet is no tick.
 */
public final class KnockbackDisplaceChecks implements AttackListener, PlayerContext.TickListener {

    /** The net turn from before the flick to after the hit may be at most this share of the smaller flick. */
    static final double RETURN_SHARE = 0.75D;
    /** Degrees of flick beyond {@code margin} at which a failure gets the full weight of 2. */
    static final double FULL_WEIGHT_DEGREES = 45.0D;
    /** KnockbackDisplaceB: ticks before the hit that still count as holding the turned yaw. */
    static final double HOLD_TOLERANCE = 20.0D;
    /**
     * KnockbackDisplaceB: longest hold of the turned yaw before the hit, in ticks. Vape holds 2-5; a legit hitflick
     * (looking away, then snapping onto the target and clicking in one tick) held it 6-8.
     */
    static final int MAX_HOLD_TICKS = 5;
    /** KnockbackDisplaceC: longest hold. The mouse steps tell a legit hitflick apart, so it may be longer. */
    static final int MAX_HOLD_TICKS_C = 10;
    private static final int HISTORY = MAX_HOLD_TICKS_C + 2;
    /** Pitch changes this many ticks after an attack or later feed the mouse step. */
    static final int CALM_TICKS = 10;
    /** Most frames per tick a client that turns once per frame is taken to have (1000 fps). */
    private static final double MAX_FRAMES = 50.0D;
    /** Most cursor events per nanosecond: the fastest mice report 8000 times a second. */
    private static final double EVENTS_PER_NANO = 8.0e-6D;
    /** Pitch closer than this to +-90 degrees is not used for the mouse step (a frame may have been clamped). */
    static final double PITCH_LIMIT = 75.0D;
    /** Smallest rounding allowed for one tick's yaw change, in degrees (legit traces stay below 0.0015 at any yaw). */
    static final double MIN_ROUNDING = 1.0e-3D;
    /** Float rounding allowed for one tick's yaw change, in ulps of the larger yaw (legit traces reach about 6). */
    static final int ROUNDING_ULPS = 16;
    /** Turns below this (degrees) arm and disarm KnockbackDisplaceC; larger ones may be the flick itself. */
    static final double SMALL_TURN = 15.0D;
    /** Ticks before the jump away that must hold no small turn off the mouse steps. */
    static final int ARM_TICKS = 10;
    private static final long ARM_MASK = (1L << ARM_TICKS) - 1L;
    /** Calm pitch samples on the step before its least-squares refinement is used. */
    static final int MIN_REFINED = 16;
    private static final CheckType[] TYPES = {CheckType.KNOCKBACK_DISPLACE_A, CheckType.KNOCKBACK_DISPLACE_B,
            CheckType.KNOCKBACK_DISPLACE_C};

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // Yaws of the last tick-ending flying packets (newest at historyNext - 1), and whether the server may have set
    // them or the client had no look yet.
    private final float[] yaws = new float[HISTORY];
    private final boolean[] usable = new boolean[HISTORY];
    /** When each packet arrived. */
    private final long[] arrivals = new long[HISTORY];
    /** The most ticks each packet's span may hold (1 unless the client skips idle ticks, see the class comment). */
    private final int[] spans = new int[HISTORY];
    private int historyNext;
    private int historyCount;

    // Mouse step from calm pitch changes, refined by least squares over every sample since the last change of step.
    private final MouseStep mouse = new MouseStep();
    private int stepChanges;
    private long refinedCount;
    private double sumKD;
    private double sumKK;
    /** Of the multiples times the most each turn's rounding can have moved it ({@link #refine}). */
    private double sumKE;
    private double sumDD;
    private boolean havePitch;
    // Bit j: the turn that ended j + 1 ticks ago had a small part that was not whole mouse steps.
    private long offMask;
    private float lastPitch;
    private int ticksSinceAttack = CALM_TICKS;
    private boolean attackedThisTick;

    // Attacks of the current tick.
    private boolean pending;
    private float attackYaw;
    private boolean flickedMissed;
    private int target;

    private final SubCheck[] checks = SubCheck.of(TYPES);
    private long judged;
    private long addedAngles;
    private double maxFlick;
    private double maxMissedFlick;

    public KnockbackDisplaceChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        attackedThisTick = true;
        if (attack.status != AttackResult.Status.OK || attack.spectatorPossible
                || attack.minRayDistance == Intersections.MISS) {
            // Not a hit along any legitimate ray: HitboxA's to judge.
            return;
        }
        if (!pending) {
            pending = true;
            attackYaw = player.self().yaw();
            flickedMissed = true;
            target = attack.targetId;
        }
        // The server knocks back every target of the tick with the same yaw: one hit along it is enough to pass.
        flickedMissed &= attack.vanillaRayDistance == Intersections.MISS;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // ViaVersion's idle packet for a 1.9+ client: no tick of its own; the tick's attacks wait for the next one.
            return;
        }
        boolean forced = player.rotationForcedThisTick() || player.cameraAwayThisTick();
        float yaw = player.self().yaw();
        if (pending && !forced && historyCount >= 2 && usable[slot(1)] && attackYaw == yaws[slot(1)]) {
            judge(player, yaw, nanos);
        }
        pending = false;
        feedMouse(player, forced, yaw, nanos);
        yaws[historyNext] = yaw;
        arrivals[historyNext] = nanos;
        spans[historyNext] = 1 + Math.min(player.tickGap(), MAX_HOLD_TICKS_C);
        usable[historyNext] = !forced && player.self().hasLook();
        historyNext = (historyNext + 1) % HISTORY;
        historyCount = Math.min(HISTORY, historyCount + 1);
    }

    /** Index of the yaw {@code back} ticks ago (1 = the tick before the current one). */
    private int slot(int back) {
        return (historyNext - back + HISTORY) % HISTORY;
    }

    /**
     * Feeds the pitch change of the tick that just ended to the mouse step when no attack was near, and records whether
     * a small turn of it (under {@value #SMALL_TURN} deg) was not whole steps.
     */
    private void feedMouse(PlayerContext player, boolean forced, float yaw, long nanos) {
        float pitch = player.self().pitch();
        boolean look = !forced && player.self().hasLook();
        boolean off = false;
        if (look && havePitch && historyCount > 0 && usable[slot(1)] && refinedCount >= MIN_REFINED) {
            double s = step();
            double err = stepError(s);
            float prevYaw = yaws[slot(1)];
            double dYaw = (double) yaw - (double) prevYaw;
            float larger = Math.max(Math.abs(yaw), Math.abs(prevYaw));
            double yawRounding = Math.max(MIN_ROUNDING, ROUNDING_ULPS * Math.ulp(larger));
            double events = mouseEvents(events(player), nanos, 2);
            off = offSteps(dYaw, s, yawRounding + Math.abs(dYaw) / s * err + eventRounding(dYaw, s, events, larger));
            if (Math.abs(pitch) < PITCH_LIMIT && Math.abs(lastPitch) < PITCH_LIMIT) {
                double dPitch = (double) pitch - (double) lastPitch;
                off |= offSteps(dPitch, s, MIN_ROUNDING + Math.abs(dPitch) / s * err
                        + eventRounding(dPitch, s, events, (float) PITCH_LIMIT));
            }
        }
        offMask = (offMask << 1) | (off ? 1L : 0L);
        ticksSinceAttack = attackedThisTick ? 0 : Math.min(CALM_TICKS, ticksSinceAttack + 1);
        attackedThisTick = false;
        if (look && havePitch && ticksSinceAttack >= CALM_TICKS && Math.abs(pitch) < PITCH_LIMIT
                && Math.abs(lastPitch) < PITCH_LIMIT) {
            double d = Math.abs((double) pitch - (double) lastPitch);
            if (d > 2.0D * MouseStep.PITCH_TOLERANCE) {
                mouse.add(d);
                mouse.update();
                refine(d, Math.max(Math.abs(pitch), Math.abs(lastPitch)), events(player)
                        ? mouseEvents(true, nanos, 2) : MAX_FRAMES);
            }
        }
        havePitch = look;
        lastPitch = pitch;
    }

    /** {@code d}: a calm turn, up to pitch {@code larger}, made and rounded in up to {@code parts} parts. */
    private void refine(double d, float larger, double parts) {
        if (!mouse.known()) {
            return;
        }
        if (mouse.changes() != stepChanges) {
            stepChanges = mouse.changes();
            refinedCount = 0;
            sumKD = 0.0D;
            sumKK = 0.0D;
            sumKE = 0.0D;
            sumDD = 0.0D;
        }
        double k = Math.rint(d / mouse.step());
        if (k < 1.0D || Math.abs(d - k * mouse.step()) > MouseStep.PITCH_TOLERANCE) {
            return;
        }
        refinedCount++;
        sumKD += k * d;
        sumKK += k * k;
        sumKE += k * Math.min(k, parts) * 0.5D * Math.ulp(larger);
        sumDD += d * d;
    }

    /** The mouse step in degrees, refined when enough samples fit it, or 0 if unknown. */
    double step() {
        if (!mouse.known()) {
            return 0.0D;
        }
        return refinedCount >= MIN_REFINED ? sumKD / sumKK : mouse.step();
    }

    /**
     * Error bound of {@link #step()} per step: three times the fit's RMS over the root of the summed multiples, and the
     * most the turns' own rounding can have moved it. Slow turns of the same few counts all round the same way.
     */
    private double stepError(double s) {
        double sq = Math.max(0.0D, sumDD - 2.0D * s * sumKD + s * s * sumKK);
        return 3.0D * Math.sqrt(sq / refinedCount) / Math.sqrt(sumKK) + sumKE / sumKK + 1.0e-9D;
    }

    /** 1.13-1.20.4: the camera turns, and rounds, on every cursor event. */
    private static boolean events(PlayerContext player) {
        return Protocols.turnsPerCursorEvent(player.protocol());
    }

    /**
     * Most cursor events whose turns the packet that arrived at {@code nanos} was the first to send: those since the
     * packet {@code back} packets ago, the one before the packet before it. The client polls them at the end of the frame
     * that sent the packet before, and a stall may have held that one up. 0 for a client that turns once per frame.
     */
    private double mouseEvents(boolean events, long nanos, int back) {
        return !events ? 0.0D : historyCount < back ? Double.POSITIVE_INFINITY
                : (double) (nanos - arrivals[slot(back)]) * EVENTS_PER_NANO;
    }

    /** The most the turn {@code delta}, made in up to {@code events} parts, may be off whole steps {@code s}. */
    private static double eventRounding(double delta, double s, double events, float angle) {
        return Math.min(Math.abs(delta) / s, events) * 0.5D * Math.ulp(angle);
    }

    /** A small, nonzero turn that is not whole steps (and whose rounding allows telling). */
    private static boolean offSteps(double delta, double s, double tolerance) {
        return delta != 0.0D && Math.abs(delta) < SMALL_TURN && tolerance < s / 4.0D
                && residual(delta, s) > tolerance;
    }

    /** Distance of {@code delta} from the nearest whole number of steps {@code s}. */
    private static double residual(double delta, double s) {
        return Math.abs(delta - Math.rint(delta / s) * s);
    }

    /**
     * True if the jump away ({@code from} to {@code to}) or the jump back ({@code to2} to {@code back}) is not whole
     * mouse steps, with the rounding of both well below a step. {@code eventsOut} and {@code eventsBack}: {@link
     * #mouseEvents} of the two.
     */
    private boolean addedAngle(float from, float to, float to2, float back, double eventsOut, double eventsBack) {
        if (!mouse.known() || refinedCount < MIN_REFINED) {
            return false;
        }
        double s = step();
        double err = stepError(s);
        double out = (double) to - (double) from;
        double ret = (double) back - (double) to2;
        float larger = Math.max(Math.max(Math.abs(from), Math.abs(to)), Math.max(Math.abs(to2), Math.abs(back)));
        double rounding = Math.max(MIN_ROUNDING, ROUNDING_ULPS * Math.ulp(larger));
        double outTolerance = rounding + Math.abs(out) / s * err + eventRounding(out, s, eventsOut, larger);
        double retTolerance = rounding + Math.abs(ret) / s * err + eventRounding(ret, s, eventsBack, larger);
        if (outTolerance >= s / 4.0D || retTolerance >= s / 4.0D) {
            return false;
        }
        return residual(out, s) > outTolerance || residual(ret, s) > retTolerance;
    }

    private void judge(PlayerContext player, float yaw, long nanos) {
        int protocol = player.protocol();
        // Up to 1.10 the client aims with the yaw of the tick before (the head yaw), the one the server knocks back
        // with; from 1.11 with the yaw sent after the attack, so a hand that looks away for a tick and snaps back to
        // hit sends the same yaws as a displacing client (A and B need the flicked ray to be the aim).
        boolean headYaw = Protocols.picksWithHeadYaw(protocol);
        // C: from 1.11 the flicked yaw is not the aim when the attack's tick is the one that sent the yaw after it
        // (proven one tick).
        boolean judgeC = headYaw || player.oneTick();
        // The turned yaw may have been held for some ticks before the hit (Vape HitFlick): the yaw before the flick is
        // the first one further back that is not near the yaw of the hit.
        int hold = 1;
        while (hold < historyCount && usable[slot(hold + 1)]
                && Math.abs(wrap(yaws[slot(hold + 1)] - attackYaw)) <= HOLD_TOLERANCE) {
            hold++;
        }
        // In ticks: a client that skips idle ticks may have held the turned yaw in ticks it did not send.
        int holdTicks = 1;
        for (int j = 1; j < hold; j++) {
            holdTicks += spans[slot(j)];
        }
        int holdC = hold;
        if (hold >= historyCount || !usable[slot(hold + 1)]) {
            hold = 1;
            holdC = 1;
        } else if (holdTicks > MAX_HOLD_TICKS) {
            hold = 1;
            if (holdTicks > MAX_HOLD_TICKS_C) {
                holdC = 1;
            }
        }
        if (hold == 1 && !usable[slot(2)]) {
            // No held flick and no usable tick before: nothing to judge.
            return;
        }
        float beforeYaw = yaws[slot(hold + 1)];
        double out = wrap(attackYaw - beforeYaw);
        double back = wrap(yaw - attackYaw);
        // Away and back again: a small net turn (180 deg each way wraps to the same sign).
        double flick = Math.min(Math.abs(out), Math.abs(back));
        double net = Math.abs(wrap(yaw - beforeYaw));
        boolean returned = net <= RETURN_SHARE * flick;
        judged++;
        if (returned) {
            maxFlick = Math.max(maxFlick, flick);
            if (flickedMissed) {
                maxMissedFlick = Math.max(maxMissedFlick, flick);
            }
        }
        // KnockbackDisplaceC: the same flick over its own (longer) hold, made of an angle no mouse turned.
        float beforeC = yaws[slot(holdC + 1)];
        double outC = wrap(attackYaw - beforeC);
        double flickC = Math.min(Math.abs(outC), Math.abs(back));
        boolean returnedC = Math.abs(wrap(yaw - beforeC)) <= RETURN_SHARE * flickC;
        // Armed: no small turn off the steps in the ARM_TICKS ticks before the jump away (no smoothed camera, zoom or
        // aim assist). Bit j of offMask is the turn that ended j + 1 ticks ago; the jump away ended holdC ticks ago.
        boolean armed = ((offMask >>> holdC) & ARM_MASK) == 0L;
        // The flicked ray missing ties the added angle to the knockback: the client cannot have aimed along it. From
        // 1.11 the aim is the yaw after the attack whatever the flicked ray does.
        boolean addedAngle = judgeC && returnedC && (flickedMissed || !headYaw) && armed
                && addedAngle(beforeC, yaws[slot(holdC)], attackYaw, yaw,
                mouseEvents(events(player), arrivals[slot(holdC)], holdC + 2), mouseEvents(events(player), nanos, 2));
        if (addedAngle) {
            addedAngles++;
        }

        CheckType failedAB = hold == 1 ? CheckType.KNOCKBACK_DISPLACE_A : CheckType.KNOCKBACK_DISPLACE_B;
        for (CheckType type : TYPES) {
            CheckSettings s = config.get().get(type);
            int i = index(type);
            if (!s.enabled) {
                continue;
            }
            boolean c = type == CheckType.KNOCKBACK_DISPLACE_C;
            if (c ? !judgeC : !headYaw) {
                continue;
            }
            boolean fails = c ? addedAngle && flickC >= s.margin
                    : type == failedAB && returned && flickedMissed && flick >= s.margin;
            if (!fails) {
                checks[i].pass(s);
                continue;
            }
            int h = c ? holdC : hold;
            double o = c ? outC : out;
            double f = c ? flickC : flick;
            double weight = 1.0D + Math.min(1.0D, (f - s.margin) / FULL_WEIGHT_DEGREES);
            checks[i].failWeighted(player, s, sink, weight, f, String.format("hit %d with the yaw turned %.1f deg "
                            + "away%s and %.1f deg back (net %.1f), only for the hit%s", target, o,
                    h == 1 ? "" : " for " + h + " ticks", back, Math.abs(wrap(yaw - yaws[slot(h + 1)])),
                    c ? String.format(", not whole mouse steps of %.5f deg", step()) : ""));
        }
    }

    private static int index(CheckType type) {
        if (type == CheckType.KNOCKBACK_DISPLACE_A) {
            return 0;
        }
        if (type == CheckType.KNOCKBACK_DISPLACE_B) {
            return 1;
        }
        if (type == CheckType.KNOCKBACK_DISPLACE_C) {
            return 2;
        }
        throw new IllegalArgumentException(type.id() + " is not a knockback displace check");
    }

    /** Wraps an angle difference into [-180, 180). */
    static double wrap(double degrees) {
        double d = degrees % 360.0D;
        if (d >= 180.0D) {
            d -= 360.0D;
        } else if (d < -180.0D) {
            d += 360.0D;
        }
        return d;
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.KNOCKBACK_DISPLACE_A || type == CheckType.KNOCKBACK_DISPLACE_B
                || type == CheckType.KNOCKBACK_DISPLACE_C;
    }

    /** KnockbackDisplaceA. */
    public double buffer() {
        return checks[0].buffer();
    }

    /** KnockbackDisplaceA. */
    public int violations() {
        return checks[0].violations();
    }

    /** KnockbackDisplaceA. */
    public long failures() {
        return checks[0].failures();
    }

    public double buffer(CheckType type) {
        return checks[index(type)].buffer();
    }

    public int violations(CheckType type) {
        return checks[index(type)].violations();
    }

    public long failures(CheckType type) {
        return checks[index(type)].failures();
    }

    /** Ticks with a hit whose flick could be judged. */
    public long judged() {
        return judged;
    }

    /** Largest returned flick seen on a judged hit, failed or not (degrees). */
    public double maxFlick() {
        return maxFlick;
    }

    /** Returned flicks with the flicked ray missing whose turn away and back were an added angle (any size). */
    public long addedAngles() {
        return addedAngles;
    }

    /** The player's mouse step in degrees as KnockbackDisplaceC uses it, or 0 if not known yet. */
    public double mouseStep() {
        return step();
    }

    /** Largest returned flick on a judged hit whose flicked yaw missed the target (degrees). */
    public double maxMissedFlick() {
        return maxMissedFlick;
    }
}
