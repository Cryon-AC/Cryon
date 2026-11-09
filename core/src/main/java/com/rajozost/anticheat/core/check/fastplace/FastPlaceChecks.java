package com.rajozost.anticheat.core.check.fastplace;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * FastPlaceA and FastPlaceB: block clicks ({@code C08} with a face) a 1.8.9 client cannot send. See
 * {@code docs/checks/fastplace.md}.
 *
 * <p>The client handles right clicks in {@code Minecraft.runTick()}: it picks the block under the crosshair once
 * ({@code getMouseOver(1.0F)}, "pick"), then calls {@code rightClickMouse()} once per mouse press of the tick and, while
 * the button is held, once more when {@code rightClickDelayTimer} is 0. Every call sets the timer to 4 and the timer
 * counts down once per tick, so a held button clicks every 4th tick. The flying packet of the tick is sent after the
 * clicks, so the {@code C08}s between two tick-ending flying packets are one tick's clicks.
 * <ul>
 *   <li><b>FastPlaceA</b>: block clicks exactly one tick apart, {@value #STREAK} times in a row (20 per second without
 *       a gap or a double click in one tick). A held button gives one per 4 ticks; FastPlace with delay 0 gives one per
 *       tick for as long as the button is held. Pressing the button by hand that steadily 20 times a second is
 *       possible only by chance: fast clickers (butterfly, jitter) put two presses in one tick or skip a tick.
 *       Cadences of 2 and 3 ticks (FastPlace delay 1-2) are not judged: a steady clicker at 7-10 cps gives them
 *       too.</li>
 *   <li><b>FastPlaceB</b>: two block clicks in one tick at different blocks, faces or cursor points. One tick's clicks
 *       all use the same pick, so they all carry the same position, face and hit point (Scaffold/multi-place that
 *       places several blocks per tick). Exact, no timing.</li>
 * </ul>
 * Ticks are counted from flying packets, so lag and packet bursts do not change a cadence. A span in which the client
 * may have looked through another entity (S43, no flying packets) ends every run. O(1) per packet, no allocation
 * until a report.
 */
public final class FastPlaceChecks implements PlayerContext.PlaceListener, PlayerContext.TickListener {

    /** One-tick intervals in a row from which FastPlaceA fails (plus the setting's margin, rounded). */
    public static final int STREAK = 8;
    /** Run length at which a FastPlaceA failure gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT = 2.0D * STREAK;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    /** Tick-ending flying packets seen; block clicks before the next one belong to tick {@code ticks}. */
    private long ticks;

    // FastPlaceA
    private long lastPlaceTick = Long.MIN_VALUE;
    private int run;
    private int longestRun;
    private long judged;

    // FastPlaceB: the first target of this tick.
    private int pendingFace = -1;
    private long targetTick = Long.MIN_VALUE;
    private int targetX;
    private int targetY;
    private int targetZ;
    private int targetFace;
    private int targetCursor;
    private long targets;

    private final double[] buffers = new double[2];
    private final int[] violations = new int[2];
    private final long[] failures = new long[2];

    public FastPlaceChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.cameraAwayThisTick()) {
            // Clicks of many ticks may have arrived without flying packets between them.
            lastPlaceTick = Long.MIN_VALUE;
            run = 0;
            targetTick = Long.MIN_VALUE;
        }
        ticks++;
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        pendingFace = face;
        judged++;
        long interval = lastPlaceTick == Long.MIN_VALUE ? -1 : ticks - lastPlaceTick;
        lastPlaceTick = ticks;
        if (interval != 1) {
            // A double click in one tick, a gap, or the first click: the run of one-tick clicks ends.
            if (run > 0) {
                pass(0, config.get().get(CheckType.FASTPLACE_A));
            }
            run = 0;
            return;
        }
        run++;
        if (run > longestRun) {
            longestRun = run;
        }
        CheckSettings s = config.get().get(CheckType.FASTPLACE_A);
        if (!s.enabled || run < STREAK + (int) Math.round(s.margin)) {
            return;
        }
        fail(player, 0, s, run, String.format("%d block clicks in a row one tick apart (held: 4 ticks)", run + 1));
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        int face = pendingFace;
        pendingFace = -1;
        if (face < 0) {
            return;
        }
        int cursor = (cursorX & 0xFF) << 16 | (cursorY & 0xFF) << 8 | (cursorZ & 0xFF);
        if (targetTick != ticks) {
            targetTick = ticks;
            targetX = x;
            targetY = y;
            targetZ = z;
            targetFace = face;
            targetCursor = cursor;
            return;
        }
        targets++;
        CheckSettings s = config.get().get(CheckType.FASTPLACE_B);
        if (x == targetX && y == targetY && z == targetZ && face == targetFace && cursor == targetCursor) {
            pass(1, s);
            return;
        }
        if (!s.enabled) {
            return;
        }
        fail(player, 1, s, FULL_WEIGHT_AT, String.format("clicked %d,%d,%d face %d after %d,%d,%d face %d in one tick",
                x, y, z, face, targetX, targetY, targetZ, targetFace));
    }

    private void pass(int i, CheckSettings s) {
        buffers[i] = Math.max(0.0D, buffers[i] - s.decay);
    }

    private void fail(PlayerContext player, int i, CheckSettings s, double magnitude, String detail) {
        failures[i]++;
        buffers[i] = Math.min(2.0D * s.threshold, buffers[i] + 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT));
        boolean confirmed = buffers[i] >= s.threshold;
        if (confirmed) {
            violations[i]++;
        }
        sink.onViolation(new Violation(i == 0 ? CheckType.FASTPLACE_A : CheckType.FASTPLACE_B, player.uuid(),
                player.name(), (int) failures[i], confirmed, buffers[i], magnitude, detail,
                player.latency().medianRttNanos()));
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    private static int index(CheckType type) {
        if (type == CheckType.FASTPLACE_A) {
            return 0;
        }
        if (type == CheckType.FASTPLACE_B) {
            return 1;
        }
        throw new IllegalArgumentException(type.id() + " is not a FastPlace check");
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.FASTPLACE_A || type == CheckType.FASTPLACE_B;
    }

    /** Block clicks seen (FastPlaceA judges every one). */
    public long judged() {
        return judged;
    }

    /** Block clicks FastPlaceB compared with an earlier click of the same tick. */
    public long sameTickClicks() {
        return targets;
    }

    /** Longest run of one-tick intervals seen. */
    public int longestRun() {
        return longestRun;
    }

    public double buffer(CheckType type) {
        return buffers[index(type)];
    }

    public int violations(CheckType type) {
        return violations[index(type)];
    }

    public long failures(CheckType type) {
        return failures[index(type)];
    }
}
