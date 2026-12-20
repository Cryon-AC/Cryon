package com.rajozost.anticheat.core.check;

/**
 * Which cheat explains a player's hits from too far: Reach (a longer ray, or a box moved closer), Hitbox (a grown box)
 * or Misplace (the target shown closer). The three make the same attacks fail (a ray or a nearest point beyond 3.0, an
 * edge hit), so without this one cheat raised alerts in all three families. One player, one network thread.
 *
 * <h2>Owner</h2>
 * A right click's hit point says it exactly ({@code CombatChecks.onHitPoint}): on the vanilla box and on a look ray
 * (longer ray, or a clean click: box and position vanilla), outside the box (a box moved towards the attacker or a grown
 * one, {@link #outsidePoint}), or on the box but off every ray (Misplace). That verdict owns the player's failures for
 * {@link #HIT_POINT_EVIDENCE_EVENTS} events. Without one, attacks decide as ReachA/HitboxB always did: Reach while a hit
 * only longer reach explains is recent, Hitbox otherwise; Misplace has no attack-only evidence.
 *
 * <h2>Moved or grown</h2>
 * A grown box puts every hit point exactly its growth outside the vanilla box, on whichever face the ray enters; a box
 * moved towards the attacker puts it the move times the cosine to that face, which changes as the players move. So two
 * successive outside points as far outside (float precision) on different faces, three on one face, or one point no
 * move explains, show growth; two that differ show a move. Until one of these, the first outside points fail HitboxD and
 * ReachD quietly.
 *
 * <h2>Quiet</h2>
 * A failure of another family than the owner is buffered quietly ({@link SubCheck#failQuietly}) while the owner is
 * catching the cheat (a reported confirmed failure within {@link #CATCHING_EVENTS} events). While it is not, the report
 * waits a little ({@code CombatChecks.hold}): reported if the owner still catches nothing by then, so no detection is
 * lost (a check confirms at once when it has to report on its own). Exception: a ray that misses the box (HitboxA) is
 * always reported for a longer-ray owner, which cannot explain it.
 */
final class CombatAttribution {

    static final int NONE = -1;
    static final int REACH = 0;
    static final int HITBOX = 1;
    static final int MISPLACE = 2;

    /** Events (evaluated attacks and judged hit points) a hit point's verdict names the owner. */
    static final int HIT_POINT_EVIDENCE_EVENTS = 100;
    /** Events after its last reported confirmed failure a family still counts as catching the cheat. */
    static final int CATCHING_EVENTS = 200;
    /** Two outside points this close in distance outside the box are as far outside (float rounding is ~1e-7). */
    static final double SAME_OUTSIDE = 1.0e-5D;
    /** Two outside points farther apart than this in distance outside the box are not one grown box's. */
    static final double OTHER_OUTSIDE = 1.0e-3D;
    /** Pairs of successive outside points on one face as far outside that show growth. */
    static final int SAME_OUTSIDE_POINTS = 2;
    /** Outside points without evidence either way after which they count as moved. */
    static final int UNTOLD_OUTSIDE_POINTS = 4;

    private static final long LONG_AGO = Long.MIN_VALUE / 2;

    private long events;
    private final long[] lastConfirmed = {LONG_AGO, LONG_AGO, LONG_AGO};
    private int hitPointFamily = NONE;
    /** The latest Reach hit point was a box moved closer, which also explains small misses at the box's edges. */
    private boolean hitPointMoved;
    private long hitPointAt = LONG_AGO;
    /** The latest evidence of {@link #outsidePoint}: {@link #HITBOX}, {@link #REACH} or {@link #NONE} (none yet). */
    private int outsideVerdict = NONE;
    private int untoldOutside;
    /** Successive outside points as far outside on the same face, after the first. */
    private int sameOutside;
    private double lastOut = Double.NaN;
    private int lastAxis = -1;
    private boolean lastMovable;

    /** One evaluated attack or judged hit point. */
    void event() {
        events++;
    }

    /** The family of a check, or {@link #NONE} for one outside the three (BacktrackE). */
    static int family(CheckType type) {
        switch (type) {
            case REACH_A:
            case REACH_B:
            case REACH_C:
            case REACH_D:
                return REACH;
            case HITBOX_A:
            case HITBOX_B:
            case HITBOX_C:
            case HITBOX_D:
                return HITBOX;
            case MISPLACE_A:
            case MISPLACE_B:
                return MISPLACE;
            default:
                return NONE;
        }
    }

    /** A judged hit point's verdict ({@code moved}: a box moved closer). */
    void hitPoint(int family, boolean moved) {
        hitPointFamily = family;
        hitPointMoved = family == REACH && moved;
        hitPointAt = events;
    }

    /**
     * Which box explains a hit point outside the vanilla box on a look ray: {@link #HITBOX} (grown), {@link #REACH}
     * (moved towards the attacker) or {@link #NONE} while the points have not told them apart (see class comment).
     *
     * @param out     distance outside the vanilla box
     * @param axis    face it lies beyond (0: x, 1: y, 2: z)
     * @param movable some move towards the attacker puts it on the moved box
     */
    int outsidePoint(double out, int axis, boolean movable) {
        if (!movable) {
            outsideVerdict = HITBOX;
        } else if (lastAxis >= 0) {
            double change = Math.abs(out - lastOut);
            if (change <= SAME_OUTSIDE) {
                // On another face, or a third time on one (a move would need the angle to stay within 1e-4).
                if (axis != lastAxis || ++sameOutside >= SAME_OUTSIDE_POINTS) {
                    outsideVerdict = HITBOX;
                }
            } else {
                sameOutside = 0;
                if (change > OTHER_OUTSIDE && lastMovable) {
                    outsideVerdict = REACH;
                }
            }
        }
        lastOut = out;
        lastAxis = axis;
        lastMovable = movable;
        if (outsideVerdict == NONE && ++untoldOutside >= UNTOLD_OUTSIDE_POINTS) {
            outsideVerdict = REACH;
        }
        return outsideVerdict;
    }

    /** The family the latest hit point named, if recent enough; {@link #NONE} otherwise. */
    int hitPointOwner() {
        return events - hitPointAt <= HIT_POINT_EVIDENCE_EVENTS ? hitPointFamily : NONE;
    }

    /** The owner of an attack's failures: the hit point's family, else Reach while reach is shown, else Hitbox. */
    int attackOwner(boolean reachShown) {
        int exact = hitPointOwner();
        if (exact != NONE) {
            return exact;
        }
        return reachShown ? REACH : HITBOX;
    }

    /** A reported failure of {@code family} left its buffer at the threshold. */
    void confirmed(int family) {
        if (family != NONE) {
            lastConfirmed[family] = events;
        }
    }

    boolean catching(int family) {
        return events - lastConfirmed[family] <= CATCHING_EVENTS;
    }

    /** {@link #verdict}: report the failure under its own name now. */
    static final int REPORT = 0;
    /** {@link #verdict}: buffer the failure quietly, the owner reports the cheat. */
    static final int QUIET = 1;
    /** {@link #verdict}: hold the report until the owner has had time to catch the cheat. */
    static final int HOLD = 2;

    /** What becomes of a failure of {@code type}, given the owner of the hit (see class comment). */
    int verdict(CheckType type, int owner) {
        int family = family(type);
        if (family == NONE || owner == NONE || family == owner) {
            return REPORT;
        }
        if (type == CheckType.HITBOX_A && owner == REACH && !(hitPointOwner() == REACH && hitPointMoved)) {
            return REPORT; // a miss is no longer ray's: only a box moved closer explains it as reach
        }
        return catching(owner) ? QUIET : HOLD;
    }
}
