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
 * TickBaseA: the game kept running frames but ran no ticks, then caught all of them up in one burst and hit. See
 * {@code docs/checks/tickbase.md}.
 *
 * <p>TickBase pauses the client's ticks while it keeps rendering (and answering the server), then runs the banked ticks
 * at once to close the distance to a target and hit first. TimerA does not see it: the burst only spends time the
 * transaction clock proved, exactly like a vanilla catch-up after a freeze. What a freeze cannot give is <em>proof that
 * frames ran during the pause</em>: two transaction answers arrive after the last flying packet, and the later one
 * answers a transaction the server wrote {@code lead} ms after the earlier answer had already arrived. TCP keeps the
 * client's order, so the client wrote both answers with no tick between them, at least {@code lead} ms apart in real
 * time (answer 1 left before it arrived, transaction 2 was read after it was written), whatever the network did.
 *
 * <p>Fails when such a pause with {@code lead >= }{@value #LEAD_MS} ms (+ {@code margin}) ends in a burst that brings at
 * least {@value #FULL_BURST} of the ticks the pause lasted, and the client attacks in the burst or within
 * {@value #ATTACK_AFTER_MS} ms after it. Legit traces do show such pauses (leads up to 191 ms, likely clients that
 * answer transactions off the game thread while a frame hitches), but never with an attack. O(1) per packet, no
 * allocation unless it reports.
 */
public final class TickBaseChecks implements PlayerContext.TickListener, PlayerContext.TransactionListener,
        AttackListener {

    static final int LEAD_MS = 100;
    /** Ticks arriving at most this far apart belong to one burst. */
    static final long BURST_GAP_NANOS = 10_000_000L;
    static final double FULL_BURST = 0.8D;
    static final int ATTACK_AFTER_MS = 150;
    private static final long MS = 1_000_000L;
    private static final long TICK_NANOS = 50L * MS;
    private static final long NONE = Long.MIN_VALUE;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.TICKBASE_A);

    // The current outbound gap: last flying packet, earliest answer since, best proof lead since.
    private long lastFlying = NONE;
    private long firstAnswer = Long.MAX_VALUE;
    private long lead;

    // A proven pause and its burst.
    private boolean episode;
    private long episodeGap;
    private long episodeLead;
    private long burstStart;
    private long lastBurstTick;
    private int burstTicks;
    private boolean burstOpen;
    private boolean attacked;
    private long episodes;

    public TickBaseChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (lastFlying == NONE) {
            return;
        }
        long sent = nanos - rttNanos;
        if (firstAnswer != Long.MAX_VALUE && sent - firstAnswer > lead) {
            lead = sent - firstAnswer;
        }
        if (nanos < firstAnswer) {
            firstAnswer = nanos;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        CheckSettings s = config.get().get(CheckType.TICKBASE_A);
        if (episode) {
            if (burstOpen && nanos - lastBurstTick <= BURST_GAP_NANOS) {
                burstTicks++;
                lastBurstTick = nanos;
            } else {
                burstOpen = false;
                if (attacked || nanos - lastBurstTick > ATTACK_AFTER_MS * MS) {
                    finish(player, s);
                }
            }
        } else {
            check.pass(s);
        }
        if (!episode && lastFlying != NONE && lead >= LEAD_MS * MS + Math.round(s.margin * MS)) {
            episode = true;
            episodeGap = nanos - lastFlying;
            episodeLead = lead;
            burstStart = nanos;
            lastBurstTick = nanos;
            burstTicks = 1;
            burstOpen = true;
            attacked = false;
        }
        lastFlying = nanos;
        firstAnswer = Long.MAX_VALUE;
        lead = 0;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        if (!episode) {
            return;
        }
        long t = attack.arrivalNanos;
        // An attack is written in the tick it belongs to, just before that tick's flying packet.
        if (t >= burstStart - BURST_GAP_NANOS && t <= lastBurstTick + ATTACK_AFTER_MS * MS) {
            attacked = true;
            if (!burstOpen) {
                finish(player, config.get().get(CheckType.TICKBASE_A));
            }
        }
    }

    private void finish(PlayerContext player, CheckSettings s) {
        episode = false;
        episodes++;
        long skipped = episodeGap / TICK_NANOS;
        if (!attacked || !s.enabled || burstTicks < Math.max(2.0D, FULL_BURST * skipped)) {
            return;
        }
        check.fail(player, s, sink, episodeLead / 1e9, String.format(
                "no ticks for %.0fms while frames ran %.0fms apart (answers), then %d ticks at once and a hit",
                episodeGap / 1e6, episodeLead / 1e6, burstTicks));
    }

    /** Pauses with proof that frames ran, judged or not. */
    public long episodes() {
        return episodes;
    }

    public long failures() {
        return check.failures();
    }

    public int violations() {
        return check.violations();
    }

    public double buffer() {
        return check.buffer();
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.TICKBASE_A;
    }
}
