package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.check.RuleSource;
import java.util.function.Consumer;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.latency.LatencyTracker;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * BacktrackA and FakeLagA: packets held back on purpose while fighting; BacktrackB: incoming packets held back for a
 * large share of the time while fighting (own hit or knockback within 10 s); BacktrackC: short inbound holds from
 * one hit to the next; Blink: own packets held back at any time; FakeLagC: a keep-alive answered ahead of own packets held back. See {@code docs/checks/backtrack-fakelag.md}.
 *
 * <h2>Model</h2>
 * A hold shows up as own transactions answered later than the connection's <em>floor</em> (the fastest round trip in
 * the last {@value #FLOOR_WINDOW_SECONDS} s). One late answer proves nothing: networks have spikes. What a network does
 * not do is hold packets again and again exactly while the player attacks, on a connection that otherwise answers
 * fast. So a check only fails when its {@value #EPISODES_TO_FAIL}th <em>combat hold</em> arrives within
 * {@value #EPISODE_WINDOW_SECONDS} s, <em>and</em> the player holds packets more than {@value #BACKTRACK_RATIO}
 * (BacktrackA) or {@value #FAKELAG_RATIO} (FakeLagA) times as often per second of fighting as per second out of
 * combat, beyond chance (the player's own baseline, decayed over {@value #BASELINE_TAU_SECONDS} s, known after
 * {@value #MIN_CALM_SECONDS} s out of combat). A player with a bad connection spikes in and out of combat alike; a
 * cheat holds packets when it helps.
 * <ul>
 *   <li><b>BacktrackA</b> (inbound hold, Backtrack): a run of answers more than {@value #INBOUND_EXCESS_MS} ms above
 *       the floor while the client's flying packets kept arriving at least every {@value #SMOOTH_GAP_MS} ms, and the
 *       hold exceeds the longest tick gap since it began by more than {@value #INBOUND_EXCESS_MS} ms beyond one tick
 *       (a frame hitch delays answers and ticks alike). The uplink was fine, so the delay was on the way in: the client
 *       sat on the server's packets, which shows the target at an old position.</li>
 *   <li><b>FakeLagA</b> (outbound hold, FakeLag, LagRange, Blink): a gap of {@value #STALL_GAP_MS} ms to
 *       {@value #MAX_STALL_GAP_MS} ms between flying packets that ends in a burst whose transaction answers are
 *       more than {@value #OUTBOUND_EXCESS_MS} ms above the floor and come between the ticks, not all in one frame
 *       ({@link #HELD_ROWS}). Longer gaps are freezes, left to the timer checks.</li>
 * </ul>
 * A hold counts as a combat hold when the player attacked within 1 s before it began or while it lasted. Both checks
 * abstain while the floor is above {@value #MAX_FLOOR_MS} ms: a slow connection (or Clumsy) jitters by hundreds of
 * milliseconds and the shape of a hold cannot be told apart from it. A cheat that adds a constant delay from login on
 * is plain latency and is not detectable here; Reach already judges hits against what the client had been sent.
 */
public final class LagChecks implements RuleSource, PlayerContext.TickListener, PlayerContext.TransactionListener,
        PlayerContext.KeepAliveListener, PlayerContext.MotionListener, AttackListener {

    static final int FLOOR_WINDOW_SECONDS = 30;
    static final int EPISODE_WINDOW_SECONDS = 20;
    static final int EPISODES_TO_FAIL = 3;
    static final int INBOUND_EXCESS_MS = 50;
    static final int OUTBOUND_EXCESS_MS = 150;
    static final int SMOOTH_GAP_MS = 110;
    static final int STALL_GAP_MS = 150;
    static final int MAX_STALL_GAP_MS = 2000;
    static final int MAX_FLOOR_MS = 80;
    static final long TICK_NANOS = 50_000_000L;
    static final long COMBAT_LEAD_NANOS = 1_000_000_000L;
    /** Answers that arrive this long after the end of a stall still belong to its burst. */
    static final long BURST_NANOS = 20_000_000L;
    private static final double FULL_WEIGHT_AT_MS = 200.0D;
    /** Time constant of the player's hold baseline. */
    static final int BASELINE_TAU_SECONDS = 120;
    /** Out-of-combat time (decayed) needed before the baseline can be trusted. */
    static final int MIN_CALM_SECONDS = 10;
    /** BacktrackB judges only after this much time out of combat (its own definition: no hit or knockback in 10 s). */
    static final int SHARE_MIN_CALM_SECONDS = 20;
    /**
     * Prior added to the out-of-combat rate: as if the player had held this many times in {@link #CALM_PRIOR_SECONDS}
     * s. Keeps a few lucky calm seconds without holds from making every combat hold look suspicious, so the baseline
     * can be used after a short calm.
     */
    static final double CALM_PRIOR_HOLDS = 1.0D;
    static final double CALM_PRIOR_SECONDS = 5.0D;
    /** How many times more often than out of combat a player must hold packets while fighting. */
    static final double BACKTRACK_RATIO = 3.0D;
    static final double FAKELAG_RATIO = 2.5D;
    /**
     * A cheat holds for its configured delay every time, a bad connection for whatever the loss costs. When the last
     * {@value #STEADY_HOLDS} combat holds of BacktrackA all lasted {@value #STEADY_MIN_ANSWERS}+ answers and their
     * excess differs by at most {@value #STEADY_SPREAD_MS} ms, the baseline only needs {@value #STEADY_RATIO}x, and its
     * prior counts as {@value #STEADY_PRIOR_SECONDS} s: a line that pauses for the same time again and again (a Wi-Fi
     * scan) holds in and out of combat alike.
     *
     * <p>Unless a lost packet costs just that. TCP sends it again a round trip after a later one was written: at once if
     * the same tick wrote more, a tick later if it did not (or if a proxy sends each tick as one packet). So every loss
     * on a line holds for about the same time, a round trip and up to a tick, and then lets everything go at once. A row
     * of that length ({@value #RESEND_SLACK_MS} ms over it at most) says nothing by being equal, unless half of its holds
     * let go bit by bit, and is judged like uneven holds.
     *
     * <p>Or unless the line's jitter alone makes holds: the longest of many round trips all lie near the top of its
     * spread. That is a line where the usual answer comes nearer to a hold than to the floor ({@link #jitterHolds}).
     */
    static final int STEADY_HOLDS = 6;
    static final int STEADY_MIN_ANSWERS = 3;
    static final long STEADY_SPREAD_MS = 15L;
    static final double STEADY_RATIO = 1.5D;
    static final double STEADY_PRIOR_SECONDS = 10.0D;
    static final long RESEND_SLACK_MS = 3L;
    /** A row of holds let go at once: the answers of each arrive within this (a frame, and what the line splits). */
    static final long AT_ONCE_MS = 25L;
    /** Weight of a new answer in {@link #usualExcess}. */
    private static final double USUAL_WEIGHT = 1.0D / 64.0D;
    /** Answers {@link #meanExcess} averages over: 9 s of three per tick, so that it does not follow single spikes. */
    private static final int MEAN_ANSWERS = 512;
    /**
     * BacktrackA and frames (#131). A client answers at the start of a frame, before the frame's ticks, so an answer can
     * wait for a whole frame: up to a tick or more at 20 fps or less, on top of the line's jitter. That wait is no hold.
     * What proves one is a tick: a flying packet that arrives after the answer was due (sent + floor) by more than the
     * line's jitter comes from a frame that ran without answering. Without such a tick the hold only counts for a client
     * whose answers show frames shorter than a tick ({@link AnswerFrames}) and whose ticks show no long frame between
     * them for {@link #SHORT_FRAMES_NANOS} (a stutter), and only by as much as it is longer than any tick gap beyond that
     * jitter. The jitter is the player's own calm answers' ({@link PlayerContext#calmAllowanceNanos}), at least
     * {@value #LINE_MIN_MS} ms (what {@link #INBOUND_EXCESS_MS} leaves beyond a frame of half a tick) and at most
     * {@value #LINE_MAX_MS} ms, which is also what it is while the calm answers are not known.
     *
     * <p>A flying packet leaves only when its tick has done the work before it, so on a slow PC it does not date its
     * frame. Two ticks of one frame come up to {@value #SAME_FRAME_MS} ms apart (and half of what the jitter is above its
     * minimum more), with no answer between them, and the frame began at the first. That first one follows the frame's
     * answers by up to {@value #FIRST_TICK_MS} ms: for a client that ran two ticks in a frame lately
     * ({@link #CATCH_UP_NANOS}), only a longer wait between an answer and its flying packet shows a frame without a tick.
     */
    static final long LINE_MIN_MS = 25L;
    static final long LINE_MAX_MS = 50L;
    static final long FIRST_TICK_MS = 20L;
    static final long SAME_FRAME_MS = 30L;
    private static final long CATCH_UP_NANOS = 5_000_000_000L;
    private static final long LONGEST_FRAME_NANOS = 100_000_000L;
    private static final long SHORT_FRAMES_NANOS = 1_000_000_000L;
    /**
     * FakeLagA and frames (#456). A client answers whatever waits at the start of a frame, before the frame's ticks. One
     * that froze (a frame hitch) therefore gives every answer the freeze delayed in one row, with no flying packet in
     * between, and an outage both ways brings the held ticks before the late answers. Packets held on the way out come
     * in the order they were written, tick by tick. So a stall is a hold only if its late answers come in at least this
     * many rows with a flying packet between them. Late: due (sent + floor) before the stall ended by more than
     * {@value #LINE_MIN_MS} ms and twice what this player's answers usually take above the floor.
     */
    static final int HELD_ROWS = 2;
    /** How long after a stall its late answers are read, at most: a flush may reach the server in several parts. */
    static final long LATE_READ_NANOS = 250_000_000L;
    /** The most likely a connection may be to hold this often in combat by chance (see aboveBaseline). */
    static final double CHANCE = 0.005D;
    /** BlinkE needs this many answers to transactions sent during the stall, ... */
    static final int BLINK_MIN_ANSWERS = 8;
    /** ... and this share of them processed on time, between the client ticks they belong to. */
    static final double BLINK_ON_TIME = 0.9D;
    /** How far from its tick an answer may sit in the burst, beyond the floor round trip. */
    static final long BLINK_SLACK_NANOS = 100_000_000L;
    private static final double BLINK_FULL_WEIGHT_MS = 2000.0D;
    /**
     * BlinkB: an answer the server sent at least this long after the last flying packet arrived, received while no
     * flying packet has come since, proves the connection works and the client wrote no tick in that time. TCP keeps
     * the client's packets in order: a tick written before the answer arrives before it, lost or not. Keep-alives are
     * answered on the client's network thread, so they also pass a frozen game.
     */
    static final int PROOF_LEAD_MS = 100;
    /** BlinkB: shortest stall judged. */
    static final int BLINKB_MIN_STALL_MS = 150;
    /** BlinkB: the burst must bring at least this share of the ticks the stall lasted (a freeze over 0.55 s brings 10). */
    static final double BLINKB_BURST_SHARE = 0.8D;
    /**
     * BlinkB: answers to transactions sent before the proof that sit between the burst's ticks, on time. They reached
     * the client before the proof did (TCP order), so a client that only hitched answered them before its catch-up
     * ticks.
     */
    static final int BLINKB_MIN_PROVEN_ANSWERS = 2;
    /** A frame can run at most 10 catch-up ticks. Allow two frames already in progress around the proof,
     * two rounding ticks, and 25 ticks/s (more than vanilla's 20) for all server time since the proof was sent. */
    static final int BLINKB_FRAME_ALLOWANCE = 22;
    static final long BLINKB_PROOF_TICK_NANOS = 40_000_000L;
    /**
     * BlinkB: the proof must come at least this long into the stall (was 1 s from 2026-11-09 to 2026-11-16). A client
     * that only hitched cannot pass at any length: it handles the transactions queued during the freeze at the start of
     * its next frame, before all of that frame's catch-up ticks, so none of them sit between the burst's ticks on time.
     * A lost uplink segment cannot give a proof at all: the answer queues behind it with the ticks (TCP order). The 1 s
     * minimum only cost every blink under a second (the probes give a proof ~100-200 ms into each one).
     */
    static final int BLINKB_MIN_PROOF_MS = 150;
    /**
     * BlinkD, E and F look at stalls whose burst brought {@value #FULL_BURST_SHARE} of their ticks; BlinkD at those
     * under this. A frozen
     * client catches up at most 10 ticks per frame, so a full burst after a long stall means the ticks were written on
     * time and held back somewhere: by the network (TCP retransmission) or by a cheat.
     */
    static final int BLINKD_MAX_STALL_MS = 1000;
    static final double FULL_BURST_SHARE = 0.9D;
    /**
     * BlinkE: one long silence the client did not lose. The burst brings {@value #FULL_BURST_SHARE} of its ticks
     * (a frozen client catches up 10 per frame) and {@value #BLINK_ON_TIME} of the answers sit one round trip after
     * their transaction, between the ticks they belong to. A real uplink outage cannot give that for long: the server
     * gets no ACKs, its retransmission timer collapses the window and the downlink stops within a few hundred ms, so
     * the transactions of the rest of the outage reach the client late. A cheat keeps the kernel's ACKs flowing.
     */
    static final int BLINKE_MIN_STALL_MS = 2000;
    /**
     * BlinkF: a full-burst stall of {@value #BLINKF_MIN_STALL_MS} ms or more at a low floor, the
     * {@value #BLINKF_STALLS}th within {@value #BLINKF_WINDOW_SECONDS} s, of any length, with the server's packets
     * handled on time or not. A frozen client cannot bring a full burst (10 ticks per frame); at a low floor no legit
     * trace has a single full-burst stall this long (the longest are 680-850 ms at 160-315 ms floors, Clumsy lag). A
     * lost uplink segment needs three losses in a row to stall ~1 s; doing it twice in 30 s needs a connection that
     * barely works.
     */
    static final int BLINKF_MIN_STALL_MS = 700;
    static final int BLINKF_STALLS = 2;
    static final int BLINKF_WINDOW_SECONDS = 30;
    /**
     * BlinkF above {@value #MAX_FLOOR_MS} ms: the minimum grows by this much per ms of floor. A segment lost twice
     * stalls about 200 ms + the floor (three later segments and a round trip) + a retransmission timeout (the floor +
     * 200-300 ms), so ~2 x floor + 500 ms (legit traces: 750-850 ms at a 163 ms floor); the third loss waits for a
     * doubled timeout, ~4 x floor + 1100 ms. The minimum stays between the two at every floor, as 700 ms does at 80.
     */
    static final int BLINKF_STALL_PER_FLOOR = 3;
    /**
     * BlinkF, the first two of a series: what a segment lost three times stalls, {@value #BLINKF_THRICE_PER_FLOOR} x the
     * floor + this many ms. Two shorter ones may be one bad moment of a line (a Wi-Fi outage of half a second holds the
     * uplink as long; the packet fuzzer's lines do it twice in 30 s once in 156 hours), so they fail but are not reported
     * before a third or another Blink failure says the same.
     */
    static final int BLINKF_THRICE_MS = 1100;
    static final int BLINKF_THRICE_PER_FLOOR = 4;
    /**
     * BlinkF, steady blinks: a stall of the floor + this many ms is longer than one lost segment makes it (legit
     * traces at floors of 160-340 ms: at most the floor + 407 ms). With the server's packets handled on time all through
     * it, the line was not down either. What is left is one segment lost at least twice while all else got through.
     */
    static final int BLINKF_ABOVE_FLOOR_MS = 480;
    /** BlinkF, steady blinks: answers in the burst that say the server's packets were handled on time. */
    static final int BLINKF_ANSWERS = 5;
    /**
     * BlinkF against random loss: a line that loses packets has mostly stalls of one loss, and only a share of them
     * (the loss rate) are lost again. So the long stalls are counted among all full-burst stalls of the last
     * {@value #BLINKF_RING} and must be so many that chance brings them at most {@value #BLINKF_CHANCE} of the time, if
     * each stall were long with a chance of {@value #BLINKF_TWICE_LOST} (steady blinks: at least
     * {@value #BLINKF_STEADY_STALLS} in {@value #BLINKF_STEADY_WINDOW_SECONDS} s) or over the minimum with a chance of
     * {@value #BLINKF_THRICE_LOST} (above a {@value #MAX_FLOOR_MS} ms floor, where every lossy line stalls longer). At
     * least half of them must be long at any rate: a line that drops 10 % of its packets loses more than one again. A
     * Blink of 0.6 s has no short stalls beside it.
     */
    static final int BLINKF_RING = 16;
    static final double BLINKF_CHANCE = 1e-3D;
    static final double BLINKF_TWICE_LOST = 0.15D;
    static final double BLINKF_THRICE_LOST = 0.02D;
    static final int BLINKF_STEADY_STALLS = 4;
    static final int BLINKF_STEADY_WINDOW_SECONDS = 60;
    /** BlinkF: how many of n (index) full-burst stalls must be long, and over the minimum above the low floors. */
    private static final int[] BLINKF_STEADY_NEED = fewestBeyondChance(BLINKF_TWICE_LOST, BLINKF_STEADY_STALLS);
    private static final int[] BLINKF_SLOW_NEED = fewestBeyondChance(BLINKF_THRICE_LOST, BLINKF_STALLS);
    /**
     * BlinkG (Blink In): the server's kernel says the client's kernel has acknowledged every byte written to it (the
     * socket's send queue is empty, {@link #kernelAcked}), yet the oldest own transaction is still unanswered at least
     * this long beyond the floor, while the client's ticks keep coming. The transaction reached the client's machine
     * and the game, which handles what it received at the start of every frame, has not handled it. A network that
     * holds the server's packets holds them before the client's kernel, which then acknowledges nothing. Needs a direct
     * connection: a proxy (BungeeCord, TCPShield) acknowledges for the client, so nothing is sampled behind one.
     */
    static final int BLINKG_MIN_HELD_MS = 500;
    /** BlinkG: a second empty send queue at least this long after the first, for the same unanswered transaction. */
    static final int BLINKG_CONFIRM_MS = 150;
    /** BlinkG: the client's ticks must still be coming (a frozen game handles nothing). */
    static final int BLINKG_TICK_GAP_MS = 150;
    static final int BLINKD_WINDOW_SECONDS = 30;
    /**
     * BlinkD only counts stalls (under {@value #BLINKD_SPACED_MIN_STALL_MS} ms) that follow each other with at most this much normal play between them: a blink set
     * to a fixed duration restarts right after its flush, while TCP retransmission timeouts (which can repeat a
     * length) come with the loss bursts of a bad connection, not back to back.
     */
    static final int BLINKD_CHAIN_GAP_MS = 3000;
    static final int BLINKD_CAPACITY = 16;
    /**
     * BlinkD: a blink set to a fixed duration under a second repeats its length (Slinky's "Maximum duration" 0.25-0.5 s, Blink in Vape's HitFlick).
     * A full-burst stall of {@value #BLINKD_MIN_STALL_MS} ms up to {@value #BLINKD_MAX_STALL_MS} ms fails when at least
     * {@value #BLINKD_MATCHES} earlier ones in the same back-to-back chain lasted the same within
     * {@value #BLINKD_SPREAD_MS} ms. Lost uplink segments stall a low-ping connection for a few hundred ms too, but
     * their length follows the retransmission (fast retransmit after three later segments, or a timeout): legit
     * low-ping traces never show more than 2 matches in a chain at 8 ms, Slinky 0.25 / 0.5 s 8-24. Clumsy lag of
     * 150 ms+ with drops gives timeouts of ~400 ms that repeat as precisely as a blink (17 matches), so above a floor of
     * {@value #MAX_FLOOR_MS} ms only stalls of the floor + {@value #BLINKF_ABOVE_FLOOR_MS} ms or more count, longer than
     * one loss makes them, and the equal ones must be more than chance gives among all of the window (as in BlinkF: two
     * losses in a row repeat a length too when the round trip is steady). Not judged when an answer proved the silence (see BlinkB): a game that freezes
     * or runs at a few frames per second while tabbed out answers keep-alives and transactions during it.
     */
    static final int BLINKD_MIN_STALL_MS = 200;
    /**
     * BlinkD above a floor of {@value #BLINKD_NEAR_FLOOR_MS} ms: a stall must last the floor + this many ms. A lost
     * packet is sent again once three later ones have arrived: up to a tick of silence before it, three ticks and a
     * round trip, so a line that loses packets repeats that length for as long as it does. Nearer the server that is
     * under {@value #BLINKD_MIN_STALL_MS} ms.
     */
    static final int BLINKD_ABOVE_FLOOR_MS = 200;
    static final int BLINKD_NEAR_FLOOR_MS = 20;
    static final int BLINKD_MATCHES = 5;
    static final long BLINKD_SPREAD_MS = 8L;
    /**
     * BlinkD: a stall of at least this long needs no back-to-back chain, only {@value #BLINKD_MATCHES} equal ones within
     * {@value #BLINKD_SPACED_WINDOW_SECONDS} s. At a floor of {@value #MAX_FLOOR_MS} ms or less one lost uplink segment
     * stalls for one retransmission timeout (200 ms on Linux, 300 ms on Windows) plus the floor and a tick: legit
     * traces stall at most 345 ms. Longer needs the retransmission lost too, and then the doubled timeout does not
     * repeat a length to 8 ms five times in a minute. A blink of 0.6 s every 4 s leaves 3.4 s of play between its holds,
     * past {@value #BLINKD_CHAIN_GAP_MS} ms.
     */
    static final int BLINKD_SPACED_MIN_STALL_MS = 500;
    static final int BLINKD_SPACED_WINDOW_SECONDS = 60;
    /** Attacks arriving after this much proven silence, or in the burst after it, were held back (hit cancelling). */
    static final int HELD_HIT_LEAD_MS = 150;
    /**
     * BacktrackB adds up the inbound holds of {@value #SHARE_MIN_HOLD_MS} ms or more (excess above the floor, smooth
     * ticks, as BacktrackA) that began in the last {@value #SHARE_WINDOW_SECONDS} s. It fails when they add up to
     * {@value #SHARE_HELD_MS} ms (+ {@code margin}) in at least {@value #SHARE_MIN_HOLDS} holds. A real downlink loses a
     * segment now and then and recovers within a few round trips; the worst legit trace (delta002 on bad wifi) held
     * 1036 ms in 10 s. Slinky Blink In, Backtrack and Knockback Delay hold for their delay again and again.
     */
    static final int SHARE_WINDOW_SECONDS = 10;
    static final int SHARE_MIN_HOLD_MS = 150;
    static final int SHARE_HELD_MS = 1250;
    static final int SHARE_MIN_HOLDS = 3;
    /**
     * BacktrackB only judges a hold while the player fights: an own attack or knockback ({@code S12}) at most this
     * long before the hold began, or during it. Out of combat a held downlink gains nothing, and a bad wifi or a
     * congested downlink looks the same as Blink In (Charli 2026-11-17: ~300 ms held every second for 4 s, walking
     * alone, 1.9 s in 10 s; alfa the same day: 0.8-4.8 s held while standing).
     */
    static final long SHARE_COMBAT_NANOS = SHARE_WINDOW_SECONDS * 1_000_000_000L;
    /**
     * BacktrackB also needs the held share in combat to be {@value #SHARE_RATIO} times the player's own share out of
     * combat (held time of 150 ms+ holds per second, both decaying with the BacktrackA baseline's tau). Bad wifi holds
     * as much while walking as while fighting (Charli 2026-11-17: 1.9 s per 10 s walking alone); a Backtrack holds when
     * a target is near. The prior ({@value #SHARE_PRIOR_HELD_MS} ms held in {@value #SHARE_PRIOR_SECONDS} s) keeps a
     * short calm without holds from making every combat hold suspicious, and lets a player who fights from the first
     * second be judged against a share of 2%.
     */
    static final double SHARE_RATIO = 3.0D;
    static final int SHARE_PRIOR_HELD_MS = 200;
    static final int SHARE_PRIOR_SECONDS = 10;
    private static final int SHARE_CAPACITY = 64;
    /**
     * BacktrackC: a hit-triggered hold. A Backtrack that only holds for a short delay right after its own hit (target
     * in range) shows as one batch of transactions answered {@value #FLUSH_EXCESS_MS}+ ms above the floor that was
     * sent at most {@value #FLUSH_AFTER_ATTACK_MS} ms after an attack, whose first answer arrives at most
     * {@value #FLUSH_RELEASE_MS} ms after a tick with an attack (the cheat flushes when it hits again), with ticks
     * smooth. A bad connection spikes at random: its holds rarely start after a hit and end on one.
     */
    static final int FLUSH_EXCESS_MS = 40;
    static final int FLUSH_AFTER_ATTACK_MS = 100;
    static final int FLUSH_RELEASE_MS = 10;
    /** The hold must exceed the longest tick gap since the batch was sent, minus one tick, by this much (hitches). */
    static final int FLUSH_SMOOTH_MS = 20;
    /** Answers to transactions sent this close together are one batch (the server writes them in the same tick). */
    static final long FLUSH_BATCH_NANOS = 10_000_000L;
    /** BacktrackC fails at the {@value #FLUSH_HOLDS}th hit-triggered hold within {@value #FLUSH_WINDOW_SECONDS} s ... */
    static final int FLUSH_HOLDS = 3;
    static final int FLUSH_WINDOW_SECONDS = 30;
    /** ... when they are at least this share of all held batches in that time (a bad connection holds many at random). */
    static final double FLUSH_SHARE = 0.25D;
    private static final double FLUSH_WEIGHT = 1.5D;
    private static final int FLUSH_CAPACITY = 16;
    private static final int ATTACK_CAPACITY = 16;
    /**
     * FakeLagC: a keep-alive answered while an own transaction the server wrote before it is still unanswered, and at
     * least {@value #OVERTAKE_MIN_TICKS} (+ {@code margin}) flying packets arrive before that answer. Downstream the
     * client reads both in order (TCP), answers the keep-alive at once on its network thread and the transaction in its
     * next frame, before that frame's ticks; upstream its packets arrive in the order it wrote them. So the only ticks
     * that can come between are the rest of the frame running when the transaction arrived: at most
     * {@value #OVERTAKE_FRAME_TICKS} (a 1.8.9 frame catches up at most 10 ticks), written back to back. More ticks,
     * or ticks spread over {@value #OVERTAKE_SPREAD_MS} ms or more, were written in later frames that held the
     * answer back: the client holds its own packets and lets keep-alives through.
     */
    static final int OVERTAKE_MIN_TICKS = 3;
    static final int OVERTAKE_FRAME_TICKS = 10;
    static final int OVERTAKE_SPREAD_MS = 150;
    private static final double OVERTAKE_FULL_WEIGHT_TICKS = 20.0D;

    private static final long MS = 1_000_000L;
    private static final long FLOOR_WINDOW_NANOS = FLOOR_WINDOW_SECONDS * 1_000_000_000L;
    private static final long EPISODE_WINDOW_NANOS = EPISODE_WINDOW_SECONDS * 1_000_000_000L;
    private static final int FLOOR_CAPACITY = 2048;
    private static final int FLYING_CAPACITY = 128;
    private static final int EPISODE_CAPACITY = 64;
    private static final int RECENT_CAPACITY = 128;
    /** Answers of a burst read for its longest round trip. */
    private static final int BURST_ANSWERS = 32;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // Round trips in arrival order, kept as a monotonic deque: the head is the minimum of the window.
    private final long[] floorNanos = new long[FLOOR_CAPACITY];
    private final long[] floorRtt = new long[FLOOR_CAPACITY];
    private int floorHead;
    private int floorSize;

    // Recent answers (the floor deque drops slow ones), to read the round trips of a burst and, for a client that skips
    // idle ticks (PlayerContext.skipsTicks), as signs that it ran: standing still without turning it sends no tick.
    private final long[] recentNanos = new long[RECENT_CAPACITY];
    private final long[] recentRtts = new long[RECENT_CAPACITY];
    private int recentCount;

    // Recent flying packet arrival times, to judge whether the uplink was smooth during an inbound hold.
    private final long[] flyings = new long[FLYING_CAPACITY];
    /** Per flying packet: an answer came between the one before and it, so it is from a later frame. */
    private final boolean[] flyingAfterAnswer = new boolean[FLYING_CAPACITY];
    private boolean answerSinceFlying;
    private int flyingCount;
    private long lastFlying = -1;

    private long lastAttack = Long.MIN_VALUE;
    /** Last own attack or knockback (S12) for this player, for BacktrackB. */
    private long lastCombat = Long.MIN_VALUE;

    // Inbound hold in progress.
    private boolean inbound;
    private long inboundStart;
    private long inboundMaxExcess;
    private int inboundAnswers;
    /** Arrival of this hold's first answer, and how long after it the last one came. */
    private long inboundFirst;
    private long inboundSpan;
    /** How long after one of the held answers was due a frame still began before it, at most. */
    private long inboundOverdue;
    /** The line's jitter in this hold (see {@link #LINE_MIN_MS}). */
    private long inboundLine;
    /** The last flying packet that came as close behind another as the ticks of one frame do. */
    private long lastCatchUp = -1;
    private final AnswerFrames frames = new AnswerFrames();
    // The last combat inbound holds: excess, answer count and span, newest at steadyNext - 1.
    private final long[] steadyExcess = new long[STEADY_HOLDS];
    private final int[] steadyAnswers = new int[STEADY_HOLDS];
    private final long[] steadySpan = new long[STEADY_HOLDS];
    private int steadyNext;
    private int steadyCount;
    /** How far above the floor this player's answers usually come (frames, jitter), without the held ones. */
    private double usualExcess;
    /** The same over the last {@link #MEAN_ANSWERS} answers. */
    private double meanExcess;
    private int meanCount;

    // Outbound stall waiting for the answers of its burst.
    private boolean stall;
    private long stallStart;
    private long stallEnd;
    private long stallFloor;
    private long stallMaxRtt;
    /** Flying packets in the stall's burst (the one that ended the gap and those within {@link #BURST_NANOS} of it). */
    private int stallTicks;
    /**
     * The stall's client skips idle ticks (1.9+, {@link PlayerContext#skipsTicks}): a gap may be a span in which it
     * neither moved nor turned, which ends with one packet; only a burst of two or more held ticks shows a hold.
     */
    private boolean stallSkips;
    /** The stall's rows of late answers with a flying packet between them (see {@link #HELD_ROWS}). */
    private int stallRows;
    /** An answer came late since the last flying packet. */
    private boolean lateSinceFlying;

    private final long[][] episodes = new long[2][EPISODE_CAPACITY];
    private final int[] episodeCount = new int[2];
    private final int[] episodeNext = new int[2];

    // Blink: the burst after a stall of BLINK_MIN_STALL_MS or more, while it is being read.
    private boolean blink;
    private long blinkStart;
    private long blinkEnd;
    private int blinkTicks;
    private int blinkAnswers;
    private long blinkFloor;
    private long blinkProofSent;
    private int blinkProven;
    private int blinkOnTime;

    // BlinkD: the same for the full-burst stalls under BLINKD_MAX_STALL_MS.
    private final long[] shortStart = new long[BLINKD_CAPACITY];
    private final long[] shortLength = new long[BLINKD_CAPACITY];
    private int shortNext;
    private int shortCount;
    private boolean blinkFloorLow;
    private boolean blinkFloorKnown;
    /** BlinkF: start of the last qualifying stall (or -1). */
    private long longStallStart = -1L;
    private long prevLongStall = -1L;
    /** BlinkF: the last qualifying stall was longer than three losses make it. */
    private boolean longStallSure;
    /** BlinkF: a Blink check has failed a stall since the last qualifying one began. */
    private boolean failedSinceLong;
    /** BlinkF: the failure of a series' first two stalls, reported with the next Blink failure (or null). */
    private Violation firstPair;
    // BlinkF: start of the recent full-burst stalls, newest at stallNext - 1, and which were long (steady blinks) or over
    // the minimum.
    private final long[] stallStarts = new long[BLINKF_RING];
    private final boolean[] stallSteady = new boolean[BLINKF_RING];
    private final boolean[] stallOver = new boolean[BLINKF_RING];
    private int stallNext;
    private int stallCount;
    /** BlinkF: the full-burst stalls in the window of steady blinks, the start of the first and the long ones of them. */
    private int steadyOf;
    private long steadySince;
    private int steadyStalls;
    /** BlinkG: send time of the unanswered transaction of the first proof, when that proof came, and the last flagged. */
    private long inPending = Long.MIN_VALUE;
    private long inFirstProof;
    private long inFlagged = Long.MIN_VALUE;

    // Proof that the connection works during the current silence (since lastFlying); reset by every tick.
    private long proofSent = -1;

    // The player's own baseline (decayed): holds per second of fighting vs. per second out of combat, judged time only.
    private final double[] combatRateHolds = new double[2];
    private final double[] calmRateHolds = new double[2];
    /** BacktrackB's baseline: seconds out of combat (no attack or knockback in 10 s) and held time in them. */
    private double shareCalmSeconds;
    private double calmHeldSeconds;
    private double combatSeconds;
    private double calmSeconds;

    // BacktrackB: start and excess of the recent inbound holds of SHARE_MIN_HOLD_MS or more, newest at shareNext - 1.
    private final long[] shareStart = new long[SHARE_CAPACITY];
    private final long[] shareExcess = new long[SHARE_CAPACITY];
    private int shareNext;
    private int shareCount;

    // BacktrackC: recent attack arrivals, the batch being read, hit-triggered holds and held batches per second.
    private final long[] attacks = new long[ATTACK_CAPACITY];
    private int attackCount;
    private boolean tickAttacked;
    private long flushBatch = Long.MIN_VALUE;
    private final long[] flushTimes = new long[FLUSH_CAPACITY];
    private int flushNext;
    private int flushCount;
    private final int[] heldPerSecond = new int[FLUSH_WINDOW_SECONDS];
    private final long[] heldSecond = new long[FLUSH_WINDOW_SECONDS];

    // FakeLagC: the newest own transaction written before a keep-alive the client answered first, and the ticks since.
    private long overtakeSeq = -1;
    private int overtakeTicks;
    private long overtakeFirstTick;
    private long overtakeLastTick;
    private long overtakeAnswered;

    /** The checks in {@link #index} order. */
    private final SubCheck[] checks = SubCheck.of(CheckType.BACKTRACK_A, CheckType.FAKELAG_A, CheckType.BLINK_B,
            CheckType.BACKTRACK_C, CheckType.BLINK_D, CheckType.FAKELAG_C, CheckType.BLINK_E, CheckType.BLINK_F,
            CheckType.BLINK_G, CheckType.BACKTRACK_B);
    private final long[] combatHolds = new long[10];

    // Hits made on a held-back view of the target (AttackResult.heldAdvantage), shown in the Backtrack alerts.
    private static final int ADVANTAGE_HITS = 32;
    private final boolean[] advantageRing = new boolean[ADVANTAGE_HITS];
    private int advantageNext;
    private int advantageCount;
    private int advantageHits;

    /**
     * For the alert: of the last hits made while the client's view was held back, how many hit only because of it
     * (a miss or beyond reach on the target's fresh position). Empty when there were none.
     */
    private String advantageNote() {
        return advantageCount == 0 ? "" : String.format("; %d of the last %d held hits only legal on the held view",
                advantageHits, advantageCount);
    }


    public LagChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
        Arrays.fill(heldSecond, Long.MIN_VALUE);
    }

    /**
     * Mobs are fighting too; an attack on an id the client was never sent (the server ignores it) is not: it would keep
     * every second "fighting", so the calm baselines were never learnt (review 2026-12-20).
     */
    @Override
    public boolean acceptsMobs() {
        return true;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult result) {
        if (result.status == AttackResult.Status.UNKNOWN_TARGET) {
            return;
        }
        lastAttack = Math.max(lastAttack, result.arrivalNanos);
        if (result.freshRayDistance == result.freshRayDistance) {
            boolean advantage = result.heldAdvantage();
            if (advantageCount == ADVANTAGE_HITS) {
                advantageHits -= advantageRing[advantageNext] ? 1 : 0;
            } else {
                advantageCount++;
            }
            advantageRing[advantageNext] = advantage;
            advantageHits += advantage ? 1 : 0;
            advantageNext = (advantageNext + 1) % ADVANTAGE_HITS;
        }
        lastCombat = Math.max(lastCombat, result.arrivalNanos);
        attacks[attackCount % ATTACK_CAPACITY] = result.arrivalNanos;
        attackCount++;
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        // Sent on the main thread between ticks; the last flying packet's arrival is close enough for a 10 s window.
        if (lastFlying >= 0) {
            lastCombat = Math.max(lastCombat, lastFlying);
        }
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (overtakeSeq >= 0 && sequence >= overtakeSeq) {
            overtaken(player, nanos);
        }
        long floor = floor(nanos);
        addFloorSample(nanos, rttNanos);
        long sent = nanos - rttNanos;
        if (proves(sent)) {
            // Proves the connection, not the game: some clients (not vanilla) answer transactions off the game thread,
            // so answers that keep coming while ticks do not can be a client that hitches while it loads chunks.
            proofSent = Math.max(proofSent, sent);
        }
        if (blink) {
            blinkAnswer(nanos, rttNanos);
        }
        frames.onAnswer(nanos);
        answerSinceFlying = true;
        recentNanos[recentCount % RECENT_CAPACITY] = nanos;
        recentRtts[recentCount % RECENT_CAPACITY] = rttNanos;
        recentCount++;
        if (stall) {
            stallAnswer(player, nanos, rttNanos);
        }
        if (!stall) {
            lateSinceFlying |= floor >= 0 && late(rttNanos - floor);
        }
        if (floor < 0 || floor > MAX_FLOOR_MS * MS) {
            inbound = false;
            return;
        }
        hitHold(player, nanos, rttNanos, floor);
        CheckSettings s = config.get().get(CheckType.BACKTRACK_A);
        long excess = rttNanos - floor;
        boolean held = excess > INBOUND_EXCESS_MS * MS + Math.round(s.margin * MS);
        boolean skips = player.skipsTicks();
        if (held) {
            if (!inbound) {
                inbound = true;
                inboundStart = nanos - rttNanos;
                inboundMaxExcess = 0;
                inboundAnswers = 0;
                inboundFirst = nanos;
                inboundOverdue = Long.MIN_VALUE;
                long calm = player.calmAllowanceNanos(nanos, floor);
                inboundLine = calm < 0 ? LINE_MAX_MS * MS : Math.max(LINE_MIN_MS * MS, Math.min(LINE_MAX_MS * MS, calm));
            }
            inboundMaxExcess = Math.max(inboundMaxExcess, excess);
            inboundAnswers++;
            inboundSpan = nanos - inboundFirst;
            if (lastFlying >= 0) {
                inboundOverdue = Math.max(inboundOverdue, excess - (nanos - frameStart(nanos, skips)));
            }
            return;
        }
        usualExcess += (excess - usualExcess) * USUAL_WEIGHT;
        meanCount = Math.min(MEAN_ANSWERS, meanCount + 1);
        meanExcess += (excess - meanExcess) / meanCount;
        if (inbound) {
            inbound = false;
            // A client that stalls itself (a frame hitch) delays its answers by as much as it delays its next flying
            // packet; only a hold clearly longer than any tick gap since it began was on the way in.
            long gap = maxGapSince(inboundStart, nanos, skips);
            if (gap >= 0 && gap <= SMOOTH_GAP_MS * MS
                    && inboundMaxExcess > gap - TICK_NANOS + INBOUND_EXCESS_MS * MS) {
                heldShare(player, inboundStart, inboundMaxExcess, floor);
                hold(player, s, CheckType.BACKTRACK_A, 0, inboundStart, nanos, inboundMaxExcess,
                        heldBeyondFrame(nanos, gap, skips), String.format(
                                "answers held %.0fms above the %.0fms floor with smooth ticks",
                                inboundMaxExcess / 1e6, floor / 1e6));
            }
        }
    }

    /** BacktrackA: true if no frame of this client explains the hold that just ended (see {@link #LINE_MIN_MS}). */
    private boolean heldBeyondFrame(long nanos, long gap, boolean skips) {
        if (inboundOverdue > inboundLine) {
            return true;
        }
        // Half the round trip's jitter is one way's.
        long together = inboundLine / 2;
        if (lastCatchUp >= 0 && nanos - lastCatchUp <= CATCH_UP_NANOS) {
            together = Math.max(together, FIRST_TICK_MS * MS);
        }
        if (inboundMaxExcess <= gap + inboundLine - LINE_MIN_MS * MS || !frames.betweenTicks(together, skips)) {
            return false;
        }
        long lately = maxGapSince(nanos - SHORT_FRAMES_NANOS, nanos, skips);
        return lately >= 0 && lately <= TICK_NANOS + inboundLine;
    }

    /**
     * Arrival of the first flying packet of the last frame that ran a tick (see {@link #LINE_MIN_MS}). For a client that
     * skips idle ticks ({@code skips}) a later answer shows a frame as well, once the line cannot have split it from the
     * answer at {@code nanos}.
     */
    private long frameStart(long nanos, boolean skips) {
        long together = SAME_FRAME_MS * MS + (inboundLine - LINE_MIN_MS * MS) / 2;
        long start = lastFlying;
        int n = Math.min(flyingCount, FLYING_CAPACITY);
        for (int k = 1; k < n && !flyingAfterAnswer[(flyingCount - k) % FLYING_CAPACITY]; k++) {
            long before = flyings[(flyingCount - 1 - k) % FLYING_CAPACITY];
            if (start - before > together || lastFlying - before > LONGEST_FRAME_NANOS) {
                break;
            }
            start = before;
        }
        n = skips ? Math.min(recentCount, RECENT_CAPACITY) : 0;
        for (int k = 1; k <= n; k++) {
            long answer = recentNanos[(recentCount - k) % RECENT_CAPACITY];
            if (answer - start <= 0) {
                break;
            }
            if (nanos - answer > LINE_MAX_MS * MS) {
                return answer;
            }
        }
        return start;
    }

    @Override
    public void onKeepAliveAck(PlayerContext player, long rttNanos, long nanos) {
        long sent = nanos - rttNanos;
        if (proves(sent)) {
            proofSent = Math.max(proofSent, sent);
        }
        LatencyTracker latency = player.latency();
        long before = latency.lastKeepAliveSequence();
        if (overtakeSeq < 0 && before > 0 && !latency.hasOverflowed() && latency.ackedSequence() < before) {
            overtakeSeq = before;
            overtakeTicks = 0;
            overtakeAnswered = nanos;
        }
    }

    /** FakeLagC: the transaction a keep-alive overtook is answered; judge the ticks that came in between. */
    private void overtaken(PlayerContext player, long nanos) {
        overtakeSeq = -1;
        CheckSettings s = config.get().get(CheckType.FAKELAG_C);
        long spread = overtakeTicks > 1 ? overtakeLastTick - overtakeFirstTick : 0;
        if (overtakeTicks < OVERTAKE_MIN_TICKS + Math.round(s.margin)
                || overtakeTicks <= OVERTAKE_FRAME_TICKS && spread < OVERTAKE_SPREAD_MS * MS) {
            return;
        }
        combatHolds[5]++;
        if (!s.enabled) {
            return;
        }
        checks[5].failWeighted(player, s, sink, 1.0D + Math.min(1.0D, overtakeTicks / OVERTAKE_FULL_WEIGHT_TICKS),
                overtakeTicks, String.format(
                        "keep-alive answered %.0fms before a transaction sent before it; %d ticks over %.0fms came between",
                        (nanos - overtakeAnswered) / 1e6, overtakeTicks, spread / 1e6));
    }

    /**
     * BlinkG: the server's send queue to this client was empty at {@code nanos} (every byte written was acknowledged by
     * the client's kernel). Call on the player's network thread. O(1), no allocation.
     */
    public void kernelAcked(PlayerContext player, long nanos) {
        long age = player.latency().oldestPendingAgeNanos(nanos);
        long floor = floor(nanos);
        if (age <= 0 || floor < 0 || floor > MAX_FLOOR_MS * MS || age < floor + BLINKG_MIN_HELD_MS * MS
                || lastFlying < 0 || nanos - lastFlying > BLINKG_TICK_GAP_MS * MS) {
            return;
        }
        long sent = nanos - age;
        if (sent != inPending) {
            inPending = sent;
            inFirstProof = nanos;
            return;
        }
        if (nanos - inFirstProof < BLINKG_CONFIRM_MS * MS || inFlagged == sent) {
            return;
        }
        inFlagged = sent;
        blinkFailure(player, CheckType.BLINK_G, 8, age, String.format(
                "a transaction unanswered for %.0fms (floor %.0fms) although the client's machine had acknowledged it"
                        + " %.0fms earlier, while its ticks kept coming", age / 1e6, floor / 1e6,
                (nanos - inFirstProof) / 1e6));
    }

    /**
     * True if an attack arriving now comes while BlinkG has proven that the client is holding the server's packets:
     * the transaction it failed on is still unanswered. Never a flag on its own. O(1), no allocation.
     */
    public boolean heldInbound(PlayerContext player, long nanos) {
        long age = player.latency().oldestPendingAgeNanos(nanos);
        return age > 0 && nanos - age == inFlagged;
    }

    /** True if an answer to a packet sent at {@code sent}, arriving now, proves the silence since the last tick. */
    private boolean proves(long sent) {
        return lastFlying >= 0 && sent - lastFlying >= PROOF_LEAD_MS * MS;
    }

    /**
     * True if an attack arriving now was held back by the client: no tick for {@value #HELD_HIT_LEAD_MS} ms or more
     * while the connection was proven to work, or the burst that ends such a silence. A client that froze sends no
     * attacks, so only Blink (or the first click after a long freeze) loses a hit. Never a flag on its own.
     */
    public boolean heldHit(long nanos) {
        if (lastFlying < 0) {
            return false;
        }
        if (proofSent >= 0 && proofSent - lastFlying >= HELD_HIT_LEAD_MS * MS) {
            return true;
        }
        return blink && blinkProofSent - blinkStart >= HELD_HIT_LEAD_MS * MS && nanos - lastFlying <= BURST_NANOS;
    }

    /**
     * Mitigation, never a flag: true if an attack arriving now comes from a client whose Backtrack or FakeLag is
     * confirmed (its buffer is at or above the threshold, so a hold failed in the last minute or so) and that is holding
     * packets right now: its oldest unanswered transaction is more than {@value #INBOUND_EXCESS_MS} ms older than the
     * floor (it has not processed what the server sent, or not sent its answers), or the attack came in the burst that
     * ends a FakeLag stall. The hit was aimed at a world older than the connection explains. A legit lag spike alone
     * never cancels a hit: legit traces never confirm these checks. O(1), no allocation.
     */
    public boolean laggedHit(PlayerContext player, long nanos) {
        long floor = floor(nanos);
        if (floor < 0 || floor > MAX_FLOOR_MS * MS || lastFlying < 0) {
            return false;
        }
        CheckConfig cfg = config.get();
        if (!confirmed(cfg, CheckType.BACKTRACK_A, 0)
                && !confirmed(cfg, CheckType.BACKTRACK_B, 9)
                && !confirmed(cfg, CheckType.BACKTRACK_C, 3)
                && !confirmed(cfg, CheckType.FAKELAG_A, 1)
                && !confirmed(cfg, CheckType.FAKELAG_C, 5)) {
            return false;
        }
        if (player.latency().oldestPendingAgeNanos(nanos) > floor + INBOUND_EXCESS_MS * MS) {
            return true;
        }
        return stall && nanos - stallEnd <= BURST_NANOS;
    }

    private boolean confirmed(CheckConfig cfg, CheckType type, int i) {
        CheckSettings s = cfg.get(type);
        return s.enabled && checks[i].buffer() >= s.threshold;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // ViaVersion's idle packet for a 1.9+ client: written on the translator's clock, not a tick of the client.
            return;
        }
        if (stall && (nanos - stallEnd > LATE_READ_NANOS || nanos - lastFlying >= STALL_GAP_MS * MS)) {
            finishStall(player);
        } else if (stall) {
            stallTicks += nanos - stallEnd <= BURST_NANOS ? 1 : 0;
            stallRows += lateSinceFlying ? 1 : 0;
        }
        if (blink) {
            if (nanos - lastFlying <= BURST_NANOS) {
                blinkTicks++;
            } else {
                finishBlink(player);
            }
        }
        if (lastFlying >= 0 && (nanos - lastFlying >= BLINKD_MIN_STALL_MS * MS
                || nanos - lastFlying >= BLINKB_MIN_STALL_MS * MS && proofSent >= 0)) {
            long floor = floor(nanos);
            blink = true;
            blinkFloorLow = floor >= 0 && floor <= MAX_FLOOR_MS * MS;
            blinkFloorKnown = floor >= 0;
            blinkStart = lastFlying;
            blinkEnd = nanos;
            blinkTicks = 1;
            blinkAnswers = 0;
            blinkFloor = Math.max(0L, floor);
            blinkProofSent = proofSent;
            blinkProven = 0;
            blinkOnTime = 0;
        }
        proofSent = -1;
        if (overtakeSeq >= 0) {
            if (overtakeTicks == 0) {
                overtakeFirstTick = nanos;
            }
            overtakeTicks++;
            overtakeLastTick = nanos;
        }
        tickAttacked = lastFlying >= 0 && lastAttack != Long.MIN_VALUE && lastAttack - lastFlying > 0;
        if (lastFlying >= 0) {
            long gap = nanos - lastFlying;
            long floor = floor(nanos);
            if (floor >= 0 && floor <= MAX_FLOOR_MS * MS) {
                // A client that skips idle ticks shows nothing of a hold over a gap longer than a smooth one (an idle
                // span): that time is neither fighting nor calm time of the baselines, it only decays them.
                accountTime(nanos, gap, !player.skipsTicks() || gap <= SMOOTH_GAP_MS * MS);
            }
            if (!stall && gap >= STALL_GAP_MS * MS && gap <= MAX_STALL_GAP_MS * MS
                    && floor >= 0 && floor <= MAX_FLOOR_MS * MS) {
                stall = true;
                stallTicks = 1;
                stallSkips = player.skipsTicks();
                stallStart = lastFlying;
                stallEnd = nanos;
                stallFloor = floor;
                // Answers that arrived in the same burst just before this flying packet.
                stallMaxRtt = recentRtt(nanos - MS);
                stallRows = lateSinceFlying ? 1 : 0;
            }
        }
        frames.onTick(nanos);
        if (lastFlying >= 0 && nanos - lastFlying <= SAME_FRAME_MS * MS) {
            lastCatchUp = nanos;
        }
        lastFlying = nanos;
        flyings[flyingCount % FLYING_CAPACITY] = nanos;
        flyingAfterAnswer[flyingCount % FLYING_CAPACITY] = answerSinceFlying;
        answerSinceFlying = false;
        lateSinceFlying = false;
        flyingCount++;
        CheckConfig cfg = config.get();
        decay(cfg.get(CheckType.BACKTRACK_A), 0);
        decay(cfg.get(CheckType.FAKELAG_A), 1);
        decay(cfg.get(CheckType.BLINK_B), 2);
        decay(cfg.get(CheckType.BACKTRACK_C), 3);
        decay(cfg.get(CheckType.BLINK_D), 4);
        decay(cfg.get(CheckType.FAKELAG_C), 5);
        decay(cfg.get(CheckType.BLINK_E), 6);
        decay(cfg.get(CheckType.BLINK_F), 7);
        decay(cfg.get(CheckType.BLINK_G), 8);
        decay(cfg.get(CheckType.BACKTRACK_B), 9);
    }

    /** FakeLagA: an answer after a stall. The first that was not held up ends the reading: answers come in order. */
    private void stallAnswer(PlayerContext player, long nanos, long rttNanos) {
        boolean burst = nanos - stallEnd <= BURST_NANOS;
        boolean late = late(stallEnd - (nanos - rttNanos) - stallFloor);
        if (!burst && (!late || nanos - stallEnd > LATE_READ_NANOS)) {
            finishStall(player);
            return;
        }
        lateSinceFlying |= late;
        if (burst) {
            stallMaxRtt = Math.max(stallMaxRtt, rttNanos);
        }
    }

    /** FakeLagA: true if an answer that waited this long beyond the floor was held up (see {@link #HELD_ROWS}). */
    private boolean late(long excess) {
        return excess > LINE_MIN_MS * MS + 2.0D * usualExcess;
    }

    private void finishStall(PlayerContext player) {
        stall = false;
        if (stallSkips && stallTicks < 2) {
            return;
        }
        stallRows += lateSinceFlying ? 1 : 0;
        CheckSettings s = config.get().get(CheckType.FAKELAG_A);
        long excess = stallMaxRtt - stallFloor;
        if (excess > OUTBOUND_EXCESS_MS * MS + Math.round(s.margin * MS)) {
            hold(player, s, CheckType.FAKELAG_A, 1, stallStart, stallEnd, excess, stallRows >= HELD_ROWS, String.format(
                    "%.0fms without ticks, then a burst with answers %.0fms above the %.0fms floor",
                    (stallEnd - stallStart) / 1e6, excess / 1e6, stallFloor / 1e6));
        }
    }

    /**
     * An answer that arrived in the burst ending a long stall. The client answers a transaction while it processes
     * packets at the start of a frame, before that frame's ticks, so its place in the burst says when the client
     * handled it: after the {@code blinkTicks}th tick of the stall. If that matches when the transaction was sent, the
     * client received and processed everything on time and only its own packets were held (Blink). A frozen client
     * answers everything in its first frame after the freeze; an outage both ways delivers the transactions late.
     */
    private void blinkAnswer(long nanos, long rttNanos) {
        long sent = nanos - rttNanos;
        if (nanos - lastFlying > BURST_NANOS || sent - blinkStart < 0 || sent - blinkEnd > 0) {
            return;
        }
        blinkAnswers++;
        long tick = blinkStart + blinkTicks * TICK_NANOS;
        long lag = tick - sent;
        // Without the hold, the tick before the answer would have arrived one round trip after the transaction was
        // sent, less up to one tick.
        if (lag >= -BLINK_SLACK_NANOS && lag <= blinkFloor + BLINK_SLACK_NANOS) {
            blinkOnTime++;
            if (blinkProofSent >= 0 && sent - blinkProofSent <= 0) {
                blinkProven++;
            }
        }
    }

    /**
     * The burst after a long stall has been read. BlinkB first: the stall was proven not to be the network (an answer
     * came through while ticks did not), the burst brought the ticks of the whole stall (a frozen or dead client, or
     * one in an unloaded chunk, brings few or none) and the client handled the server's packets between them on time
     * (a client that only hitched answers them before its catch-up ticks). BlinkE judges the stalls of 2 s or more
     * that BlinkB did not fail, then BlinkF (a second long full-burst stall within 30 s).
     */
    private void finishBlink(PlayerContext player) {
        blink = false;
        long stalled = blinkEnd - blinkStart;
        boolean onTimeB = blinkAnswers > 0 && blinkOnTime >= BLINK_ON_TIME * blinkAnswers;
        boolean fullBurst = blinkTicks >= BLINKB_BURST_SHARE * (stalled / TICK_NANOS);
        // The server's own standstill (its transactions stopped too): the client's ticks waited unread on the server,
        // then came in at once. Only the rest of the silence can be the client's (BlinkE, F); D skips it.
        long paused = player.latency().serverPausedNanos(blinkStart, blinkEnd);
        long own = stalled - paused;
        // BlinkF: judged after B and E, so one stall gives one Blink failure.
        boolean repeatedLong = false;
        boolean steadyBlinks = false;
        boolean onlyPair = false;
        if (blinkFloorKnown && blinkTicks >= FULL_BURST_SHARE * (stalled / TICK_NANOS)) {
            boolean over = own >= BLINKF_MIN_STALL_MS * MS
                    + BLINKF_STALL_PER_FLOOR * Math.max(0L, blinkFloor - MAX_FLOOR_MS * MS);
            boolean steady = own >= blinkFloor + BLINKF_ABOVE_FLOOR_MS * MS && onTimeB && blinkAnswers >= BLINKF_ANSWERS;
            rememberStall(over, steady);
            if (over) {
                prevLongStall = longStallStart;
                repeatedLong = longStallStart >= 0
                        && blinkStart - longStallStart <= BLINKF_WINDOW_SECONDS * 1_000_000_000L
                        && (blinkFloorLow || overBeyondChance());
                boolean sure = own >= BLINKF_THRICE_MS * MS + BLINKF_THRICE_PER_FLOOR * blinkFloor;
                onlyPair = firstPair == null && !(sure && longStallSure) && !failedSinceLong;
                if (!repeatedLong) {
                    firstPair = null;
                }
                longStallStart = blinkStart;
                longStallSure = sure;
                failedSinceLong = false;
            }
            steadyBlinks = steady && steadyStalls >= BLINKF_STEADY_NEED[steadyOf];
            onlyPair &= !steadyBlinks;
        }
        if (paused < TICK_NANOS) {
            repeatedShortStall(player, stalled);
        }
        // An answer in the silence proves the player's uplink was not blocked up to that response. The
        // response was written before every flying packet in the burst (TCP order), and no earlier than the
        // server sent its request. Even if the game froze, two in-progress/catch-up frames and all time
        // from that send until the final burst packet arrived cannot produce more than this many vanilla ticks.
        long sinceProof = Math.max(0L, lastFlying - blinkProofSent);
        long possibleTicks = BLINKB_FRAME_ALLOWANCE + sinceProof / BLINKB_PROOF_TICK_NANOS;
        boolean beyondCatchup = paused < TICK_NANOS && blinkTicks > possibleTicks;
        if (stalled >= BLINKB_MIN_STALL_MS * MS && fullBurst && blinkProofSent >= 0
                && blinkProofSent - blinkStart >= BLINKB_MIN_PROOF_MS * MS && beyondCatchup) {
            blinkFailure(player, CheckType.BLINK_B, 2, stalled, String.format(
                    "%.0fms without ticks with an answer in the silence; %d burst ticks exceed conservative catch-up bound %d",
                    stalled / 1e6, blinkTicks, possibleTicks));
            return;
        }
        if (stalled >= BLINKB_MIN_STALL_MS * MS && fullBurst && blinkProofSent >= 0
                && blinkProofSent - blinkStart >= BLINKB_MIN_PROOF_MS * MS && onTimeB && blinkProven >= BLINKB_MIN_PROVEN_ANSWERS) {
            String detail = String.format("%.0fms without ticks while answers still came through (%.0fms into it), then"
                    + " %d ticks at once with %d of %d transactions handled on time", stalled / 1e6,
                    (blinkProofSent - blinkStart) / 1e6, blinkTicks, blinkOnTime, blinkAnswers);
            blinkFailure(player, CheckType.BLINK_B, 2, stalled, detail);
            return;
        }
        if (own >= BLINKE_MIN_STALL_MS * MS && blinkTicks >= FULL_BURST_SHARE * (stalled / TICK_NANOS)
                && blinkAnswers >= BLINK_MIN_ANSWERS && onTimeB) {
            blinkFailure(player, CheckType.BLINK_E, 6, stalled, String.format(
                    "%.0fms without ticks, then %d ticks at once; %d of %d transactions sent meanwhile were handled on"
                            + " time", stalled / 1e6, blinkTicks, blinkOnTime, blinkAnswers));
            return;
        }
        if (repeatedLong) {
            String detail = String.format("%.0fms without ticks, then %d ticks at once, %.1fs after another such stall"
                            + " (%d of %d transactions on time)%s", stalled / 1e6, blinkTicks,
                    (blinkStart - prevLongStall) / 1e9, blinkOnTime, blinkAnswers, pausedNote(paused));
            if (onlyPair) {
                deferPair(player, stalled, detail);
            } else {
                blinkFailure(player, CheckType.BLINK_F, 7, stalled, detail);
            }
            return;
        }
        if (steadyBlinks) {
            blinkFailure(player, CheckType.BLINK_F, 7, stalled, String.format(
                    "%.0fms without ticks, then %d ticks at once (%d of %d transactions on time); %d of the last %d"
                            + " stalls lasted over %.0fms, longer than a lost packet at a %.0fms floor%s",
                    stalled / 1e6, blinkTicks, blinkOnTime, blinkAnswers, steadyStalls, steadyOf,
                    blinkFloor / 1e6 + BLINKF_ABOVE_FLOOR_MS, blinkFloor / 1e6, pausedNote(paused)));
            return;
        }
    }

    /** BlinkF: remembers the full-burst stall that just ended and counts the steady blinks. O(capacity), no allocation. */
    private void rememberStall(boolean over, boolean steady) {
        stallStarts[stallNext] = blinkStart;
        stallOver[stallNext] = over;
        stallSteady[stallNext] = steady;
        stallNext = (stallNext + 1) % BLINKF_RING;
        stallCount = Math.min(BLINKF_RING, stallCount + 1);
        steadyOf = 0;
        steadyStalls = 0;
        for (int k = 1; k <= stallCount; k++) {
            int at = Math.floorMod(stallNext - k, BLINKF_RING);
            if (blinkStart - stallStarts[at] > BLINKF_STEADY_WINDOW_SECONDS * 1_000_000_000L) {
                break;
            }
            steadyOf++;
            steadySince = stallStarts[at];
            steadyStalls += stallSteady[at] ? 1 : 0;
        }
    }

    /** BlinkF above the low floors: too many stalls over the minimum among all of the window for random loss. */
    private boolean overBeyondChance() {
        int of = 0;
        int over = 0;
        for (int k = 1; k <= stallCount; k++) {
            int at = Math.floorMod(stallNext - k, BLINKF_RING);
            if (blinkStart - stallStarts[at] > BLINKF_WINDOW_SECONDS * 1_000_000_000L) {
                break;
            }
            of++;
            over += stallOver[at] ? 1 : 0;
        }
        return over >= BLINKF_SLOW_NEED[of];
    }

    /**
     * For n stalls (index) that are each long with {@code chance}: the fewest long ones, at least {@code atLeast} and
     * half of them, that come together at most {@link #BLINKF_CHANCE} of the time (n + 1: never enough).
     */
    private static int[] fewestBeyondChance(double chance, int atLeast) {
        int[] need = new int[BLINKF_RING + 1];
        for (int n = 0; n < need.length; n++) {
            need[n] = n + 1;
            double tail = 0.0D;
            // P(exactly k of n), added up from k = n down while the sum stays small enough.
            double exactly = Math.pow(chance, n);
            for (int k = n; k >= atLeast && 2 * k >= n && tail + exactly <= BLINKF_CHANCE; k--) {
                tail += exactly;
                need[n] = k;
                exactly *= k / (double) (n - k + 1) * (1.0D - chance) / chance;
            }
        }
        return need;
    }

    /**
     * BlinkD: a full-burst stall under a second, at a low floor, that lasted as long as at least
     * {@value #BLINKD_MATCHES} earlier ones in the same back-to-back chain. O(capacity), no allocation.
     */
    private void repeatedShortStall(PlayerContext player, long stalled) {
        // Any answer the server sent 100 ms+ into the silence that arrived before the burst means the client was still
        // reading and writing: a frozen game or one capped to a few frames per second while tabbed out (keep-alives on
        // the network thread, transactions at the start of each frame, before its ticks), or a Blink that lets
        // keep-alives through (BlinkB). A short blink that holds everything, and a lost uplink segment, never give one.
        long least = !blinkFloorKnown || blinkFloor <= BLINKD_NEAR_FLOOR_MS * MS ? BLINKD_MIN_STALL_MS * MS
                : blinkFloor + (blinkFloorLow ? BLINKD_ABOVE_FLOOR_MS : BLINKF_ABOVE_FLOOR_MS) * MS;
        if (stalled < least || stalled >= BLINKD_MAX_STALL_MS * MS || !blinkFloorKnown
                || blinkProofSent >= 0 || blinkTicks < FULL_BURST_SHARE * (stalled / TICK_NANOS)) {
            return;
        }
        boolean spaced = !blinkFloorLow || stalled >= BLINKD_SPACED_MIN_STALL_MS * MS;
        long window = (spaced ? BLINKD_SPACED_WINDOW_SECONDS : BLINKD_WINDOW_SECONDS) * 1000L * MS;
        int matches = 0;
        int recentEqual = 1;
        long shortest = stalled;
        long longest = stalled;
        long chainStart = blinkStart;
        for (int k = 1; k <= shortCount; k++) {
            int at = Math.floorMod(shortNext - k, BLINKD_CAPACITY);
            if (blinkStart - shortStart[at] > window
                    || !spaced && chainStart - (shortStart[at] + shortLength[at]) > BLINKD_CHAIN_GAP_MS * MS) {
                break;
            }
            chainStart = shortStart[at];
            long length = shortLength[at];
            if (Math.abs(length - stalled) <= BLINKD_SPREAD_MS * MS) {
                matches++;
                recentEqual += shortStart[at] - steadySince >= 0 ? 1 : 0;
                shortest = Math.min(shortest, length);
                longest = Math.max(longest, length);
            }
        }
        shortStart[shortNext] = blinkStart;
        shortLength[shortNext] = stalled;
        shortNext = (shortNext + 1) % BLINKD_CAPACITY;
        shortCount = Math.min(BLINKD_CAPACITY, shortCount + 1);
        // Above the low floors the equal ones must also stand out from all recent full-burst stalls (as in BlinkF).
        if (matches < BLINKD_MATCHES || !blinkFloorLow && recentEqual < BLINKF_STEADY_NEED[steadyOf]) {
            return;
        }
        blinkFailure(player, CheckType.BLINK_D, 4, stalled, String.format(
                "%.0fms without ticks, then %d ticks at once; %d earlier stalls %s lasted the same (%.0f-%.0fms)",
                stalled / 1e6, blinkTicks, matches, spaced ? "of the last " + BLINKD_SPACED_WINDOW_SECONDS + "s"
                        : "in a row", shortest / 1e6, longest / 1e6));
    }

    private static String pausedNote(long paused) {
        return paused > 0 ? String.format(", server paused %.0fms of it", paused / 1e6) : "";
    }

    private void blinkFailure(PlayerContext player, CheckType type, int i, long stalled, String detail) {
        CheckSettings s = config.get().get(type);
        combatHolds[i]++;
        failedSinceLong = true;
        if (firstPair != null) {
            if (lastFlying - longStallStart <= BLINKF_WINDOW_SECONDS * 1_000_000_000L
                    && config.get().get(CheckType.BLINK_F).enabled) {
                checks[7].report(sink, firstPair);
            }
            firstPair = null;
        }
        if (!s.enabled) {
            return;
        }
        checks[i].failWeighted(player, s, sink, blinkWeight(stalled), stalled / 1e6, detail);
    }

    private static double blinkWeight(long stalled) {
        return 1.0D + Math.min(1.0D, stalled / 1e6 / BLINK_FULL_WEIGHT_MS);
    }

    /** BlinkF's first two stalls of a series: a failure as any other, but its report waits ({@link #firstPair}). */
    private void deferPair(PlayerContext player, long stalled, String detail) {
        CheckSettings s = config.get().get(CheckType.BLINK_F);
        combatHolds[7]++;
        if (!s.enabled) {
            return;
        }
        Violation v = checks[7].failDeferred(player, s, blinkWeight(stalled), stalled / 1e6, detail);
        if (v.confirmed) {
            checks[7].report(sink, v);
        } else {
            firstPair = v;
        }
    }

    /** BacktrackB: an inbound hold has ended; fails if the recent long holds add up to a large share of the time. */
    private void heldShare(PlayerContext player, long start, long excess, long floor) {
        if (excess < SHARE_MIN_HOLD_MS * MS) {
            return;
        }
        if (lastCombat == Long.MIN_VALUE || lastCombat < start - SHARE_COMBAT_NANOS) {
            calmHeldSeconds += excess / 1e9;
            return;
        }
        shareStart[shareNext] = start;
        shareExcess[shareNext] = excess;
        shareNext = (shareNext + 1) % SHARE_CAPACITY;
        shareCount = Math.min(SHARE_CAPACITY, shareCount + 1);
        long held = 0;
        int holds = 0;
        for (int k = 0; k < shareCount; k++) {
            if (start - shareStart[k] <= SHARE_WINDOW_SECONDS * 1_000_000_000L) {
                held += shareExcess[k];
                holds++;
            }
        }
        CheckSettings s = config.get().get(CheckType.BACKTRACK_B);
        if (holds < SHARE_MIN_HOLDS || held < SHARE_HELD_MS * MS + Math.round(s.margin * MS)) {
            return;
        }
        // Too little time out of combat to know the connection: not judged. Holds of one length are no proof here:
        // Wi-Fi power save holds for whole beacon intervals (~102 ms), so bad wifi clusters too (simulated duels
        // on bad wifi and power save failed with 5 equal holds).
        double calmShare = (calmHeldSeconds + SHARE_PRIOR_HELD_MS / 1000.0D) / (shareCalmSeconds + SHARE_PRIOR_SECONDS);
        if (shareCalmSeconds < SHARE_MIN_CALM_SECONDS || held / 1e9 < SHARE_RATIO * calmShare * SHARE_WINDOW_SECONDS) {
            return;
        }
        combatHolds[9]++;
        if (!s.enabled) {
            return;
        }
        checks[9].failWeighted(player, s, sink, 1.0D + Math.min(1.0D, excess / 1e6 / FULL_WEIGHT_AT_MS), held / 1e6,
                String.format("incoming packets held %.0fms of the last %ds in %d holds (this one %.0fms) above the "
                                + "%.0fms floor with smooth ticks", held / 1e6, SHARE_WINDOW_SECONDS, holds,
                        excess / 1e6, floor / 1e6) + advantageNote());
    }

    /**
     * BacktrackC: reads the first answer of each batch of transactions. A held batch that was sent right after an
     * attack and released right after the next attack tick, with smooth ticks, is a hit-triggered hold; the
     * {@value #FLUSH_HOLDS}th in {@value #FLUSH_WINDOW_SECONDS} s fails when they are {@value #FLUSH_SHARE} or more of
     * all held batches in that time. O(capacity), no allocation.
     */
    private void hitHold(PlayerContext player, long nanos, long rtt, long floor) {
        long sent = nanos - rtt;
        if (flushBatch != Long.MIN_VALUE && Math.abs(sent - flushBatch) <= FLUSH_BATCH_NANOS) {
            return;
        }
        flushBatch = sent;
        CheckSettings s = config.get().get(CheckType.BACKTRACK_C);
        long excess = rtt - floor;
        if (excess <= FLUSH_EXCESS_MS * MS + Math.round(s.margin * MS)) {
            return;
        }
        long second = Math.floorDiv(nanos, 1_000_000_000L);
        int slot = (int) Math.floorMod(second, (long) FLUSH_WINDOW_SECONDS);
        if (heldSecond[slot] != second) {
            heldSecond[slot] = second;
            heldPerSecond[slot] = 0;
        }
        heldPerSecond[slot]++;
        long attack = attackAtOrBefore(sent);
        if (attack == Long.MIN_VALUE || sent - attack > FLUSH_AFTER_ATTACK_MS * MS
                || !tickAttacked || nanos - lastFlying > FLUSH_RELEASE_MS * MS) {
            return;
        }
        long gap = maxGapSince(sent, nanos, player.skipsTicks());
        if (gap < 0 || gap > SMOOTH_GAP_MS * MS || excess <= gap - TICK_NANOS + FLUSH_SMOOTH_MS * MS) {
            return;
        }
        if (flushCount > 0 && nanos - flushTimes[Math.floorMod(flushNext - 1, FLUSH_CAPACITY)] < TICK_NANOS) {
            return; // another batch of the same flush
        }
        flushTimes[flushNext] = nanos;
        flushNext = (flushNext + 1) % FLUSH_CAPACITY;
        flushCount = Math.min(FLUSH_CAPACITY, flushCount + 1);
        long window = FLUSH_WINDOW_SECONDS * 1_000_000_000L;
        int recent = 0;
        for (int k = 0; k < flushCount; k++) {
            if (nanos - flushTimes[k] <= window) {
                recent++;
            }
        }
        int held = 0;
        for (int k = 0; k < FLUSH_WINDOW_SECONDS; k++) {
            if (heldSecond[k] != Long.MIN_VALUE && second - heldSecond[k] < FLUSH_WINDOW_SECONDS) {
                held += heldPerSecond[k];
            }
        }
        combatHolds[3]++;
        if (!s.enabled || recent < FLUSH_HOLDS || recent < FLUSH_SHARE * held) {
            return;
        }
        // Holds are short (the cheat's delay), so a flat weight: the second failure within ~25 s is confirmed.
        checks[3].failWeighted(player, s, sink, FLUSH_WEIGHT, excess / 1e6, String.format(
                "incoming packets held %.0fms above the %.0fms floor from %.0fms after a hit until the next hit;"
                        + " %d such holds in %ds, %d held batches in all", excess / 1e6, floor / 1e6,
                (sent - attack) / 1e6, recent, FLUSH_WINDOW_SECONDS, held) + advantageNote());
    }

    /** Arrival of the latest attack at or before {@code nanos}, or {@code Long.MIN_VALUE} if none is remembered. */
    private long attackAtOrBefore(long nanos) {
        int n = Math.min(attackCount, ATTACK_CAPACITY);
        for (int k = 1; k <= n; k++) {
            long t = attacks[(attackCount - k) % ATTACK_CAPACITY];
            if (t - nanos <= 0) {
                return t;
            }
        }
        return Long.MIN_VALUE;
    }

    /**
     * A hold has ended. {@code proven}: false if the client's own frames explain it. Such a hold never fails. For
     * BacktrackA it is still what this player's line and game do, so it counts for the calm rate and breaks a row of
     * equal holds; for FakeLagA it is a freeze, which says nothing about the line.
     */
    private void hold(PlayerContext player, CheckSettings s, CheckType type, int i, long start, long nanos, long excess,
                      boolean proven, String detail) {
        // Combat or calm by the state at the start of the hold, exactly as the time is counted (accountTime): a hold
        // that begins in calm time and catches the first attack of a fight would otherwise count as a combat hold
        // against calm time (a 15 FPS client, whose answers wait up to a frame, failed BacktrackA at every fight).
        long attackBefore = attackAtOrBefore(start);
        if (attackBefore == Long.MIN_VALUE || attackBefore < start - COMBAT_LEAD_NANOS) {
            calmRateHolds[i] += proven || i == 0 ? 1.0D : 0.0D;
            return;
        }
        boolean steady = false;
        if (i == 0) {
            steadyExcess[steadyNext] = excess;
            steadyAnswers[steadyNext] = inboundAnswers;
            steadySpan[steadyNext] = inboundSpan;
            steadyNext = (steadyNext + 1) % STEADY_HOLDS;
            steadyCount = Math.min(STEADY_HOLDS, steadyCount + 1);
            steady = steady() && !jitterHolds() && !lostPackets(floor(nanos));
        }
        combatHolds[i]++;
        if (!proven) {
            return;
        }
        combatRateHolds[i]++;
        long[] times = episodes[i];
        times[episodeNext[i]] = nanos;
        episodeNext[i] = (episodeNext[i] + 1) % EPISODE_CAPACITY;
        episodeCount[i] = Math.min(EPISODE_CAPACITY, episodeCount[i] + 1);
        int recent = 0;
        for (int k = 0; k < episodeCount[i]; k++) {
            if (nanos - times[k] <= EPISODE_WINDOW_NANOS) {
                recent++;
            }
        }
        if (!s.enabled || recent < EPISODES_TO_FAIL || !aboveBaseline(i, steady)) {
            return;
        }
        double weight = 1.0D + Math.min(1.0D, excess / 1e6 / FULL_WEIGHT_AT_MS);
        // Every failed hold is reported; only confirmed ones count as violations for punishment.
        checks[i].failWeighted(player, s, sink, weight, excess / 1e6, detail + String.format(
                ", %d combat holds in %ds%s", recent, EPISODE_WINDOW_SECONDS, steady ? ", all of the same length" : "")
                + (i == 0 ? advantageNote() : ""));
    }

    /**
     * True if this player holds packets clearly more often while fighting than out of combat. A bad connection holds
     * them all the time; a cheat holds them when it helps. Needs some time out of combat to know the connection.
     */
    private boolean aboveBaseline(int i, boolean steady) {
        // Steady holds need no calm time of their own: a bad connection never holds 6 times in a row for the same
        // length (but for what lostPackets and jitterHolds excuse), and the prior alone stands in for the calm rate (a
        // player who fights from the first second).
        if (!steady && calmSeconds < MIN_CALM_SECONDS || combatSeconds <= 0.0D) {
            return false;
        }
        // Both rates are estimates from a few holds: a line that loses packets stalls two or three times in the first
        // seconds of a fight now and then. So even a connection that held ratio times as often as in calm play would
        // hardly ever hold this many times in the same time by chance (Poisson).
        double calmRate = (calmRateHolds[i] + CALM_PRIOR_HOLDS)
                / (calmSeconds + (steady ? STEADY_PRIOR_SECONDS : CALM_PRIOR_SECONDS));
        double usual = calmRate * combatSeconds;
        return steady ? combatRateHolds[i] >= STEADY_RATIO * usual
                : chanceOf(Math.round(combatRateHolds[i]), (i == 0 ? BACKTRACK_RATIO : FAKELAG_RATIO) * usual) < CHANCE;
    }

    /** The chance of {@code holds} or more where {@code expected} are usual (Poisson). */
    static double chanceOf(long holds, double expected) {
        double term = Math.exp(-expected);
        double fewer = 0.0D;
        for (int n = 0; n < holds; n++) {
            fewer += term;
            term *= expected / (n + 1);
        }
        return 1.0D - fewer;
    }

    /** True if the last {@link #STEADY_HOLDS} combat inbound holds were long and all of about the same excess. */
    private boolean steady() {
        if (steadyCount < STEADY_HOLDS) {
            return false;
        }
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (int k = 0; k < STEADY_HOLDS; k++) {
            if (steadyAnswers[k] < STEADY_MIN_ANSWERS) {
                return false;
            }
            min = Math.min(min, steadyExcess[k]);
            max = Math.max(max, steadyExcess[k]);
        }
        return max - min <= STEADY_SPREAD_MS * MS;
    }

    /** True if this line's jitter alone holds answers for as long as a cheat (see {@link #STEADY_HOLDS}). */
    private boolean jitterHolds() {
        return 2.0D * meanExcess > INBOUND_EXCESS_MS * MS;
    }

    /** True if one lost packet per hold explains a row of steady holds (see {@link #STEADY_HOLDS}). */
    private boolean lostPackets(long floor) {
        long sum = 0;
        int atOnce = 0;
        for (int k = 0; k < STEADY_HOLDS; k++) {
            sum += steadyExcess[k];
            atOnce += steadySpan[k] <= AT_ONCE_MS * MS ? 1 : 0;
        }
        long mean = sum / STEADY_HOLDS;
        // The resend took the line's round trip (at least the floor, usually usualExcess more) and up to a tick before
        // it, and its answer came as late as this player's answers usually do.
        return 2 * atOnce > STEADY_HOLDS && mean >= floor
                && mean <= floor + Math.round(2.0D * usualExcess) + TICK_NANOS + RESEND_SLACK_MS * MS;
    }

    /** Decays the baselines over {@code gap}; adds it to fighting or calm time if a hold in it could have been seen. */
    private void accountTime(long nanos, long gap, boolean observed) {
        double dt = Math.min(gap, 1_000_000_000L) / 1e9;
        double keep = Math.exp(-dt / (double) BASELINE_TAU_SECONDS);
        combatSeconds *= keep;
        calmSeconds *= keep;
        for (int i = 0; i < 2; i++) {
            combatRateHolds[i] *= keep;
            calmRateHolds[i] *= keep;
        }
        shareCalmSeconds *= keep;
        calmHeldSeconds *= keep;
        if (!observed) {
            return;
        }
        if (attackedSince(nanos - COMBAT_LEAD_NANOS)) {
            combatSeconds += dt;
        } else {
            calmSeconds += dt;
        }
        if (lastCombat == Long.MIN_VALUE || lastCombat < nanos - SHARE_COMBAT_NANOS) {
            shareCalmSeconds += dt;
        }
    }

    private void decay(CheckSettings s, int i) {
        checks[i].pass(s);
    }

    private boolean attackedSince(long nanos) {
        return lastAttack != Long.MIN_VALUE && lastAttack - nanos >= 0;
    }

    /**
     * Largest gap between flying packets since {@code start}, or -1 if the ticks back to it are not remembered. For a
     * client that skips idle ticks ({@code skips}) the gap is between its answers and flying packets.
     */
    private long maxGapSince(long start, long now, boolean skips) {
        int n = Math.min(flyingCount, FLYING_CAPACITY);
        int answers = skips ? Math.min(recentCount, RECENT_CAPACITY) : 0;
        // The gap still open counts too: a client at a low frame rate answers a frame's transactions just before that
        // frame's ticks, so its held answers end before the next tick arrives (4-15 FPS failed BacktrackA/B).
        long max = 0;
        long next = now;
        int answer = 1;
        for (int k = 1; k <= n; k++) {
            long t = flyings[(flyingCount - k) % FLYING_CAPACITY];
            for (; answer <= answers; answer++) {
                long a = recentNanos[(recentCount - answer) % RECENT_CAPACITY];
                if (a - t <= 0) {
                    break;
                }
                max = Math.max(max, next - a);
                if (a - start < 0) {
                    return max;
                }
                next = a;
            }
            max = Math.max(max, next - t);
            if (k > 1 && t - start < 0) {
                return max;
            }
            next = t;
        }
        return -1;
    }

    // ---- floor -----------------------------------------------------------------------------------------------------

    private void addFloorSample(long nanos, long rtt) {
        while (floorSize > 0 && floorRtt[(floorHead + floorSize - 1) % FLOOR_CAPACITY] >= rtt) {
            floorSize--;
        }
        if (floorSize == FLOOR_CAPACITY) {
            floorHead = (floorHead + 1) % FLOOR_CAPACITY;
            floorSize--;
        }
        int slot = (floorHead + floorSize) % FLOOR_CAPACITY;
        floorNanos[slot] = nanos;
        floorRtt[slot] = rtt;
        floorSize++;
    }

    /** Fastest round trip answered in the last {@link #FLOOR_WINDOW_SECONDS} s, or -1 without samples. */
    private long floor(long now) {
        while (floorSize > 0 && now - floorNanos[floorHead] > FLOOR_WINDOW_NANOS) {
            floorHead = (floorHead + 1) % FLOOR_CAPACITY;
            floorSize--;
        }
        return floorSize == 0 ? -1 : floorRtt[floorHead];
    }

    /** Largest round trip among the recent answers that arrived at or after {@code since}, or 0. */
    private long recentRtt(long since) {
        long max = 0;
        int n = Math.min(recentCount, BURST_ANSWERS);
        for (int k = 1; k <= n; k++) {
            int slot = (recentCount - k) % RECENT_CAPACITY;
            if (recentNanos[slot] - since < 0) {
                break;
            }
            max = Math.max(max, recentRtts[slot]);
        }
        return max;
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    private static int index(CheckType type) {
        if (type == CheckType.BACKTRACK_A) {
            return 0;
        }
        if (type == CheckType.FAKELAG_A) {
            return 1;
        }
        if (type == CheckType.BLINK_B) {
            return 2;
        }
        if (type == CheckType.BACKTRACK_C) {
            return 3;
        }
        if (type == CheckType.BLINK_D) {
            return 4;
        }
        if (type == CheckType.FAKELAG_C) {
            return 5;
        }
        if (type == CheckType.BLINK_E) {
            return 6;
        }
        if (type == CheckType.BLINK_F) {
            return 7;
        }
        if (type == CheckType.BLINK_G) {
            return 8;
        }
        if (type == CheckType.BACKTRACK_B) {
            return 9;
        }
        throw new IllegalArgumentException(type.id() + " is not a lag check");
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.BACKTRACK_A || type == CheckType.FAKELAG_A
                || type == CheckType.BLINK_B || type == CheckType.BACKTRACK_C || type == CheckType.BLINK_D
                || type == CheckType.FAKELAG_C || type == CheckType.BLINK_E
                || type == CheckType.BLINK_F || type == CheckType.BLINK_G
                || type == CheckType.BACKTRACK_B;
    }

    public double buffer(CheckType type) {
        return checks[index(type)].buffer();
    }

    /** Failed holds that left the buffer at or above the threshold (confirmed violations). */
    public int violations(CheckType type) {
        return checks[index(type)].violations();
    }

    /** Holds that failed the check (the {@link #EPISODES_TO_FAIL}th or later within the window). */
    public long failures(CheckType type) {
        return checks[index(type)].failures();
    }

    /**
     * Combat holds seen, failed or not; for Blink the stalls that looked like one, for
     * BacktrackB the holds that ended above its share.
     */
    public long combatHolds(CheckType type) {
        return combatHolds[index(type)];
    }

    @Override
    public void rules(Consumer<SubCheck> each) {
        for (SubCheck check : checks) {
            each.accept(check);
        }
    }
}
