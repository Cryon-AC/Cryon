package com.rajozost.anticheat.core.check.cheststealer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SameTimes;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * ChestStealerE: chests that are all emptied with the same times ({@link SameTimes}), from the client's answer to the
 * transaction after the {@code S2D} on. See {@code docs/checks/cheststealer.md}.
 */
public final class ChestPatternChecks extends CheckFamily implements PlayerContext.WindowListener,
        PlayerContext.TransactionListener, PlayerContext.TickListener {

    private static final int MODE_SHIFT = 1;

    private final SubCheck check = sub(CheckType.CHESTSTEALER_E);
    private final SameTimes times = new SameTimes(3);
    /** The chest that is open or on its way, -1 for none, and its slots. */
    private int window = -1;
    private int slots;
    /** The transaction before its {@code S2D}, or -1 once the client has handled it. */
    private long openSeq = -1L;

    public ChestPatternChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.CHESTSTEALER_E);
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        drop();
        slots = player.window().chestSlots();
        if (slots > 0 && !player.window().menu()) {
            window = windowId;
            openSeq = player.latency().sentSequence();
        }
    }

    private void drop() {
        times.drop();
        window = -1;
        openSeq = -1L;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (openSeq >= 0L && sequence > openSeq) {
            openSeq = -1L;
            times.open(player, nanos);
        }
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        if (window < 0) {
            return;
        }
        if (windowId != window || openSeq >= 0L || mode != MODE_SHIFT || slot < 0 || slot >= slots) {
            // Before the answer, or something else than taking.
            drop();
            return;
        }
        times.click(player, nanos);
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        if (fromServer) {
            drop();
        }
    }

    @Override
    public void onClientClose(PlayerContext player, long nanos) {
        if (window >= 0 && times.judging()) {
            int result = times.close(player, nanos);
            CheckSettings s = check.settings();
            if (result < 0) {
                check.pass(s);
            } else if (result > 0 && s.enabled) {
                check.fail(player, s, sink, 1.0D, times.detail("chests"));
            }
        }
        drop();
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        times.tick();
    }

    /** What speaks against a hand, reported from {@code Evidence.FIRST} on. */
    public double patternEvidence() {
        return times.evidence();
    }
}
