package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.SMOOTH_GAP_MS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * Packets held back on purpose: the server's (BacktrackA-C, H, BlinkG) and the client's own (FakeLagA and C, BlinkB, D-F
 * and H). A hold shows as own transactions answered later than the connection's floor
 * ({@link com.rajozost.anticheat.core.latency.LatencyTracker#floorNanos}). One late answer proves nothing, networks have
 * spikes; what they do not do is hold packets again and again exactly while the player attacks, on a line that otherwise
 * answers fast. The checks abstain while the floor is above {@value LagLine#MAX_FLOOR_MS} ms, where a hold cannot be told
 * from the line's jitter. A constant delay from login on is plain latency; Reach judges hits against what the client had
 * been sent. One class per rule, see {@code docs/checks/backtrack-fakelag.md}.
 */
public final class LagChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.TransactionListener, PlayerContext.KeepAliveListener, PlayerContext.MotionListener,
        PlayerContext.SocketListener, PlayerContext.EntityMoveListener, AttackListener {

    private static final CheckType[] TYPES = {CheckType.BACKTRACK_A, CheckType.FAKELAG_A, CheckType.BLINK_B,
            CheckType.BACKTRACK_C, CheckType.BLINK_D, CheckType.FAKELAG_C, CheckType.BLINK_E, CheckType.BLINK_F,
            CheckType.BLINK_G, CheckType.BACKTRACK_B, CheckType.BACKTRACK_H,
            CheckType.BLINK_H};
    /** The rules that say this player holds packets in a fight. */
    private static final CheckType[] COMBAT = {CheckType.BACKTRACK_A, CheckType.BACKTRACK_B, CheckType.BACKTRACK_C,
            CheckType.FAKELAG_A, CheckType.FAKELAG_C};

    private final LagLine line = new LagLine();
    private final HeldHits heldHits = new HeldHits();
    private final FightHolds inboundRate = new FightHolds(line, InboundHolds.BACKTRACK_RATIO);
    private final FightHolds outboundRate = new FightHolds(line, OutboundStalls.FAKELAG_RATIO);
    private final SteadyHolds equalHolds = new SteadyHolds(line);
    private final HeldShare share = new HeldShare(sub(CheckType.BACKTRACK_B), line, heldHits);
    private final InboundHolds inbound =
            new InboundHolds(sub(CheckType.BACKTRACK_A), line, inboundRate, equalHolds, share, heldHits);
    private final HitHolds hitHolds = new HitHolds(sub(CheckType.BACKTRACK_C), line, heldHits);
    private final OutboundStalls stalls = new OutboundStalls(sub(CheckType.FAKELAG_A), line, outboundRate);
    private final OvertakenAnswer overtaken = new OvertakenAnswer(sub(CheckType.FAKELAG_C));
    private final BlinkSeries series = new BlinkSeries(sub(CheckType.BLINK_F), line);
    private final RunningGame game = new RunningGame();
    private final BlinkStalls blinks = new BlinkStalls(sub(CheckType.BLINK_B), sub(CheckType.BLINK_E),
            sub(CheckType.BLINK_H), line, new EqualStalls(sub(CheckType.BLINK_D), series), series, game);
    private final HeldOrder heldOrder = new HeldOrder(line, game);
    private final FightHolds unreadRate = new FightHolds(line, InboundHolds.BACKTRACK_RATIO);
    private final UnreadTicks unreadTicks = new UnreadTicks(sub(CheckType.BACKTRACK_H), unreadRate);
    private final UnreadPackets unread = new UnreadPackets(sub(CheckType.BLINK_G), line, series);

    public LagChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, TYPES);
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return Arrays.asList(TYPES).contains(type);
    }

    @Override
    public boolean acceptsMobs() {
        return true;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult result) {
        if (result.status != AttackResult.Status.UNKNOWN_TARGET) {
            line.onAttack(result.arrivalNanos);
            heldHits.onAttack(result);
        }
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        line.onKnockback();
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        overtaken.onAnswer(player, sequence, nanos);
        long floor = player.latency().floorNanos(nanos);
        line.onFloor(player, floor);
        blinks.onProof(nanos, nanos - rttNanos);
        blinks.onAnswer(player, nanos, rttNanos);
        heldOrder.onAnswer(player, nanos, rttNanos);
        inbound.onFrame(nanos);
        line.onAnswer(nanos, rttNanos);
        unreadTicks.onAnswer(player, sequence, nanos);
        stalls.onAnswer(player, nanos, rttNanos, floor);
        if (!line.judged()) {
            inbound.abort();
            return;
        }
        hitHolds.onAnswer(player, nanos, rttNanos, floor);
        inbound.onAnswer(player, sequence, nanos, rttNanos, floor);
    }

    @Override
    public void onKeepAliveAck(PlayerContext player, long rttNanos, long nanos) {
        blinks.onProof(nanos, nanos - rttNanos);
        overtaken.onKeepAlive(player, nanos);
        game.onKeepAlive(player);
        heldOrder.onKeepAlive(nanos, rttNanos);
        inbound.onKeepAlive(player, nanos, rttNanos);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        long floor = player.latency().floorNanos(nanos);
        line.onFloor(player, floor);
        stalls.onTick(player, nanos, floor);
        blinks.onTick(player, nanos, floor);
        heldOrder.onTick(player, nanos);
        overtaken.onTick();
        unread.onTick(player, nanos, floor);
        long packets = line.sentSinceTick(player);
        if (line.lastFlying >= 0 && line.judged()) {
            long gap = nanos - line.lastFlying;
            accountTime(nanos, gap, player.skipsTicks(), packets);
        }
        if (line.lastFlying >= 0) {
            long gap = nanos - line.lastFlying;
            unreadRate.addTime(FightHolds.keep(gap), player.socket().seesHolds() ? FightHolds.seconds(gap) : 0.0D,
                    line.attackedSince(nanos - FightHolds.COMBAT_LEAD_NANOS));
        }
        inbound.onTick(player.self(), nanos);
        line.onTick(nanos);
        CheckConfig cfg = config.get();
        for (SubCheck check : checks) {
            check.pass(cfg.get(check.type));
        }
    }

    /**
     * Decays the baselines over {@code gap}; adds it to fighting or calm time if a hold in it could have been seen. An
     * inbound one must last longer than the client's own gaps: a window in the background at a few fps would only add calm
     * time without holds. A client that skips idle ticks shows neither kind in a gap longer than a smooth one.
     */
    private void accountTime(long nanos, long gap, boolean skips, long packets) {
        double keep = FightHolds.keep(gap);
        double inbound = line.slowFrames() || skips && gap > SMOOTH_GAP_MS * MS ? 0.0D : FightHolds.seconds(gap);
        double outbound = skips && gap > SMOOTH_GAP_MS * MS ? 0.0D : FightHolds.seconds(gap);
        double sent = packets * inbound * 1e9 / Math.max(1L, gap);
        boolean fighting = line.attackedSince(nanos - FightHolds.COMBAT_LEAD_NANOS);
        inboundRate.addTime(keep, inbound, fighting);
        inboundRate.addPackets(keep, sent, fighting);
        outboundRate.addTime(keep, outbound, fighting);
        equalHolds.addTime(nanos, inbound);
        share.addTime(nanos, keep, inbound, sent);
    }

    @Override
    public void onEntityMove(PlayerContext player, int entityId, long seqBefore, long nanos) {
        line.onEntityMove();
    }

    @Override
    public void onSocketSample(PlayerContext player, long nanos) {
        unread.onSample(player, nanos);
        blinks.judgeMachine(player);
    }

    /**
     * True if an attack arriving now comes while BlinkG has proven that the client is holding the server's packets:
     * the transaction it failed on is still unanswered. Never a flag on its own. O(1), no allocation.
     */
    public boolean heldInbound(PlayerContext player, long nanos) {
        return unread.holding(player);
    }

    /**
     * True if an attack arriving now was held back by the client, in a silence or in the burst that ends it
     * ({@link HeldOrder}). A client that froze answers all it has before it ticks and attacks, so it keeps its hits.
     * Never a flag on its own.
     */
    public boolean heldHit(PlayerContext player, long nanos) {
        return heldOrder.heldHit(player, nanos);
    }

    /**
     * Mitigation, never a flag: true if an attack arriving now comes from a client whose Backtrack or FakeLag is
     * confirmed and that is holding packets right now: its oldest unanswered transaction is more than
     * {@value InboundHolds#INBOUND_EXCESS_MS} ms older than the floor, or the attack came in the burst that ends a
     * FakeLag stall. A legit lag spike alone never cancels a hit. O(1), no allocation.
     */
    public boolean laggedHit(PlayerContext player, long nanos) {
        long floor = player.latency().floorNanos(nanos);
        return line.judged() && line.lastFlying >= 0 && confirmed()
                && (player.latency().oldestPendingAgeNanos(nanos) > floor + InboundHolds.INBOUND_EXCESS_MS * MS
                || stalls.inBurst(nanos));
    }

    private boolean confirmed() {
        for (CheckType type : COMBAT) {
            if (sub(type).confirmed()) {
                return true;
            }
        }
        return false;
    }

    /** What the rule looks for, seen: combat holds, stalls that look like a blink, or holds above BacktrackB's share. */
    public long combatHolds(CheckType type) {
        return sub(type).judged;
    }
}
