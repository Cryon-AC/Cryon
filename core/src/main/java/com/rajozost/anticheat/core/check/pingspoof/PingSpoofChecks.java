package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.util.Stamps;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Supplier;

/**
 * PingSpoof: answers held back to look laggier than the line. PingSpoofA and B are here: a keep-alive answered behind
 * later transactions or never, and one that was never sent. Why each reference cannot be too small is in
 * {@code docs/checks/pingspoof.md}.
 */
public final class PingSpoofChecks extends CheckFamily implements PlayerContext.KeepAliveListener,
        PlayerContext.TransactionListener, PlayerContext.TickListener, PlayerContext.SocketListener {

    /** Samples come once a second when nothing is late, a little sooner or later. */
    private static final long KERNEL_PING_EVERY = 900_000_000L;
    static final long SECOND = 1_000_000_000L;
    /** Transactions answered ahead of the keep-alive at which a failure gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT = 20.0D;
    /** Excess (ms) over the margin at which a failure of the other rules gets it. */
    private static final double FULL_WEIGHT_MS = 100.0D;

    private final SubCheck order = sub(CheckType.PINGSPOOF_A);
    private final SubCheck unknown = sub(CheckType.PINGSPOOF_B);
    private final SubCheck slower = sub(CheckType.PINGSPOOF_G);
    private final KernelPing kernelPing = new KernelPing(sub(CheckType.PINGSPOOF_C));
    private final KernelHold kernelHold = new KernelHold(sub(CheckType.PINGSPOOF_D));
    final ReferencePing status = new ReferencePing(sub(CheckType.PINGSPOOF_E), "server-list ping before the join");
    final ReferencePing join = new ReferencePing(sub(CheckType.PINGSPOOF_F), "keep-alive before JoinGame");
    final AnswerGap gap = new AnswerGap();
    private long lastKernelPing = Stamps.NEVER;

    /** 1.19.4+: the transactions answered when the last tick's flying packet came. */
    private long ackedAtTick = -1L;
    /** 1.19.4+: a keep-alive that looks ignored but may come with the next tick (-1: none), its count. */
    private long ignoredSeq = -1L;
    private long ignoredLater;
    /** The last own transaction written before the newest keep-alive that counted as ignored, or -1. */
    private long counted = -1L;

    public PingSpoofChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.PINGSPOOF_A, CheckType.PINGSPOOF_B, CheckType.PINGSPOOF_C, CheckType.PINGSPOOF_D,
                CheckType.PINGSPOOF_E, CheckType.PINGSPOOF_F, CheckType.PINGSPOOF_G);
    }

    /** Of a failure this many milliseconds over the margin. */
    static double weight(double excessMs) {
        return 1.0D + Math.min(1.0D, excessMs / FULL_WEIGHT_MS);
    }

    @Override
    public void onKeepAliveAck(PlayerContext player, long rttNanos, long nanos) {
        LatencyTracker latency = player.latency();
        long before = latency.keepAlives().lastSequence();
        if (before == ignoredSeq) {
            ignoredSeq = -1L;
        }
        gap.onKeepAlive(latency, rttNanos, nanos);
        kernelPing.onKeepAlive(rttNanos, nanos);
        // One that counted when it was overdue does not count again when it comes at last.
        if (before <= 0 || before <= counted || latency.hasOverflowed()) {
            return;
        }
        long ahead = latency.ackedSequence() - before;
        if (ahead > 0 && mayWaitForTick(player, before)) {
            return;
        }
        order.judged++;
        if (ahead <= 0) {
            order.pass();
        } else {
            order.failWeighted(player, 1.0D + Math.min(1.0D, ahead / FULL_WEIGHT_AT), ahead, String.format(
                    "keep-alive answered after %d later transaction%s, rtt %.0f ms", ahead, ahead == 1 ? "" : "s",
                    rttNanos / 1e6));
        }
    }

    /**
     * No tick since the first transaction answered ahead of the keep-alive written after {@code before}: a 1.19.4+ client
     * frozen in glfwPollEvents answers it in the first tick after the freeze, behind that frame's transaction answers.
     */
    private boolean mayWaitForTick(PlayerContext player, long before) {
        return ackedAtTick <= before && Protocols.defersKeepAliveWhileFrozen(player.protocol());
    }

    /** The keep-alive that is never answered: the 1.8 server does not kick for it, so a cheat may drop them. */
    @Override
    public void onIgnoredKeepAlive(PlayerContext player, long later, long nanos) {
        long before = player.latency().ackedSequence() - later;
        if (mayWaitForTick(player, before)) {
            ignoredSeq = before;
            ignoredLater = later;
        } else {
            ignored(player, before, later);
        }
    }

    private void ignored(PlayerContext player, long before, long later) {
        if (!player.latency().hasOverflowed()) {
            counted = before;
            order.failWeighted(player, 2.0D, FULL_WEIGHT_AT, "keep-alive not answered, " + later
                    + " later transactions were");
        }
    }

    @Override
    public void onUnknownKeepAlive(PlayerContext player, long id, long nanos) {
        // GuiDownloadTerrain.updateScreen sends C00(0) every 20 ticks until the S08 after JoinGame/Respawn.
        if (player.latency().keepAlives().idsReliable() && (id != 0L || !player.terrainScreenMayBeOpen())) {
            unknown.failWeighted(player, 2.0D, FULL_WEIGHT_AT, "keep-alive id " + id
                    + " was never sent or already answered");
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        ackedAtTick = player.latency().ackedSequence();
        if (ignoredSeq >= 0L) {
            ignored(player, ignoredSeq, ignoredLater);
            ignoredSeq = -1L;
        }
        gap.onTick(nanos);
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        status.onAnswer(player, player.statusRttNanos(), rttNanos, nanos);
        join.onAnswer(player, player.joinRttNanos(), rttNanos, nanos);
        if (gap.onTransaction(sequence, rttNanos, nanos, player.skipsTicks())) {
            judgeGap(player);
        }
        kernelHold.onAnswer(player, sequence, nanos);
    }

    /** PingSpoofG: {@link AnswerGap}'s comparison, if one was due with this answer. */
    private void judgeGap(PlayerContext player) {
        CheckSettings s = slower.settings();
        double limitMs = s.margin + gap.frameNanos() / 1e6;
        double gapMs = gap.nanos() / 1e6;
        if (gapMs <= limitMs || gap.disproved()) {
            slower.pass(s);
        } else if (s.enabled && gap.newestNanos() / 1e6 > limitMs) {
            slower.failWeighted(player, weight(gapMs - limitMs), gapMs, gap.toString());
            gap.failed();
        }
    }

    /** PingSpoofC: one sample a second of the kernel's round trip to the player's machine. */
    @Override
    public void onSocketSample(PlayerContext player, long nanos) {
        if (player.socket().ofPlayer() && player.socket().rttNanos() > 0L
                && !Stamps.within(lastKernelPing, nanos, KERNEL_PING_EVERY)) {
            lastKernelPing = nanos;
            kernelPing.onSample(player, nanos, player.socket().rttNanos());
        }
    }

    public KernelPing kernelPing() {
        return kernelPing;
    }

    public KernelHold kernelHold() {
        return kernelHold;
    }

    /** Keep-alive answers judged by PingSpoofA. */
    public long judged() {
        return order.judged;
    }
}
