package com.rajozost.anticheat.core.punish;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.rating.CheckProfile;

/**
 * Whether independent checks have confirmed one player lately. One check that is wrong about an honest player makes no
 * suspect, however often it confirms, and neither do several that are wrong for the same reason: rules share a cause
 * when one wrong target position, one bad connection or one wrong block can fail them all.
 *
 * <p>Any thread; synchronized, O(causes), no allocation.
 */
public final class SuspectWindow {

    private static final int NONE = -1;
    /** The cause of each {@link CheckType}, by ordinal; {@link #NONE} for a rule that says nothing about a fight. */
    private static final int[] CAUSE = new int[CheckType.values().length];

    static {
        for (CheckType type : CheckType.values()) {
            CAUSE[type.ordinal()] = causeOf(type);
        }
    }

    private final long[] confirmedAt = new long[Check.values().length];
    private final boolean[] seen = new boolean[confirmedAt.length];

    /** The check that stands for everything one mistake can fail together with {@code type}. */
    private static int causeOf(CheckType type) {
        Check check = Check.of(type);
        if (check == Check.CLIENT || check == Check.CRASHER) {
            return NONE;
        }
        if (CheckProfile.judgesTargetPosition(type)) {
            return Check.REACH.ordinal();
        }
        if (CheckProfile.lagSensitive(type) || type.family().equals("KnockbackDelay")) {
            return Check.BLINK.ordinal();
        }
        switch (check) {
            case TIMER:
            case BACKTRACK:
            case BLINK:
            case PINGSPOOF:
                return Check.BLINK.ordinal();
            case MOVEMENT:
            case PHASE:
            case VELOCITY:
            case INVENTORY_WALK:
                return Check.MOVEMENT.ordinal();
            default:
                return check.ordinal();
        }
    }

    /** Whether one mistake can fail both rules. */
    static boolean sameCause(CheckType a, CheckType b) {
        return CAUSE[a.ordinal()] == CAUSE[b.ordinal()];
    }

    /** A confirmed violation of {@code type}. */
    public synchronized void confirmed(CheckType type, long now) {
        int cause = CAUSE[type.ordinal()];
        if (cause != NONE) {
            seen[cause] = true;
            confirmedAt[cause] = now;
        }
    }

    /** Whether at least {@code needed} causes were confirmed in the last {@code windowNanos}. */
    public synchronized boolean suspect(long now, long windowNanos, int needed) {
        int causes = 0;
        for (int i = 0; i < seen.length; i++) {
            if (seen[i] && now - confirmedAt[i] < windowNanos) {
                causes++;
            }
        }
        return causes >= needed;
    }
}
