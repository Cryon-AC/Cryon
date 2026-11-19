package com.rajozost.anticheat.core.check.nuker;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * NukerA: digging ({@code C07} START or FINISH) at two or more different blocks in one client tick. See
 * {@code docs/checks/nuker.md}.
 *
 * <p>The 1.8.9 client digs one block at a time, and only the block its crosshair picked at the start of the tick
 * ({@code objectMouseOver}). In {@code Minecraft.runTick} a new left click ({@code clickMouse}) runs before the held
 * button ({@code sendClickBlockToController}), and both use that same pick:
 * <ul>
 *   <li>{@code PlayerControllerMP.clickBlock} sends ABORT for the old block and START for the picked one; an instant
 *       break (relative hardness 1 or more, creative) happens there, without a FINISH. Once broken the block is air,
 *       so {@code clickMouse} skips it and the held button only repeats a START at the same position.</li>
 *   <li>{@code onPlayerDamageBlock} sends FINISH for the block it was hitting once the damage reaches 1 and then waits
 *       5 ticks ({@code blockHitDelay}); a START elsewhere in that tick would need a new pick.</li>
 * </ul>
 * So all START and FINISH packets of one tick name one block position. ABORT is not counted (it names the old block
 * next to a START). A Nuker that breaks every block around the player sends them for many. Exact: there is no
 * margin. Ticks in which the camera may have been on another entity hold several real ticks (no flying packets), so
 * they are not judged. O(1) per packet, no allocation unless it reports.
 */
public final class NukerChecks implements PlayerContext.DigListener, PlayerContext.TickListener {

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.NUKER_A);

    private int pendingAction = -1;
    /** Distinct START/FINISH positions this tick (the first one kept to compare against), capped. */
    private int distinct;
    private int firstX;
    private int firstY;
    private int firstZ;
    private int lastX;
    private int lastY;
    private int lastZ;
    private long judgedTicks;

    public NukerChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        pendingAction = action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH ? action : -1;
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (pendingAction < 0) {
            return;
        }
        pendingAction = -1;
        if (distinct == 0) {
            firstX = x;
            firstY = y;
            firstZ = z;
            lastX = x;
            lastY = y;
            lastZ = z;
            distinct = 1;
        } else if ((x != firstX || y != firstY || z != firstZ) && (x != lastX || y != lastY || z != lastZ)) {
            // Counts changes of position; the client never returns to a block within a tick, so this is a lower
            // bound on distinct blocks and exact for 2.
            lastX = x;
            lastY = y;
            lastZ = z;
            if (distinct < Integer.MAX_VALUE) {
                distinct++;
            }
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        int blocks = distinct;
        distinct = 0;
        pendingAction = -1;
        if (blocks == 0 || player.cameraAwayThisTick()) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.NUKER_A);
        if (!s.enabled) {
            return;
        }
        judgedTicks++;
        if (blocks >= 2 + (int) s.margin) {
            check.fail(player, s, sink, blocks - 1, String.format("dug %d blocks in one tick (vanilla: 1)", blocks));
        } else {
            check.pass(s);
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.NUKER_A;
    }

    /** Ticks with a dig that were judged. */
    public long judgedTicks() {
        return judgedTicks;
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
