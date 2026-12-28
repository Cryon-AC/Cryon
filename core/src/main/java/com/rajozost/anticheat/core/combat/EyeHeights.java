package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.latency.SyncedValue;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;

/**
 * The eye heights a client may have picked with: its sneak state's, a swimming client's, and those of the poses it has
 * for want of room, each at every scale a modern server gave it. Allocation-free; one instance per player context.
 */
public final class EyeHeights {

    /** The most eye heights a client may have at once ({@link #copy}). */
    public static final int MAX = 3 * SyncedValue.MAX_VALUES;
    /** The swimming pose's eye height (1.13+). */
    private static final double SWIM_EYE_HEIGHT = (double) 0.4F;

    /** The heights of the last {@link #of}. */
    double[] heights = new double[3];
    /** The scales a modern server's client may have ({@link #setScale}), or null: the vanilla 1. */
    private double[] scales;
    private int scaleCount;
    // Facts of the client's release (setVersion); the defaults are 1.8's.
    private double sneakEye = SelfState.EYE_HEIGHT_SNEAKING;
    private boolean swims;
    private boolean flyingShiftStands;
    // The attacker's pose facts for the next evaluation (setPose).
    private boolean swimPossible;
    /** 1.9+: without room for its box the client has a lower pose than its shift key says ({@link SwimPose}). */
    private boolean staysLow;
    /**
     * The room that brings in the swimming eye: 1.13.x lies until its standing box fits, 1.14+ crouches as soon as it
     * can.
     */
    private int lyingNeeds;
    private boolean forcedPossible;
    /** One that is stuck in a block keeps the pose it had, also standing with its shift key down ({@link #keepsPose}). */
    private boolean keepsPose;
    /** How many of the last {@link #of}'s poses the client has only where it lies or is stuck: the last ones. */
    private int lyingPoses;
    /** {@link #of} adds the poses the client's packets do not say ({@link #lowEyes}). */
    private int lowEyes = SwimPose.OWN;
    private boolean standPossible;
    /** The server has it in a low pose ({@link #setLying}). */
    private boolean lying;

    void setVersion(int protocol) {
        sneakEye = Protocols.sneakEyeHeight(protocol);
        swims = Protocols.swims(protocol);
        staysLow = Protocols.newerThan18(protocol);
        lyingNeeds = protocol >= Protocols.V1_14 ? SwimPose.LYING : SwimPose.CROUCHED;
        flyingShiftStands = Protocols.flyingShiftStands(protocol);
    }

    /**
     * The world around the attacker is known block by block (a modern server's): whether it is stuck in one shows as
     * {@link SwimPose#LYING}.
     */
    void keepsPose() {
        keepsPose = true;
    }

    /** The scales the client may have now ({@code Attributes.SCALE}): its eye heights are multiplied by them. */
    public void setScale(SyncedValue scale) {
        if (scales == null) {
            scales = new double[SyncedValue.MAX_VALUES];
            heights = new double[MAX];
        }
        scaleCount = scale.values(scales);
    }

    /**
     * Pose facts for the evaluations that follow: {@code lowPossible} if the client may have the low pose's eye 0.4
     * (sprinting, a 1.13+ client may swim), {@code mayFly} if it may fly (a 1.14+ client then may stand while shift is
     * down).
     */
    public void setPose(boolean lowPossible, boolean mayFly) {
        swimPossible = swims && lowPossible;
        standPossible = flyingShiftStands && mayFly;
    }

    /**
     * A modern server says that the client may be in a pose with the low eye (it glides, swims, crawls): the blocks around
     * it need not explain it.
     */
    public void setLying(boolean possible) {
        lying = possible;
    }

    /**
     * Whether the world around the attacker is looked up for a hit only a lower pose explains ({@code SwimPose}): then
     * a 1.9+ client may also have had one for want of room.
     */
    public void setWorldKnown(boolean known) {
        forcedPossible = staysLow && known;
    }

    /** Whether the client may have had a lower pose than its packets say ({@link #setPose}, {@link #setWorldKnown}). */
    public boolean lowPossible() {
        return swimPossible || forcedPossible;
    }

    /**
     * The distances that follow are measured from the eyes of those poses too, down to {@code lowest} ({@link
     * SwimPose}).
     */
    public void lowEyes(int lowest) {
        lowEyes = lowest;
    }

    /**
     * Fills {@link #heights} with the eye heights the client may have picked with: the one of its sneak state, both
     * while that state is uncertain or a 1.14+ client may fly, and the swimming one while it may swim; with
     * {@link #lowEyes} also those it has for want of room. Returns how many.
     */
    int of(boolean sneaking, boolean sneakUncertain) {
        int n;
        if (sneakUncertain || sneaking && standPossible) {
            heights[0] = SelfState.EYE_HEIGHT;
            heights[1] = sneakEye;
            n = 2;
        } else {
            heights[0] = sneaking ? sneakEye : SelfState.EYE_HEIGHT;
            n = 1;
        }
        boolean forced = lowEyes != SwimPose.OWN && forcedPossible;
        if (forced && n == 1 && !sneaking) {
            heights[n++] = sneakEye;
        }
        lyingPoses = 0;
        if (swimPossible || forced && swims && lowEyes >= lyingNeeds) {
            heights[n++] = SWIM_EYE_HEIGHT;
            lyingPoses++;
        }
        if (keepsPose && forced && lowEyes == SwimPose.LYING && heights[0] != SelfState.EYE_HEIGHT) {
            heights[n++] = SelfState.EYE_HEIGHT;
            lyingPoses++;
        }
        return scaleCount == 0 || scaleCount == 1 && scales[0] == 1.0D ? n : scaled(n);
    }

    /** {@link #of(boolean, boolean)} for {@code view}'s sneak state. */
    int of(PickView view) {
        return of(view.sneaking, view.sneakUncertain);
    }

    /**
     * Every one of the {@code n} eye heights at every scale the client may have ({@code EntityDimensions.scale}): those
     * of one pose side by side ({@link #perPose}), the poses in their order.
     */
    private int scaled(int n) {
        for (int e = n - 1; e >= 0; e--) {
            float height = (float) heights[e];
            for (int s = 0; s < scaleCount; s++) {
                heights[e * scaleCount + s] = (double) (height * (float) scales[s]);
            }
        }
        return n * scaleCount;
    }

    /** How many of {@link #of} belong to each pose: one per scale. */
    private int perPose() {
        return Math.max(1, scaleCount);
    }

    private float leastScale() {
        float least = scaleCount == 0 ? 1.0F : (float) scales[0];
        for (int s = 1; s < scaleCount; s++) {
            least = Math.min(least, (float) scales[s]);
        }
        return least;
    }

    private double mostScale() {
        double most = scaleCount == 0 ? 1.0D : scales[0];
        for (int s = 1; s < scaleCount; s++) {
            most = Math.max(most, scales[s]);
        }
        return most;
    }

    /**
     * The eye heights the client may have now ({@link #setPose} first), into {@code out} ({@link #MAX} long); how many.
     */
    int copy(boolean sneaking, boolean sneakUncertain, double[] out) {
        int n = of(sneaking, sneakUncertain);
        System.arraycopy(heights, 0, out, 0, n);
        return n;
    }

    /**
     * Lowest and highest eye height the client may have picked with in its sneak state ({@link
     * AttackGeometry#evaluate}'s), in {@code out[0]} and {@code out[1]}.
     */
    public void range(boolean sneaking, boolean sneakUncertain, double[] out) {
        int n = of(sneaking, sneakUncertain);
        double lo = heights[0];
        double hi = heights[0];
        for (int e = 1; e < n; e++) {
            lo = Math.min(lo, heights[e]);
            hi = Math.max(hi, heights[e]);
        }
        out[0] = lo;
        out[1] = hi;
    }

    /** Fills the eye heights of {@code out}, {@code count} of {@link #of} known already. */
    void facts(int count, AttackResult out) {
        int upright = upright(count);
        out.eyeLow = heights[0];
        out.eyeHigh = heights[0];
        for (int e = 1; e < upright; e++) {
            out.eyeLow = Math.min(out.eyeLow, heights[e]);
            out.eyeHigh = Math.max(out.eyeHigh, heights[e]);
        }
        out.eyeLowUpright = out.eyeLow;
        for (int e = upright; e < count; e++) {
            out.eyeLow = Math.min(out.eyeLow, heights[e]);
        }
        // How low its pose can be where the world leaves no room, or in water.
        out.eyeLowest = swims || staysLow
                ? (double) ((float) (swims ? SWIM_EYE_HEIGHT : sneakEye) * leastScale()) : Double.NaN;
        out.eyeHighest = keepsPose ? (double) ((float) SelfState.EYE_HEIGHT * (float) mostScale()) : out.eyeHigh;
        out.maySwim = swimPossible;
        out.scale = mostScale();
        out.lying = lying;
    }

    /** How many of the {@code count} of {@link #of} are upright: the swimming pose comes last. */
    int upright(int count) {
        return swimPossible ? count - perPose() : count;
    }

    /**
     * As {@link #of}, with every lower pose the client may have had for want of room, the lying one last: they follow
     * the upright ones.
     */
    int withLow(PickView view) {
        lowEyes = SwimPose.LYING;
        int count = of(view);
        lowEyes = SwimPose.OWN;
        return count;
    }

    /** How many of the {@code count} of {@link #withLow} come before the lying pose's. */
    int crouched(int count) {
        return lyingNeeds == SwimPose.LYING ? count - lyingPoses * perPose() : count;
    }
}
