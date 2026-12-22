package com.rajozost.anticheat.core.check.wtap;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackCharge;
import com.rajozost.anticheat.core.version.Protocols;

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
 * <p>Each reset that follows a sprinting hit is <i>fast</i> when the stop came in the tick of the first sprinting hit
 * and the start the very next tick (W let go with the click, up for one tick). When {@value #MIN_FAST} or more of the
 * last {@value #WINDOW} judged resets are fast, every further fast reset fails (weight 1; threshold 2.5, decay per slow
 * reset). Vape's sprint reset stops in the hit tick on every fast reset, 39-77 % of its resets; the hands measured do
 * this in 12 % of their resets at most (W let go the tick after the click is as common for them, and was fast before
 * 2026-12-21). The margin holds for whole sessions of the most regular hand, not one window
 * ({@code docs/checks/wtap.md}).
 * <ul>
 *   <li>The server's echo ({@code S1C}, sprint bit on) restarts only a client that does not hold the sprint key
 *   (double-tap sprinting): with the key held a start the tick after the stop needs W pressed again, and with W still
 *   up {@code onLivingUpdate} stops the echo's sprint in the same tick. A client without the key has its sprint stopped
 *   by every sprinting hit on a player in that very tick, so a stop 1+ ticks after such a hit among the last
 *   {@value #LOCK_WINDOW} resets proves the key. Without that proof a fast reset whose start the echo may explain is
 *   not judged (neither fast nor slow).</li>
 *   <li>A stop in the tick an item use started is a blockhit: {@code EntityPlayerSP.onLivingUpdate} scales the input by
 *   0.2 from that very tick on, which stops the sprint, and the start comes when the block is released. Not judged. An
 *   item that is not kept in use (a block, a rod) and a use before or after that tick stopped nothing;
 *   one after the stop may have kept the sprint off, so then only a fast reset is judged.</li>
 * </ul>
 * Exact client ticks are counted from tick-ending flying packets, so ping and jitter do not move them. O(1) per packet,
 * no allocation unless it reports.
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
 * stop no item use caused (a use in the tick of the stop: blockhits are not separable, hands block in the hit
 * tick too).
 * <ul>
 *   <li><b>WTapD</b> (stop locked to the hit): the stop in the hit tick itself, with a start that neither a double tap
 *   nor the server's echo explains. With the sprint key held, the hit's {@code setSprinting(false)} is undone in the
 *   same tick ({@code onLivingUpdate}: not sprinting, forward, sprint key down), so a stop in the hit tick needs W let
 *   go in the very tick of the click. Without the key (double-tap sprinting) every such hit stops the sprint, but the
 *   start then needs a double tap on the ground ({@link #doubleTapStart}) or the server's echo of an earlier start
 *   ({@code S1C}, sprint bit on, processed while not sprinting). A module stops in the hit tick and starts 1-3 ticks
 *   later; a hand W-taps 0-6+ ticks after the click. {@code margin} (18) of the last {@value #LOCK_WINDOW} locked
 *   fails each further locked reset (weight 1; threshold 2.5, decay 1 per other reset).</li>
 *   <li><b>WTapE</b> (fixed delay): the stop the same number of ticks (1+) after the hit in {@code margin} (40) judged
 *   resets in a row: a module's fixed "delay after attack" in ticks. Each further reset at that delay fails.</li>
 * </ul>
 * Measured on every bundled trace (181, 2026-12-21): WTapD worst 7 of 20 for a hand (Vape's sprint reset 13-18); WTapE
 * longest run 5. The margins hold for a whole session, not one window: the overlapping windows of a long fight
 * and a hand's own rhythm (lag-1 correlation) are in the numbers of {@code docs/checks/wtap.md}. O(1) per packet,
 * fixed arrays.
 *
 * <h2>1.9+ clients (ViaVersion)</h2>
 * The sprint rules are 1.8.9's ({@code LocalPlayer.aiStep}, {@code sendIsSprintingIfNeeded}) but for:
 * <ul>
 *   <li>A hit stops the client's sprint only when its attack charge was above 0.9 ({@link AttackCharge}). After any
 *   other hit the server's echo (sprint bit off) stops a client without the sprint key, a round trip later and so
 *   always at about the same delay: WTapD, WTapE and the proof of the sprint key take only surely charged hits.</li>
 *   <li>Any item use from the hit to the start makes the reset a blockhit (offhand and version-dependent uses).</li>
 *   <li>1.14+: a sneaking player keeps a running sprint but cannot start one, so a hit while crouched stops the sprint
 *   of a player who holds every key, and so does the server's echo of the hit when the player crouches after it.
 *   Such resets are not judged.</li>
 *   <li>Double taps: from 1.13 also under water, from 1.21.5 anywhere, from 1.21.9 up to 10 ticks apart
 *   ({@link Protocols#doubleTapNeedsGround}, {@link Protocols#doubleTapTicks}).</li>
 *   <li>A client that skips idle ticks ({@link PlayerContext#skipsTicks}): a reset counts as fast, locked or at a fixed
 *   delay only where every tick from the hit to the start is proven one tick; a reset that was longer for certain is
 *   still a slow one. ViaVersion's idle packets are no ticks.</li>
 * </ul>
 */
public final class WTapChecks implements PlayerContext.FlagListener, PlayerContext.TickListener,
        PlayerContext.MotionListener, PlayerContext.ItemUseListener {

    /** Resets looked at. */
    static final int WINDOW = 16;
    /** Fast resets among the last {@link #WINDOW} from which a fast reset fails. */
    static final int MIN_FAST = 12;
    /** WTapD/E: resets looked at. */
    static final int LOCK_WINDOW = 20;
    /** WTapE: delays from this on never count as fixed. */
    static final int MAX_DELAY = 16;
    /** {@code EntityPlayerSP.sprintToggleTimer} after the first press of a double tap. */
    static final int TOGGLE_TIMER = 7;
    /** 1.13+: how close to gravity's a fall must be to prove the player is not in water. */
    private static final double FALL_EPSILON = 0.01D;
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
    /** Tick of the last use of an item that slows the client (sword block, food, bow) since the sprinting hit, or -1. */
    private long itemUseTick = -1;
    /** The last stop came in the tick of such a use: the use stopped the sprint (blockhit), not judged. */
    private boolean stopItem;
    private long itemResets;
    /** {@link #lockJudged} at the last reset that stopped 1+ ticks after a sprinting hit on a player (sprint key held). */
    private long keyProof = Long.MIN_VALUE / 2;
    private long echoExcused;
    /** Ticks beyond one the spans so far may have held ({@link PlayerContext#tickGap}), summed. */
    private long gaps;
    /** {@link #gaps} at the last first hits, and whether those hits can be judged (see the class comment, 1.9+). */
    private long sprintHitGaps;
    private long playerHitGaps;
    private boolean sprintHitCrouched;
    private boolean playerHitJudged;
    /** Tick of the last hit made while crouched (1.14+). */
    private long crouchedHitTick = Long.MIN_VALUE / 2;
    private long gapExcused;
    /** A start waits for the flying packet of its tick ({@link #judgeStart}), with what it is judged by. */
    private boolean startPending;
    private boolean startEcho;
    private boolean startDoubleTap;
    /** Ticks from the hit on a player to the stop (WTapD/E), or -1: not judged. */
    private long startLock;
    private long startLockGaps;
    /** Ticks from the hit to the stop and from the stop to the start (WTapA), or -1: not judged. */
    private long startReset = -1L;
    private long startAfterStop;
    private boolean startCrouched;
    private long startGaps;
    private double lastY = Double.NaN;
    private double lastDy = Double.NaN;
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
    /** Tick of the last stop of any kind. */
    private long lastStopTick = Long.MIN_VALUE / 2;
    /** Latest first press of a double tap that explains the starts so far (the toggle timer's origin). */
    private long lastPress = Long.MIN_VALUE / 2;
    /** Bit k: on the ground and not sneaking at the end of the tick k + 1 before the current one. */
    private int standBits;
    /** Acked transaction at the end of the previous tick. */
    private long prevTickAcked = -1;
    /** Transactions written before an echo of the own flag byte with the sprint bit on (or a guessed one). */
    private final EchoRing startEchoes = new EchoRing();
    /** 1.14+: echoes with the sprint bit off. */
    private final EchoRing stopEchoes = new EchoRing();
    private final boolean[] lockedRing = new boolean[LOCK_WINDOW];
    /** WTapE: the last judged reset's delay (-1: none yet) and the judged resets in a row at it. */
    private long lastDelay = -1;
    private int delayRun;
    private int lockCount;
    private int lockNext;
    private int lockedInWindow;
    private long lockJudged;
    private long echoStarts;
    private long doubleTapStarts;
    private int bestLocked;
    private int bestFast;
    private int bestDelayRun;

    public WTapChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        switch (cause) {
            case ATTACK:
                if (crouched(player)) {
                    crouchedHitTick = tick;
                }
                if (sprinting == 1 && sprintHitTick < 0) {
                    sprintHitTick = tick;
                    sprintHitGaps = gaps;
                    sprintHitCrouched = crouched(player);
                }
                if (!player.selfFlagsReported()) {
                    // The hit ends the server's sprint: the echo follows within a few transactions.
                    stopEchoes.add(player.latency().sentSequence());
                }
                if (sprinting == 1 && playerHitTick < 0 && player.entities().get(target) != null) {
                    playerHitTick = tick;
                    playerHitGaps = gaps;
                    // Only judged when every span up to the start is one tick, which settles the charge too.
                    playerHitJudged = !Protocols.newerThan18(player.protocol())
                            || AttackCharge.settle(player.attackCharge().last(), 0) == AttackCharge.FULL
                            && !crouched(player);
                }
                break;
            case STOP_SPRINTING:
                judgeRepeat(player, cause);
                sprinting = 0;
                stopTick = sprintHitTick >= 0 ? tick : -1;
                playerStopTick = playerHitTick >= 0 ? tick : -1;
                stopItem = itemUseTick >= 0 && (Protocols.newerThan18(player.protocol()) || itemUseTick == tick);
                // 1.14+: this tick's crouched hit stopped the sprint, whenever the first one came.
                playerHitJudged &= crouchedHitTick != tick;
                // 1.14+: the echo of the hit stops the sprint a round trip later, and a crouched player who holds every
                // key cannot start it again: the same delay after every hit.
                playerHitJudged &= !(crouched(player) && stopEchoes.mayArrive(player, prevTickAcked));
                lastStopTick = tick;
                break;
            case START_SPRINTING:
                judgeRepeat(player, cause);
                boolean doubleTap = doubleTapStart(player.protocol());
                // handleEntityMetadata sets the sprint flag of a client that is not sprinting, and the tick's
                // onUpdateWalkingPlayer sends START_SPRINTING with no key.
                boolean echo = startEchoes.mayArrive(player, prevTickAcked);
                if (startPending) {
                    // Two starts in one tick (no vanilla tick): the first one's span is only known up to here.
                    judgeStart(player, gaps + player.likelyGapAt(player.flagNanos()));
                }
                startPending = true;
                startEcho = echo;
                startDoubleTap = doubleTap;
                startLock = playerStopTick >= 0 && !stopItem && playerHitJudged && !player.selfPossiblyRiding()
                        ? playerStopTick - playerHitTick : -1L;
                startLockGaps = playerHitGaps;
                if (!player.selfFlagsReported()) {
                    // The server's sprint goes on with this start: its echo follows within a few transactions.
                    startEchoes.add(player.latency().sentSequence());
                }
                if (stopTick >= 0) {
                    boolean fast = stopTick == sprintHitTick && tick - stopTick <= 1;
                    if (stopItem || itemUseTick >= 0
                            && (!fast || Protocols.newerThan18(player.protocol()))) {
                        // Blockhit: the item use slowed the input and stopped the sprint, or kept it off, not a W-tap.
                        itemResets++;
                    } else {
                        startReset = stopTick - sprintHitTick;
                        startAfterStop = tick - stopTick;
                        startCrouched = sprintHitCrouched;
                        startGaps = sprintHitGaps;
                    }
                }
                sprinting = 1;
                sprintHitTick = -1;
                itemUseTick = -1;
                stopTick = -1;
                playerHitTick = -1;
                playerStopTick = -1;
                break;
            default:
                break;
        }
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        // A block, a snowball or a rod is not kept in use and slows nobody.
        if (sprintHitTick >= 0 && (kind != ConnectionEvents.USE_NONE
                || Protocols.newerThan18(player.protocol()))) {
            itemUseTick = tick;
        }
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        int gap = player.tickGap();
        gaps += player.likelyGap();
        if (startPending) {
            // What the reset took is known with the flying packet: its move may prove that no tick was skipped.
            judgeStart(player, gaps);
        }
        if (gap > 0 && player.skipsTicks() && player.tickStatusOnly()) {
            // The translator's idle packet, no tick of the client.
            return;
        }
        tick++;
        boolean stand = !player.self().sneaking() && mayDoubleTap(player);
        standBits = standBits << 1 | (stand ? 1 : 0);
        prevTickAcked = player.latency().ackedSequence();
    }

    /** The start of this tick; {@code open}: {@link #gaps} up to it, 0 more than at the hit when every span was a tick. */
    private void judgeStart(PlayerContext player, long open) {
        startPending = false;
        if (startLock >= 0L && open == startLockGaps) {
            judgeLock(player, startLock, startDoubleTap, startEcho);
        }
        if (startReset >= 0L) {
            judge(player, startReset, startAfterStop, startEcho, !startCrouched && open == startGaps);
            startReset = -1L;
        }
    }

    /** Whether a double tap could start the sprint in the next tick, as far as the player's place goes. */
    private boolean mayDoubleTap(PlayerContext player) {
        int protocol = player.protocol();
        if (!Protocols.newerThan18(protocol)) {
            return player.self().onGround();
        }
        double y = player.self().y();
        double dy = y - lastY;
        // 1.13+ also start it with the eyes in water, which only the server's world shows: not while falling freely.
        boolean falls = Math.abs(dy - (lastDy - 0.08D) * 0.98D) < FALL_EPSILON;
        lastY = y;
        lastDy = dy;
        return player.self().onGround() || !Protocols.doubleTapNeedsGround(protocol) || Protocols.swims(protocol) && !falls;
    }

    /** 1.14+: crouched in the tick of this packet, which keeps the sprint key from starting a sprint again. */
    private static boolean crouched(PlayerContext player) {
        return Protocols.sneakSlowsByPose(player.protocol()) && player.self().sneaking();
    }

    @Override
    public void onServerSelfFlags(PlayerContext player, int flags) {
        ((flags & 8) != 0 ? startEchoes : stopEchoes).add(player.latency().sentSequence());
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

    /** The last echoes of the player's own flag byte, by the last transaction written before each. */
    private static final class EchoRing {
        private final long[] seqs = new long[ECHOES];
        private int next;
        private int count;

        void add(long seq) {
            if (count > 0 && seqs[(next + ECHOES - 1) % ECHOES] == seq) {
                return;
            }
            seqs[next] = seq;
            next = (next + 1) % ECHOES;
            count = Math.min(ECHOES, count + 1);
        }

        /**
         * True if the client may have processed one of them in this tick: an echo written after transaction {@code j} is
         * processed after the answer to {@code j} and before the one to {@code j + 1}.
         */
        boolean mayArrive(PlayerContext player, long prevTickAcked) {
            long acked = player.latency().ackedSequence();
            int span = player.selfFlagsReported() ? 1 : ECHO_GUESS;
            for (int i = 0; i < count; i++) {
                if (seqs[i] <= acked && prevTickAcked < seqs[i] + span) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * True if a double-tap sprinter (no sprint key) could have sent this tick's start without letting go of the forward
     * key in the tick of the last stop. {@code onLivingUpdate} starts the sprint of a client without the sprint key
     * only on a double tap: on the ground and not sneaking at the end of the last tick, the forward key up then and down
     * now, and the toggle timer (7, counted down at the start of every tick) still running from a first press
     * {@code P <= E - 2}, which needed the ground, no sneak and the forward key up in {@code P - 1}, no sprint and no
     * timer running ({@code P - P' >= 7}). A key let go in the tick of the stop ({@code P - 1} or {@code E - 1} equal to
     * it) is the hand of a W-tap in the hit tick, as locked as a sprint-key holder's: the press must follow
     * {@code stop + 1}. Keeps the latest such press as the timer's origin. 1.21.9+ players choose the timer (up to
     * 10): any that fits counts.
     */
    private boolean doubleTapStart(int protocol) {
        long e = tick;
        int timer = Protocols.doubleTapTicks(protocol);
        boolean chosen = timer != TOGGLE_TIMER;
        if ((standBits & 1) == 0) {
            return false;
        }
        long sinceStop = e - lastStopTick;
        if (e - lastPress <= timer - 1 && sinceStop >= 2) {
            return true;
        }
        // P in (max(stop + 1, E - 7), E - 2]: k = E - P from 2 to min(E - stop - 1, 7) - 1.
        int maxK = (int) Math.min(sinceStop - 1, timer) - 1;
        for (int k = 2; k <= maxK; k++) {
            // Press P = E - k: bit k holds the end of tick P - 1.
            if ((standBits >>> k & 1) != 0 && e - k - lastPress >= (chosen ? k + 1 : timer)) {
                lastPress = e - k;
                return true;
            }
        }
        return false;
    }

    /** {@link PlayerContext#newEntitySeq} at the last judged sprint action. */
    private long repeatEntitySeq = Long.MIN_VALUE;

    private void judgeRepeat(PlayerContext player, PlayerContext.FlagCause cause) {
        PlayerContext.FlagCause last = lastSprintAction;
        if (player.latency().ackedSequence() <= player.newEntitySeq()) {
            // Maybe still the player entity before the join or respawn.
            lastSprintAction = null;
            return;
        }
        if (repeatEntitySeq != player.newEntitySeq()) {
            // The first action certainly of the new player entity, which starts without a sprint: the last one was the
            // old entity's (a world change in the middle of a sprint).
            repeatEntitySeq = player.newEntitySeq();
            last = null;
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

    /** {@code exact}: every tick from the hit to the start is proven, and the hit was no crouched one (1.9+). */
    private void judge(PlayerContext player, long delay, long gap, boolean echo, boolean exact) {
        CheckSettings s = config.get().get(CheckType.WTAP_A);
        if (!s.enabled) {
            return;
        }
        boolean fast = delay == 0 && gap <= 1;
        if (fast && !exact) {
            gapExcused++;
            return;
        }
        if (fast && echo && !keyHeld()) {
            // No sprint key proven: the server's echo may have started the sprint with W held. Not judged (neither fast
            // nor slow), so a module that never shows the key is judged by the resets the echo does not explain.
            echoExcused++;
            return;
        }
        judged++;
        if (windowCount == WINDOW && window[windowNext]) {
            fastInWindow--;
        }
        window[windowNext] = fast;
        windowNext = (windowNext + 1) % WINDOW;
        windowCount = Math.min(WINDOW, windowCount + 1);
        if (fast) {
            fastInWindow++;
            bestFast = Math.max(bestFast, fastInWindow);
        }
        if (fast && fastInWindow >= MIN_FAST) {
            check.fail(player, s, sink, 0.0D, String.format("sprint reset in the tick of the hit and back the next "
                    + "tick, %d of the last %d resets like that", fastInWindow, windowCount));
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
        if (lockCount == LOCK_WINDOW && lockedRing[lockNext]) {
            lockedInWindow--;
        }
        lockedRing[lockNext] = isLocked;
        lockNext = (lockNext + 1) % LOCK_WINDOW;
        lockCount = Math.min(LOCK_WINDOW, lockCount + 1);
        if (isLocked) {
            lockedInWindow++;
        }
        lockJudged++;
        if (delay >= 1) {
            keyProof = lockJudged;
        }
        bestLocked = Math.max(bestLocked, lockedInWindow);
        boolean fixed = delay >= 1 && delay < MAX_DELAY;
        delayRun = fixed && delay == lastDelay ? delayRun + 1 : fixed ? 1 : 0;
        lastDelay = delay;
        bestDelayRun = Math.max(bestDelayRun, delayRun);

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
            if (fixed && delayRun >= e.margin) {
                fixedDelay.fail(player, e, sink, 0.0D, String.format("stopped sprinting %d tick%s after the hit in %d "
                        + "resets in a row", delay, delay == 1 ? "" : "s", delayRun));
            } else {
                fixedDelay.pass(e);
            }
        }
    }

    /**
     * True if one of the last {@value #LOCK_WINDOW} resets after a sprinting hit on a player stopped 1+ ticks after the
     * hit: a client without the sprint key stops in the hit tick ({@code attackTargetEntityWithCurrentItem}), so this
     * one held it, and an echo cannot have started its sprint.
     */
    private boolean keyHeld() {
        return lockJudged - keyProof < LOCK_WINDOW;
    }

    public int bestFast() {
        return bestFast;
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

    /** WTapE: most judged resets in a row at one delay (1+). */
    public int bestDelayRun() {
        return bestDelayRun;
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

    /** WTapA: resets in the hit tick that the server's echo may have started (no sprint key proven); not judged. */
    public long echoExcused() {
        return echoExcused;
    }

    /** WTapA: fast-looking resets of a 1.9+ client with ticks it may have skipped or a crouched hit; not judged. */
    public long gapExcused() {
        return gapExcused;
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
