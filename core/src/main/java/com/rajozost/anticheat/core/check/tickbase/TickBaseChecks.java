package com.rajozost.anticheat.core.check.tickbase;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;

import java.util.function.Supplier;

/**
 * TickBaseA, TickBaseB: a frame of the game skipped a tick that was due, the skipped ticks were made up faster than 20
 * per second, and the client hit with them. See {@code docs/checks/tickbase.md}.
 *
 * <p>TickBase pauses the client's ticks while it keeps rendering (and answering the server), then runs the banked ticks
 * at once to close the distance to a target and hit first. TimerA does not see it: the burst only spends time the
 * transaction clock proved, exactly like a vanilla catch-up after a freeze. What a freeze cannot give is <em>proof that
 * a frame skipped a due tick</em>. Vanilla handles packets at the start of a frame, then runs every tick that is due,
 * and a tick is due at most 50 ms after the one before it (62 ms right after a freeze of over 1 s, {@link #tickNanos}).
 * With {@code floor} the line's fastest round trip:
 * <ol>
 * <li>an answer to a transaction written at {@code s1}, with {@code s1 + floor} at least a tick after the last flying
 * packet arrived, is from a frame in which the next tick was due;</li>
 * <li>an answer to one written at {@code s2}, with {@code s2 + floor} after the first answer arrived, is from a later
 * frame than that.</li>
 * </ol>
 * Both answers without a flying packet before the second one: the first frame skipped its tick. TCP keeps the client's
 * order and delays only add to the round trip, so no hitch, jitter or loss gives this, only a floor that is higher than
 * the line's real one. Both steps therefore need {@value #ALLOWANCE_MS} ms more, plus the floor's own spread
 * ({@code LatencyTracker.floorSpreadNanos}) and TickBaseB's {@code margin}, or, without any allowance, only answers that
 * came promptly (at most {@value #PROMPT_EXCESS_MS} ms over the floor), transactions written at least every
 * {@value #MAX_WRITE_GAP_MS} ms, and {@code lead + floor >= }{@value #PROMPT_SPAN_MS} ms (+ {@code margin}).
 *
 * <p>A dead, respawning or teleported player and an unloaded chunk have frames without ticks too, but no ticks to make
 * up. So the pause counts when at least one of its ticks was made up, at once or within {@value #CATCH_UP_MS} ms
 * ({@value #FULL_BURST} of them when it holds a respawn, a teleport or another camera; every one on a client that skips
 * idle ticks, unless its move proves that it skipped none: a due tick with nothing to send leaves no packet, but no later
 * tick makes up for it), and the client attacks before
 * that or within {@value #ATTACK_AFTER_MS} ms after. The failure is TickBaseA's when the server wrote the last answered
 * transaction {@value #LEAD_MS} ms (+ {@code margin}) or more after the pause's first answer arrived ({@code lead}), else
 * TickBaseB's (a pause of 2 ticks, or longer ones at a high ping). O(1) per packet (O(30) in a proven pause), no
 * allocation unless it reports.
 */
public final class TickBaseChecks implements PlayerContext.TickListener, PlayerContext.TransactionListener,
        AttackListener {

    static final int LEAD_MS = 100;
    static final int PROMPT_SPAN_MS = 75;
    static final int PROMPT_EXCESS_MS = 20;
    static final int MAX_WRITE_GAP_MS = 55;
    /** Allowance of the skipped-tick proof on a perfectly steady line. */
    static final int ALLOWANCE_MS = 5;
    /** Own transactions answered before the floor is trusted (about 10 s): the first seconds of a session are slow. */
    static final int MIN_ANSWERS = 200;
    /** Packets of one frame arrive at most this far apart. */
    static final long FRAME_NANOS = 10_000_000L;
    static final double FULL_BURST = 0.8D;
    /**
     * A longer silence (no tick, no answer) may be a freeze of over 1 s that began behind a late packet (client reference
     * M6): vanilla gives it no ticks at all, and its next clock sync, about a second later, slows the timer by up to a
     * fifth of its speed; every sync after that takes a fifth of the loss back.
     */
    static final int FREEZE_MS = 500;
    private static final double SYNC_STEP = 0.2D;
    /** Most of its speed the timer is taken to lose, however many freezes there were. */
    private static final double SLOW_MAX = 0.9D;
    /** Longest time between two clock syncs: 1 s and the frame that ends it. */
    private static final long SYNC_NANOS = 1_250_000_000L;
    /** How long after a pause its ticks may be made up over several frames (faster than 20 per second). */
    static final int CATCH_UP_MS = 400;
    static final int ATTACK_AFTER_MS = 150;
    private static final long MS = 1_000_000L;
    private static final long TICK_NANOS = 50L * MS;
    private static final long NONE = Long.MIN_VALUE;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.TICKBASE_A);
    private final SubCheck shortPause = new SubCheck(CheckType.TICKBASE_B);

    private long lastSent = NONE;
    private long lastSequence = NONE;
    private long lastFlying = NONE;
    /** Arrival of the last flying packet or answer: a frozen game sends neither. */
    private long lastHeard = NONE;
    /** Largest share the vanilla timer may run slow by after the freezes seen (joining is one), and when it next heals. */
    private double slowBy;
    private long healsAt;
    /** Longest time between two vanilla ticks when frames run. */
    private long tickNanos = TICK_NANOS;
    /** Arrival of a frame less than {@link #tickNanos} before the next tick: the last one's, or the first after a freeze. */
    private long anchor;
    // Since the anchor: the first answer, how long after its arrival the last answered transaction was written, the
    // largest answer delay over the floor, and whether the server wrote often enough to notice a hitch.
    private long firstAnswer = NONE;
    private long lead;
    private long maxExcess;
    private boolean writesDense;
    private long floorNanos;
    /** The proof with its allowance, and without any (that one counts only with prompt answers). */
    private final SkippedTick skipped = new SkippedTick();
    private final SkippedTick prompt = new SkippedTick();
    /** At the last flying packet: teleport answers and answered own transactions so far. */
    private long gapTeleports;
    private long gapAcked;

    // A proven pause and the ticks after it.
    private boolean episode;
    private boolean episodeLong;
    private long episodeGap;
    /** How long after the last tick a frame certainly ran without the next one. */
    private long episodeProof;
    private long resumed;
    private int ticks;
    /** Most ticks since {@link #resumed} beyond real time (one is normal), when, and how many the failure takes. */
    private double ahead;
    private long aheadAt;
    private int aheadTicks;
    private double needed;
    private boolean attacked;
    private long episodes;

    /** The fastest round trip of the last seconds (a seam for tests). */
    interface Floor {
        long nanos(PlayerContext player, long now);
    }

    private final Floor floor;

    public TickBaseChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this(config, sink, (player, now) -> player.latency().floorNanos(now));
    }

    TickBaseChecks(Supplier<CheckConfig> config, ViolationSink sink, Floor floor) {
        this.config = config;
        this.sink = sink;
        this.floor = floor;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        long sent = nanos - rttNanos;
        if (sequence != lastSequence + 1 || sent - lastSent > MAX_WRITE_GAP_MS * MS) {
            writesDense = false;
        }
        lastSequence = sequence;
        lastSent = sent;
        if (thawed(nanos)) {
            anchor(nanos);
            return;
        }
        if (lastFlying == NONE || sequence < MIN_ANSWERS) {
            return;
        }
        floorNanos = floor.nanos(player, nanos);
        maxExcess = Math.max(maxExcess, rttNanos - floorNanos);
        if (firstAnswer == NONE) {
            firstAnswer = nanos;
        }
        lead = sent - firstAnswer;
        long due = anchor + tickNanos - floorNanos;
        prompt.answer(sent, nanos, due, floorNanos, 0L);
        if (prompt.overdueAnswer != NONE) {
            skipped.answer(sent, nanos, due, floorNanos, skipped.overdueAnswer != NONE ? skipped.allowance
                    : ALLOWANCE_MS * MS + marginNanos(CheckType.TICKBASE_B)
                    + player.latency().floorSpreadNanos(nanos, floorNanos));
        }
    }

    private long marginNanos(CheckType type) {
        return Math.round(config.get().get(type).margin * MS);
    }

    /** The proof that a frame skipped a due tick, from the answers since the last flying packet (class comment). */
    private static final class SkippedTick {
        /** The first answer from a frame in which the tick was due: its transaction's write time and its arrival. */
        long overdueSent;
        long overdueAnswer = NONE;
        long allowance;
        /** The last answer is from a later frame than that one. */
        boolean proven;

        void answer(long sent, long nanos, long due, long floor, long allowed) {
            if (overdueAnswer != NONE && overdueSent < due + allowance) {
                overdueAnswer = NONE; // a faster answer lowered the floor: the tick may not have been due yet
            }
            if (overdueAnswer != NONE) {
                proven = sent + floor >= overdueAnswer + allowance;
                return;
            }
            proven = false;
            if (sent >= due + allowed) {
                overdueSent = sent;
                overdueAnswer = nanos;
                allowance = allowed;
            }
        }

        void reset() {
            overdueAnswer = NONE;
            proven = false;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (episode) {
            makeUp(player, nanos);
        } else {
            check.pass(config.get().get(CheckType.TICKBASE_A));
            shortPause.pass(config.get().get(CheckType.TICKBASE_B));
        }
        if (skipped.proven || prompt.proven && writesDense && maxExcess <= PROMPT_EXCESS_MS * MS
                && lead + floorNanos >= PROMPT_SPAN_MS * MS + marginNanos(CheckType.TICKBASE_B)) {
            episode = true;
            episodes++;
            episodeLong = lead >= LEAD_MS * MS + marginNanos(CheckType.TICKBASE_A);
            episodeGap = nanos - lastFlying;
            episodeProof = lastSent + floorNanos - lastFlying;
            boolean mayHaveNoTicks = player.teleportAnswers() != gapTeleports || player.lastRespawnSeq() >= gapAcked
                    || player.cameraAwayThisTick() || player.possiblyDead(player.latency().ackedSequence());
            needed = Math.max(2.0D, player.tickGap() > 0 ? episodeGap / (double) TICK_NANOS
                    : mayHaveNoTicks ? FULL_BURST * (episodeGap / TICK_NANOS) : 0.0D)
                    - FRAME_NANOS / (double) TICK_NANOS;
            resumed = nanos;
            ticks = 1;
            ahead = 1.0D;
            aheadAt = nanos;
            aheadTicks = 1;
            attacked = false;
        }
        thawed(nanos);
        anchor(nanos);
        lastFlying = nanos;
        gapTeleports = player.teleportAnswers();
        gapAcked = player.latency().ackedSequence();
    }

    /** A tick or an answer arrived: whether a possible freeze ended with it, and the longest vanilla tick from here on. */
    private boolean thawed(long nanos) {
        boolean frozen = lastHeard == NONE || nanos - lastHeard > FREEZE_MS * MS;
        lastHeard = nanos;
        if (frozen) {
            slowBy = Math.min(SLOW_MAX, SYNC_STEP + (1.0D - SYNC_STEP) * slowBy);
            healsAt = nanos + 2L * SYNC_NANOS;
        } else if (slowBy > 0.0D && nanos - healsAt >= 0L) {
            slowBy = slowBy < 1e-3D ? 0.0D : (1.0D - SYNC_STEP) * slowBy;
            healsAt += SYNC_NANOS;
        } else {
            return false;
        }
        tickNanos = Math.round(TICK_NANOS / (1.0D - slowBy));
        return frozen;
    }

    private void anchor(long nanos) {
        anchor = nanos;
        firstAnswer = NONE;
        lead = 0L;
        maxExcess = 0L;
        writesDense = true;
        skipped.reset();
        prompt.reset();
    }

    /** One more tick after a proven pause. */
    private void makeUp(PlayerContext player, long nanos) {
        ticks++;
        double beyond = ticks - (nanos - resumed) / (double) TICK_NANOS;
        if (beyond > ahead) {
            ahead = beyond;
            aheadAt = nanos;
            aheadTicks = ticks;
        }
        if (ahead < needed ? nanos - resumed > CATCH_UP_MS * MS
                : nanos - aheadAt > (attacked ? FRAME_NANOS : ATTACK_AFTER_MS * MS)) {
            finish(player);
        }
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        // An attack is written in the tick it belongs to, just before that tick's flying packet.
        if (episode && attack.arrivalNanos >= resumed - FRAME_NANOS) {
            attacked = true;
        }
    }

    private void finish(PlayerContext player) {
        episode = false;
        CheckType type = episodeLong ? CheckType.TICKBASE_A : CheckType.TICKBASE_B;
        CheckSettings s = config.get().get(type);
        if (!attacked || !s.enabled || ahead < needed) {
            return;
        }
        sub(type).fail(player, s, sink, episodeProof / 1e9, String.format(
                "no tick for %.0fms, but frames ran until %.0fms after the last one (answers), then %d ticks in %.0fms"
                        + " and a hit", episodeGap / 1e6, episodeProof / 1e6, aheadTicks, (aheadAt - resumed) / 1e6));
    }

    /** Pauses with proof that a frame skipped a due tick, judged or not. */
    public long episodes() {
        return episodes;
    }

    public long failures(CheckType type) {
        return sub(type).failures();
    }

    public int violations(CheckType type) {
        return sub(type).violations();
    }

    public double buffer(CheckType type) {
        return sub(type).buffer();
    }

    private SubCheck sub(CheckType type) {
        return type == CheckType.TICKBASE_B ? shortPause : check;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.TICKBASE_A || type == CheckType.TICKBASE_B;
    }
}
