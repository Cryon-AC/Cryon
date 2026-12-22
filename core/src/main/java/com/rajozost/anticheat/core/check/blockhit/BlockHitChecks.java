package com.rajozost.anticheat.core.check.blockhit;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * BlockHitA: the client held its own packets while the server saw it blocking, took hits through the block, and
 * released and attacked as soon as the packets came out. See {@code docs/checks/blockhit.md}.
 *
 * <p>The server halves the damage of a player who blocks with a sword, judged when the hit lands. A client that blocks
 * and then holds back its own packets (Blink/FakeLag timed to the block) stays "blocking" on the server for the whole
 * hold, while it keeps attacking on its own screen; when the packets come out, the release and the attacks arrive in
 * one burst. A vanilla 1.8.9 client cannot attack while blocking (the attack key is ignored while the use key is held),
 * so it always takes a tick to release first.
 *
 * <p>An episode: the client was blocking (server view: {@code C08} with a sword, no release yet) when its flying packets
 * stopped for {@value #MIN_GAP_MS}-{@value #MAX_GAP_MS} ms; the server's knockback for at least one hit on the player
 * was written in that gap; the transaction answers that came out with the burst were more than {@value #EXCESS_MS} ms
 * above the fastest recent round trip (at most {@value #MAX_FLOOR_MS} ms, a steady connection); and within
 * {@value #BURST_TICKS} ticks of the gap the client released and attacked. Each episode adds 1, each tick removes
 * {@code decay} (0.002 = 0.04 a second), threshold 2.5: the third episode within about 25 s is confirmed. O(1) per
 * packet, no allocation unless it reports.
 *
 * <p>1.9+ clients block with the item ViaVersion gives them (its shield, or the sword from 1.21.4; the item-use events
 * know) and cannot attack while using it either ({@code Minecraft.handleKeybinds}). One that skips idle ticks sends no
 * flying packet while it stands and blocks, so its hold is a silence of everything it sends: it answers the server's
 * transaction every tick whether it moves or not. The translator's idle packets are none of its own and do not end one.
 */
public final class BlockHitChecks implements PlayerContext.ItemUseListener, PlayerContext.FlagListener,
        PlayerContext.MotionListener, PlayerContext.TransactionListener, PlayerContext.TickListener {

    static final int MIN_GAP_MS = 150;
    static final int MAX_GAP_MS = 2000;
    /** Burst answers this far above the floor: the packets were held, not just a slow tick. */
    static final int EXCESS_MS = 150;
    static final int MAX_FLOOR_MS = 80;
    /** Ticks after the gap in which the release and the attack must come. */
    static final int BURST_TICKS = 3;
    private static final long MS = 1_000_000L;
    /** Smallest velocity (blocks/tick, vertical or horizontal) that counts as a hit's knockback. */
    static final double MIN_KNOCKBACK = 0.1D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.BLOCKHIT_A);

    private boolean blocking;
    private boolean blockingAtLastTick;
    private long lastFlying = -1;
    /** Own knockback written since the last flying packet. */
    private int hitsSinceTick;
    /** Largest round trip of the answers since the last flying packet. */
    private long rttSinceTick;
    /** A release, and an attack after it, since the last flying packet. */
    private boolean releasedSinceTick;
    private boolean attackedSinceTick;

    // A client that skips idle ticks: its last flying packet or transaction answer, and the silence before one.
    private long lastPacket = -1;
    private boolean blockingAtLastPacket;
    private int hitsSincePacket;
    /** The silence since the last flying packet that may be a hold, 0 for none. */
    private long silence;
    private int silenceHits;

    private boolean episode;
    private int episodeTicks;
    private long episodeGap;
    private int episodeHits;
    private long episodeRtt;
    private long episodeFloor;
    private boolean released;
    private boolean attacked;
    private long episodes;

    public BlockHitChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        blocking = kind == ConnectionEvents.USE_BLOCK;
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        if (!fromServer) {
            blocking = false;
        }
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.RELEASE_ITEM) {
            releasedSinceTick = true;
            released = true;
        } else if (cause == PlayerContext.FlagCause.ATTACK) {
            attackedSinceTick |= releasedSinceTick;
            attacked |= released;
        }
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        // A hit's knockback, not a small push (plugin, piston): the same floor as KnockbackDelayChecks.
        if (Math.abs(y) >= MIN_KNOCKBACK || x * x + z * z >= MIN_KNOCKBACK * MIN_KNOCKBACK) {
            hitsSinceTick++;
            hitsSincePacket++;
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
        if (player.skipsTicks()) {
            packet(nanos);
        }
        rttSinceTick = Math.max(rttSinceTick, rttNanos);
        if (episode) {
            episodeRtt = Math.max(episodeRtt, rttNanos);
        }
    }

    /** A packet of a client that skips idle ticks: notes the silence before it if hits landed on its block in it. */
    private void packet(long nanos) {
        long gap = lastPacket < 0 ? 0 : nanos - lastPacket;
        if (silence == 0 && blockingAtLastPacket && hitsSincePacket > 0 && gap >= MIN_GAP_MS * MS
                && gap <= MAX_GAP_MS * MS) {
            silence = gap;
            silenceHits = hitsSincePacket;
        }
        if (silence == 0) {
            // Nothing held so far: a release, attack or late answer before now is not the burst's.
            releasedSinceTick = false;
            attackedSinceTick = false;
            rttSinceTick = 0;
        }
        lastPacket = nanos;
        hitsSincePacket = 0;
        blockingAtLastPacket = blocking;
    }

    @Override
    public void onTransactionAnomaly(PlayerContext player, int skipped, short actionId, long nanos) {
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        CheckSettings s = config.get().get(CheckType.BLOCKHIT_A);
        check.pass(s);
        boolean skips = player.skipsTicks();
        if (skips) {
            if (player.tickStatusOnly()) {
                return;
            }
            packet(nanos);
        }
        if (episode && ++episodeTicks >= BURST_TICKS) {
            finish(player, s);
        }
        long gap = skips ? silence : lastFlying < 0 ? 0 : nanos - lastFlying;
        int hits = skips ? silenceHits : hitsSinceTick;
        if (!episode && s.enabled && (skips || blockingAtLastTick) && hits > 0 && gap >= MIN_GAP_MS * MS
                && gap <= MAX_GAP_MS * MS) {
            long floor = player.latency().minRecentRttNanos();
            if (floor >= 0 && floor <= MAX_FLOOR_MS * MS) {
                episode = true;
                episodeTicks = 0;
                episodeGap = gap;
                episodeHits = hits;
                episodeRtt = rttSinceTick;
                episodeFloor = floor;
                // The release and attack of this burst may have come just before its first flying packet.
                released = releasedSinceTick;
                attacked = attackedSinceTick;
            }
        }
        blockingAtLastTick = blocking;
        lastFlying = nanos;
        hitsSinceTick = 0;
        silence = 0;
        silenceHits = 0;
        rttSinceTick = 0;
        releasedSinceTick = false;
        attackedSinceTick = false;
    }

    private void finish(PlayerContext player, CheckSettings s) {
        episode = false;
        long excess = episodeRtt - episodeFloor;
        if (!s.enabled || !released || !attacked || excess <= EXCESS_MS * MS + Math.round(s.margin * MS)) {
            return;
        }
        episodes++;
        check.fail(player, s, sink, 0.0D, String.format("blocked through %d hit%s during a %.0fms hold (answers %.0fms"
                        + " above the %.0fms floor), then released and attacked in the burst", episodeHits,
                episodeHits == 1 ? "" : "s", episodeGap / 1e6, excess / 1e6, episodeFloor / 1e6));
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.BLOCKHIT_A;
    }

    /** Holds that matched the pattern (blocking, hit, held, release and attack in the burst). */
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
}
