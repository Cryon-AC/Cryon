package com.rajozost.anticheat.core.check.hitselect;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ReachScan;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackCharge;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Supplier;

/**
 * HitSelectA: the player never clicks while the target cannot take damage, and clicks again exactly when it can. See
 * {@code docs/checks/hitselect.md}.
 */
public final class HitSelectChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.FlagListener, PlayerContext.MotionListener, PlayerContext.ItemUseListener,
        PlayerContext.DigListener {

    /** Ticks of hurt resistance after a landed hit in which another hit does nothing. */
    static final int RESIST_TICKS = 10;
    /** Last tick after {@link #RESIST_TICKS} that still counts as on time. */
    static final int ON_TIME_SLACK = 2;
    /**
     * The same for 1.9+: the sword rhythm those clients teach (charge full after 20 / 1.6 = 12.5 ticks) puts half of a
     * legit hand's hits in tick 12.
     */
    static final int ON_TIME_SLACK_MODERN = 1;
    /** Samples judged at once. */
    static final int WINDOW = 20;
    /** Samples between two failures while the window holds. */
    static final int FAIL_EVERY = 5;
    /** Ticks after a landed hit after which an open sample is dropped (the fight paused). */
    static final int MAX_AGE = 30;
    static final double REACH = 3.0D;
    /** HitSelectB: silent ticks next to a player before the hit. */
    static final int FIRST_SILENT = 10;
    /**
     * 1.9+: hands keep the attack cooldown's rhythm (a sword 12.5 ticks, an axe up to 25) even where ViaVersion takes the
     * cooldown away, so only a longer silence is one that waits.
     */
    static final int FIRST_SILENT_MODERN = 30;
    /** HitSelectB: most ticks from the processed hit to the first click that count as fast. */
    static final int FIRST_REACT = 1;
    /** HitSelectB: the player's silences next to a player that are kept to tell how they end. */
    static final int SILENCES = 64;
    /** HitSelectB: a module's share of fast engagements: over 12 clicks a second all of them, over 8 0.8, over 6 0.6. */
    static final double FIRST_SHARE = 0.7D;
    /** HitSelectB: a silence that ends in time by itself more often than this is not judged: a fast click tells little. */
    static final double FIRST_CHANCE = 0.25D;
    /** HitSelectB: the evidence a fast engagement fails from: 100,000 to 1 against the player's own silences. */
    static final double FIRST_EVIDENCE = Math.log(100_000.0D);
    /** Evidence beyond {@link #FIRST_EVIDENCE} is not kept, so a few slow engagements end it. */
    private static final double FIRST_EVIDENCE_MAX = FIRST_EVIDENCE + 3.0D;
    /** Before any silence is known one in eight is taken to end in time by itself; it weighs like four silences. */
    private static final double CHANCE_ENDED = 0.5D;
    private static final double CHANCE_SEEN = 4.0D;
    /** HitSelectB: ticks after the hit after which the engagement is dropped. */
    private static final int FIRST_MAX = 20;
    /** Targets remembered for their last landed hit. */
    private static final int TARGETS = 8;

    private final SubCheck check = sub(CheckType.HITSELECT_A);
    private final SubCheck first = sub(CheckType.HITSELECT_B);
    private final CancelledHits cancelledHits = new CancelledHits(sub(CheckType.HITSELECT_C));

    // HitSelectB state.
    private boolean usingItem;
    /** The use goes on until the client has processed the server packet after this transaction, or -1. */
    private long useEndSeq = -1L;
    /** A right click with an item came in this tick, kept in use or not. */
    private boolean usedItem;
    private int silent;
    private boolean kbPending;
    private long kbSeq;
    private long kbTick = -1;
    /** Silent ticks when the client processed the hit of {@link #kbTick}. */
    private int silentAtKb;
    /** {@link #gaps} before the span {@link #kbTick} closed, and {@link TickSpans#skipClockFloor} at it. */
    private long kbGaps;
    private double kbFloor;
    /** Ticks of the last silences that lasted {@link #firstSilent} or more; negative: not ended by a click. */
    private final int[] silences = new int[SILENCES];
    private int silenceCount;
    private int silenceNext;
    private double evidence;
    private double mostEvidence;
    private long engagements;
    private long fastEngagements;
    private final ReachScan near = new ReachScan(REACH);

    private long tick;
    /** Ticks beyond one the spans so far may have held ({@link TickSpans#tickGap}), summed. */
    private long gaps;
    /** {@link #gaps} before the span this tick closes. */
    private long gapsBefore;
    private final int[] targetIds = new int[TARGETS];
    /** Tick of the last hit that landed, or that may have. */
    private final long[] landedTicks = new long[TARGETS];
    /** {@link #gapsBefore} and {@link TickSpans#skipClockFloor} at that hit. */
    private final long[] landedGaps = new long[TARGETS];
    private final double[] landedFloor = new double[TARGETS];
    /** That hit may have landed or not (its age was a range around {@link #RESIST_TICKS}). */
    private final boolean[] landedUnsure = new boolean[TARGETS];
    private int targetNext;
    /** Attacks of the span this tick closes on entities the client was sent, in order. */
    private final int[] attacked = new int[8];
    private int attackedCount;
    private int knownAttacks;

    private boolean sampleOpen;
    private int sampleTarget;
    private long sampleStart;
    /** {@link #gapsBefore} and {@link TickSpans#skipClockFloor} at the sample's hit. */
    private long sampleGaps;
    private double sampleFloor;
    /** Samples left out because their age was a range (skipped ticks). */
    private long inexactSamples;

    private final boolean[] early = new boolean[WINDOW];
    private final boolean[] onTime = new boolean[WINDOW];
    private int count;
    private int next;
    private int earlyInWindow;
    private int onTimeInWindow;
    private long samples;
    private long nextFail;
    private int bestOnTime;

    public HitSelectChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.HITSELECT_A, CheckType.HITSELECT_B, CheckType.HITSELECT_C);
        java.util.Arrays.fill(targetIds, Integer.MIN_VALUE);
    }

    /**
     * An attack on an id the server never spawned for the client (it ignores it) is no click on a target: one per landed
     * hit used to count as early and kept HitSelectA from judging (review 2026-12-20).
     */
    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause != PlayerContext.FlagCause.ATTACK
                || player.entities().get(target) == null && player.mobs().get(target) == null) {
            return;
        }
        knownAttacks++;
        if (attackedCount < attacked.length) {
            attacked[attackedCount++] = target;
        }
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        cancelledHits.dug(player, action);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        gapsBefore = gaps;
        gaps += player.spans().likelyGap();
        if (!player.skipsTicks() || !player.tickStatusOnly()) {
            // Not for the translator's idle packet, which is no tick of the client.
            tick++;
        }
        boolean usable = player.self().hasPosition() && !player.selfPossiblyRiding()
                && player.camera().cameraEntityId() < 0;
        boolean clicked = player.clicks().clicksThisTick() > 0 || knownAttacks > 0;
        if (sampleOpen) {
            long age = tick - sampleStart;
            // clickMouse sends C02 on what the mouse-over holds: a swing alone while every legitimate look held the
            // target is no vanilla click (a fake one to look like a hand clicking into the span).
            boolean fake = clicked && knownAttacks == 0 && age < RESIST_TICKS && player.clickPickedProbe();
            if (!usable || !clicksFreely(player)) {
                sampleOpen = false;
            } else if (clicked && !fake) {
                long most = age + player.spans().skippedSince(gaps - sampleGaps, sampleFloor);
                int late = RESIST_TICKS + slack(player);
                // A range counts where all of it is early, on time or late.
                if (most == age || most < RESIST_TICKS || age > late || age >= RESIST_TICKS && most <= late) {
                    record(player, age);
                } else {
                    inexactSamples++;
                }
                sampleOpen = false;
            } else if (age < RESIST_TICKS && !certainlyInReach(player, sampleTarget)) {
                sampleOpen = false;
            } else if (age > MAX_AGE) {
                sampleOpen = false;
            }
        }
        // An item swings too, and any attack may be the click's.
        if (!usedItem && player.clicks().movementAttacksThisTick() == 0 && player.clickPickedProbe()) {
            cancelledHits.swung(player, tick);
        }
        for (int i = 0; i < attackedCount; i++) {
            int id = attacked[i];
            cancelledHits.hit(player, settings(CheckType.HITSELECT_C), sink, id, tick);
            hit(player, id, usable);
        }
        attackedCount = 0;
        knownAttacks = 0;
        // A sample's target is the player hit last, too.
        player.probePick(cancelledHits.probe(tick));
        firstHit(player, usable, clicked);
        usedItem = false;
    }

    /** A hit on {@code id} this tick: one that surely landed, with the target in reach, opens a sample. */
    private void hit(PlayerContext player, int id, boolean usable) {
        int slot = slotOf(id);
        if (slot < 0) {
            slot = targetNext;
            targetNext = (targetNext + 1) % TARGETS;
            targetIds[slot] = id;
            landedTicks[slot] = Long.MIN_VALUE / 2;
            landedGaps[slot] = 0L;
            landedUnsure[slot] = false;
        }
        long age = tick - landedTicks[slot];
        if (age >= RESIST_TICKS) {
            landedTicks[slot] = tick;
            landedGaps[slot] = gapsBefore;
            landedFloor[slot] = player.spans().skipClockFloor();
            landedUnsure[slot] = false;
            if (usable && clicksFreely(player) && certainlyInReach(player, id)) {
                sampleOpen = true;
                sampleTarget = id;
                sampleStart = tick;
                sampleGaps = gapsBefore;
                sampleFloor = landedFloor[slot];
            }
        } else if (landedUnsure[slot]
                || age + player.spans().skippedSince(gaps - landedGaps[slot], landedFloor[slot]) >= RESIST_TICKS) {
            // It may have landed: the next sure one is 10 ticks after it.
            landedTicks[slot] = tick;
            landedGaps[slot] = gapsBefore;
            landedFloor[slot] = player.spans().skipClockFloor();
            landedUnsure[slot] = true;
        }
    }

    private void firstHit(PlayerContext player, boolean usable, boolean clicked) {
        if (!usable) {
            silent = 0;
            kbPending = false;
            kbTick = -1;
            return;
        }
        if (useEndSeq >= 0L && player.latency().ackedSequence() > useEndSeq) {
            usingItem = false;
            useEndSeq = -1L;
        }
        int enough = firstSilent(player);
        if (kbPending && player.latency().ackedSequence() > kbSeq) {
            kbPending = false;
            // The silence the client itself saw: one that ended between the server's hit and its arrival is no waiting.
            if (silent >= enough && kbTick < 0) {
                kbTick = tick;
                silentAtKb = silent;
                kbGaps = gapsBefore;
                kbFloor = player.spans().skipClockFloor();
            }
        }
        if (kbTick >= 0) {
            int react = (int) (tick - kbTick);
            if (clicked) {
                if (react > FIRST_REACT || react + player.spans().skippedSince(gaps - kbGaps, kbFloor) <= FIRST_REACT) {
                    judgeFirst(player, react);
                }
                ended(silentAtKb + react);
                kbTick = -1;
                silent = 0;
                return;
            }
            if (react > FIRST_MAX) {
                ended(-(silentAtKb + react));
                kbTick = -1;
                silent = 0;
            }
        }
        if (clicked || usingItem || usedItem) {
            if (silent >= enough && kbTick < 0) {
                ended(clicked ? silent : -silent);
            }
            silent = 0;
            return;
        }
        if (near.anyone(player)) {
            silent++;
        } else {
            if (silent >= enough && kbTick < 0) {
                ended(-silent);
            }
            silent = 0;
        }
    }

    /** A silence next to a player ended after {@code ticks} by a click, or in another way after {@code -ticks}. */
    private void ended(int ticks) {
        silences[silenceNext] = ticks;
        silenceNext = (silenceNext + 1) % SILENCES;
        silenceCount = Math.min(SILENCES, silenceCount + 1);
    }

    /**
     * The chance that a silence of this player that lasted {@code ticks} ends by a click within {@link #FIRST_REACT} ticks
     * more by itself: the share of the kept ones that did, hit or not. A hit that has nothing to do with the click finds
     * it as often as that.
     */
    private double chance(int ticks) {
        double seen = CHANCE_SEEN;
        double ended = CHANCE_ENDED;
        for (int i = 0; i < silenceCount; i++) {
            int s = silences[i];
            if (s >= ticks && s <= ticks + FIRST_REACT) {
                seen++;
                ended++;
            } else if (Math.abs(s) > ticks + FIRST_REACT) {
                seen++;
            }
        }
        return ended / seen;
    }

    private static int firstSilent(PlayerContext player) {
        // A mace on a modern server charges for 34 ticks.
        return Protocols.newerThan18(player.protocol())
                ? Math.max(FIRST_SILENT_MODERN, 2 * player.attackCharge().chargedAt()) : FIRST_SILENT;
    }

    /**
     * No attack charge to wait for, or none that takes longer than a bare hand's 5 ticks. On a modern server a sword
     * takes 12.5 ticks and with Haste about 10: a hand that waits for it clicks when the target can be hurt again.
     */
    private static boolean clicksFreely(PlayerContext player) {
        return player.attackCharge().chargedAt() <= AttackCharge.DEFAULT_SPEED_TICKS;
    }

    private void judgeFirst(PlayerContext player, int react) {
        boolean isFast = react <= FIRST_REACT;
        double chance = chance(silentAtKb);
        if (chance > FIRST_CHANCE) {
            return;
        }
        double weight = isFast ? Math.log(FIRST_SHARE / chance) : Math.log((1.0D - FIRST_SHARE) / (1.0D - chance));
        evidence = Math.max(0.0D, Math.min(FIRST_EVIDENCE_MAX, evidence + weight));
        mostEvidence = Math.max(mostEvidence, evidence);
        engagements++;
        if (isFast) {
            fastEngagements++;
        }
        CheckSettings s = settings(CheckType.HITSELECT_B);
        if (!s.enabled) {
            return;
        }
        if (isFast && evidence >= FIRST_EVIDENCE) {
            Violation v = first.failDeferred(player, s, 1.0D, 0.0D, String.format("stood next to a player %d ticks"
                    + " without clicking, was hit and clicked %d tick%s later; %d of %d times like that, and %.0f%% of"
                    + " its silences that long end by themselves in that time", silentAtKb, react,
                    react == 1 ? "" : "s", fastEngagements, engagements, 100.0D * chance));
            if (v.confirmed) {
                // A pausing hand has a single failure now and then: counted, but not reported.
                first.report(sink, v);
            }
        } else if (!isFast) {
            first.pass(s);
        }
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        if (!kbPending) {
            kbPending = true;
            kbSeq = player.latency().sentSequence();
        }
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        usedItem = true;
        // A snowball or a rod is not kept in use, so no end of it ever comes.
        usingItem = kind != ConnectionEvents.USE_NONE;
        useEndSeq = -1L;
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        if (!fromServer) {
            usingItem = false;
            useEndSeq = -1L;
        } else if (usingItem) {
            useEndSeq = player.latency().sentSequence();
        }
    }

    @Override
    public void onItemUseMayEnd(PlayerContext player) {
        // It may go on: no end.
    }

    @Override
    public void onItemUseMayGoOn(PlayerContext player) {
        useEndSeq = -1L;
    }

    private int slotOf(int id) {
        for (int i = 0; i < TARGETS; i++) {
            if (targetIds[i] == id) {
                return i;
            }
        }
        return -1;
    }

    /** Every lag branch of the target within {@link #REACH} of the eye; false for anything not a tracked player. */
    private boolean certainlyInReach(PlayerContext player, int id) {
        TrackedPlayer target = player.entities().get(id);
        return target != null && !target.degraded() && target.branchCount() > 0
                && target.spawnedOnClient(player.latency().ackedSequence())
                && player.maxPointDistance(target) <= REACH;
    }

    private static int slack(PlayerContext player) {
        return Protocols.newerThan18(player.protocol()) ? ON_TIME_SLACK_MODERN : ON_TIME_SLACK;
    }

    private void record(PlayerContext player, long age) {
        boolean isEarly = age < RESIST_TICKS;
        int slack = slack(player);
        boolean isOnTime = !isEarly && age <= RESIST_TICKS + slack;
        if (count == WINDOW) {
            if (early[next]) {
                earlyInWindow--;
            }
            if (onTime[next]) {
                onTimeInWindow--;
            }
        }
        early[next] = isEarly;
        onTime[next] = isOnTime;
        next = (next + 1) % WINDOW;
        count = Math.min(WINDOW, count + 1);
        if (isEarly) {
            earlyInWindow++;
        }
        if (isOnTime) {
            onTimeInWindow++;
        }
        samples++;
        if (count < WINDOW) {
            return;
        }
        if (earlyInWindow == 0) {
            bestOnTime = Math.max(bestOnTime, onTimeInWindow);
        }
        CheckSettings s = settings(CheckType.HITSELECT_A);
        if (!s.enabled) {
            return;
        }
        if (earlyInWindow == 0 && onTimeInWindow >= s.margin) {
            if (samples >= nextFail) {
                nextFail = samples + FAIL_EVERY;
                check.fail(player, s, sink, 0.0D, String.format("no click in the %d ticks after %d landed hits in a row"
                        + " (target in reach), next click %d-%d ticks after the hit %d of %d times; this one %d",
                        RESIST_TICKS - 1, WINDOW, RESIST_TICKS, RESIST_TICKS + slack, onTimeInWindow, WINDOW,
                        age));
            }
        } else {
            check.pass(s);
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    /** HitSelectB: engagements judged (silent next to a player, hit, then a click). */
    public long engagements() {
        return engagements;
    }

    /** HitSelectB: the most evidence so far, {@link #FIRST_EVIDENCE} fails (research). */
    public double mostEvidence() {
        return mostEvidence;
    }

    /** HitSelectC: ticks that swung at a player in the crosshair and sent no hit, between two hits on it. */
    public long cancelled() {
        return cancelledHits.cancelled();
    }

    /** Landed hits judged (a click after them with the target in reach). */
    public long samples() {
        return samples;
    }

    /** Samples of 1.9+ clients left out: skipped ticks made the age of the click a range. */
    public long inexactSamples() {
        return inexactSamples;
    }

    /** Most on-time samples in a window of {@value #WINDOW} without an early click. */
    public int bestOnTime() {
        return bestOnTime;
    }
}
