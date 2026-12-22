package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Supplier;

/**
 * PingSpoofA and PingSpoofB: keep-alive answers a 1.8.9 client cannot send. See {@code docs/checks/pingspoof.md}.
 *
 * <p>The server's keep-alives and the anti-cheat's transactions travel in one TCP stream. The 1.8.9 client answers a
 * keep-alive on its network thread the moment it reads it, and a transaction later, in a game frame; a client that
 * handles both in the game thread still handles them in the order they came. So no transaction written after a
 * keep-alive is ever answered before it. A client that delays its keep-alive answers (ping spoof: look laggier than it
 * is, or hide a hold from keep-alive based ping) breaks that order as soon as it holds one longer than the next
 * transaction takes, and the anti-cheat writes one every tick.
 * <ul>
 *   <li><b>PingSpoofA</b>: a keep-alive answered after a transaction written after it. Magnitude: how many such
 *       transactions were answered first. Also a keep-alive that stays unanswered while the transactions after it are
 *       answered ({@link LatencyTracker#ignoredKeepAlive()}).
 *       1.19.4+ ({@link Protocols#defersKeepAliveWhileFrozen}) answer a keep-alive that came while the game sat in
 *       {@code glfwPollEvents} for over 200 ms (a dragged window) in the first tick after it, behind the transactions
 *       that frame answered at its start and before that tick's movement packet; no tick runs while the game is frozen.
 *       So such a keep-alive is judged only when a tick's flying packet came between the first transaction answered
 *       ahead of it and its answer (TCP keeps that order whatever the network does). A client that holds keep-alives
 *       while it plays sends ticks in between.</li>
 *   <li><b>PingSpoofB</b>: a keep-alive answer that matches no keep-alive the server wrote and has not answered yet,
 *       once ids are reliable ({@link LatencyTracker#keepAliveIdsReliable()}). Not id 0 while the client's terrain
 *       screen may be open ({@link PlayerContext#terrainScreenMayBeOpen()}): it sends that one itself. Nothing passes
 *       it: a vanilla client never sends another unknown id, so two in one session confirm.</li>
 * </ul>
 * Both are exact protocol facts with no timing in them, so a single failure is enough evidence; the buffer still
 * needs two before a failure is confirmed. Every call is O(1) and allocates only when it reports. TCP delivers a
 * stream in order: a lost segment holds back every byte after it until it is retransmitted, so a retransmitted
 * keep-alive answer still arrives ahead of the transaction answers the client sent after it.
 *
 * <p><b>PingSpoofC</b> (game ping above network ping): the client's kernel acknowledges the proxy's TCP segments the
 * moment they arrive, whatever the game does with them, so the proxy's kernel round trip ({@code tcpi_rtt}, via
 * Cryon-Proxy) is the network's own ping. The game's round trip (transaction to answer) is that plus at most one
 * client frame, plus the proxy-backend hop. A client that holds packets in the game, in either direction (constant
 * FakeLag, Backtrack, ping spoof), adds its delay to the game's round trip only. Each sample (one a second) compares
 * the fastest of the last 64 transaction round trips with the sum of both kernel round trips; delayed ACKs and queues
 * in the network make the kernel's value larger, never smaller, so they can only hide a cheat. A sample more than
 * {@code margin} ms over fails once {@value #C_RUN} samples in a row are over, then every {@value #C_REPEAT} more.
 *
 * <p><b>PingSpoofD</b> (hold per transaction): while a transaction is pending, the server's own TCP table (or the
 * proxy's) shows moments when everything written to the client was acknowledged by the client's kernel
 * ({@link #kernelAcked}). The first such moment after a transaction was written is no earlier than its arrival on the
 * client's machine plus the ACK's way back; its answer travels the same uplink. So {@code answer - proof} is at least
 * how long the game held it, minus at most the frame it waited for and the uplink's jitter. This catches holds that
 * come and go (FakeLag only in fights), which PingSpoofC's minimum hides. A second fails when at least half of its
 * judged transactions were held over {@code margin} ms; {@value #D_NEED} such seconds among the last
 * {@value #D_WINDOW} judged ones fail, and each held second after.
 *
 * <p><b>PingSpoofE</b> (game ping above the server-list ping, no kernel data): the multiplayer menu's ping is an
 * application-level round trip on its own connection (the 1.8.9 client answers the status response with {@code C01}
 * on its network thread at once), taken before the player is in a world, where lag modules hold nothing. It travels
 * the same path as the game, through any TCP proxy in front, so it is the player's ping. A constant FakeLag or Backtrack
 * from the join adds its delay to every transaction answer. From the first answer after the status ping is known, the
 * fastest answer is kept; {@value #E_FIRST_SECONDS} s and {@value #E_MIN_ANSWERS} answers in, and then
 * {@value #E_STEP_SECONDS} s after each judgement until one is at {@value #E_LAST_SECONDS} s or later, a fastest answer
 * more than {@code margin} ms above the status ping fails. The fastest of over a thousand answers has no frame wait and no queue left in it (chunk loading
 * and downloads come and go), and the status ping is a single sample that only queues can make larger.
 *
 * <p><b>PingSpoofF</b> (game ping above the join ping, no kernel data, no server list): the same rule with another
 * reference. Right after login success, before {@code JoinGame}, the server writes one keep-alive. The 1.8.9 client
 * answers keep-alives on its network thread ({@code handleKeepAlive} does not wait for the main thread) and has no
 * world or player yet, so lag modules that act only in a world pass it. It is one round trip on the game connection's
 * own path (Direct Connect, launchers, TCPShield) that only queues and slow start can make larger.
 */
public final class PingSpoofChecks implements PlayerContext.KeepAliveListener, PlayerContext.TransactionListener,
        PlayerContext.TickListener {

    /** Transactions answered ahead of the keep-alive at which a failure gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT = 20.0D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    /** PingSpoofC: samples in a row over the margin before the first failure (one sample a second). */
    static final int C_RUN = 20;
    static final int C_REPEAT = 10;
    /** PingSpoofC: excess (ms) over the margin at which a failure gets the full weight of 2. */
    private static final double C_FULL_WEIGHT_MS = 100.0D;
    private static final CheckType[] TYPES = {CheckType.PINGSPOOF_A, CheckType.PINGSPOOF_B, CheckType.PINGSPOOF_C,
            CheckType.PINGSPOOF_D, CheckType.PINGSPOOF_E, CheckType.PINGSPOOF_F, CheckType.PINGSPOOF_G};
    /** PingSpoofG: seconds compared, judged every {@link #G_STEP_SECONDS}, with at least these many answers. */
    static final int G_SECONDS = 30;
    static final int G_STEP_SECONDS = 5;
    static final int G_MIN_TRANSACTIONS = 200;
    static final int G_MIN_KEEPALIVE_SECONDS = 5;
    /** PingSpoofG: excess (ms) over the margin at which a failure gets the full weight of 2. */
    private static final double G_FULL_WEIGHT_MS = 100.0D;
    /**
     * PingSpoofG: what a frame-locked client can wait at most, on top of {@code margin}, unless frames were proven
     * skipped: one server tick (a transaction that waits longer is answered in the same frame as the next one).
     */
    static final long G_FRAME_BOUND_NANOS = 50_000_000L;
    /** PingSpoofG: a skipped frame is a tick this long after the overtaking keep-alive's answer... */
    static final long G_SKIP_AFTER_NANOS = 20_000_000L;
    /** ...and this long after the flying packet before it (not the tail of the frame running when it arrived). */
    static final long G_SKIP_GAP_NANOS = 30_000_000L;
    /** PingSpoofG: overtakes with a skipped frame needed in the window, and their share of all overtakes. */
    static final int G_MIN_SKIPS = 3;
    static final double G_SKIP_SHARE = 0.1D;
    /** PingSpoofA, 1.19.4+: the transactions answered when the last tick's flying packet came. */
    private long ackedAtTick = -1L;
    /** PingSpoofA, 1.19.4+: a keep-alive that looks ignored but may come with the next tick (-1: none), its count. */
    private long ignoredSeq = -1L;
    private long ignoredLater;
    /** PingSpoofE: first judgement this long after the first answer with the status ping known, then every step. */
    static final int E_FIRST_SECONDS = 60;
    static final int E_STEP_SECONDS = 30;
    static final int E_LAST_SECONDS = 180;
    static final int E_MIN_ANSWERS = 600;
    /** PingSpoofE: excess (ms) over the margin at which a failure gets the full weight of 2. */
    private static final double E_FULL_WEIGHT_MS = 100.0D;

    /** PingSpoofD: a transaction pending this long gets the kernel's queue read (the probes' trigger). */
    public static final long D_PENDING_MS = 100L;
    /**
     * PingSpoofD: transactions written within this long before a proof are not counted as acknowledged (their bytes
     * may still be on the way to the socket).
     */
    static final long D_FLUSH_SLACK_NANOS = 50_000_000L;
    static final int D_WINDOW = 10;
    static final int D_NEED = 6;
    private static final int D_PROOFS = 16;
    private static final long SECOND = 1_000_000_000L;

    private final SubCheck[] checks = SubCheck.of(TYPES);
    // PingSpoofG: per second (ring of G_SECONDS), the fastest transaction and keep-alive answer and the counts.
    private final long[] gSecond = new long[G_SECONDS];
    private final long[] gTxMin = new long[G_SECONDS];
    private final int[] gTxCount = new int[G_SECONDS];
    private final long[] gKaMin = new long[G_SECONDS];
    private final int[] gOvertakes = new int[G_SECONDS];
    private final int[] gSkips = new int[G_SECONDS];
    /** PingSpoofG: the transaction a keep-alive answer overtook (-1: none), when, and whether a frame was skipped. */
    private long gOvSeq = -1;
    private long gOvAnswered;
    private boolean gOvSkipped;
    /**
     * PingSpoofG, a client that skips idle ticks: the answer that closed an overtake without a skipped frame, until the
     * next tick shows whether the client was ticking (counted) or idle (not judgeable); {@code Long.MIN_VALUE} if none.
     */
    private long gOvClosed = Long.MIN_VALUE;
    /** PingSpoofG: a tick at most this long after such an answer shows the client was ticking (one tick, plus jitter). */
    static final long G_TICKING_NANOS = 100_000_000L;
    private int gLastOvertakes;
    private int gLastSkips;
    private long gLastJudged = Long.MIN_VALUE;
    /** PingSpoofG: the last second scanned (the minimums may not be met yet; one scan a second at most). */
    private long gLastScan = Long.MIN_VALUE;
    private long gJudged;
    private long gLastGapNanos = Long.MIN_VALUE;
    private long gMaxGapNanos = Long.MIN_VALUE;
    // PingSpoofE [0] and F [1]: fastest answer since the reference ping was known, and when judging started.
    private final long[] eStart = {Long.MIN_VALUE, Long.MIN_VALUE};
    private final long[] eFastest = {Long.MAX_VALUE, Long.MAX_VALUE};
    private final int[] eAnswers = new int[2];
    private final int[] eJudgedAt = new int[2];
    private final long[] eLastExcessNanos = {Long.MIN_VALUE, Long.MIN_VALUE};
    // PingSpoofD: proofs (sequence covered, time), oldest first; ring.
    private final long[] proofSeqs = new long[D_PROOFS];
    private final long[] proofNanos = new long[D_PROOFS];
    private int proofHead;
    private int proofSize;
    private long provenSeq;
    private long bucket = Long.MIN_VALUE;
    private int bucketJudged;
    private int bucketHeld;
    private long bucketMaxHold;
    private int heldHistory;
    private int historySize;
    private long holdJudged;
    private long maxHoldNanos = Long.MIN_VALUE;
    private long judged;
    private long kernelSamples;
    private int overRun;
    private long lastExcessNanos = Long.MIN_VALUE;
    private long maxExcessNanos = Long.MIN_VALUE;
    private long lastKernelRttNanos = -1L;
    /** Arrival of the last flying packet (PingSpoofD). */
    private long lastTickNanos = Long.MIN_VALUE;
    /** PingSpoofD: answers not judged because the client sent no tick between the proof and the answer. */
    private long frozenSkipped;

    public PingSpoofChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
        java.util.Arrays.fill(gSecond, Long.MIN_VALUE);
    }

    /** PingSpoofG: the ring slot of {@code second}, cleared when it held an older second. */
    private int gSlot(long second) {
        int slot = (int) Math.floorMod(second, (long) G_SECONDS);
        if (gSecond[slot] != second) {
            gSecond[slot] = second;
            gTxMin[slot] = Long.MAX_VALUE;
            gTxCount[slot] = 0;
            gKaMin[slot] = Long.MAX_VALUE;
            gOvertakes[slot] = 0;
            gSkips[slot] = 0;
        }
        return slot;
    }

    /**
     * PingSpoofG, every {@value #G_STEP_SECONDS} s: the fastest transaction answer of the last {@value #G_SECONDS} s
     * minus the fastest keep-alive answer of the same seconds. The 1.8.9 client answers a keep-alive on its network
     * thread the moment it reads it, and a transaction at the start of its next frame: of hundreds of answers some
     * arrive just before a frame, so the fastest of each kind is the same round trip (legit traces: at most 3.7 ms
     * apart, also on Clumsy lag and loss). A client that delays only its transaction answers raises the floor every lag
     * check and the hit window use (a free backtrack that also switches the floor-gated checks off above 80 ms) while
     * its keep-alive ping stays. O(G_SECONDS) every 5 s (every second until the window has enough answers), no
     * allocation unless it reports.
     *
     * <p>A client whose frames are capped to a steady rate (an unfocused FPS limit while tabbed out) is locked to the
     * server's ticks: every transaction arrives at the same point of a frame and waits the same, up to one frame. It
     * can never wait longer than one server tick, though: a transaction still waiting when the next one arrives is
     * answered in the same frame as it. So without proof of a skipped frame the gap may reach {@code margin} plus one
     * tick ({@value #G_FRAME_BOUND_NANOS} ns, or the window's mean transaction spacing if the server is slower). The
     * proof: a keep-alive answered while a transaction written before it waits (it overtook it), then a tick that is
     * neither close to that answer nor to the flying packet before it, then the transaction's answer. That tick ran in
     * a frame that started after the transaction had arrived, and a vanilla frame answers what has arrived before its
     * ticks. With such ticks in {@value #G_MIN_SKIPS}+ overtakes (and {@value #G_SKIP_SHARE} of them), {@code margin}
     * alone applies.
     */
    private void gJudge(PlayerContext player, long second) {
        if (second == gLastScan || gLastJudged != Long.MIN_VALUE && second - gLastJudged < G_STEP_SECONDS) {
            return;
        }
        gLastScan = second;
        long tx = Long.MAX_VALUE;
        long ka = Long.MAX_VALUE;
        int txCount = 0;
        int kaSeconds = 0;
        int overtakes = 0;
        int skips = 0;
        for (int i = 0; i < G_SECONDS; i++) {
            long at = gSecond[i];
            if (at == Long.MIN_VALUE || at > second || second - at >= G_SECONDS) {
                continue;
            }
            txCount += gTxCount[i];
            overtakes += gOvertakes[i];
            skips += gSkips[i];
            tx = Math.min(tx, gTxMin[i]);
            if (gKaMin[i] != Long.MAX_VALUE) {
                kaSeconds++;
                ka = Math.min(ka, gKaMin[i]);
            }
        }
        if (txCount < G_MIN_TRANSACTIONS || kaSeconds < G_MIN_KEEPALIVE_SECONDS) {
            return;
        }
        gLastJudged = second;
        gJudged++;
        long gap = tx - ka;
        gLastGapNanos = gap;
        gMaxGapNanos = Math.max(gMaxGapNanos, gap);
        gLastOvertakes = overtakes;
        gLastSkips = skips;
        CheckSettings s = config.get().get(CheckType.PINGSPOOF_G);
        if (!s.enabled) {
            return;
        }
        boolean skipped = skips >= G_MIN_SKIPS && skips >= G_SKIP_SHARE * overtakes;
        long frame = skipped ? 0L : Math.max(G_FRAME_BOUND_NANOS, G_SECONDS * SECOND / txCount);
        double gapMs = gap / 1e6;
        double limitMs = s.margin + frame / 1e6;
        if (gapMs <= limitMs) {
            pass(6, s);
            return;
        }
        fail(player, 6, s, 1.0D + Math.min(1.0D, (gapMs - limitMs) / G_FULL_WEIGHT_MS), gapMs, String.format(
                "fastest of %d transaction answers in %d s %.0f ms, fastest keep-alive %.0f ms (+%.0f ms held in the"
                        + " client; %s)", txCount, G_SECONDS, tx / 1e6, ka / 1e6, gapMs, skipped
                        ? String.format("frames skipped in %d of %d overtakes", skips, overtakes)
                        : String.format("over a frame-locked wait of %.0f ms", frame / 1e6)));
    }

    @Override
    public void onKeepAliveAck(PlayerContext player, long rttNanos, long nanos) {
        if (rttNanos > 0) {
            int slot = gSlot(Math.floorDiv(nanos, SECOND));
            gKaMin[slot] = Math.min(gKaMin[slot], rttNanos);
        }
        LatencyTracker latency = player.latency();
        long before = latency.lastKeepAliveSequence();
        if (before >= ignoredSeq) {
            ignoredSeq = -1L;
        }
        if (gOvSeq < 0 && before > 0 && !latency.hasOverflowed() && latency.ackedSequence() < before) {
            gOvSeq = before;
            gOvAnswered = nanos;
            gOvSkipped = false;
        }
        if (before <= 0 || latency.hasOverflowed()) {
            return;
        }
        long ahead = latency.ackedSequence() - before;
        if (ahead > 0 && ackedAtTick <= before && Protocols.defersKeepAliveWhileFrozen(player.protocol())) {
            // No tick since the first transaction answered ahead of it: a 1.19.4+ client frozen in glfwPollEvents
            // answers it in the first tick after the freeze, behind that frame's transaction answers.
            return;
        }
        judged++;
        CheckSettings s = config.get().get(CheckType.PINGSPOOF_A);
        if (ahead <= 0 || !s.enabled) {
            pass(0, s);
            return;
        }
        fail(player, 0, s, ahead, String.format("keep-alive answered after %d later transaction%s, rtt %.0f ms", ahead,
                ahead == 1 ? "" : "s", rttNanos / 1e6));
    }

    /** PingSpoofA, the keep-alive that is never answered: the 1.8 server does not kick for it, so a cheat may drop them. */
    @Override
    public void onIgnoredKeepAlive(PlayerContext player, long later, long nanos) {
        long before = player.latency().ackedSequence() - later;
        if (ackedAtTick <= before && Protocols.defersKeepAliveWhileFrozen(player.protocol())) {
            // The burst of answers after a freeze: a 1.19.4+ client answers the keep-alive in the tick that follows.
            ignoredSeq = before;
            ignoredLater = later;
            return;
        }
        ignored(player, later);
    }

    private void ignored(PlayerContext player, long later) {
        CheckSettings s = config.get().get(CheckType.PINGSPOOF_A);
        if (s.enabled && !player.latency().hasOverflowed()) {
            fail(player, 0, s, FULL_WEIGHT_AT, "keep-alive not answered, " + later + " later transactions were");
        }
    }

    @Override
    public void onUnknownKeepAlive(PlayerContext player, long id, long nanos) {
        if (!player.latency().keepAliveIdsReliable() || id == 0L && player.terrainScreenMayBeOpen()) {
            // GuiDownloadTerrain.updateScreen sends C00(0) every 20 ticks until the S08 after JoinGame/Respawn.
            return;
        }
        CheckSettings s = config.get().get(CheckType.PINGSPOOF_B);
        if (!s.enabled) {
            return;
        }
        fail(player, 1, s, FULL_WEIGHT_AT, "keep-alive id " + id + " was never sent or already answered");
    }

    /**
     * PingSpoofC: one sample of the kernel's smoothed round trips from the proxy, in nanoseconds ({@code backendRtt}
     * 0 when the proxy and backend share a host). O(64), no allocation unless it reports.
     */
    public void kernelRtt(PlayerContext player, long nanos, long clientRttNanos, long backendRttNanos) {
        LatencyTracker latency = player.latency();
        long game = latency.minRecentRttNanos();
        if (game < 0 || clientRttNanos <= 0 || latency.stalled(nanos)) {
            return;
        }
        kernelSamples++;
        lastKernelRttNanos = clientRttNanos;
        long excess = game - clientRttNanos - Math.max(0L, backendRttNanos);
        lastExcessNanos = excess;
        maxExcessNanos = Math.max(maxExcessNanos, excess);
        CheckSettings s = config.get().get(CheckType.PINGSPOOF_C);
        if (!s.enabled) {
            return;
        }
        double excessMs = excess / 1e6;
        if (excessMs <= s.margin) {
            overRun = 0;
            pass(2, s);
            return;
        }
        overRun++;
        if (overRun < C_RUN || (overRun - C_RUN) % C_REPEAT != 0) {
            return;
        }
        fail(player, 2, s, 1.0D + Math.min(1.0D, (excessMs - s.margin) / C_FULL_WEIGHT_MS), excessMs,
                String.format("game ping %.0f ms, network ping %.0f ms (+%.0f ms held in the client, %d samples in a row)",
                        game / 1e6, (clientRttNanos + Math.max(0L, backendRttNanos)) / 1e6, excessMs, overRun));
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // ViaVersion's idle packet for a 1.9+ client: written on the translator's clock, not a tick of the client.
            return;
        }
        ackedAtTick = player.latency().ackedSequence();
        if (ignoredSeq >= 0L) {
            ignoredSeq = -1L;
            ignored(player, ignoredLater);
        }
        if (gOvClosed != Long.MIN_VALUE) {
            if (nanos - gOvClosed <= G_TICKING_NANOS) {
                gOvertakes[gSlot(Math.floorDiv(gOvClosed, SECOND))]++;
            }
            gOvClosed = Long.MIN_VALUE;
        }
        if (gOvSeq >= 0 && nanos - gOvAnswered > G_SKIP_AFTER_NANOS
                && (lastTickNanos == Long.MIN_VALUE || nanos - lastTickNanos > G_SKIP_GAP_NANOS)) {
            gOvSkipped = true;
        }
        lastTickNanos = nanos;
    }

    /** PingSpoofD: answers skipped because no tick came between the kernel's proof and the answer (diagnostics). */
    public long frozenSkipped() {
        return frozenSkipped;
    }

    /**
     * PingSpoofD: at {@code nanos} or before, the client's kernel had acknowledged everything written to the socket
     * before {@code writtenBy} (its send queue was seen empty). Network thread. O(log pending), no allocation.
     */
    public void kernelAcked(PlayerContext player, long writtenBy, long nanos) {
        long covered = player.latency().sequenceSentBy(writtenBy - D_FLUSH_SLACK_NANOS);
        if (covered <= provenSeq || covered <= player.latency().ackedSequence()) {
            return;
        }
        provenSeq = covered;
        if (proofSize == D_PROOFS) {
            proofHead = (proofHead + 1) % D_PROOFS;
            proofSize--;
        }
        int slot = (proofHead + proofSize) % D_PROOFS;
        proofSeqs[slot] = covered;
        proofNanos[slot] = nanos;
        proofSize++;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        referenceAck(player, 0, player.statusRttNanos(), rttNanos, nanos);
        referenceAck(player, 1, player.joinRttNanos(), rttNanos, nanos);
        if (gOvSeq >= 0 && sequence >= gOvSeq) {
            if (gOvSkipped || !player.skipsTicks()) {
                int slot = gSlot(Math.floorDiv(nanos, SECOND));
                gOvertakes[slot]++;
                if (gOvSkipped) {
                    gSkips[slot]++;
                }
            } else if (lastTickNanos != Long.MIN_VALUE && gOvAnswered - lastTickNanos <= G_TICKING_NANOS) {
                // A client that skips idle ticks may have run frames without a tick before this answer: the overtake
                // counts only if it was ticking around it (a tick just before the keep-alive's answer and one right
                // after this one), so that a held answer would have shown.
                gOvClosed = nanos;
            }
            gOvSeq = -1;
        }
        if (rttNanos > 0) {
            long gs = Math.floorDiv(nanos, SECOND);
            int slot = gSlot(gs);
            gTxMin[slot] = Math.min(gTxMin[slot], rttNanos);
            gTxCount[slot]++;
            gJudge(player, gs);
        }
        while (proofSize > 0 && proofSeqs[proofHead] < sequence) {
            proofHead = (proofHead + 1) % D_PROOFS;
            proofSize--;
        }
        long second = nanos / SECOND;
        if (bucket != second) {
            closeSecond(player);
            bucket = second;
        }
        if (proofSize == 0 || player.latency().hasOverflowed()) {
            return;
        }
        // The earliest proof that covers this transaction (proofs are kept in order of sequence and time).
        long proof = proofNanos[proofHead];
        if (lastTickNanos == Long.MIN_VALUE || lastTickNanos - proof <= 0) {
            // No tick between the proof and the answer: the whole uplink was silent, not only the answers. A game
            // that froze (a hitch, a GC pause, tabbed out at a few frames per second) handles what it received at the
            // start of its next frame, before that frame's ticks; an outbound hold is BlinkB-F's and FakeLagA's.
            frozenSkipped++;
            return;
        }
        // Minus the server's own standstill: the answer may have waited unread on the server.
        long hold = nanos - proof - player.latency().serverPausedNanos(proof, nanos);
        holdJudged++;
        maxHoldNanos = Math.max(maxHoldNanos, hold);
        bucketJudged++;
        CheckSettings s = config.get().get(CheckType.PINGSPOOF_D);
        if (hold > (long) (s.margin * 1e6)) {
            bucketHeld++;
            bucketMaxHold = Math.max(bucketMaxHold, hold);
        }
    }

    /**
     * PingSpoofE ({@code r} 0, reference = server-list ping) and PingSpoofF ({@code r} 1, reference = join ping): one
     * transaction answer. O(1), no allocation unless it reports.
     */
    private void referenceAck(PlayerContext player, int r, long reference, long rttNanos, long nanos) {
        if (reference <= 0 || eJudgedAt[r] >= E_LAST_SECONDS || rttNanos <= 0 || player.latency().hasOverflowed()) {
            return;
        }
        if (eStart[r] == Long.MIN_VALUE) {
            eStart[r] = nanos;
        }
        eAnswers[r]++;
        eFastest[r] = Math.min(eFastest[r], rttNanos);
        long elapsed = (nanos - eStart[r]) / SECOND;
        int due = eJudgedAt[r] == 0 ? E_FIRST_SECONDS : eJudgedAt[r] + E_STEP_SECONDS;
        if (elapsed < due || eAnswers[r] < E_MIN_ANSWERS) {
            return;
        }
        // From now: answers counted late (a slow server) give one judgement, not one per missed step.
        eJudgedAt[r] = (int) elapsed;
        long excess = eFastest[r] - reference;
        eLastExcessNanos[r] = excess;
        int i = 4 + r;
        CheckSettings s = config.get().get(TYPES[i]);
        if (!s.enabled) {
            return;
        }
        double excessMs = excess / 1e6;
        if (excessMs <= s.margin) {
            pass(i, s);
            return;
        }
        fail(player, i, s, 1.0D + Math.min(1.0D, (excessMs - s.margin) / E_FULL_WEIGHT_MS), excessMs,
                String.format("fastest of %d answers in %d s %.0f ms, %s %.0f ms (+%.0f ms held in the client)",
                        eAnswers[r], elapsed, eFastest[r] / 1e6, r == 0 ? "server-list ping before the join"
                                : "keep-alive before JoinGame", reference / 1e6, excessMs));
    }

    private void closeSecond(PlayerContext player) {
        int judgedNow = bucketJudged;
        int held = bucketHeld;
        long maxHold = bucketMaxHold;
        bucketJudged = 0;
        bucketHeld = 0;
        bucketMaxHold = 0L;
        if (judgedNow < 2) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.PINGSPOOF_D);
        boolean heldSecond = held * 2 >= judgedNow;
        heldHistory = ((heldHistory << 1) | (heldSecond ? 1 : 0)) & ((1 << D_WINDOW) - 1);
        historySize = Math.min(D_WINDOW, historySize + 1);
        if (!s.enabled) {
            return;
        }
        if (!heldSecond) {
            pass(3, s);
            return;
        }
        int count = Integer.bitCount(heldHistory);
        if (count < D_NEED) {
            return;
        }
        fail(player, 3, s, 1.0D, maxHold / 1e6, String.format("held %d of %d transactions over %.0f ms after the "
                        + "client's machine had acknowledged them (up to %.0f ms), in %d of the last %d seconds", held,
                judgedNow, s.margin, maxHold / 1e6, count, historySize));
    }

    private void pass(int i, CheckSettings s) {
        checks[i].pass(s);
    }

    private void fail(PlayerContext player, int i, CheckSettings s, double magnitude, String detail) {
        fail(player, i, s, 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT), magnitude, detail);
    }

    private void fail(PlayerContext player, int i, CheckSettings s, double weight, double magnitude, String detail) {
        checks[i].failWeighted(player, s, sink, weight, magnitude, detail);
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    private static int index(CheckType type) {
        if (type == CheckType.PINGSPOOF_A) {
            return 0;
        }
        if (type == CheckType.PINGSPOOF_B) {
            return 1;
        }
        if (type == CheckType.PINGSPOOF_C) {
            return 2;
        }
        if (type == CheckType.PINGSPOOF_D) {
            return 3;
        }
        if (type == CheckType.PINGSPOOF_E) {
            return 4;
        }
        if (type == CheckType.PINGSPOOF_F) {
            return 5;
        }
        if (type == CheckType.PINGSPOOF_G) {
            return 6;
        }
        throw new IllegalArgumentException(type.id() + " is not a PingSpoof check");
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.PINGSPOOF_A || type == CheckType.PINGSPOOF_B || type == CheckType.PINGSPOOF_C
                || type == CheckType.PINGSPOOF_D || type == CheckType.PINGSPOOF_E
                || type == CheckType.PINGSPOOF_F || type == CheckType.PINGSPOOF_G;
    }

    /** PingSpoofG: judgements so far. */
    public long gapJudged() {
        return gJudged;
    }

    /** PingSpoofG: the last fastest-transaction-minus-fastest-keep-alive, or Long.MIN_VALUE before the first. */
    public long lastGapNanos() {
        return gLastGapNanos;
    }

    /** PingSpoofG: keep-alive answers that overtook a transaction in the last judged window, and those with a frame
     * proven skipped before the transaction's answer. */
    public int lastOvertakes() {
        return gLastOvertakes;
    }

    public int lastSkips() {
        return gLastSkips;
    }

    /** PingSpoofG: the largest gap judged, or Long.MIN_VALUE. */
    public long maxGapNanos() {
        return gMaxGapNanos;
    }

    /** PingSpoofC: kernel round-trip samples judged. */
    public long kernelSamples() {
        return kernelSamples;
    }

    /** PingSpoofC: the last game-minus-network excess, or Long.MIN_VALUE before the first sample. */
    public long lastExcessNanos() {
        return lastExcessNanos;
    }

    public long maxExcessNanos() {
        return maxExcessNanos;
    }

    /** The proxy's last kernel round trip to the client, or -1. */
    public long lastKernelRttNanos() {
        return lastKernelRttNanos;
    }

    /** PingSpoofD: transactions with a kernel proof, and the longest hold seen (or Long.MIN_VALUE). */
    public long holdJudged() {
        return holdJudged;
    }

    public long maxHoldNanos() {
        return maxHoldNanos;
    }

    /** PingSpoofE: seconds judged so far (0 before the first judgement). */
    public int statusJudgedSeconds() {
        return eJudgedAt[0];
    }

    /** PingSpoofE: the last fastest-answer-minus-status-ping, or Long.MIN_VALUE before the first judgement. */
    public long statusExcessNanos() {
        return eLastExcessNanos[0];
    }

    /** PingSpoofF: seconds judged so far (0 before the first judgement). */
    public int joinJudgedSeconds() {
        return eJudgedAt[1];
    }

    /** PingSpoofF: the last fastest-answer-minus-join-ping, or Long.MIN_VALUE before the first judgement. */
    public long joinExcessNanos() {
        return eLastExcessNanos[1];
    }

    /** Keep-alive answers judged by PingSpoofA. */
    public long judged() {
        return judged;
    }

    public double buffer(CheckType type) {
        return checks[index(type)].buffer();
    }

    public int violations(CheckType type) {
        return checks[index(type)].violations();
    }

    public long failures(CheckType type) {
        return checks[index(type)].failures();
    }
}
