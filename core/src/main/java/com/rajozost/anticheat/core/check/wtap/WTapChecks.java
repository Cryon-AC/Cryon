package com.rajozost.anticheat.core.check.wtap;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * WTapA: sprint resets after hits that are too fast and too regular for a hand. See {@code docs/checks/wtap.md}.
 *
 * <p>A 1.8 server gives the extra sprint knockback only to the first hit after the player started sprinting (the hit
 * stops the server's sprint flag), so players reset the sprint between hits: they let go of W (the client sends
 * {@code STOP_SPRINTING}) and press it again ({@code START_SPRINTING}). A WTap/SprintReset module does that itself on
 * every hit: it stops in the tick of the hit or the next one and starts again the tick after. A human's resets come
 * at varying delays after the hit, and letting go of W for a single tick is rare.
 *
 * <p>Each reset that follows a sprinting hit is <i>fast</i> when the stop came at most {@value #FAST_DELAY} tick after
 * the first sprinting hit and the start the very next tick. When {@value #MIN_FAST} or more of the last
 * {@value #WINDOW} resets are fast, every further fast reset fails (weight 1; threshold 2.5, decay per slow reset).
 * A reset with an item use after the hit is a blockhit: {@code EntityPlayerSP.onLivingUpdate} scales the input by 0.2
 * while the item is in use, which stops the sprint, and the start comes when the block is released. Those are not judged.
 * Legit worst on every trace: 5 of 10 (a fast human W-tapper); Vape's sprint reset: 7-10 of 10. Exact client ticks are
 * counted from tick-ending flying packets, so ping and jitter do not move them. O(1) per packet, no allocation unless
 * it reports.
 *
 * <p>WTapB (NoStop): the same sprint action twice in a row. {@code EntityPlayerSP.onUpdateWalkingPlayer} sends
 * {@code START_SPRINTING} only when {@code isSprinting() != serverSprintState} and then sets {@code serverSprintState},
 * so one player entity alternates START and STOP. A NoStop module keeps the sprint on and sends {@code START_SPRINTING}
 * again after hits, so the server (whose sprint the hit stopped) gives every hit the sprint knockback without a
 * {@code STOP_SPRINTING} that WTapA, BadPacketsF or SpeedC could see. A new entity (join, {@code S07}) starts with
 * {@code serverSprintState} false, so the state is forgotten until the client answers a transaction written after it.
 * Exact.
 */
public final class WTapChecks implements PlayerContext.FlagListener, PlayerContext.TickListener {

    /** Ticks from the first sprinting hit to the stop that still count as the module's reset. */
    static final int FAST_DELAY = 1;
    /** Resets looked at. */
    static final int WINDOW = 10;
    /** Fast resets among the last {@link #WINDOW} from which a fast reset fails. */
    static final int MIN_FAST = 7;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.WTAP_A);
    private final SubCheck noStop = new SubCheck(CheckType.WTAP_B);
    /** WTapB: the last sprint action of this player entity, as a {@link PlayerContext.FlagCause}, or null. */
    private PlayerContext.FlagCause lastSprintAction;
    private long judgedActions;

    private long tick;
    /** 1 sprinting, 0 not, -1 unknown (no sprint action seen yet). */
    private int sprinting = -1;
    /** Tick of the first attack since the client last started sprinting, or -1. */
    private long sprintHitTick = -1;
    /** Tick of the stop after a sprinting hit, or -1. */
    private long stopTick = -1;
    /** The client started using an item (sword block, food, bow) since the sprinting hit. */
    private boolean itemUseSinceHit;
    private long itemResets;
    private final boolean[] window = new boolean[WINDOW];
    private int windowCount;
    private int windowNext;
    private int fastInWindow;
    private long judged;

    public WTapChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        switch (cause) {
            case ATTACK:
                if (sprinting == 1 && sprintHitTick < 0) {
                    sprintHitTick = tick;
                }
                break;
            case USE_ITEM:
                if (sprintHitTick >= 0) {
                    itemUseSinceHit = true;
                }
                break;
            case STOP_SPRINTING:
                judgeRepeat(player, cause);
                sprinting = 0;
                stopTick = sprintHitTick >= 0 ? tick : -1;
                break;
            case START_SPRINTING:
                judgeRepeat(player, cause);
                if (stopTick >= 0) {
                    if (itemUseSinceHit) {
                        // Blockhit: the item use slowed the input and stopped the sprint, not a W-tap.
                        itemResets++;
                    } else {
                        judge(player, stopTick - sprintHitTick, tick - stopTick);
                    }
                }
                sprinting = 1;
                sprintHitTick = -1;
                stopTick = -1;
                itemUseSinceHit = false;
                break;
            default:
                break;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        tick++;
    }

    private void judgeRepeat(PlayerContext player, PlayerContext.FlagCause cause) {
        PlayerContext.FlagCause last = lastSprintAction;
        if (player.latency().ackedSequence() <= player.newEntitySeq()) {
            // Maybe still the player entity before the join or respawn.
            lastSprintAction = null;
            return;
        }
        lastSprintAction = cause;
        if (last == null) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.WTAP_B);
        if (!s.enabled) {
            return;
        }
        judgedActions++;
        if (cause == last) {
            noStop.fail(player, s, sink, 0.0D, cause == PlayerContext.FlagCause.START_SPRINTING
                    ? "NoStop: started sprinting again without stopping" : "stopped sprinting again without starting");
        } else {
            noStop.pass(s);
        }
    }

    private void judge(PlayerContext player, long delay, long gap) {
        CheckSettings s = config.get().get(CheckType.WTAP_A);
        if (!s.enabled) {
            return;
        }
        judged++;
        boolean fast = delay <= FAST_DELAY && gap <= 1;
        if (windowCount == WINDOW && window[windowNext]) {
            fastInWindow--;
        }
        window[windowNext] = fast;
        windowNext = (windowNext + 1) % WINDOW;
        windowCount = Math.min(WINDOW, windowCount + 1);
        if (fast) {
            fastInWindow++;
        }
        if (fast && fastInWindow >= MIN_FAST) {
            check.fail(player, s, sink, 0.0D, String.format("sprint reset %d tick%s after the hit and back the next "
                    + "tick, %d of the last %d resets like that", delay, delay == 1 ? "" : "s", fastInWindow,
                    windowCount));
        } else if (!fast) {
            check.pass(s);
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.WTAP_A || type == CheckType.WTAP_B;
    }

    /** WTapB: sprint actions judged against the one before. */
    public long judgedActions() {
        return judgedActions;
    }

    public long noStopFailures() {
        return noStop.failures();
    }

    public int noStopViolations() {
        return noStop.violations();
    }

    /** Sprint resets after a sprinting hit. */
    public long judged() {
        return judged;
    }

    /** Sprint resets after a sprinting hit that an item use (blockhit) caused; not judged. */
    public long itemResets() {
        return itemResets;
    }

    /** Fast resets among the last {@link #WINDOW}. */
    public int fastInWindow() {
        return fastInWindow;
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
