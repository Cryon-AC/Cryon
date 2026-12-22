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
 * Answers that arrive with the burst (less than {@value #BURST_GAP_NANOS} ns before its first flying packet, chained)
 * do not count for TickBaseA: vanilla answers at the start of the frame that then runs the catch-up ticks, so one
 * hitched frame between the last answering frame and the burst gives the same pair (packet fuzzer, seeds with a
 * 300-500 ms hitch during a fight).
 *
 * <p>Fails when such a pause with {@code lead >= }{@value #LEAD_MS} ms (+ {@code margin}) ends in a burst that brings at
 * least {@value #FULL_BURST} of the ticks the pause lasted, and the client attacks in the burst or within
 * {@value #ATTACK_AFTER_MS} ms after it. Legit traces do show such pauses (leads up to 191 ms, likely clients that
 * answer transactions off the game thread while a frame hitches), but never with an attack. O(1) per packet, no
 * allocation unless it reports.
 *
 * <p>TickBaseB: the same pause, burst and hit, proven with a shorter span when every answer in the pause came
 * promptly (at most {@value #RESPONSIVE_EXCESS_MS} ms over the floor) and the server wrote a transaction at least every
 * {@value #MAX_WRITE_GAP_MS} ms. Vanilla processes packets at the start of a frame, before that frame's ticks, and runs
 * a tick in the first frame after one is due (every 50 ms). The two answering frames of the proof lie after the frame
 * of the last tick and at the latest in the frame of the next one, so they are at most 50 ms apart, and the proof's
 * lead plus the round trip ({@code lead + floor}) is at most 50 ms. A frame hitch that stretches this delays the
 * transactions written during it (the frame after the hitch answers them), which the prompt rule excludes. Fails at
 * {@code lead + floor >= }{@value #RESPONSIVE_SPAN_MS} ms: TickBase "Past" of 2 ticks, which TickBaseA's 100 ms lead
 * misses. Measured: legit 44 ms at most (corpus, archive, simulator), TickBase Past 2 up to 95.
 */
public final class TickBaseChecks implements PlayerContext.TickListener, PlayerContext.TransactionListener,
        AttackListener {

    static final int LEAD_MS = 100;
    static final int RESPONSIVE_SPAN_MS = 75;
    static final int RESPONSIVE_EXCESS_MS = 20;
    static final int MAX_WRITE_GAP_MS = 55;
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
    private final SubCheck responsive = new SubCheck(CheckType.TICKBASE_B);

    // The current outbound gap: last flying packet, earliest answer since, best proof lead since.
    private long lastFlying = NONE;
    private long firstAnswer = Long.MAX_VALUE;
    private long lead;
    // TickBaseA's proof without the answers of the burst's own frame: leads proven by earlier clusters of answers
    // (answers less than BURST_GAP apart), the current cluster's best lead, and when its last answer arrived.
    private long settledLead;
    private long clusterLead;
    private long lastAnswer = NONE;
    // Since the last flying packet: the largest answer delay over the floor, and whether the server wrote often enough.
    private long maxExcess;
    private long fastest = -1;
    private boolean writesDense;
    private long lastSent = NONE;
    private long lastSequence = Long.MIN_VALUE;

    // A proven pause and its burst.
    private boolean episode;
    private long episodeGap;
    private long episodeLead;
    /** The episode is TickBaseB's (responsive proof) rather than TickBaseA's. */
    private boolean episodeResponsive;
    private long burstStart;
    private long lastBurstTick;
    private int burstTicks;
    private boolean burstOpen;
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
        boolean consecutive = sequence == lastSequence + 1 && sent - lastSent <= MAX_WRITE_GAP_MS * MS;
        lastSequence = sequence;
        lastSent = sent;
        if (lastFlying == NONE) {
            return;
        }
        if (!consecutive) {
            writesDense = false;
        }
        fastest = floor.nanos(player, nanos);
        long excess = fastest < 0 ? Long.MAX_VALUE : rttNanos - fastest;
        if (excess > maxExcess) {
            maxExcess = excess;
        }
        if (lastAnswer != NONE && nanos - lastAnswer > BURST_GAP_NANOS) {
            settledLead = Math.max(settledLead, clusterLead);
            clusterLead = 0;
        }
        lastAnswer = nanos;
        if (firstAnswer != Long.MAX_VALUE && sent - firstAnswer > lead) {
            lead = sent - firstAnswer;
        }
        if (firstAnswer != Long.MAX_VALUE && sent - firstAnswer > clusterLead) {
            clusterLead = sent - firstAnswer;
        }
        if (nanos < firstAnswer) {
            firstAnswer = nanos;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // ViaVersion's idle packet for a 1.9+ client: written on the translator's clock, not a tick of the client.
            return;
        }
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
            responsive.pass(config.get().get(CheckType.TICKBASE_B));
        }
        // Vanilla answers at the start of a frame and runs that frame's ticks right after: answers arriving with the
        // burst are its own frame's, which a single hitched frame also gives, so they do not prove frames ran.
        long provenA = lastAnswer != NONE && nanos - lastAnswer > BURST_GAP_NANOS ? Math.max(settledLead, clusterLead)
                : settledLead;
        boolean proofA = provenA >= LEAD_MS * MS + Math.round(s.margin * MS);
        boolean proofB = !proofA && lead > 0 && writesDense && fastest >= 0 && maxExcess <= RESPONSIVE_EXCESS_MS * MS
                && lead + fastest >= RESPONSIVE_SPAN_MS * MS
                + Math.round(config.get().get(CheckType.TICKBASE_B).margin * MS);
        if (!episode && lastFlying != NONE && (proofA || proofB)) {
            episode = true;
            episodeResponsive = proofB;
            episodeGap = nanos - lastFlying;
            episodeLead = proofA ? provenA : lead;
            burstStart = nanos;
            lastBurstTick = nanos;
            burstTicks = 1;
            burstOpen = true;
            attacked = false;
        }
        lastFlying = nanos;
        firstAnswer = Long.MAX_VALUE;
        lead = 0;
        settledLead = 0;
        clusterLead = 0;
        lastAnswer = NONE;
        maxExcess = 0;
        writesDense = true;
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

    private void finish(PlayerContext player, CheckSettings a) {
        episode = false;
        episodes++;
        CheckSettings s = episodeResponsive ? config.get().get(CheckType.TICKBASE_B) : a;
        long skipped = episodeGap / TICK_NANOS;
        if (!attacked || !s.enabled || burstTicks < Math.max(2.0D, FULL_BURST * skipped)) {
            return;
        }
        (episodeResponsive ? responsive : check).fail(player, s, sink, episodeLead / 1e9, String.format(
                "no ticks for %.0fms while frames ran %.0fms apart (answers%s), then %d ticks at once and a hit",
                episodeGap / 1e6, episodeLead / 1e6, episodeResponsive ? ", all prompt" : "", burstTicks));
    }

    /** Pauses with proof that frames ran, judged or not. */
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
        return type == CheckType.TICKBASE_B ? responsive : check;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.TICKBASE_A || type == CheckType.TICKBASE_B;
    }
}
