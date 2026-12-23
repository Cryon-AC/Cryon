package com.rajozost.anticheat.core.check.knockbackdelay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.version.TickGaps;

import java.util.function.Supplier;

/**
 * KnockbackDelayA: the client starts holding the server's packets exactly when it receives its own knockback. See
 * {@code docs/checks/knockback-delay.md}.
 *
 * <h2>Model</h2>
 * The platform writes a transaction right before (same flush) and right after every {@code S12} for the player
 * itself, so the velocity sits between transaction v and v+1 with nothing else between them. A client handles both in
 * the same frame or in neighbouring ones: the second answer comes at most a frame and some network jitter later than
 * the first, relative to when each was sent.
 * Knockback Delay (Slinky: Max delay 50-1000 ms, only in the air near a target) holds every inbound packet from the
 * {@code S12} on, so the client keeps the old motion; holding only the {@code S12} would let v+1 through and fail
 * VelocityA/B. So v is answered on time and v+1 only when the hold ends: the <em>onset</em>
 * {@code rtt(v+1) - rtt(v)} is the delay.
 *
 * <p>A knockback is <b>delayed</b> when its onset is above {@value #ONSET_MS} ms plus {@code margin} while the
 * client's flying packets kept coming (no gap above {@value #SMOOTH_GAP_MS} ms, and the onset longer than the
 * longest gap by {@value #ONSET_MS} ms beyond one tick: a frame hitch delays answers and ticks alike). The same onset
 * is measured on every other pair of neighbouring answers, which gives the connection's own rate of such holds
 * (decayed over about {@value #BASELINE_PAIRS} pairs). A delayed knockback <b>fails</b> when at least
 * {@value #MIN_DELAYED} of the last {@value #RECENT} knockbacks were delayed and that share is at least
 * {@value #RATIO} times the connection's rate, and so many are chance at that rate less often than
 * 10 to the {@value #MOST_CHANCE}. A bad connection holds packets at any time; the cheat holds them when
 * it is hit. A knockback that was not delayed removes {@code decay}.
 *
 * <h2>KnockbackDelayB: short delays</h2>
 * A hold of 25 ms (Slinky's lowest Max delay) hides in the jitter of one knockback, not in ten: a vanilla client's
 * onset is about 0 (median), a held one's the delay every time. A knockback is <b>slowed</b> when its onset is above
 * {@value #SMALL_ONSET_MS} ms plus {@code margin} with smooth ticks (the onset longer than the longest gap by that much
 * beyond one tick). It fails when at least {@value #MIN_SLOWED} of the last {@value #RECENT} knockbacks were slowed
 * and that share is at least {@value #SMALL_RATIO} times the connection's own rate of such onsets, with A's limit on
 * chance.
 *
 * <h2>KnockbackDelayC: rare long holds</h2>
 * A hold on a few knockbacks only (a second on one in 25) never makes {@value #MIN_DELAYED} of {@value #RECENT}. A
 * knockback is <b>held long</b> when its onset is above {@value #LONG_ONSET_MS} ms with smooth ticks: beyond the
 * jitter of neighbouring answers, so only a stall reaches it. The connection's rate of such holds on the other answer
 * pairs bounds how often lag can hold a knockback's pair (v and v+1 go out milliseconds apart, the other pairs about
 * 40 ms apart). A held one fails when that many among the last {@value #LONG_WINDOW} knockbacks have a binomial tail
 * below {@code 10^-margin} under that rate.
 *
 * <h2>KnockbackDelayD: ticks slowed after the knockback</h2>
 * A timer that slows the ticks right after its knockback and catches up later stays inside TimerA's balance (about
 * 50 ms plus half the round trip). Each tick's arrival offset is its arrival minus {@value #TICK_NANOS} ns times its
 * number; a window's lateness is the highest offset among the {@value #LATE_TICKS} ticks after the last tick before
 * the answer, minus that tick's offset. A knockback's window is <b>late</b> beyond {@value #LATE_MS} ms. The reference
 * is the same window after the connection's other answers in the same fight (from {@value #LATE_TICKS} to
 * {@value #LATE_COMBAT_TICKS} ticks after a knockback, never within {@value #LATE_TICKS} ticks before the next), so
 * frame drops in fights count on both sides. Windows with a gap over {@value #LATE_GAP_MS} ms, a death or respawn, or
 * a server pause are not counted. It fails when the late ones among the last {@value #LONG_WINDOW} knockbacks have a
 * binomial tail below {@code 10^-margin} under the reference rate.
 *
 * <h2>KnockbackDelayE: holds behind a frozen client</h2>
 * A hold while the client also stopped ticking (a flying gap above {@value #SMOOTH_GAP_MS} ms, or the hold no longer
 * than the longest gap allows) is no evidence for A-C, but it used to count as a knockback that was not held and took
 * their decay off: a cheat that freezes its own ticks for each hold passed every knockback (review 2026-12-20). Such a
 * <b>frozen hold</b> (onset above A's limit without smooth ticks) now never passes A-C. It has its own rate on the
 * other answer pairs, where every frame hitch and lag spike lands (v and v+1 share a flush and a frame, so a legit
 * knockback pair is held less often than they are), and fails as C does: that many frozen holds among the last
 * {@value #LONG_WINDOW} knockbacks with a binomial tail below {@code 10^-margin} under that rate.
 *
 * <h2>1.9+ clients</h2>
 * A 1.9+ client (ViaVersion) answers transactions as 1.8.9 does, at the start of a frame before its ticks (1.17+ the
 * ping that ViaVersion turns into one), so A-C and E judge it unchanged. It sends no flying packet in a tick that left it
 * where it was ({@code PlayerContext.skipsTicks}), so a hold while it stands still has no smooth ticks and counts for E,
 * on its knockbacks and its other answer pairs alike. ViaVersion's idle packets (proxy, or {@code nms-player-ticking:
 * false}) are written on the translator's clock and are not its ticks. D counts ticks, and a late tick of such a
 * client may have followed skipped ones: its arrival time cannot tell, and a proof from it would keep the late windows
 * out of the reference, not the knockbacks. So a window counts (as a reference or a knockback alike) only when each of
 * its ticks after the first one after the answer came one tick after the previous by its move alone
 * ({@link TickGaps#exactFall}: free flight, which a knockback starts; {@link TickGaps#adjacent}: a fall; {@code
 * PlayerContext.movedEveryTick}: farther than a tick after a skipped one can move), and its
 * lateness is measured from that first tick: the first tick's own lateness (a knockback processed after idle ticks
 * may follow them) is left out.
 */
public final class KnockbackDelayChecks implements PlayerContext.MotionListener, PlayerContext.TransactionListener,
        PlayerContext.TickListener {

    public static final long ONSET_MS = 21L;
    static final long SMOOTH_GAP_MS = 110L;
    static final long TICK_NANOS = 50_000_000L;
    /** Velocities smaller than this (blocks per tick) on both axes are not judged. */
    static final double MIN_VELOCITY = 0.1D;
    static final int RECENT = 10;
    static final int MIN_DELAYED = 3;
    /** A and B: log10 of the most that so many held knockbacks of {@value #RECENT} may be chance at the line's own rate. */
    static final double MOST_CHANCE = -5.0D;
    static final double RATIO = 2.0D;
    static final long SMALL_ONSET_MS = 8L;
    static final int MIN_SLOWED = 4;
    static final double SMALL_RATIO = 2.0D;
    /** KnockbackDelayC: knockbacks remembered, and the onset of a long hold. */
    static final int LONG_WINDOW = 100;
    static final long LONG_ONSET_MS = 100L;
    /** Time constant of the connection's baseline, in answer pairs (about 25 per second). */
    static final int BASELINE_PAIRS = 3000;
    /** Prior added to the baseline: as if one hold had been seen in {@value #PRIOR_PAIRS} pairs. */
    static final double PRIOR_HOLDS = 1.0D;
    static final double PRIOR_PAIRS = 200.0D;
    private static final double FULL_WEIGHT_AT_MS = 200.0D;
    /** KnockbackDelayD: ticks judged after each answer, the lateness that counts, and the gap that voids a window. */
    static final int LATE_TICKS = 10;
    static final long LATE_MS = 20L;
    static final long LATE_GAP_MS = 500L;
    /** References start only this many ticks after a knockback at most: in the fight, at the fight's frame rate. */
    static final int LATE_COMBAT_TICKS = 60;
    /** Reference windows needed before a knockback is judged. */
    static final double LATE_MIN_REFS = 100.0D;
    /**
     * The prior of the reference rate: Jeffreys' (half a late window in one), in independent windows. The references
     * overlap (one per answer, {@value #LATE_TICKS} ticks each, so neighbours share all but one tick):
     * {@value #LATE_TICKS} of them are about one window's evidence, and a hitch or a low frame rate makes a run of them
     * late at once. Counted per raw window (1 late in 20, before 2026-12-22), a fight without such a moment made the
     * rate near zero within seconds, and three hitches that fell in knockback windows failed (packet fuzzer, #239).
     * Against the old prior the baseline can only rise.
     */
    static final double LATE_PRIOR = 5.0D;
    static final double LATE_PRIOR_REFS = 10.0D;
    private static final double LATE_FULL_WEIGHT_AT_MS = 100.0D;
    /** Arrival offsets of the latest ticks and the windows waiting for their ticks (powers of two). */
    private static final int LATE_RING = 32;
    private static final int LATE_PENDING = 32;
    private static final byte PENDING_REF = 0;
    private static final byte PENDING_KNOCKBACK = 1;
    private static final byte PENDING_VOID = 2;
    private static final long MS = 1_000_000L;
    private static final int WATCH_CAPACITY = 16;
    private static final int FLYING_CAPACITY = 128;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // Transactions written right before a velocity (v), oldest first.
    private final long[] watched = new long[WATCH_CAPACITY];
    private int watchedCount;

    private long lastAckSeq;
    private long lastAckRtt;

    private final long[] flyings = new long[FLYING_CAPACITY];
    private int flyingCount;
    private long lastFlying = -1;

    // The connection's baseline, decayed per pair.
    private double pairs;
    private double holds;
    private double slows;
    private double longHolds;

    private final boolean[] recent = new boolean[RECENT];
    private final boolean[] recentSlow = new boolean[RECENT];
    private int recentNext;
    private int recentCount;

    private final SubCheck a = new SubCheck(CheckType.KNOCKBACK_DELAY_A);
    private long judged;
    private long delayed;
    private long maxOnsetNanos;
    private final SubCheck b = new SubCheck(CheckType.KNOCKBACK_DELAY_B);
    private long slowed;
    private final boolean[] longRing = new boolean[LONG_WINDOW];
    private int longNext;
    private int longCount;
    private int longHeld;
    private double lowestLongLog;
    private final SubCheck c = new SubCheck(CheckType.KNOCKBACK_DELAY_C);
    private double frozenHolds;
    private final boolean[] frozenRing = new boolean[LONG_WINDOW];
    private int frozenNext;
    private int frozenCount;
    private int frozenHeld;
    private double lowestFrozenLog;
    private final SubCheck e = new SubCheck(CheckType.KNOCKBACK_DELAY_E);

    private long lateTick;
    /** Whether each of the latest ticks is proven to follow its predecessor by one tick (1.9+, see the class comment). */
    private final boolean[] lateProven = new boolean[LATE_RING];
    private final TickGaps gaps = new TickGaps();
    private long gapAnswers = -1;
    private int gapRespawns;
    private final long[] lateOffsets = new long[LATE_RING];
    private final long[] pendingBase = new long[LATE_PENDING];
    private final byte[] pendingKind = new byte[LATE_PENDING];
    private final int[] pendingRespawns = new int[LATE_PENDING];
    /** Last tick the player may have been dead at (the death screen stops or slows the ticks). */
    private long lateDeadTick = -1;
    private int pendingHead;
    private int pendingSize;
    private long lastRefBase;
    private long noRefUntil = Long.MAX_VALUE;
    private long lastKnockbackBase = Long.MIN_VALUE / 2;
    private double lateRefs;
    private double refs;
    private final boolean[] lateRing = new boolean[LONG_WINDOW];
    private int lateNext;
    private int lateCount;
    private int lateHeld;
    private long lateJudged;
    private long maxLateNanos;
    private double lowestLateLog;
    private final SubCheck d = new SubCheck(CheckType.KNOCKBACK_DELAY_D);

    public KnockbackDelayChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        long v = player.latency().sentSequence();
        if (v <= 0 || (Math.abs(y) < MIN_VELOCITY && x * x + z * z < MIN_VELOCITY * MIN_VELOCITY)) {
            return;
        }
        if (watchedCount > 0 && watched[watchedCount - 1] == v) {
            return;
        }
        if (watchedCount == WATCH_CAPACITY) {
            System.arraycopy(watched, 1, watched, 0, watchedCount - 1);
            watchedCount--;
        }
        watched[watchedCount++] = v;
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // ViaVersion's idle packet for a 1.9+ client: written on the translator's clock, not a tick of the client.
            return;
        }
        lastFlying = nanos;
        flyings[flyingCount % FLYING_CAPACITY] = nanos;
        flyingCount++;
        lateTick++;
        lateOffsets[(int) (lateTick & (LATE_RING - 1))] = nanos - lateTick * TICK_NANOS;
        boolean proven = true;
        if (player.skipsTicks()) {
            // A 1.9+ client's tick proven one tick after the previous by its move alone, never by its arrival time.
            boolean reset = player.teleportAnswers() != gapAnswers || player.respawns() != gapRespawns;
            gapAnswers = player.teleportAnswers();
            gapRespawns = player.respawns();
            gaps.onTick(true, player.protocol(), player.self(), 0, reset);
            proven = player.movedEveryTick() || gaps.exactFall() || gaps.adjacent();
        }
        lateProven[(int) (lateTick & (LATE_RING - 1))] = proven;
        if (player.possiblyDead(player.latency().ackedSequence())) {
            lateDeadTick = lateTick;
        }
        while (pendingSize > 0 && pendingBase[pendingHead] + LATE_TICKS <= lateTick) {
            int k = pendingHead;
            pendingHead = (pendingHead + 1) & (LATE_PENDING - 1);
            pendingSize--;
            // A death or respawn in the window stops the ticks for a reason of the server's.
            if (pendingKind[k] != PENDING_VOID && lateDeadTick < pendingBase[k]
                    && pendingRespawns[k] == player.respawns()) {
                finishLate(player, pendingBase[k], pendingKind[k] == PENDING_KNOCKBACK, nanos);
            }
        }
    }

    /** Starts a lateness window at the last tick before this answer. */
    private void startLate(PlayerContext player, boolean knockback) {
        long base = lateTick;
        if (base == 0) {
            return;
        }
        int last = (pendingHead + pendingSize - 1) & (LATE_PENDING - 1);
        boolean sameBase = pendingSize > 0 && pendingBase[last] == base;
        if (knockback) {
            // References whose window would hold this knockback's ticks are void, and none start until it is over.
            for (int n = 0; n < pendingSize; n++) {
                int k = (pendingHead + n) & (LATE_PENDING - 1);
                if (pendingKind[k] == PENDING_REF && pendingBase[k] >= base - LATE_TICKS) {
                    pendingKind[k] = PENDING_VOID;
                }
            }
            noRefUntil = base + LATE_TICKS;
            lastKnockbackBase = base;
            if (sameBase) {
                pendingKind[last] = PENDING_KNOCKBACK;
                return;
            }
        } else if (sameBase || base <= noRefUntil || base > lastKnockbackBase + LATE_COMBAT_TICKS
                || base == lastRefBase) {
            return;
        } else {
            lastRefBase = base;
        }
        if (pendingSize == LATE_PENDING) {
            pendingHead = (pendingHead + 1) & (LATE_PENDING - 1);
            pendingSize--;
        }
        int tail = (pendingHead + pendingSize) & (LATE_PENDING - 1);
        pendingBase[tail] = base;
        pendingKind[tail] = knockback ? PENDING_KNOCKBACK : PENDING_REF;
        pendingRespawns[tail] = player.respawns();
        pendingSize++;
    }

    /** The lateness of the {@value #LATE_TICKS} ticks after {@code base}, as a reference or a knockback. */
    private void finishLate(PlayerContext player, long base, boolean knockback, long nanos) {
        long first = base;
        if (player.skipsTicks()) {
            // A 1.9+ client: from the first tick after the answer, every later tick of the window proven by its move.
            first = base + 1;
            for (long t = first + 1; t <= base + LATE_TICKS; t++) {
                if (!lateProven[(int) (t & (LATE_RING - 1))]) {
                    return;
                }
            }
        }
        long origin = lateOffsets[(int) (first & (LATE_RING - 1))];
        if (player.latency().serverPausedNanos(origin + base * TICK_NANOS, nanos) > 0L) {
            // The server stood still (GC, a slow tick): it read the ticks late, not the client.
            return;
        }
        long prev = origin;
        long late = Long.MIN_VALUE;
        for (long t = first + 1; t <= base + LATE_TICKS; t++) {
            long o = lateOffsets[(int) (t & (LATE_RING - 1))];
            if (o - prev + TICK_NANOS > LATE_GAP_MS * MS) {
                return;
            }
            late = Math.max(late, o - origin);
            prev = o;
        }
        boolean isLate = late > LATE_MS * MS;
        if (!knockback) {
            double keep = 1.0D - 1.0D / BASELINE_PAIRS;
            refs = refs * keep + 1.0D;
            lateRefs = lateRefs * keep + (isLate ? 1.0D : 0.0D);
            return;
        }
        judgeLate(player, config.get().get(CheckType.KNOCKBACK_DELAY_D), isLate, late);
    }

    private void judgeLate(PlayerContext player, CheckSettings s, boolean late, long lateNanos) {
        if (refs < LATE_MIN_REFS) {
            return;
        }
        lateJudged++;
        if (lateCount == LONG_WINDOW) {
            lateHeld -= lateRing[lateNext] ? 1 : 0;
        } else {
            lateCount++;
        }
        lateRing[lateNext] = late;
        lateHeld += late ? 1 : 0;
        lateNext = (lateNext + 1) % LONG_WINDOW;
        maxLateNanos = Math.max(maxLateNanos, lateNanos);
        if (!s.enabled || !late) {
            return;
        }
        double baseline = (lateRefs + LATE_PRIOR) / (refs + LATE_PRIOR_REFS);
        double log = VelocityHitChecks.log10Tail(lateCount, lateHeld, baseline);
        lowestLateLog = Math.min(lowestLateLog, log);
        if (log >= -s.margin) {
            d.pass(s);
            return;
        }
        double weight = 1.0D + Math.min(1.0D, lateNanos / 1e6 / LATE_FULL_WEIGHT_AT_MS);
        d.failWeighted(player, s, sink, weight, -log, String.format(
                "ticks %.0fms behind their schedule after the knockback; %d of the last %d knockbacks this late, "
                        + "the connection otherwise %.1f%% (chance 10^%.1f)",
                lateNanos / 1e6, lateHeld, lateCount, 100.0D * baseline, log));
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        boolean pair = lastAckSeq > 0 && sequence == lastAckSeq + 1;
        boolean knockback = false;
        int drop = 0;
        while (drop < watchedCount && watched[drop] < sequence) {
            knockback |= watched[drop] == sequence - 1;
            drop++;
        }
        if (drop > 0) {
            System.arraycopy(watched, drop, watched, 0, watchedCount - drop);
            watchedCount -= drop;
        }
        startLate(player, knockback);
        if (pair) {
            long onset = rttNanos - lastAckRtt;
            CheckSettings s = config.get().get(CheckType.KNOCKBACK_DELAY_A);
            CheckSettings b = config.get().get(CheckType.KNOCKBACK_DELAY_B);
            long limit = ONSET_MS * MS + Math.round(s.margin * MS);
            long smallLimit = SMALL_ONSET_MS * MS + Math.round(b.margin * MS);
            long sent = nanos - rttNanos;
            boolean overLimit = onset > limit;
            boolean smooth = (overLimit || onset > LONG_ONSET_MS * MS)
                    && smooth(sent, nanos, onset, ONSET_MS * MS);
            boolean held = overLimit && smooth;
            boolean overSmall = onset > smallLimit;
            boolean slow = overSmall && smooth(sent, nanos, onset, SMALL_ONSET_MS * MS);
            boolean longHold = onset > LONG_ONSET_MS * MS && smooth;
            // Held while the client stopped ticking: no evidence for A-C, and no pass either (KnockbackDelayE).
            boolean frozen = overLimit && !smooth;
            if (knockback) {
                judge(player, s, held, frozen, onset);
                judgeSmall(player, b, slow, frozen || overSmall && !slow, onset);
                judgeLong(player, config.get().get(CheckType.KNOCKBACK_DELAY_C), longHold, onset);
                judgeFrozen(player, config.get().get(CheckType.KNOCKBACK_DELAY_E), frozen, onset);
            } else {
                double keep = 1.0D - 1.0D / BASELINE_PAIRS;
                pairs = pairs * keep + 1.0D;
                holds = holds * keep + (held ? 1.0D : 0.0D);
                slows = slows * keep + (slow ? 1.0D : 0.0D);
                longHolds = longHolds * keep + (longHold ? 1.0D : 0.0D);
                frozenHolds = frozenHolds * keep + (frozen ? 1.0D : 0.0D);
            }
        }
        lastAckSeq = sequence;
        lastAckRtt = rttNanos;
    }

    private void judge(PlayerContext player, CheckSettings s, boolean held, boolean frozen, long onset) {
        judged++;
        recent[recentNext] = held;
        recentNext = (recentNext + 1) % RECENT;
        recentCount = Math.min(RECENT, recentCount + 1);
        if (!s.enabled) {
            return;
        }
        if (!held) {
            if (!frozen) {
                a.pass(s);
            }
            return;
        }
        delayed++;
        maxOnsetNanos = Math.max(maxOnsetNanos, onset);
        int recentHeld = 0;
        for (int k = 0; k < recentCount; k++) {
            recentHeld += recent[k] ? 1 : 0;
        }
        double baseline = (holds + PRIOR_HOLDS) / (pairs + PRIOR_PAIRS);
        double share = recentHeld / (double) RECENT;
        if (recentHeld < MIN_DELAYED || share < RATIO * baseline
                || VelocityHitChecks.log10Tail(RECENT, recentHeld, baseline) > MOST_CHANCE) {
            return;
        }
        double weight = 1.0D + Math.min(1.0D, onset / 1e6 / FULL_WEIGHT_AT_MS);
        a.failWeighted(player, s, sink, weight, onset / 1e6, String.format(
                "packets held %.0fms from the knockback on with smooth ticks; %d of the last %d knockbacks "
                        + "held, the connection otherwise %.1f%%",
                onset / 1e6, recentHeld, RECENT, 100.0D * baseline));
    }

    private void judgeSmall(PlayerContext player, CheckSettings s, boolean slow, boolean frozen, long onset) {
        // judge() already advanced recentNext and recentCount for this knockback.
        recentSlow[(recentNext + RECENT - 1) % RECENT] = slow;
        if (!s.enabled) {
            return;
        }
        if (!slow) {
            if (!frozen) {
                b.pass(s);
            }
            return;
        }
        slowed++;
        int recentSlowed = 0;
        for (int k = 0; k < recentCount; k++) {
            recentSlowed += recentSlow[k] ? 1 : 0;
        }
        double baseline = (slows + PRIOR_HOLDS) / (pairs + PRIOR_PAIRS);
        double share = recentSlowed / (double) RECENT;
        if (recentSlowed < MIN_SLOWED || share < SMALL_RATIO * baseline
                || VelocityHitChecks.log10Tail(RECENT, recentSlowed, baseline) > MOST_CHANCE) {
            return;
        }
        double weight = 1.0D + Math.min(1.0D, onset / 1e6 / FULL_WEIGHT_AT_MS);
        b.failWeighted(player, s, sink, weight, onset / 1e6, String.format(
                "packets held %.0fms from the knockback on with smooth ticks; %d of the last %d knockbacks "
                        + "held %dms+, the connection otherwise %.1f%%",
                onset / 1e6, recentSlowed, RECENT, SMALL_ONSET_MS, 100.0D * baseline));
    }

    private void judgeLong(PlayerContext player, CheckSettings s, boolean held, long onset) {
        if (longCount == LONG_WINDOW) {
            longHeld -= longRing[longNext] ? 1 : 0;
        } else {
            longCount++;
        }
        longRing[longNext] = held;
        longHeld += held ? 1 : 0;
        longNext = (longNext + 1) % LONG_WINDOW;
        if (!s.enabled || !held) {
            return;
        }
        double baseline = (longHolds + PRIOR_HOLDS) / (pairs + PRIOR_PAIRS);
        double log = VelocityHitChecks.log10Tail(longCount, longHeld, baseline);
        lowestLongLog = Math.min(lowestLongLog, log);
        if (log >= -s.margin) {
            c.pass(s);
            return;
        }
        double weight = 1.0D + Math.min(1.0D, onset / 1e6 / FULL_WEIGHT_AT_MS);
        c.failWeighted(player, s, sink, weight, -log, String.format(
                "packets held %.0fms from the knockback on with smooth ticks; %d of the last %d knockbacks held, "
                        + "the connection otherwise %.2f%% (chance 10^%.1f)",
                onset / 1e6, longHeld, longCount, 100.0D * baseline, log));
    }

    private void judgeFrozen(PlayerContext player, CheckSettings s, boolean frozen, long onset) {
        if (frozenCount == LONG_WINDOW) {
            frozenHeld -= frozenRing[frozenNext] ? 1 : 0;
        } else {
            frozenCount++;
        }
        frozenRing[frozenNext] = frozen;
        frozenHeld += frozen ? 1 : 0;
        frozenNext = (frozenNext + 1) % LONG_WINDOW;
        if (!s.enabled || !frozen) {
            return;
        }
        double baseline = (frozenHolds + PRIOR_HOLDS) / (pairs + PRIOR_PAIRS);
        double log = VelocityHitChecks.log10Tail(frozenCount, frozenHeld, baseline);
        lowestFrozenLog = Math.min(lowestFrozenLog, log);
        if (log >= -s.margin) {
            e.pass(s);
            return;
        }
        double weight = 1.0D + Math.min(1.0D, onset / 1e6 / FULL_WEIGHT_AT_MS);
        e.failWeighted(player, s, sink, weight, -log, String.format(
                "packets held %.0fms from the knockback on while its ticks stopped; %d of the last %d knockbacks held "
                        + "so, the connection otherwise %.2f%% (chance 10^%.1f)",
                onset / 1e6, frozenHeld, frozenCount, 100.0D * baseline, log));
    }

    /**
     * True if the client kept ticking while the second answer was held: no gap between flying packets since it was
     * sent above {@value #SMOOTH_GAP_MS} ms, and the hold longer than the longest gap by {@code by} beyond a tick.
     *
     * <p>Two clocks meet here, both the server's {@code System.nanoTime()}. {@code sent} is a write time: the answer's
     * read time {@code now} minus its round trip, so exactly when the second transaction was written. The flying times
     * are read times. The window therefore starts when the server wrote the transaction, not when the client got it
     * (a one-way trip later), and also holds the flyings the client sent up to a round trip before it saw the
     * knockback. Those can only add gaps, so the mix errs towards "not smooth" (a frozen hold, KnockbackDelayE) and
     * never makes a frame hitch look smooth. The onset (a difference of two round trips) and the gaps (differences of
     * read times) are both durations on the same clock, so they compare directly; the uplink's jitter is in both.
     *
     * <p>The window ends at this answer, not at the newest flying: a 1.8.9 client answers at the start of a frame
     * (client reference P1) and sends that frame's flyings after it, so after a freeze the answer arrives before any
     * flying of the frame that ends it. The gap from the newest flying to the answer is the freeze itself.
     */
    private boolean smooth(long sent, long now, long onset, long by) {
        int n = Math.min(flyingCount, FLYING_CAPACITY);
        long max = flyingCount > 0 ? now - lastFlying : 0L;
        long next = lastFlying;
        for (int k = 1; k < n; k++) {
            long t = flyings[(flyingCount - 1 - k) % FLYING_CAPACITY];
            max = Math.max(max, next - t);
            if (t - sent < 0) {
                return max <= SMOOTH_GAP_MS * MS && onset > max - TICK_NANOS + by;
            }
            next = t;
        }
        return false;
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.KNOCKBACK_DELAY_A || type == CheckType.KNOCKBACK_DELAY_B
                || type == CheckType.KNOCKBACK_DELAY_C || type == CheckType.KNOCKBACK_DELAY_D
                || type == CheckType.KNOCKBACK_DELAY_E;
    }

    public double buffer() {
        return a.buffer();
    }

    public int violations() {
        return a.violations();
    }

    public long failures() {
        return a.failures();
    }

    /** Knockbacks whose onset could be measured (both answers arrived in order). */
    public long judged() {
        return judged;
    }

    public double buffer(CheckType type) {
        return sub(type).buffer();
    }

    public int violations(CheckType type) {
        return sub(type).violations();
    }

    public long failures(CheckType type) {
        return sub(type).failures();
    }

    private SubCheck sub(CheckType type) {
        return type == CheckType.KNOCKBACK_DELAY_B ? b : type == CheckType.KNOCKBACK_DELAY_C ? c
                : type == CheckType.KNOCKBACK_DELAY_D ? d : type == CheckType.KNOCKBACK_DELAY_E ? e : a;
    }

    /** KnockbackDelayC: held knockbacks among the last {@value #LONG_WINDOW}, and the lowest log10 chance so far. */
    public int longHeld() {
        return longHeld;
    }

    public double lowestLongLog() {
        return lowestLongLog;
    }

    /** KnockbackDelayD: late knockbacks among the last {@value #LONG_WINDOW}, and the lowest log10 chance so far. */
    public int lateHeld() {
        return lateHeld;
    }

    public double lowestLateLog() {
        return lowestLateLog;
    }

    /** KnockbackDelayD: knockbacks judged, and the latest ticks after one, in milliseconds. */
    public long lateJudged() {
        return lateJudged;
    }

    public double maxLateMs() {
        return maxLateNanos / 1e6;
    }

    /** KnockbackDelayD: the connection's share of late reference windows, and how many there were (decayed). */
    public double lateBaseline() {
        return (lateRefs + LATE_PRIOR) / (refs + LATE_PRIOR_REFS);
    }

    public double lateRefs() {
        return refs;
    }

    /** KnockbackDelayE: frozen holds among the last {@value #LONG_WINDOW} knockbacks, and the lowest log10 chance. */
    public int frozenHeld() {
        return frozenHeld;
    }

    public double lowestFrozenLog() {
        return lowestFrozenLog;
    }

    /** Knockbacks after which the packets were held {@value #SMALL_ONSET_MS} ms or more (KnockbackDelayB). */
    public long slowed() {
        return slowed;
    }

    /** Knockbacks after which the packets were held. */
    public long delayed() {
        return delayed;
    }

    /** Longest hold that began at a knockback, in milliseconds. */
    public double maxOnsetMs() {
        return maxOnsetNanos / 1e6;
    }

    /** The connection's own share of answer pairs with such a hold, without knockback. */
    public double baselineShare() {
        return pairs <= 0.0D ? 0.0D : holds / pairs;
    }
}
