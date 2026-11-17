package com.rajozost.anticheat.core.check.autofish;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * AutoFishA: the rod is reeled in within a tick of the client hearing the bite. See {@code docs/checks/autofish.md}.
 *
 * <p>A 1.8 bite ({@code EntityFishHook.onUpdate}) plays {@code random.splash} at the hook and then stays catchable
 * for 10-30 server ticks; the platform reports that splash for the player's own hook
 * ({@link ConnectionEvents#serverFishBite}). The client plays the sound when it handles the packet in a frame and
 * answers the transaction written after it in the same frame. Its mouse is read in {@code runTick}, which sends the
 * {@code C08} use packet before the tick's flying packet. So the client ticks counted from that answer to the
 * {@code C08} are the reaction: 0 when it reeled in the next tick it ran, 1 the tick after. A human reacts to a sound
 * in 150 ms or more (auditory reaction time, plus the sound output's latency); within 1 tick (at most 100 ms) is a
 * bot reading the sound packet or the hook's motion.
 *
 * <p>A reel-in fails when it came at most {@value #FAST_TICKS} tick after the answer and the tick that carried it
 * arrived at most {@value #FAST_MS} ms after the answer (a client that stalled right after the bite runs several
 * ticks at once). Each failure adds 1, a slower reel-in removes {@code decay} (1 by default), so the third fast one
 * in a row is confirmed. A reel-in before the answer (the player clicked before hearing it), a slot change, another
 * held item in use and a bite left alone for {@value #BITE_WINDOW_TICKS} ticks are not judged. O(1) per event, no
 * allocation unless it reports.
 */
public final class AutoFishChecks implements PlayerContext.FishListener, PlayerContext.TransactionListener,
        PlayerContext.TickListener, PlayerContext.ItemUseListener, PlayerContext.FlagListener {

    /** Fastest reaction (client ticks after hearing the bite) that fails. */
    static final int FAST_TICKS = 1;
    /** And the tick with the reel-in arrived at most this long after the answer to the bite's transaction. */
    static final int FAST_MS = 110;
    /** A bite is catchable for at most 30 server ticks; later clicks are casts, not reactions. */
    static final int BITE_WINDOW_TICKS = 40;
    private static final long MS = 1_000_000L;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.AUTOFISH_A);

    /** Transaction written before the last bite the client has not answered past yet, or -1. */
    private long biteSeq = -1;
    /** Client ticks since the client handled the bite, or -1 when no bite is heard and waiting. */
    private int ticksSinceHeard = -1;
    private long heardNanos;
    /** Reaction of a reel-in in this tick, judged when the tick ends; -1 for none. */
    private int reelTicks = -1;
    private long judged;

    public AutoFishChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onFishBite(PlayerContext player, long nanos) {
        biteSeq = player.latency().sentSequence();
        ticksSinceHeard = -1;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (biteSeq >= 0 && sequence > biteSeq) {
            biteSeq = -1;
            ticksSinceHeard = 0;
            heardNanos = nanos;
        }
    }

    @Override
    public void onTransactionAnomaly(PlayerContext player, int skipped, short actionId, long nanos) {
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        if (ticksSinceHeard >= 0 && (kind == ConnectionEvents.USE_NONE || kind == ConnectionEvents.USE_UNKNOWN)) {
            reelTicks = ticksSinceHeard;
        }
        // Any use ends the bite: a rod reels in (or the click came before the bite was heard), another item is no rod.
        biteSeq = -1;
        ticksSinceHeard = -1;
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.HELD_ITEM) {
            // Another slot: the server kills the hook (EntityFishHook checks the angler's held rod every tick).
            biteSeq = -1;
            ticksSinceHeard = -1;
            reelTicks = -1;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (reelTicks >= 0) {
            judge(player, reelTicks, nanos - heardNanos);
            reelTicks = -1;
        }
        if (ticksSinceHeard >= 0 && ++ticksSinceHeard > BITE_WINDOW_TICKS) {
            ticksSinceHeard = -1;
        }
    }

    private void judge(PlayerContext player, int ticks, long elapsedNanos) {
        CheckSettings s = config.get().get(CheckType.AUTOFISH_A);
        if (!s.enabled) {
            return;
        }
        judged++;
        if (ticks <= FAST_TICKS && elapsedNanos <= FAST_MS * MS) {
            check.fail(player, s, sink, 0.0D, String.format("reeled in %d tick%s (%.0f ms) after hearing the bite",
                    ticks, ticks == 1 ? "" : "s", elapsedNanos / 1e6));
        } else {
            check.pass(s);
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.AUTOFISH_A;
    }

    /** Reel-ins after a heard bite that were judged. */
    public long judged() {
        return judged;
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
