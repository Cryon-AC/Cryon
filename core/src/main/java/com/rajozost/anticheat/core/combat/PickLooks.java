package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

/**
 * Every distinct look vector a client may have aimed with at its mouse-over, each through every trig implementation: the
 * rotations a client holds then, never a mix no client has. Pitch is live, so it is the current one with every yaw
 * candidate: previous (vanilla head yaw), current (mouse-delay fix) and the previous tick-ending one when a teleport
 * answer replaced the previous; plus the whole previous tick-ending rotation in that case. Entry 0 is the strict vanilla
 * one (previous yaw, current pitch, vanilla table).
 *
 * <p>From 1.11 the client picks with its current rotation (entry 0); 1.9-1.21.1 add the previous rotation whole, which is
 * the one an attack in a tick without a flying packet (no move, no turn) was aimed with, unless the span was certainly
 * one tick ({@link AttackGeometry#setSpan}). A 1.21.11+ client holding an item picks first with its attack range
 * ({@link Protocols#picksWithItemRange}): along {@code getHeadLookAngle()}, the yaw of the previous tick's {@code aiStep}
 * ({@code yHeadRot}) and the current pitch, the same candidates as the head yaw up to 1.10, added as item looks.
 */
public final class PickLooks {

    /** The trig implementations, as {@link LookVector#variant} numbers them. */
    public static final int TRIG_VANILLA = 0;
    public static final int TRIG_FAST = 1;
    public static final int TRIG_PRECISE = 2;
    /** Lunar's newer Fast Math table ({@code ModernFastMath}). */
    public static final int TRIG_MODERN = 3;

    /** Yaw a client aims with at mouse-over: the previous tick's (vanilla head yaw) or the current one (mouse-delay fix). */
    private static final int YAW_PREVIOUS = 1;
    private static final int YAW_CURRENT = 1 << 1;
    private static final int ANY_YAW = YAW_PREVIOUS | YAW_CURRENT;
    private static final int YAW_SOURCES = 2;
    /**
     * Number of interpretations: a yaw source and a trig implementation, a fixed trait of one client. Bit
     * {@code source * TRIG_VARIANTS + trig} of {@link #mask} and {@link AttackResult#reachInterpretations}.
     */
    public static final int INTERPRETATIONS = YAW_SOURCES * LookVector.TRIG_VARIANTS;

    /**
     * The most looks, per trig: three yaw candidates, the tick-ending and the 1.9-1.21.1 rotation; for a 1.21.11+ client
     * the current and the previous rotation and up to four item looks.
     */
    private static final int MAX = 6 * LookVector.TRIG_VARIANTS;

    final double[] x = new double[MAX];
    final double[] y = new double[MAX];
    final double[] z = new double[MAX];
    /** The interpretations that produce each look. */
    final int[] mask = new int[MAX];
    /** A 1.21.11+ item look ({@code AttackGeometry.itemDistance}), not a plain ray. */
    final boolean[] item = new boolean[MAX];
    /** How many looks the arrays hold; -1: none yet. */
    private int count = -1;

    private final Vec3 look = new Vec3();
    /** The rotations (float bits) and the idle ticks the looks were computed for. */
    private final int[] key = new int[6];
    private boolean keyIdle;

    private int formula = LookVector.FORMULA_LEGACY;
    private boolean headYaw = true;
    private boolean itemPick;
    /** 1.7: the ray ends 3.0 look vectors from the eye. From 1.8 on its hit point must lie within 3.0 blocks. */
    private boolean measuresInLooks;

    void setVersion(int protocol, boolean itemPick) {
        formula = Protocols.lookFormula(protocol);
        measuresInLooks = Protocols.legacy(protocol);
        headYaw = Protocols.picksWithHeadYaw(protocol);
        setItemPick(itemPick);
    }

    void setItemPick(boolean on) {
        itemPick = on;
        count = -1;
    }

    int formula() {
        return formula;
    }

    /** True for a client that picks with the rotation it has as its tick ends, and with no other. */
    boolean current() {
        return !headYaw && !itemPick;
    }

    /** Fills the arrays with the looks of {@code v}; {@code idleTicks}: also those of a tick without a flying packet. */
    int of(PickView v, boolean idleTicks) {
        // One attack asks for the same rotations up to four times (evaluate, the fresh view, the hit point, HitSelectA's
        // pick probe): the vectors of the last call are kept. Keyed by the bits, so -0.0 and 0.0 stay apart.
        boolean same = count >= 0 && idleTicks == keyIdle;
        same &= same(0, v.prevYaw);
        same &= same(1, v.prevPitch);
        same &= same(2, v.curYaw);
        same &= same(3, v.curPitch);
        same &= same(4, v.tickYaw);
        same &= same(5, v.tickPitch);
        if (same) {
            return count;
        }
        keyIdle = idleTicks;
        count = 0;
        if (headYaw) {
            addHeadLooks(v, v.curYaw, idleTicks, false);
            return count;
        }
        add(v.curYaw, v.curPitch, YAW_CURRENT, false);
        if (idleTicks && (v.prevYaw != v.curYaw || v.prevPitch != v.curPitch)) {
            add(v.prevYaw, v.prevPitch, ANY_YAW, false);
        }
        if (itemPick) {
            addHeadLooks(v, v.prevYaw, idleTicks, true);
        }
        return count;
    }

    /** Whether part {@code i} of the key is already {@code value}; it is from now on. */
    private boolean same(int i, float value) {
        int bits = Float.floatToRawIntBits(value);
        boolean same = key[i] == bits;
        key[i] = bits;
        return same;
    }

    /**
     * The head-yaw looks: the current pitch with the previous yaw, {@code curYaw} (a mouse-delay fix; the previous for an
     * item look) and the previous tick-ending yaw after a teleport answer; that tick-ending rotation whole; and for a
     * client that skips idle ticks the previous rotation whole.
     */
    private void addHeadLooks(PickView v, float curYaw, boolean idleTicks, boolean item) {
        // The previous tick-ending yaw after a teleport answer is a one-off state, not a client trait: it stands for
        // every yaw source.
        boolean answered = v.tickYaw != v.prevYaw;
        add(v.prevYaw, v.curPitch, curYaw == v.prevYaw ? ANY_YAW : YAW_PREVIOUS, item);
        if (curYaw != v.prevYaw) {
            add(curYaw, v.curPitch, answered && curYaw == v.tickYaw ? ANY_YAW : YAW_CURRENT, item);
        }
        if (answered && v.tickYaw != curYaw) {
            add(v.tickYaw, v.curPitch, ANY_YAW, item);
        }
        if (v.tickPitch != v.curPitch && (answered || v.tickPitch != v.prevPitch)) {
            add(v.tickYaw, v.tickPitch, ANY_YAW, item);
        }
        if (idleTicks && v.prevPitch != v.curPitch) {
            add(v.prevYaw, v.prevPitch, ANY_YAW, item);
        }
    }

    /** Adds the look of one rotation through every trig implementation, or its yaw {@code sources} to an equal one. */
    private void add(float yaw, float pitch, int sources, boolean item) {
        for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
            LookVector.variant(formula, trig, yaw, pitch, look);
            if (!measuresInLooks) {
                // A sine table's look is up to 0.12 % off unit length, and distances along it are in blocks.
                double length = look.length();
                look.set(look.x / length, look.y / length, look.z / length);
            }
            int bits = ((sources & YAW_PREVIOUS) != 0 ? 1 << trig : 0)
                    | ((sources & YAW_CURRENT) != 0 ? 1 << LookVector.TRIG_VARIANTS + trig : 0);
            int k = 0;
            while (k < count && !(x[k] == look.x && y[k] == look.y && z[k] == look.z && this.item[k] == item)) {
                k++;
            }
            if (k < count) {
                mask[k] |= bits;
                continue;
            }
            x[k] = look.x;
            y[k] = look.y;
            z[k] = look.z;
            mask[k] = bits;
            this.item[k] = item;
            count++;
        }
    }
}
