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
 * BacktrackA and FakeLagA: packets held back on purpose while fighting; BacktrackB: incoming packets held back for a
 * large share of the time while fighting (own hit or knockback within 10 s); BacktrackC: short inbound holds from one
 * hit to the next; Blink: own packets held back at any time; FakeLagC: a keep-alive answered ahead of own packets held
 * back. See {@code docs/checks/backtrack-fakelag.md}.
 *
 * <h2>Model</h2>
 * A hold shows up as own transactions answered later than the connection's <em>floor</em> (the fastest
 * round trip in the last {@value LagLine#FLOOR_WINDOW_SECONDS} s). One late answer proves nothing: networks have
 * spikes. What a network does not do is hold packets again and again exactly while the player attacks, on a connection
 * that otherwise answers fast. So a check only fails when its {@value HoldRate#EPISODES_TO_FAIL}th <em>combat hold</em>
 * arrives within {@value HoldRate#EPISODE_WINDOW_SECONDS} s, <em>and</em> the player holds packets more than
 * {@value InboundHolds#BACKTRACK_RATIO} (BacktrackA) or {@value OutboundStalls#FAKELAG_RATIO} (FakeLagA) times as often
 * per second of fighting as per second out of combat, beyond chance (the player's own baseline, decayed over
 * {@value FightTime#BASELINE_TAU_SECONDS} s, known after {@value HoldRate#MIN_CALM_SECONDS} s out of combat). A player
 * with a bad connection spikes in and out of combat alike; a cheat holds packets when it helps.
 * <ul>
 *   <li><b>BacktrackA</b> (inbound hold, Backtrack): a run of answers more than {@value InboundHolds#INBOUND_EXCESS_MS}
 *       ms above the floor while the client's flying packets kept arriving at least every
 *       {@value LagLine#SMOOTH_GAP_MS} ms, and the hold exceeds the longest tick gap since it began by more than
 *       {@value InboundHolds#INBOUND_EXCESS_MS} ms beyond one tick (a frame hitch delays answers and ticks alike). The
 *       uplink was fine, so the delay was on the way in: the client sat on the server's packets, which shows the target
 *       at an old position.</li>
 *   <li><b>FakeLagA</b> (outbound hold, FakeLag, LagRange, Blink): a gap of {@value OutboundStalls#STALL_GAP_MS} ms to
 *       {@value OutboundStalls#MAX_STALL_GAP_MS} ms between flying packets that ends in a burst whose transaction
 *       answers are more than {@value OutboundStalls#OUTBOUND_EXCESS_MS} ms above the floor and come between the ticks,
 *       not all in one frame ({@link OutboundStalls#HELD_ROWS}). Longer gaps are freezes, left to the timer
 *       checks.</li>
 * </ul>
 * A hold counts as a combat hold when the player attacked within 1 s before it began or while it lasted. Both
 * checks abstain while the floor is above {@value LagLine#MAX_FLOOR_MS} ms: a slow connection (or Clumsy) jitters by
 * hundreds of milliseconds and the shape of a hold cannot be told apart from it. A cheat that adds a constant delay
 * from login on is plain latency and is not detectable here; Reach already judges hits against what the client had been
 * sent.
 */
public final class LagChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.TransactionListener, PlayerContext.KeepAliveListener, PlayerContext.MotionListener,
        AttackListener {

    /** Every rule this class judges. */
    private static final CheckType[] TYPES = {CheckType.BACKTRACK_A, CheckType.FAKELAG_A, CheckType.BLINK_B,
            CheckType.BACKTRACK_C, CheckType.BLINK_D, CheckType.FAKELAG_C, CheckType.BLINK_E, CheckType.BLINK_F,
            CheckType.BLINK_G, CheckType.BACKTRACK_B};

    /** One per {@link #TYPES}, in its order. */
    private final LagRule[] rules = new LagRule[TYPES.length];
    private final LagRule backtrackA;
    private final LagRule backtrackB;
    private final LagRule backtrackC;
    private final LagRule fakeLagA;
    private final LagRule fakeLagC;

    private final LagLine line = new LagLine();
    private final FightTime time = new FightTime();
    private final HeldHits heldHits = new HeldHits();
    private final HoldRate inboundRate = new HoldRate(line, time, InboundHolds.BACKTRACK_RATIO);
    private final HoldRate outboundRate = new HoldRate(line, time, OutboundStalls.FAKELAG_RATIO);
    private final HeldShare share;
    private final InboundHolds inbound;
    private final HitHolds hitHolds;
    private final OutboundStalls stalls;
    private final OvertakenAnswer overtaken;
    private final BlinkStalls blinks;
    private final UnreadPackets unread;

    public LagChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, TYPES);
        for (int i = 0; i < rules.length; i++) {
            rules[i] = new LagRule(checks[i], config, sink);
        }
        backtrackA = rule(CheckType.BACKTRACK_A);
        backtrackB = rule(CheckType.BACKTRACK_B);
        backtrackC = rule(CheckType.BACKTRACK_C);
        fakeLagA = rule(CheckType.FAKELAG_A);
        fakeLagC = rule(CheckType.FAKELAG_C);
        share = new HeldShare(backtrackB, line, heldHits);
        inbound = new InboundHolds(backtrackA, line, inboundRate, share, heldHits);
        hitHolds = new HitHolds(backtrackC, line, heldHits);
        stalls = new OutboundStalls(fakeLagA, line, outboundRate);
        overtaken = new OvertakenAnswer(fakeLagC);
        BlinkSeries series = new BlinkSeries(rule(CheckType.BLINK_F), line);
        blinks = new BlinkStalls(rule(CheckType.BLINK_B), rule(CheckType.BLINK_E), line,
                new EqualStalls(rule(CheckType.BLINK_D), series), series);
        unread = new UnreadPackets(rule(CheckType.BLINK_G), line, series);
    }

    private LagRule rule(CheckType type) {
        for (LagRule rule : rules) {
            if (rule.check.type == type) {
                return rule;
            }
        }
        throw new IllegalArgumentException(type.id() + " is not a lag check");
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return Arrays.asList(TYPES).contains(type);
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
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        overtaken.onAnswer(player, sequence, nanos);
        long floor = line.floor(nanos);
        line.addFloorSample(nanos, rttNanos);
        blinks.onProof(nanos - rttNanos);
        blinks.onAnswer(nanos, rttNanos);
        inbound.onFrame(nanos);
        line.onAnswer(nanos, rttNanos);
        stalls.onAnswer(player, nanos, rttNanos, floor);
        if (!LagLine.judged(floor)) {
            inbound.abort();
            return;
        }
        hitHolds.onAnswer(player, nanos, rttNanos, floor);
        inbound.onAnswer(player, nanos, rttNanos, floor);
    }

    @Override
    public void onKeepAliveAck(PlayerContext player, long rttNanos, long nanos) {
        blinks.onProof(nanos - rttNanos);
        overtaken.onKeepAlive(player, nanos);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // ViaVersion's idle packet for a 1.9+ client: written on the translator's clock, not a tick of the client.
            return;
        }
        long floor = line.floor(nanos);
        stalls.onTick(player, nanos, floor);
        blinks.onTick(player, nanos, floor);
        overtaken.onTick(nanos);
        hitHolds.onTick();
        if (line.lastFlying >= 0 && LagLine.judged(floor)) {
            long gap = nanos - line.lastFlying;
            // A client that skips idle ticks shows nothing of a hold over a gap longer than a smooth one (an idle
            // span): that time is neither fighting nor calm time of the baselines, it only decays them.
            accountTime(nanos, gap, !player.skipsTicks() || gap <= SMOOTH_GAP_MS * MS);
        }
        inbound.onTick(nanos);
        line.onTick(nanos);
        CheckConfig cfg = config.get();
        for (SubCheck check : checks) {
            check.pass(cfg.get(check.type));
        }
    }

    /** Decays the baselines over {@code gap}; adds it to fighting or calm time if a hold in it could have been seen. */
    private void accountTime(long nanos, long gap, boolean observed) {
        double keep = FightTime.keep(gap);
        time.decay(keep);
        inboundRate.decay(keep);
        outboundRate.decay(keep);
        share.decay(keep);
        if (observed) {
            double seconds = FightTime.seconds(gap);
            time.add(seconds, line.attackedSince(nanos - FightTime.COMBAT_LEAD_NANOS));
            share.addTime(nanos, seconds);
        }
    }

    /**
     * BlinkG: the server's send queue to this client was empty at {@code nanos} (every byte written was acknowledged by
     * the client's kernel). Call on the player's network thread. O(1), no allocation.
     */
    public void kernelAcked(PlayerContext player, long nanos) {
        unread.kernelAcked(player, nanos);
    }

    /**
     * True if an attack arriving now comes while BlinkG has proven that the client is holding the server's packets:
     * the transaction it failed on is still unanswered. Never a flag on its own. O(1), no allocation.
     */
    public boolean heldInbound(PlayerContext player, long nanos) {
        return unread.holding(player, nanos);
    }

    /**
     * True if an attack arriving now was held back by the client: no tick for {@value BlinkStalls#HELD_HIT_LEAD_MS} ms
     * or more while the connection was proven to work, or the burst that ends such a silence. A client that froze sends
     * no attacks, so only Blink (or the first click after a long freeze) loses a hit. Never a flag on its own.
     */
    public boolean heldHit(long nanos) {
        return blinks.heldHit(nanos);
    }

    /**
     * Mitigation, never a flag: true if an attack arriving now comes from a client whose Backtrack or FakeLag is
     * confirmed (its buffer is at or above the threshold, so a hold failed in the last minute or so) and that is
     * holding packets right now: its oldest unanswered transaction is more than {@value InboundHolds#INBOUND_EXCESS_MS}
     * ms older than the floor (it has not processed what the server sent, or not sent its answers), or the attack came
     * in the burst that ends a FakeLag stall. The hit was aimed at a world older than the connection explains. A legit
     * lag spike alone never cancels a hit: legit traces never confirm these checks. O(1), no allocation.
     */
    public boolean laggedHit(PlayerContext player, long nanos) {
        long floor = line.floor(nanos);
        if (!LagLine.judged(floor) || line.lastFlying < 0) {
            return false;
        }
        if (!backtrackA.confirmed() && !backtrackB.confirmed() && !backtrackC.confirmed() && !fakeLagA.confirmed()
                && !fakeLagC.confirmed()) {
            return false;
        }
        return player.latency().oldestPendingAgeNanos(nanos) > floor + InboundHolds.INBOUND_EXCESS_MS * MS
                || stalls.inBurst(nanos);
    }

    /**
     * Combat holds seen, failed or not; for Blink the stalls that looked like one, for
     * BacktrackB the holds that ended above its share.
     */
    public long combatHolds(CheckType type) {
        return rule(type).seen;
    }
}
