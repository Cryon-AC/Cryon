package com.rajozost.anticheat.core.check.cheststealer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * ChestStealerF: a click in a window of the server's that the client can't have open: never opened, closed by the client
 * itself, or replaced or closed by the server and the client has handled that. See {@code docs/checks/cheststealer.md}.
 */
public final class ClosedWindowChecks extends CheckFamily implements PlayerContext.WindowListener {

    private static final int OWN_INVENTORY = 0;
    /** Windows that may be open or on their way at a time; with more nothing is judged until the client has caught up. */
    private static final int WINDOWS = 8;

    private final SubCheck check = sub(CheckType.CHESTSTEALER_F);
    private final int[] ids = new int[WINDOWS];
    /** The transaction before each window's {@code S2D}, and before what ended it on the server; -1 for a free place. */
    private final long[] opened = new long[WINDOWS];
    private final long[] ended = new long[WINDOWS];
    private int latest = -1;
    private long overflow = -1L;
    /** A window has been opened or closed since the plugin sees the connection: before that one may be open unseen. */
    private boolean known;
    /** The closed window clicked last: one failure each. */
    private int failed = -1;

    public ClosedWindowChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.CHESTSTEALER_F);
        Arrays.fill(opened, -1L);
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        known = true;
        failed = -1;
        long sent = player.latency().sentSequence();
        end(sent);
        int place = -1;
        for (int i = 0; i < WINDOWS && place < 0; i++) {
            if (opened[i] < 0L || ended[i] < player.latency().ackedSequence()) {
                place = i;
            }
        }
        if (place < 0) {
            overflow = sent;
            place = 0;
        }
        ids[place] = windowId;
        opened[place] = Math.max(0L, sent);
        ended[place] = Long.MAX_VALUE;
        latest = place;
    }

    /** The server's window is gone once the client has handled what comes after transaction {@code sequence}. */
    private void end(long sequence) {
        if (latest >= 0) {
            ended[latest] = Math.min(ended[latest], sequence);
        }
        latest = -1;
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        if (fromServer) {
            end(player.latency().sentSequence());
            return;
        }
        known = true;
        long acked = player.latency().ackedSequence();
        for (int i = 0; i < WINDOWS; i++) {
            // One the client may not have had yet can still open.
            if (opened[i] >= 0L && opened[i] < acked) {
                opened[i] = -1L;
                latest = latest == i ? -1 : latest;
            }
        }
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        long acked = player.latency().ackedSequence();
        if (windowId == OWN_INVENTORY || !known || acked <= overflow) {
            return;
        }
        CheckSettings s = check.settings();
        for (int i = 0; i < WINDOWS; i++) {
            if (opened[i] >= 0L && ids[i] == windowId && acked <= ended[i]) {
                check.pass(s);
                return;
            }
        }
        if (windowId != failed && s.enabled) {
            check.fail(player, s, sink, 1.0D, "clicked slot " + slot + " of window " + windowId + ", which is not open");
        }
        failed = windowId;
    }
}
