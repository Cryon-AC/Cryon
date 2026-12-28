package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.util.Chance;
import com.rajozost.anticheat.core.version.TickGaps;

import java.util.function.Supplier;

/**
 * VelocityG: hits timed into the knockback tick (attack-reduce velocity). See {@code docs/checks/velocity.md}.
 *
 * <p>A hit on a player in the tick the client applies its knockback multiplies the knockback's x/z by 0.6
 * ({@code EntityPlayer.attackTargetEntityWithCurrentItem}, V5), and PredictionA accepts it, since a hand clicking in a
 * fight does it now and then. Reduce modules (attack/hit "reduce" velocity modes) send that hit on purpose in exactly
 * that tick. A hand cannot: the client applies {@code S12} at the start of a frame and clicks in the same
 * {@code runTick} before the hurt is drawn, so whether a hand hits in that tick is its clicking rate at that moment, the
 * same as in the ticks before the knockback (it reacts 3+ ticks later).
 *
 * <p>A knockback is placed in one tick as VelocityE places it (the transaction before {@code S12} not answered before
 * the tick, the one after it answered by its end), and counts while the player was fighting (a hit on a player in the
 * {@value #FIGHT_TICKS} ticks before). The baseline is the player's own hit rate in the {@value #BEFORE_TICKS} ticks
 * before and {@value #AFTER_TICKS} after each knockback tick (too soon for a reaction), raised by as much more time as
 * the hand had for its clicks in the knockback ticks than in those ({@link InputTime}). Among the last {@value #WINDOW}
 * knockbacks, and among the last 120 and 300 once that many are recorded ({@link #WINDOWS}), a hit in the knockback tick
 * fails when that many or more such hits are less likely than {@code 10^-margin} under the baseline (binomial tail, the
 * baseline with a prior of one hit in two ticks, raised by two of its standard errors). O(1) per tick, fixed arrays;
 * once per knockback the tails sum up to 40 + 120 + {@value #LONGEST} terms (a long window at or below its expected
 * count is skipped).
 *
 * <p>1.9+ clients that skip idle ticks ({@code PlayerContext.skipsTicks}): a hit in a tick the client did not send is
 * counted with the next packet. Hits of one tick come after that frame's transaction answers, so a hit made before
 * the newest answer that the tick's packet arrived with belongs to an earlier frame; unless the motion proves no tick
 * was skipped ({@link TickGaps#adjacent}), such a knockback tick is left out (it may hold a skipped tick's hit). A tick
 * beside one counts with all of the wait before its packet and the hits in it.
 */
public final class VelocityHitChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.MotionListener, PlayerContext.TransactionListener, AttackListener {

    /** Knockbacks judged together, and how many must be recorded before any is judged. */
    static final int WINDOW = 40;
    static final int MIN_SAMPLES = 20;
    /**
     * The windows judged, shortest first (#248): the last {@value #WINDOW} knockbacks (from {@value #MIN_SAMPLES} on),
     * and the last 120 and 300 once that many are recorded. A module that adds its hit to only part of the knockback
     * ticks, or over a fast clicker, moves the rate too little for 40 knockbacks to show it (12 cps with 60 % of the
     * knockback ticks it would miss passed every time); over a longer fight it does not hide. Each window is the same
     * test at the same margin.
     */
    static final int[] WINDOWS = {WINDOW, 120, 300};
    static final int LONGEST = 300;
    /**
     * Ticks before and after the knockback tick whose hit rate is the baseline: next to it, so a hand's rhythm in the
     * fight is the same, and after it only ticks no hand can react in (a reaction takes 3+ ticks).
     */
    static final int BEFORE_TICKS = 2;
    static final int AFTER_TICKS = 2;
    public static final int BASE_TICKS = BEFORE_TICKS + AFTER_TICKS;
    /** A knockback whose frame had more time for clicks says too little: an even hand hits in nearly every one. */
    private static final int LONGEST_MICROS = 100_000;
    /** A tick beside a knockback counts one hit, or two with more time than this, and at most two ticks' time. */
    private static final int TWO_HITS_MICROS = 75_000;
    private static final int MOST_MICROS = 100_000;
    /** A knockback counts only with a hit on a player this many ticks before it. */
    static final int FIGHT_TICKS = 10;
    /** Ticks of hit history kept (power of two, above {@link #FIGHT_TICKS}). */
    private static final int HISTORY = 32;
    /** Velocities in flight kept. */
    private static final int MAX_PENDING = 16;

    private final SubCheck check = sub(CheckType.VELOCITY_G);

    private int hitsThisTick;
    /** Hits this tick made before the newest answer (1.9+ that skip idle ticks: maybe a skipped tick's). */
    private int earlierHits;
    private long hitAcked = -1;
    private final TickGaps gaps = new TickGaps();
    private boolean unclearThisTick;
    private long tick;
    /** Hits on players per tick ({@code tick & (HISTORY - 1)}), and whether the tick was usable. */
    private final byte[] hits = new byte[HISTORY];
    private final boolean[] usableAt = new boolean[HISTORY];
    private final InputTime inputTime = new InputTime();
    /** The time since the packet before each tick's, at most {@link #MOST_MICROS}: for the clicks counted in it. */
    private final int[] micros = new int[HISTORY];

    private final long[] kbSeq = new long[MAX_PENDING];
    private final long[] kbTick = new long[MAX_PENDING];
    private int kbPending;
    /** The last knockback placed in one tick, waiting for its ticks after; -1 if none. */
    private long placed = -1;
    /** The time the hand had for the clicks of that tick's frame. */
    private int placedMicros;

    /** The last {@value #LONGEST} knockbacks: a hit in the knockback tick, the hits around it and the time for each. */
    private final boolean[] hitRing = new boolean[LONGEST];
    private final byte[] baseRing = new byte[LONGEST];
    private final int[] hitMicros = new int[LONGEST];
    private final int[] baseMicros = new int[LONGEST];
    private int count;
    private int next;
    /** Per {@link #WINDOWS} entry: the sums of the above over that window. */
    private final int[] hitsIn = new int[WINDOWS.length];
    private final int[] baseIn = new int[WINDOWS.length];
    private final long[] hitMicrosIn = new long[WINDOWS.length];
    private final long[] baseMicrosIn = new long[WINDOWS.length];

    private long samples;
    private double lowestLog = 0.0D;

    public VelocityHitChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.VELOCITY_G);
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        switch (attack.status) {
            case OK:
            case DEGRADED:
            case UNAIMED:
                // A player on the client: the hit lands there and slows the attacker (V5).
                long acked = player.latency().ackedSequence();
                if (hitsThisTick > 0 && acked != hitAcked) {
                    // An answer came between two hits of this span: the earlier ones were in an earlier frame.
                    earlierHits = hitsThisTick;
                }
                hitAcked = acked;
                hitsThisTick++;
                break;
            case UNKNOWN_TARGET:
                // A mob never slows on the client.
                break;
            default:
                unclearThisTick = true;
                break;
        }
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        if (x * x + z * z < JumpResetChecks.MIN_HORIZONTAL * JumpResetChecks.MIN_HORIZONTAL) {
            return;
        }
        if (kbPending == MAX_PENDING) {
            remove(0);
        }
        kbSeq[kbPending] = player.latency().sentSequence();
        kbTick[kbPending] = -1;
        kbPending++;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        inputTime.onAnswer(nanos);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // A translator's packet for a tick the client skipped: its hits go with the next packet.
            return;
        }
        tick++;
        long acked = player.latency().ackedSequence();
        boolean skips = player.skipsTicks();
        gaps.onTick(skips, player.protocol(), player.self(), hitsThisTick, player.selfPossiblyRiding());
        if (hitsThisTick > 0 && hitAcked != acked) {
            earlierHits = hitsThisTick;
        }
        // A client that skips idle ticks: hits from an earlier frame may be a skipped tick's, unless none was skipped.
        boolean merged = skips && earlierHits > 0 && !gaps.adjacent();
        boolean usable = player.self().hasPosition() && !player.selfPossiblyRiding()
                && player.camera().cameraEntityId() < 0
                && !player.possiblyDead(acked) && !unclearThisTick;
        earlierHits = 0;
        int slot = (int) (tick & (HISTORY - 1));
        hits[slot] = (byte) Math.min(Byte.MAX_VALUE, hitsThisTick);
        usableAt[slot] = usable;
        long frame = inputTime.onTick(nanos, skips) / 1000L;
        micros[slot] = (int) Math.min(MOST_MICROS, inputTime.sinceLast() / 1000L);
        hitsThisTick = 0;
        unclearThisTick = false;
        if (placed >= 0 && tick - placed == AFTER_TICKS) {
            sample(player, placed);
            placed = -1;
        }
        for (int i = 0; i < kbPending; ) {
            if (kbTick[i] < 0 && acked >= kbSeq[i]) {
                kbTick[i] = tick;
            }
            if (kbTick[i] >= 0 && acked > kbSeq[i]) {
                // Certainly applied: judged only when it may have come in this tick alone. A knockback while one is
                // still waiting for its ticks after replaces it (a combo: one sample per tick span).
                if (kbTick[i] == tick) {
                    placed = merged || frame > LONGEST_MICROS ? -1 : tick;
                    placedMicros = (int) Math.min(frame, LONGEST_MICROS);
                }
                remove(i);
                continue;
            }
            i++;
        }
    }

    /** The knockback was applied in tick {@code kb}; its {@value #AFTER_TICKS} ticks after have run. */
    private void sample(PlayerContext player, long kb) {
        if (kb <= FIGHT_TICKS) {
            return;
        }
        boolean fighting = false;
        int base = 0;
        int baseTime = 0;
        for (long k = kb - FIGHT_TICKS; k <= kb + AFTER_TICKS; k++) {
            int s = (int) (k & (HISTORY - 1));
            if (!usableAt[s]) {
                return;
            }
            if (k == kb) {
                continue;
            }
            if (k < kb && hits[s] > 0) {
                fighting = true;
            }
            if (k >= kb - BEFORE_TICKS) {
                base += Math.min(hits[s], micros[s] > TWO_HITS_MICROS ? 2 : 1);
                baseTime += micros[s];
            }
        }
        if (!fighting) {
            return;
        }
        int slot = (int) (kb & (HISTORY - 1));
        record(hits[slot] > 0, placedMicros, base, baseTime);
        samples++;
        if (count >= MIN_SAMPLES) {
            judge(player, hits[slot]);
        }
    }

    private void record(boolean hit, int time, int base, int baseTime) {
        for (int w = 0; w < WINDOWS.length; w++) {
            // The knockback leaving this window: the one recorded WINDOWS[w] knockbacks ago.
            if (count >= WINDOWS[w]) {
                int out = (next - WINDOWS[w] + LONGEST) % LONGEST;
                if (hitRing[out]) {
                    hitsIn[w]--;
                }
                baseIn[w] -= baseRing[out];
                hitMicrosIn[w] -= hitMicros[out];
                baseMicrosIn[w] -= baseMicros[out];
            }
            if (hit) {
                hitsIn[w]++;
            }
            baseIn[w] += base;
            hitMicrosIn[w] += time;
            baseMicrosIn[w] += baseTime;
        }
        if (count < LONGEST) {
            count++;
        }
        hitRing[next] = hit;
        baseRing[next] = (byte) base;
        hitMicros[next] = time;
        baseMicros[next] = baseTime;
        next = (next + 1) % LONGEST;
    }

    /** {@code now} hits in the knockback tick recorded last. */
    private void judge(PlayerContext player, int now) {
        boolean hit = now > 0;
        // The least likely window: the short one from MIN_SAMPLES on, the longer ones once full.
        double log = 0.0D;
        int n = 0;
        int w = -1;
        for (int i = 0; i < WINDOWS.length; i++) {
            int len = i == 0 ? Math.min(count, WINDOWS[0]) : WINDOWS[i];
            if (count < len) {
                break;
            }
            double p = Math.min(1.0D, baseline(baseIn[i], len * BASE_TICKS) * moreTime(i));
            if (i > 0 && hitsIn[i] <= len * p) {
                // At or below the expected count: the tail is about one half or more, far from any margin.
                continue;
            }
            double l = Chance.log10Binomial(len, hitsIn[i], p);
            if (w < 0 || l < log) {
                log = l;
                n = len;
                w = i;
            }
        }
        lowestLog = Math.min(lowestLog, log);
        CheckSettings s = settings(CheckType.VELOCITY_G);
        if (!s.enabled) {
            return;
        }
        if (hit && log < -s.margin) {
            double rate = moreTime(w) * baseIn[w] / (n * BASE_TICKS);
            check.fail(player, s, sink, -log / 10.0D, String.format("hit in the knockback tick %d of the last %d "
                    + "knockbacks, %.0f%% of the ticks before them (1 in 10^%.1f by chance), %d hit%s this time",
                    hitsIn[w], n, 100.0D * rate, -log, now, now == 1 ? "" : "s"));
        } else if (!hit && log >= -s.margin) {
            // No pass while the window is significant: a module that hits a share of the knockback ticks only
            // cannot pay its failures back with the knockbacks it leaves alone.
            check.pass(s);
        }
    }

    /**
     * How many times as long the hand had for the clicks of a knockback tick as for those of a tick beside one, on
     * average over window {@code w}; not less than once.
     */
    private double moreTime(int w) {
        return Math.max(1.0D, (double) hitMicrosIn[w] * BASE_TICKS / Math.max(1L, baseMicrosIn[w]));
    }

    /**
     * Hit rate per tick before the knockbacks, raised by two standard errors. Clicks of neighbouring ticks are not
     * independent (a click interval spans 1-3 ticks), so only half of the ticks count as samples. A prior of one hit
     * in two ticks (as VelocityI's {@code allowance}) keeps it above 0: a player who never hit next to a
     * knockback would otherwise make a single hit in its tick impossible (a tail of {@code 10^-infinity}).
     */
    static double baseline(int baseHits, int baseTicks) {
        double ticks = baseTicks + 2.0D;
        double p = (baseHits + 1.0D) / ticks;
        return Math.min(1.0D, p + 2.0D * Math.sqrt(p * (1.0D - p) / (ticks * 0.5D)));
    }

    private void remove(int i) {
        kbPending--;
        for (int k = i; k < kbPending; k++) {
            kbSeq[k] = kbSeq[k + 1];
            kbTick[k] = kbTick[k + 1];
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.VELOCITY_G;
    }

    /** Knockbacks placed in one tick while fighting. */
    public long samples() {
        return samples;
    }

    /** Lowest log10 chance seen over a full window (0 before one). */
    public double lowestLog() {
        return lowestLog;
    }
}
