package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.SECOND;

import com.rajozost.anticheat.core.util.Chance;
import com.rajozost.anticheat.core.util.RecentTimes;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * How often a player holds packets while fighting against how often out of combat: what BacktrackA and FakeLagA fail on.
 * One per rule. O(capacity), no allocation.
 */
final class FightHolds {

    static final int WINDOW_SECONDS = 20;
    static final int HOLDS_TO_FAIL = 3;
    /** Time constant of the player's baseline. */
    static final int BASELINE_TAU_SECONDS = 120;
    /** An attack this long ago or less is a fight. */
    static final long COMBAT_LEAD_NANOS = SECOND;
    /** Out-of-combat time (decayed) needed before the baseline can be trusted. */
    static final int MIN_CALM_SECONDS = 10;
    /**
     * The calm rate counts as if the player had held this many times more, in this many seconds more: a few lucky calm
     * seconds without holds must not make every combat hold look suspicious.
     */
    static final double CALM_PRIOR_HOLDS = 1.0D;
    static final double CALM_PRIOR_SECONDS = 5.0D;
    /** The most likely a line may be to hold this often in combat by chance: both rates come from a few holds. */
    static final double CHANCE = 0.005D;
    private static final double FULL_WEIGHT_AT_MS = 200.0D;

    private final LagLine line;
    /** How many times more often than out of combat a player must hold packets while fighting. */
    private final double ratio;
    // Decayed: the time in and out of combat, and the holds that began in it.
    private double combatSeconds;
    private double calmSeconds;
    private double combatHolds;
    private double calmHolds;
    /** Decayed as well: the packets the server sent in that time. */
    private double combatPackets;
    private double calmPackets;
    private final RecentTimes ends = new RecentTimes(64);
    /** Ends of combat holds that the client's own frames may still turn out to explain, and of those they did not. */
    private final RecentTimes unsettled = new RecentTimes(16);
    private final RecentTimes settled = new RecentTimes(16);

    FightHolds(LagLine line, double ratio) {
        this.line = line;
        this.ratio = ratio;
    }

    /** What a baseline keeps after {@code gap}. */
    static double keep(long gap) {
        return Math.exp(-seconds(gap) / BASELINE_TAU_SECONDS);
    }

    static double seconds(long gap) {
        return Math.min(gap, SECOND) / 1e9;
    }

    /** Time went by; {@code seconds} of it, fighting or not, could have shown a hold. */
    void addTime(double keep, double seconds, boolean fighting) {
        combatHolds *= keep;
        calmHolds *= keep;
        combatSeconds = combatSeconds * keep + (fighting ? seconds : 0.0D);
        calmSeconds = calmSeconds * keep + (fighting ? 0.0D : seconds);
    }

    /** The server sent {@code packets} in that time. */
    void addPackets(double keep, double packets, boolean fighting) {
        combatPackets = combatPackets * keep + (fighting ? packets : 0.0D);
        calmPackets = calmPackets * keep + (fighting ? 0.0D : packets);
    }

    /** How many times as many packets as in calm play it sends in a fight, at least as many. */
    double busier() {
        return calmPackets == 0.0D || combatSeconds == 0.0D ? 1.0D : Math.max(1.0D, Math.min(HoldChance.MOST_BUSIER,
                combatPackets * calmSeconds / (combatSeconds * calmPackets)));
    }

    /**
     * Combat or calm by the state at the start of the hold, exactly as the time is counted: a hold that begins in calm
     * time and catches the first attack of a fight would otherwise count as a combat hold against calm time.
     */
    boolean inCombat(long start) {
        long attack = line.attacks.atOrBefore(start);
        return attack != Stamps.NEVER && start - attack <= COMBAT_LEAD_NANOS;
    }

    void addCalm() {
        calmHolds++;
    }

    /** Adds a combat hold that ended at {@code nanos}; returns how many the last seconds had. */
    int addCombat(long nanos) {
        combatHolds++;
        ends.add(nanos);
        return ends.within(nanos, WINDOW_SECONDS * SECOND) + settled.within(nanos, WINDOW_SECONDS * SECOND);
    }

    /** A combat hold ended at {@code nanos} that the client's own frames may explain. */
    void addUnsettled(long nanos) {
        unsettled.add(nanos);
    }

    /**
     * Whether they do is known now, at {@code nanos}: if not, they were {@code held} on their way in, and those of the last
     * seconds count as well, each from when it ended.
     */
    void settle(long nanos, boolean held) {
        for (int k = held ? unsettled.within(nanos, WINDOW_SECONDS * SECOND) : 0; k > 0; k--) {
            combatHolds += Math.exp((unsettled.get(k) - nanos) / 1e9 / BASELINE_TAU_SECONDS);
            settled.add(unsettled.get(k));
        }
        unsettled.clear();
    }

    static double weight(long excess) {
        return 1.0D + Math.min(1.0D, excess / 1e6 / FULL_WEIGHT_AT_MS);
    }

    /**
     * True after {@code recent} combat holds if this player holds packets clearly more often while fighting than out of
     * combat: more than chance would give a line that held {@link #ratio} times as often as in calm play.
     */
    boolean tooOften(int recent) {
        return enough(recent)
                && Chance.poisson(Math.round(combatHolds), usual() / known() * (ratio * combatSeconds)) < CHANCE;
    }

    /**
     * The same on a line that stalls by itself, {@code least} times a second or more. What a short calm showed of it is
     * chance too, so the count in a fight is negative binomial (Poisson with a gamma rate).
     */
    boolean tooOftenOnBadLine(int recent, double ratio, double least) {
        double known = known();
        return enough(recent) && Chance.negativeBinomial((int) Math.round(combatHolds), Math.max(usual(), least * known),
                known / (known + ratio * combatSeconds)) < CHANCE;
    }

    private boolean enough(int recent) {
        return recent >= HOLDS_TO_FAIL && calmSeconds >= MIN_CALM_SECONDS && combatSeconds > 0.0D;
    }

    private double known() {
        return calmSeconds + CALM_PRIOR_SECONDS;
    }

    private double usual() {
        return calmHolds + CALM_PRIOR_HOLDS;
    }
}
