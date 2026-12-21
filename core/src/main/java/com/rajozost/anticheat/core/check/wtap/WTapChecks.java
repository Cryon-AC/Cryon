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
 *
 * <p>WTapD and WTapE judge the same resets over a longer series, against what a 1.8.9 client can do by hand. Only the
 * first sprinting hit on a player counts ({@code EntityOtherPlayerMP.attackEntityFrom} returns true, so
 * {@code attackTargetEntityWithCurrentItem} stops the client's sprint; a mob's returns false), and only resets whose
 * stop no item use caused (a use between the hit and the stop: blockhits are not separable, hands block in the hit
 * tick too).
 * <ul>
 *   <li><b>WTapD</b> (stop locked to the hit): the stop in the hit tick itself, with a start that neither a double tap
 *   nor the server's echo explains. With the sprint key held, the hit's {@code setSprinting(false)} is undone in the
 *   same tick ({@code onLivingUpdate}: not sprinting, forward, sprint key down), so a stop in the hit tick needs W let
 *   go in the very tick of the click. Without the key (double-tap sprinting) every such hit stops the sprint, but the
 *   start then needs a double tap on the ground ({@link #doubleTapStart}) or the server's echo of an earlier start
 *   ({@code S1C}, sprint bit on, processed while not sprinting). A module stops in the hit tick and starts 1-3 ticks
 *   later; a hand W-taps 0-6+ ticks after the click. {@code margin} (13) of the last {@value #LOCK_WINDOW} locked
 *   fails each further locked reset (weight 1; threshold 2.5, decay 1 per other reset).</li>
 *   <li><b>WTapE</b> (fixed delay): the stop the same number of ticks (1+) after the hit in {@code margin} (18) of the
 *   last {@value #LOCK_WINDOW}: a module's fixed "delay after attack" in ticks. Each further reset at that delay fails.</li>
 * </ul>
 * Measured on every bundled trace (190, 2026-12-21): WTapD legit worst 7 of 20 (Vape's sprint reset 13-18); WTapE
 * legit worst 11 of 20. O(1) per packet (WTapE: a histogram of {@value #MAX_DELAY} buckets), fixed arrays.
 */
public final class WTapChecks implements PlayerContext.FlagListener, PlayerContext.TickListener,
        PlayerContext.MotionListener {

    /** Ticks from the first sprinting hit to the stop that still count as the module's reset. */
    static final int FAST_DELAY = 1;
    /** Resets looked at. */
    static final int WINDOW = 10;
    /** Fast resets among the last {@link #WINDOW} from which a fast reset fails. */
    static final int MIN_FAST = 6;
    /** WTapD/E: resets looked at. */
    static final int LOCK_WINDOW = 20;
    /** WTapE: delays from this on share one bucket that never locks. */
    static final int MAX_DELAY = 16;
    /** {@code EntityPlayerSP.sprintToggleTimer} after the first press of a double tap. */
    static final int TOGGLE_TIMER = 7;
    /** Guessed start echoes (no reports): transactions after the start within which the server echoes it. */
    static final int ECHO_GUESS = 3;
    private static final int ECHOES = 8;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.WTAP_A);
    private final SubCheck noStop = new SubCheck(CheckType.WTAP_B);
    private final SubCheck locked = new SubCheck(CheckType.WTAP_D);
    private final SubCheck fixedDelay = new SubCheck(CheckType.WTAP_E);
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

    // WTapD/E.
    /** Tick of the first sprinting attack on a player since the client last started sprinting, or -1. */
    private long playerHitTick = -1;
    /** Tick of the stop after it, or -1. */
    private long playerStopTick = -1;
    /** An item use came between that hit and the stop: the use stopped the sprint (blockhit), not judged. */
    private boolean playerStopItem;
    /** Tick of the last stop of any kind. */
    private long lastStopTick = Long.MIN_VALUE / 2;
    /** Latest first press of a double tap that explains the starts so far (the toggle timer's origin). */
    private long lastPress = Long.MIN_VALUE / 2;
    /** Bit k: on the ground and not sneaking at the end of the tick k + 1 before the current one. */
    private int standBits;
    /** Acked transaction at the end of the previous tick. */
    private long prevTickAcked = -1;
    /** Transactions written before an echo of the own flag byte with the sprint bit on (or a guessed one). */
    private final long[] echoSeqs = new long[ECHOES];
    private int echoNext;
    private int echoCount;
    private final boolean[] lockedRing = new boolean[LOCK_WINDOW];
    private final byte[] delayRing = new byte[LOCK_WINDOW];
    private final int[] delayCounts = new int[MAX_DELAY + 1];
    private int lockCount;
    private int lockNext;
    private int lockedInWindow;
    private long lockJudged;
    private long echoStarts;
    private long doubleTapStarts;
    private int bestLocked;
    private int bestSameDelay;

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
                if (sprinting == 1 && playerHitTick < 0 && player.entities().get(target) != null) {
                    playerHitTick = tick;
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
                playerStopTick = playerHitTick >= 0 ? tick : -1;
                playerStopItem = itemUseSinceHit;
                lastStopTick = tick;
                break;
            case START_SPRINTING:
                judgeRepeat(player, cause);
                boolean doubleTap = doubleTapStart();
                boolean echo = echoStart(player);
                if (playerStopTick >= 0 && !playerStopItem && !player.selfPossiblyRiding()) {
                    judgeLock(player, playerStopTick - playerHitTick, doubleTap, echo);
                }
                if (!player.selfFlagsReported()) {
                    // The server's sprint goes on with this start: its echo follows within a few transactions.
                    addEcho(player.latency().sentSequence());
                }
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
                playerHitTick = -1;
                playerStopTick = -1;
                itemUseSinceHit = false;
                break;
            default:
                break;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        tick++;
        boolean stand = player.self().onGround() && !player.self().sneaking();
        standBits = standBits << 1 | (stand ? 1 : 0);
        prevTickAcked = player.latency().ackedSequence();
    }

    @Override
    public void onServerSelfFlags(PlayerContext player, int flags) {
        if ((flags & 8) != 0) {
            addEcho(player.latency().sentSequence());
        }
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
    }

    private void addEcho(long seq) {
        if (echoCount > 0 && echoSeqs[(echoNext + ECHOES - 1) % ECHOES] == seq) {
            return;
        }
        echoSeqs[echoNext] = seq;
        echoNext = (echoNext + 1) % ECHOES;
        echoCount = Math.min(ECHOES, echoCount + 1);
    }

    /**
     * True if the client may have processed an echo of its flag byte with the sprint bit on in this tick:
     * {@code handleEntityMetadata} sets the sprint flag of a client that is not sprinting, and the tick's
     * {@code onUpdateWalkingPlayer} sends {@code START_SPRINTING} with no key. An echo written after transaction
     * {@code j} is processed after the answer to {@code j} and before the one to {@code j + 1}.
     */
    private boolean echoStart(PlayerContext player) {
        long acked = player.latency().ackedSequence();
        int span = player.selfFlagsReported() ? 1 : ECHO_GUESS;
        for (int i = 0; i < echoCount; i++) {
            long seq = echoSeqs[i];
            if (seq <= acked && prevTickAcked < seq + span) {
                return true;
            }
        }
        return false;
    }

    /**
     * True if a double-tap sprinter (no sprint key) could have sent this tick's start without letting go of the forward
     * key in the tick of the last stop. {@code onLivingUpdate} starts the sprint of a client without the sprint key
     * only on a double tap: on the ground and not sneaking at the end of the last tick, the forward key up then and down
     * now, and the toggle timer (7, counted down at the start of every tick) still running from a first press
     * {@code P <= E - 2}, which needed the ground, no sneak and the forward key up in {@code P - 1}, no sprint and no
     * timer running ({@code P - P' >= 7}). A key let go in the tick of the stop ({@code P - 1} or {@code E - 1} equal to
     * it) is the hand of a W-tap in the hit tick, as locked as a sprint-key holder's: the press must follow
     * {@code stop + 1}. Keeps the latest such press as the timer's origin.
     */
    private boolean doubleTapStart() {
        long e = tick;
        if ((standBits & 1) == 0) {
            return false;
        }
        long sinceStop = e - lastStopTick;
        if (e - lastPress <= TOGGLE_TIMER - 1 && sinceStop >= 2) {
            return true;
        }
        // P in (max(stop + 1, E - 7), E - 2]: k = E - P from 2 to min(E - stop - 1, 7) - 1.
        int maxK = (int) Math.min(sinceStop - 1, TOGGLE_TIMER) - 1;
        for (int k = 2; k <= maxK; k++) {
            // Press P = E - k: bit k holds the end of tick P - 1.
            if ((standBits >>> k & 1) != 0 && e - k - lastPress >= TOGGLE_TIMER) {
                lastPress = e - k;
                return true;
            }
        }
        return false;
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

    /** WTapD and WTapE on one reset after a sprinting hit on a player, {@code delay} ticks from the hit to the stop. */
    private void judgeLock(PlayerContext player, long delay, boolean doubleTap, boolean echo) {
        if (doubleTap) {
            doubleTapStarts++;
        }
        if (echo) {
            echoStarts++;
        }
        boolean isLocked = delay == 0 && !doubleTap && !echo;
        int bucket = (int) Math.min(MAX_DELAY, Math.max(0L, delay));
        if (lockCount == LOCK_WINDOW) {
            if (lockedRing[lockNext]) {
                lockedInWindow--;
            }
            delayCounts[delayRing[lockNext]]--;
        }
        lockedRing[lockNext] = isLocked;
        delayRing[lockNext] = (byte) bucket;
        lockNext = (lockNext + 1) % LOCK_WINDOW;
        lockCount = Math.min(LOCK_WINDOW, lockCount + 1);
        if (isLocked) {
            lockedInWindow++;
        }
        delayCounts[bucket]++;
        lockJudged++;
        bestLocked = Math.max(bestLocked, lockedInWindow);
        boolean fixed = bucket >= 1 && bucket < MAX_DELAY && lockCount == LOCK_WINDOW;
        if (fixed) {
            bestSameDelay = Math.max(bestSameDelay, delayCounts[bucket]);
        }

        CheckSettings d = config.get().get(CheckType.WTAP_D);
        if (d.enabled) {
            if (isLocked && lockedInWindow >= d.margin) {
                locked.fail(player, d, sink, 0.0D, String.format("stopped sprinting in the tick of the hit and started "
                        + "again without a double tap or echo, %d of the last %d resets", lockedInWindow, lockCount));
            } else if (!isLocked) {
                locked.pass(d);
            }
        }
        CheckSettings e = config.get().get(CheckType.WTAP_E);
        if (e.enabled) {
            if (fixed && delayCounts[bucket] >= e.margin) {
                fixedDelay.fail(player, e, sink, 0.0D, String.format("stopped sprinting %d tick%s after the hit in %d of "
                        + "the last %d resets", bucket, bucket == 1 ? "" : "s", delayCounts[bucket], LOCK_WINDOW));
            } else {
                fixedDelay.pass(e);
            }
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.WTAP_A || type == CheckType.WTAP_B || type == CheckType.WTAP_D
                || type == CheckType.WTAP_E;
    }

    public long failures(CheckType type) {
        switch (type) {
            case WTAP_B:
                return noStop.failures();
            case WTAP_D:
                return locked.failures();
            case WTAP_E:
                return fixedDelay.failures();
            default:
                return check.failures();
        }
    }

    public int violations(CheckType type) {
        switch (type) {
            case WTAP_B:
                return noStop.violations();
            case WTAP_D:
                return locked.violations();
            case WTAP_E:
                return fixedDelay.violations();
            default:
                return check.violations();
        }
    }

    /** WTapD/E: resets after a sprinting hit on a player, without an item use. */
    public long lockJudged() {
        return lockJudged;
    }

    /** WTapD: most locked resets in a window of {@value #LOCK_WINDOW}. */
    public int bestLocked() {
        return bestLocked;
    }

    /** WTapE: most resets at one delay (1+) in a full window of {@value #LOCK_WINDOW}. */
    public int bestSameDelay() {
        return bestSameDelay;
    }

    /** WTapD: judged starts a double tap explains. */
    public long doubleTapStarts() {
        return doubleTapStarts;
    }

    /** WTapD: judged starts the server's echo may explain. */
    public long echoStarts() {
        return echoStarts;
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
