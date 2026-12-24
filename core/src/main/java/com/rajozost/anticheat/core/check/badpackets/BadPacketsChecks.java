package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.TickSpans;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * BadPackets: packets, values and orders the client never sends. The client code behind each rule is in
 * {@code docs/checks/badpackets.md}.
 */
public final class BadPacketsChecks extends CheckFamily implements PlayerContext.TransactionListener,
        PlayerContext.TickListener, PlayerContext.FlagListener, PlayerContext.ItemUseListener,
        PlayerContext.TeleportAnswerListener, PlayerContext.VehicleListener, PlayerContext.WindowListener,
        PlayerContext.PacketFieldListener, PlayerContext.InteractListener {

    /** BadPacketsE: {@code positionUpdateTicks >= 20} sends a position, so at most 20 ticks in a row omit it. */
    static final int MAX_NO_POSITION_TICKS = 21;
    /**
     * BadPacketsY: proven time without a flying packet that fails, and again for each such stretch after it. One frame
     * without a tick gives at most {@link #SILENCE_GAP_MS}; legit traces at most 282 ms.
     */
    static final long SILENCE_MS = 600;
    /** BadPacketsY for a client that skips idle ticks: it still sends a position every 20 ticks. */
    static final long IDLE_SILENCE_MS = 2500;
    /** BadPacketsY: answers further apart may be one long frame each, which runs few ticks or none. */
    static final long SILENCE_GAP_MS = 500;
    /** BadPacketsV: a turn this big in one tick that lands within {@link #WRAP_RESIDUE} of a whole turn. */
    static final double WRAP_MIN_TURN = 320.0D;
    /** BadPacketsV: the turn minus the nearest whole multiple of 360 degrees, and the quiet tick before it. */
    static final double WRAP_RESIDUE = 30.0D;
    /** BadPacketsV: a wrapped yaw lies within one turn of 0. */
    static final double WRAP_MAX_YAW = 360.0D;
    /** BadPacketsP: every steering value a 1.8.9 keyboard produces while riding, in the client's float math. */
    private static final float[] STEER_VALUES = steerValues();
    private static final String[] DEAD_NAMES = {"", "attacked", "swung its arm", "started digging",
        "clicked a block or item", "right-clicked an entity"};
    /** BadPacketsL: {@code positionUpdateTicks >= 20} sends the position even when it did not move. */
    static final int FORCED_POSITION_TICKS = 20;
    /**
     * A use ViaVersion cancels on its own (a sword's main hand before its fake shield reached the off hand) is excused at
     * most once in this many tick-ending packets: the client's own flying packet of that tick follows it, so a client
     * that sends only use-shaped positions is still judged on every other one.
     */
    static final int USE_DELAY_TICKS = 2;
    private static final String[] ORDER_NAMES = {"arm swing (C0A)", "dig/release/drop (C07)", "block/item click (C08)",
        "sprint/sneak action (C0B)", "slot change (C09)", "window click (C0E)", "entity right click (C02 interact)"};
    private static final CheckType[] TYPES = {CheckType.BADPACKETS_A, CheckType.BADPACKETS_B,
        CheckType.BADPACKETS_C, CheckType.BADPACKETS_D, CheckType.BADPACKETS_E, CheckType.BADPACKETS_F,
        CheckType.BADPACKETS_G, CheckType.BADPACKETS_H, CheckType.BADPACKETS_I, CheckType.BADPACKETS_J,
        CheckType.BADPACKETS_K, CheckType.BADPACKETS_L, CheckType.BADPACKETS_M,
        CheckType.BADPACKETS_N, CheckType.BADPACKETS_O, CheckType.BADPACKETS_P, CheckType.BADPACKETS_Q,
        CheckType.BADPACKETS_R, CheckType.BADPACKETS_S, CheckType.BADPACKETS_T, CheckType.BADPACKETS_U,
        CheckType.BADPACKETS_V, CheckType.BADPACKETS_W, CheckType.BADPACKETS_X, CheckType.BADPACKETS_Y};
    /** Where each of {@link #TYPES} stands in {@link #checks}, by its ordinal. */
    private static final int[] INDEX = new int[CheckType.values().length];

    static {
        for (int i = 0; i < TYPES.length; i++) {
            INDEX[TYPES[i].ordinal()] = i;
        }
    }

    private static final int USE_UNKNOWN = 0;
    private static final int USE_SENT = 1;
    private static final int USE_RELEASED = 2;

    /**
     * BadPacketsB: unanswered this long beyond the fastest recent round trip. Legit worst on 224 traces: 689 ms, but
     * a slow downlink queues transactions behind chunk data for seconds (teleport, join) while ticks stay smooth, and
     * a lossy one stalls them for TCP retransmission timeouts. Only a client that stops answering for a long time is
     * judged; inbound holds of a few seconds are BacktrackB's job.
     */
    static final int UNANSWERED_MS = 10_000;
    /** BadPacketsB: longest gap between flying packets that still counts as a client that kept ticking. */
    static final int SMOOTH_GAP_MS = 110;
    private static final long MS = 1_000_000L;
    private static final double B_FULL_WEIGHT_MS = 2000.0D;

    /** {@link #judged(CheckType)}. */
    private final long[] judged = new long[TYPES.length];

    // C/D/E state from tick-ending flying packets.
    private boolean rotationKnown;
    private float lastYaw;
    private float lastPitch;
    /** The last rotation came in a packet that may have been a use rotation (1.17+, {@link PlayerContext#tickMaybeUse}). */
    private boolean lastMaybeUse;
    /** Ticks since a tick was excused as a possible use rotation, up to {@link #USE_DELAY_TICKS}. */
    private int ticksSinceMaybeUse = USE_DELAY_TICKS;
    /** C: the pitch of the last teleport answer (what the client holds until a frame with focus clamps it). */
    private float teleportPitch = Float.NaN;
    private int noPositionRun;
    /** V: the yaw turn of the previous tick-ending flying packet (0 for a tick without a look), if known. */
    private boolean turnKnown;
    private double lastTurn;
    // L: the last position a tick-ending flying packet sent, and the ticks since (the client's positionUpdateTicks).
    private boolean sentKnown;
    /**
     * L on a client that skips idle ticks: every span since the last sent position was proven one tick, so the
     * packets count its ticks exactly. A skipped or unproven tick leaves the count unknown until the next position.
     */
    private boolean sentExact;
    private double sentX;
    private double sentY;
    private double sentZ;
    private int ticksSinceSent;
    /** M: {@link PlayerContext#unansweredTeleports()} already judged. */
    private long seenUnansweredTeleports;
    /** Own attacks of this tick, judged once the tick shows where the camera was. */
    private int selfAttacks;
    /** Right clicks on the own entity this tick (C), judged like {@link #selfAttacks}. */
    private int selfInteracts;
    /**
     * T: face of the last {@code C07} ABORT that named one other than DOWN (-1: none pending), and the
     * {@link PlayerContext#clientPackets()} count before it. {@code clickBlock} sends that ABORT right before the
     * START of the new block with the same face; {@code resetBlockRemoving} aborts with DOWN.
     */
    private int abortFace = -1;
    private long abortPacket;
    /** BadPacketsF: sprint and sneak actions since the last tick-ending flying packet. */
    private int sprintActions;
    private int sneakActions;

    // G: sword block state from C08/C07/C09, in client ticks.
    private long tickIndex;
    private boolean blocking;
    private long blockTick;
    private boolean blockFailed;
    /** Sequence written before the last server packet that ends the use; a C08 sent before it was processed ends. */
    private long serverEndSeq = Long.MIN_VALUE;
    /**
     * Sequence written before the first server packet that ends the current block, or {@link Long#MAX_VALUE}: the
     * block surely goes on until the client answered it (2026-12-20, review: it was dropped when the packet was written,
     * so the durability update after every hit hid the block for a round trip).
     */
    private long blockEndSeq = Long.MAX_VALUE;
    private boolean sprintBlockPending;
    private boolean heldItemThisTick;
    // H: a failure needs a new proof of the open window before the next.
    private boolean windowArmed = true;
    // I: whether a C08 item use came since the last C07 release (unknown until the first of either).
    private int useState = USE_UNKNOWN;
    /** 1.9+: transaction written before the last flag byte that may start a use on the client, or -1 (none left). */
    private long useFlagSeq = -1;
    /** S. */
    private final ClickCounters clickCounters = new ClickCounters();

    /** Whether a flying packet's span is one client tick (1.9+ clients skip idle ticks). */
    private final TickSpans spans = new TickSpans();
    private long lastTick = Long.MIN_VALUE;
    /** Arrival of the first tick after the last gap over {@link #SMOOTH_GAP_MS}. */
    private long smoothSince = Long.MIN_VALUE;
    /** V: a gap ended at most {@link #SMOOTH_GAP_MS} ago. */
    private boolean afterGap;
    /** Acked sequence when BadPacketsB last failed: one failure per unanswered transaction. */
    private long failedAtAcked = -1;
    /** B: ticks since a keep-alive answer overtook the oldest unanswered transaction ({@link #judgeOvertaken}). */
    static final int OVERTAKEN_TICKS = 20;
    static final int OVERTAKEN_REPEAT_TICKS = 100;
    private long overtakenSeq = -1;
    /** Y: a tick-ending flying packet came since the last teleport, in the chunk of the one before. */
    private boolean silenceArmed;
    /** The client's release as known at its last flying packet: a proxy names it up to 2 s after the join. */
    private int silenceProtocol;
    private long silentFrom = Long.MIN_VALUE;
    private long silentLast;
    private int silenceFailed;
    private int tickRespawns;
    private int tickChunkX = Integer.MIN_VALUE;
    private int tickChunkZ = Integer.MIN_VALUE;
    private int overtakenTicks;

    public BadPacketsChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, TYPES);
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        count(CheckType.BADPACKETS_A);
        pass(CheckType.BADPACKETS_A);
        judgeSilence(player, nanos - rttNanos, nanos);
    }

    /**
     * Y: an answer after the last flying packet arrived at {@code silentFrom}, this one answers a transaction written
     * {@code proven} later. The client wrote both from frames at least that far apart (TickBaseA's proof), whatever the
     * network did, and the answers between them show the frames kept running. Each tick of them sends a flying packet.
     */
    private void judgeSilence(PlayerContext player, long sentNanos, long nanos) {
        if (!silenceArmed) {
            return;
        }
        if (player.protocol() != silenceProtocol) {
            // Armed by packets read as a 1.8 client's, maybe ViaVersion's for ticks in which a 1.21.4+ client still
            // loads its world and sends nothing (Protocols.worldLoadTicks); now they are dropped.
            silenceArmed = false;
            return;
        }
        if (silentFrom == Long.MIN_VALUE || nanos - silentLast > SILENCE_GAP_MS * MS) {
            silentFrom = nanos;
            silentLast = nanos;
            silenceFailed = 0;
            return;
        }
        silentLast = nanos;
        long proven = sentNanos - silentFrom;
        long limit = (player.skipsTicks() ? IDLE_SILENCE_MS : SILENCE_MS) * MS;
        if (proven < limit * (silenceFailed + 1)) {
            return;
        }
        if (player.respawns() != tickRespawns || player.possiblyDead(player.latency().ackedSequence())
                || player.selfPossiblyRiding() || player.camera().cameraMayBeAway()) {
            silenceArmed = false;
            return;
        }
        silenceFailed++;
        judge(player, CheckType.BADPACKETS_Y, String.format("answered transactions for %.1f s without a movement packet", proven / 1e9));
    }

    /** Y: a flying packet of the client's own tick (ViaVersion's filler never gets here). */
    private void endSilence(PlayerContext player) {
        pass(CheckType.BADPACKETS_Y);
        silentFrom = Long.MIN_VALUE;
        tickRespawns = player.respawns();
        // 1.14+ clients stop ticking in a chunk they do not have: not judged right after entering one.
        int chunkX = (int) Math.floor(player.self().x()) >> 4;
        int chunkZ = (int) Math.floor(player.self().z()) >> 4;
        silenceArmed = chunkX == tickChunkX && chunkZ == tickChunkZ;
        tickChunkX = chunkX;
        tickChunkZ = chunkZ;
        silenceProtocol = player.protocol();
    }

    @Override
    public void onTransactionAnomaly(PlayerContext player, int skipped, short actionId, long nanos) {
        CheckSettings s = settings(CheckType.BADPACKETS_A);
        if (!s.enabled || player.latency().hasOverflowed()) {
            return;
        }
        String detail = skipped == LatencyTracker.UNKNOWN_ANSWER
                ? "answered transaction " + actionId + ", which is not pending (never sent or answered before)"
                : "answered transaction " + actionId + " and skipped " + skipped + " older pending";
        // Seen on a legit player stuck in a block: logged, no evidence.
        double weight = skipped != LatencyTracker.UNKNOWN_ANSWER && player.setbackBurstLost() ? 0.0D : 2.0D;
        fail(player, CheckType.BADPACKETS_A, s, weight, skipped == LatencyTracker.UNKNOWN_ANSWER ? 0 : skipped, detail);
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.ATTACK) {
            if (target != -1 && target == player.selfEntityId()) {
                selfAttacks++;
            }
            return;
        }
        if (cause == PlayerContext.FlagCause.START_SPRINTING || cause == PlayerContext.FlagCause.STOP_SPRINTING) {
            sprintActions++;
            return;
        }
        if (cause == PlayerContext.FlagCause.SNEAKING) {
            sneakActions++;
            return;
        }
        if (cause == PlayerContext.FlagCause.USE_ITEM) {
            useState = USE_SENT;
            return;
        }
        if (cause == PlayerContext.FlagCause.RELEASE_ITEM) {
            // BadPacketsI: PlayerControllerMP.onStoppedUsingItem is the only sender of C07 RELEASE_USE_ITEM and runs only
            // while isUsingItem(); itemInUse is set only by sendUseItem, right after its C08, and cleared by the release.
            boolean byFlag = useFlagSeq >= 0;
            if (byFlag && player.latency().ackedSequence() > useFlagSeq) {
                useFlagSeq = -1; // the client had processed the byte: this release ended what it started
            }
            if (useState == USE_RELEASED) {
                if (!byFlag) {
                    judge(player, CheckType.BADPACKETS_I, "released an item use without using an item since its last release");
                }
            } else if (useState == USE_SENT) {
                pass(CheckType.BADPACKETS_I);
            }
            if (useState != USE_UNKNOWN) {
                count(CheckType.BADPACKETS_I);
            }
            useState = USE_RELEASED;
            return;
        }
        if (cause != PlayerContext.FlagCause.HELD_ITEM) {
            return;
        }
        heldItemThisTick = true;
        int slot = player.hand().slotPacket();
        if (slot < 0 || slot > 8) {
            judge(player, CheckType.BADPACKETS_C, "held item slot " + slot + " (the hotbar is 0-8)");
        } else if (player.hand().slotRepeated()) {
            judge(player, CheckType.BADPACKETS_D, "held item change to slot " + slot + ", the slot it already sent");
        } else {
            pass(CheckType.BADPACKETS_D);
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        abortUnfollowed(player);
        boolean oneTick = spans.next(player);
        // A use ViaVersion cancelled leaves its use rotation as a flying packet (UseRotations): excused at most once
        // in USE_DELAY_TICKS.
        if (ticksSinceMaybeUse < USE_DELAY_TICKS) {
            ticksSinceMaybeUse++;
        }
        boolean maybeUse = player.tickMaybeUse() && ticksSinceMaybeUse >= USE_DELAY_TICKS;
        if (maybeUse) {
            ticksSinceMaybeUse = 0;
        }
        boolean gap = lastTick != Long.MIN_VALUE && nanos - lastTick > SMOOTH_GAP_MS * MS;
        if (gap || lastTick == Long.MIN_VALUE) {
            smoothSince = nanos;
        }
        afterGap = gap || afterGap && nanos - smoothSince <= SMOOTH_GAP_MS * MS;
        lastTick = nanos;
        judgePackets(player, oneTick, maybeUse);
        endSilence(player);
        int dead = player.order().deadActionThisTick();
        if (dead > 0) {
            judge(player, CheckType.BADPACKETS_N, DEAD_NAMES[dead] + " while dead (the death screen was open)");
        }
        int strayDig = player.digs().strayDigThisTick();
        if (strayDig >= 0) {
            judge(player, CheckType.BADPACKETS_X, strayDig == ConnectionEvents.DIG_ABORT
                    ? "aborted digging (C07 ABORT) with no dig started since its last ABORT or FINISH"
                    : "finished digging (C07 FINISH) twice with no dig started in between");
        }
        int abilities = player.abilities().illegalAbilitiesThisTick();
        if (abilities >= 0) {
            judge(player, CheckType.BADPACKETS_O, String.format("sent abilities (flying %b, may fly %b) without being allowed to fly",
                    (abilities & 2) != 0, (abilities & 4) != 0));
        }
        judgeAnswers(player, nanos);
    }

    /** BadPacketsA, B and M alone, whose rules every client since 1.8 shares: for a modern server's clients. */
    public void addAnswerListeners(PlayerContext player) {
        PlayerContext.TransactionListener answers = new PlayerContext.TransactionListener() {
            @Override
            public void onTransactionAck(PlayerContext p, long sequence, long rttNanos, long nanos) {
                BadPacketsChecks.this.onTransactionAck(p, sequence, rttNanos, nanos);
            }

            @Override
            public void onTransactionAnomaly(PlayerContext p, int skipped, short actionId, long nanos) {
                BadPacketsChecks.this.onTransactionAnomaly(p, skipped, actionId, nanos);
            }
        };
        player.addListeners(answers);
        player.addTickListener(this::judgeAnswers);
    }

    /** BadPacketsM and B: what the client left unanswered. */
    private void judgeAnswers(PlayerContext player, long nanos) {
        // Not a burst of setbacks to one place lost together with transaction answers (a legit player stuck in a block).
        long ignored = player.unansweredTeleports() - player.unansweredTeleportsInLostBurst() - seenUnansweredTeleports;
        if (ignored > 0) {
            seenUnansweredTeleports += ignored;
            for (long i = 0; i < ignored; i++) {
                judge(player, CheckType.BADPACKETS_M, player.modernSelf() == null
                        ? "ignored a teleport (answered a later transaction without answering the S08)"
                        : "ignored a teleport or a rotation (answered a later ping without answering it)");
            }
        }
        CheckSettings s = settings(CheckType.BADPACKETS_B);
        pass(CheckType.BADPACKETS_B);
        LatencyTracker latency = player.latency();
        if (s.enabled) {
            judgeOvertaken(player, s, latency);
        }
        long age = latency.oldestPendingAgeNanos(nanos);
        long limit = UNANSWERED_MS * MS + Math.round(s.margin * MS);
        if (!s.enabled || age <= limit || latency.hasOverflowed() || nanos - age < smoothSince
                || latency.ackedSequence() == failedAtAcked) {
            return;
        }
        long floor = latency.minRecentRttNanos();
        if (floor < 0) {
            return;
        }
        long excess = age - floor;
        if (excess <= limit) {
            return;
        }
        failedAtAcked = latency.ackedSequence();
        fail(player, CheckType.BADPACKETS_B, s, 1.0D + Math.min(1.0D, excess / (B_FULL_WEIGHT_MS * MS)), excess / 1e6,
                String.format("transaction unanswered %.0fms above the %.0fms round trip while ticking every %dms",
                        excess / 1e6, floor / 1e6, SMOOTH_GAP_MS));
    }

    /**
     * B without a clock: the client answered a keep-alive written after the oldest unanswered transaction, so it has read
     * both (one TCP stream), and it handles the transaction at the start of its next frame. One frame runs at most ten
     * ticks, so after {@value #OVERTAKEN_TICKS} it dropped the transaction. Fails again every
     * {@value #OVERTAKEN_REPEAT_TICKS} ticks while it stays unanswered.
     */
    private void judgeOvertaken(PlayerContext player, CheckSettings s, LatencyTracker latency) {
        long oldest = latency.oldestPendingSequence();
        if (oldest < 0 || oldest > latency.lastKeepAliveSequence()) {
            overtakenSeq = -1;
            return;
        }
        if (oldest != overtakenSeq) {
            overtakenSeq = oldest;
            overtakenTicks = 0;
        }
        int over = ++overtakenTicks - OVERTAKEN_TICKS;
        if (over >= 0 && over % OVERTAKEN_REPEAT_TICKS == 0) {
            fail(player, CheckType.BADPACKETS_B, s, 2.0D, overtakenTicks, "transaction unanswered " + overtakenTicks
                    + " ticks after the answer to a keep-alive written later");
        }
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        long acked = player.latency().ackedSequence();
        boolean tracked = kind == ConnectionEvents.USE_BLOCK && acked > serverEndSeq;
        if (!tracked && blocking && acked < blockEndSeq) {
            return; // a C08 while the block surely goes on does not end it
        }
        blocking = tracked;
        blockTick = tickIndex;
        blockFailed = false;
        blockEndSeq = Long.MAX_VALUE;
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        if (!fromServer) {
            blocking = false;
            return;
        }
        serverEndSeq = player.latency().sentSequence();
        if (blocking && blockEndSeq == Long.MAX_VALUE) {
            blockEndSeq = serverEndSeq;
        }
    }

    @Override
    public void onServerUseFlag(PlayerContext player, boolean using) {
        if (using) {
            useFlagSeq = player.latency().sentSequence();
        }
    }

    /** G: sprinting at a tick end while blocking; judged once the next tick shows no silent end (C09, click in hand). */
    private void judgeSprintBlock(PlayerContext player) {
        boolean silentEnd = heldItemThisTick || player.window().handClicksThisTick() > 0;
        heldItemThisTick = false;
        if (sprintBlockPending) {
            sprintBlockPending = false;
            if (!silentEnd && !blockFailed) {
                blockFailed = true;
                judge(player, CheckType.BADPACKETS_G, "kept sprinting while blocking with a sword (" + (tickIndex - blockTick)
                        + " ticks after the block started)");
            }
        }
        if (player.window().handClicksThisTick() > 0 || player.latency().ackedSequence() >= blockEndSeq) {
            // A click on the slot in hand may move the sword away, which ends the block without a packet; so does the
            // server packet that replaced it once the client may have processed it.
            blocking = false;
        }
        // 1.14+ keep sprinting while they use an item (Protocols.itemUseStopsSprint); a 1.9-1.13.2 client only blocks
        // when ViaVersion's shield-blocking put a shield in its off hand, which the server does not see.
        if (blocking && !player.selfPossiblyRiding() && player.self().sprintKnown()
                && !Protocols.newerThan18(player.protocol())) {
            count(CheckType.BADPACKETS_G);
            if (player.self().sprinting()) {
                sprintBlockPending = true;
            } else {
                pass(CheckType.BADPACKETS_G);
            }
        }
        tickIndex++;
    }

    /** H: world actions while a window was certainly open; a failure waits for a new proof of the window. */
    private void judgeWindowActions(PlayerContext player) {
        int actions = player.window().worldActionsThisTick();
        boolean proven = player.window().proofsThisTick() > 0;
        if (actions == 0) {
            if (proven) {
                windowArmed = true;
            }
            return;
        }
        if (!windowArmed && !proven) {
            return;
        }
        windowArmed = false;
        int kind = player.window().worldAction();
        String what = kind == PlayerContext.WORLD_ATTACK ? "attacked" : kind == PlayerContext.WORLD_SWING
                ? "swung its arm" : kind == PlayerContext.WORLD_DIG ? "started digging" : "clicked a block or item";
        judge(player, CheckType.BADPACKETS_H, what + " with window " + player.window().openWindow() + " open"
                + (actions > 1 ? " (" + actions + " actions this tick)" : ""));
    }

    private void judgePackets(PlayerContext player, boolean oneTick, boolean maybeUse) {
        count(CheckType.BADPACKETS_C);
        judgeSprintBlock(player);
        judgeWindowActions(player);
        pass(CheckType.BADPACKETS_C);
        pass(CheckType.BADPACKETS_E);
        // BadPacketsF: onUpdateWalkingPlayer compares isSprinting()/isSneaking() with the last state it sent once a
        // tick and sends at most one action for each.
        // Several ticks may lie in a span of a client that skips idle ticks: each may send one of each.
        if (oneTick && (sprintActions > 1 || sneakActions > 1)) {
            judge(player, CheckType.BADPACKETS_F, sprintActions > 1 ? sprintActions + " sprint actions in one tick (sprint reset without"
                    + " stopping)" : sneakActions + " sneak actions in one tick");
        } else if (oneTick) {
            pass(CheckType.BADPACKETS_F);
        }
        sprintActions = 0;
        sneakActions = 0;
        boolean forced = player.rotationForcedThisTick();
        boolean riding = player.selfPossiblyRiding();
        boolean spectator = player.gameMode().possibly(GameModeTracker.SPECTATOR);
        // BadPacketsK: an action packet sent after its tick's flying packet (post). A freshly teleported or respawned
        // player can skip one flying packet, and a camera on another entity sends none.
        // On a client that skips idle ticks the action may come from an earlier tick of the span, which sent no
        // flying packet, so an answer after it proves nothing unless the span is one tick.
        int post = player.order().postActionThisTick();
        if (oneTick && post >= 0 && !forced && !player.camera().cameraAwayThisTick()) {
            judge(player, CheckType.BADPACKETS_K, ORDER_NAMES[post] + " sent after its tick's movement packet");
        } else if (oneTick) {
            pass(CheckType.BADPACKETS_K);
        }
        if (selfAttacks > 0) {
            if (!player.camera().cameraAwayThisTick() && !spectator) {
                judge(player, CheckType.BADPACKETS_C, "attacked itself (#" + player.selfEntityId() + ")");
            }
            selfAttacks = 0;
        }
        if (selfInteracts > 0) {
            if (!player.camera().cameraAwayThisTick() && !spectator) {
                judge(player, CheckType.BADPACKETS_C, "right-clicked itself (#" + player.selfEntityId() + ")");
            }
            selfInteracts = 0;
        }
        // BadPacketsE: positionUpdateTicks forces a position every 21st tick at the latest.
        if (player.self().positionExact() || riding || forced || player.tickEndAlone()) {
            noPositionRun = 0;
        } else if (++noPositionRun >= MAX_NO_POSITION_TICKS) {
            noPositionRun = 0;
            judge(player, CheckType.BADPACKETS_E, MAX_NO_POSITION_TICKS + " movement packets in a row without a position");
        }
        // BadPacketsL: a position sent without moving 0.03 (1.18.2+: 2.0E-4) before positionUpdateTicks reached 20.
        if (riding || forced) {
            sentKnown = false;
        } else {
            ticksSinceSent++;
            if (!oneTick) {
                sentExact = false;
            }
            if (maybeUse) {
                // A use rotation sends the position without moving xLast or positionReminder: not judged, and the
                // client's own next position compares with the one before it (a forced one at positionReminder 20
                // comes after FORCED_POSITION_TICKS here too).
            } else if (player.self().positionExact()) {
                double x = player.self().x();
                double y = player.self().y();
                double z = player.self().z();
                if (sentKnown && sentExact) {
                    count(CheckType.BADPACKETS_L);
                    double dx = x - sentX;
                    double dy = y - sentY;
                    double dz = z - sentZ;
                    double moved = dx * dx + dy * dy + dz * dz;
                    double threshold = Protocols.movementThresholdSquared(player.protocol());
                    if (!(moved > threshold) && ticksSinceSent < FORCED_POSITION_TICKS) {
                        judge(player, CheckType.BADPACKETS_L, String.format("sent a position %.6f from the last one after %d ticks (the"
                                + " client leaves out moves within %s for %d ticks)", Math.sqrt(moved),
                                ticksSinceSent, Protocols.movementThreshold(player.protocol()),
                                FORCED_POSITION_TICKS));
                    } else {
                        pass(CheckType.BADPACKETS_L);
                    }
                }
                sentKnown = true;
                sentExact = true;
                sentX = x;
                sentY = y;
                sentZ = z;
                ticksSinceSent = 0;
            }
        }
        if (!player.tickHadLook()) {
            if (forced) {
                // A respawned player reports from 0/0; the teleport rotation was not reported by a tick.
                rotationKnown = false;
            }
            turnKnown = !forced && !riding;
            lastTurn = 0.0D;
            return;
        }
        float yaw = player.self().yaw();
        float pitch = player.self().pitch();
        if (rotationKnown && !forced && !riding) {
            // Entity.setAngles clamps the pitch in every frame with focus; only a teleport sets one beyond +-90, which
            // the client then reports unchanged until the next frame with focus clamps it.
            if (Math.abs(pitch) > 90.0F && pitch != teleportPitch) {
                judge(player, CheckType.BADPACKETS_C, String.format("pitch %.3f (the mouse clamps it to +-90)", pitch));
            }
            if (yaw == lastYaw && pitch == lastPitch) {
                if (!lastMaybeUse) {
                    judge(player, CheckType.BADPACKETS_D, String.format("rotation %.3f/%.3f sent again unchanged", yaw, pitch));
                }
            } else {
                pass(CheckType.BADPACKETS_D);
            }
        }
        // BadPacketsV: the mouse adds to rotationYaw without bound and nothing in 1.8.9 wraps it outside a teleport,
        // so a whole-turn jump from a quiet tick is a rotation computed in [-180, 180] (atan2) and sent as is. A frame
        // that hangs is the exception: MouseHelper adds up the mouse meanwhile and one tick gets all of it.
        double turn = (double) yaw - lastYaw;
        if (rotationKnown && !forced && !riding && !player.camera().cameraAwayThisTick()) {
            if (turnKnown && !afterGap) {
                count(CheckType.BADPACKETS_V);
                double turns = Math.rint(turn / 360.0D);
                double residue = turn - turns * 360.0D;
                if (Math.abs(turn) > WRAP_MIN_TURN && Math.abs(residue) < WRAP_RESIDUE
                        && Math.abs(lastTurn) < WRAP_RESIDUE && Math.abs(yaw) < WRAP_MAX_YAW) {
                    judge(player, CheckType.BADPACKETS_V, String.format("yaw jumped %.3f to %.3f (%.0f whole turns, %.3f left), the"
                            + " client never wraps its yaw", turn, yaw, turns, residue));
                } else {
                    pass(CheckType.BADPACKETS_V);
                }
            }
            turnKnown = true;
            lastTurn = turn;
        } else {
            turnKnown = false;
        }
        rotationKnown = true;
        lastYaw = yaw;
        lastPitch = pitch;
        lastMaybeUse = maybeUse;
    }

    private void pass(CheckType type) {
        checks[INDEX[type.ordinal()]].pass(settings(type));
    }

    private void judge(PlayerContext player, CheckType type, String detail) {
        CheckSettings s = settings(type);
        if (s.enabled) {
            fail(player, type, s, 2.0D, 1.0D, detail);
        }
    }

    private void fail(PlayerContext player, CheckType type, CheckSettings s, double weight, double magnitude,
                      String detail) {
        checks[INDEX[type.ordinal()]].failWeighted(player, s, sink, weight, magnitude, detail);
    }

    private void count(CheckType type) {
        judged[INDEX[type.ordinal()]]++;
    }

    /**
     * Packets or ticks {@code type} had what it needs to judge: C the ticks of C, D and E, G those spent blocking with a
     * known sprint state, T the C07, C08 and C0B packets with their raw fields.
     */
    public long judged(CheckType type) {
        return judged[INDEX[type.ordinal()]];
    }

    @Override
    public void onTeleportAnswer(PlayerContext player, long nanos, boolean judged, boolean matched, float yaw,
                                 float pitch, float expectedYaw, float expectedPitch, int relativeFlags) {
        pass(CheckType.BADPACKETS_M);
        silenceArmed = false; // the chunk at the new place may not be there yet
        teleportPitch = pitch;
        if (!judged) {
            return;
        }
        count(CheckType.BADPACKETS_J);
        if (matched) {
            pass(CheckType.BADPACKETS_J);
        } else {
            judge(player, CheckType.BADPACKETS_J, String.format("answered a teleport to yaw %.2f pitch %.2f with yaw %.2f pitch %.2f",
                    expectedYaw, expectedPitch, yaw, pitch));
        }
    }

    @Override
    public void onImpossibleAnswer(PlayerContext player, int kind, int windowId, short actionId, long nanos) {
        String what;
        if (kind == PlayerContext.ANSWER_CANARY) {
            what = "answered canary transaction " + actionId + ", which the server wrote as accepted (a 1.8.9 client"
                    + " never answers it): the client makes its own transaction answers";
        } else if (kind == PlayerContext.ANSWER_NOT_ACCEPTED) {
            what = "answered transaction " + actionId + " in window " + windowId + " with accepted=false"
                    + " (1.8.9 always answers true)";
        } else {
            what = "answered transaction " + actionId + " in window " + windowId
                    + ", which the server never asked it to answer (accepted or never written)";
        }
        judge(player, CheckType.BADPACKETS_Q, what);
    }

    private void judgeRiding(PlayerContext player, String what) {
        if (player.selfEntityId() == -1) {
            return;
        }
        count(CheckType.BADPACKETS_R);
        if (player.selfCertainlyNotRiding()) {
            judge(player, CheckType.BADPACKETS_R, what + " while certainly riding nothing");
        } else {
            pass(CheckType.BADPACKETS_R);
        }
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        clickCounters.opened(player, windowId);
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        String wrong = clickCounters.clicked(player, windowId, slot, button, mode);
        if (wrong == null) {
            return;
        }
        count(CheckType.BADPACKETS_S);
        if (wrong.isEmpty()) {
            pass(CheckType.BADPACKETS_S);
        } else {
            judge(player, CheckType.BADPACKETS_S, wrong);
        }
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z) {
        // C: getMouseOver never returns the camera entity, so no right click (INTERACT or INTERACT_AT) names it.
        if (entityId != -1 && entityId == player.selfEntityId()) {
            selfInteracts++;
        }
    }

    @Override
    public void onRawFields(PlayerContext player, int kind, int a, int b, int c, int d, int e, long nanos) {
        String bad = null;
        if (kind == ConnectionEvents.RAW_DIG) {
            bad = abortOrder(player, a, e);
            if (bad != null) {
                count(CheckType.BADPACKETS_T);
                judge(player, CheckType.BADPACKETS_T, bad);
                bad = null;
            }
            if (a >= 3 && a <= 5) {
                // Drop, drop all and release: EntityPlayerSP.dropOneItem / PlayerControllerMP.onStoppedUsingItem.
                if (b != 0 || c != 0 || d != 0 || e != 0) {
                    bad = String.format("sent %s at %d, %d, %d face %d (1.8.9: 0, 0, 0 face DOWN)",
                            a == 5 ? "release use item (C07)" : "item drop (C07)", b, c, d, e);
                }
            } else if (a <= 2 && (e < 0 || e > 5)) {
                bad = "dug with face " + e + " (C07; 1.8.9 sends 0-5)";
            }
        } else if (kind == ConnectionEvents.RAW_PLACE) {
            if (a == ConnectionEvents.PLACE_FACE_USE_ITEM) {
                int cursor = e & 0xFFFFFF;
                if (b != -1 || c != -1 || d != -1 || cursor != 0) {
                    bad = String.format("used an item (C08) at %d, %d, %d cursor %06x (1.8.9: -1, -1, -1 cursor 0)",
                            b, c, d, cursor);
                } else if ((e & ConnectionEvents.RAW_PLACE_NO_ITEM) != 0 && player.protocol() <= Protocols.V1_8) {
                    // rightClickMouse sends the item use only with a stack in hand (sendUseItem(currentItem)). A 1.9+
                    // client also uses its off hand, which ViaVersion sends with the main hand's item.
                    bad = "used an item (C08) without an item in the packet (1.8.9 sends the held stack)";
                }
            } else if (a < 0 || a > 5) {
                bad = "clicked a block with face " + a + " (C08; 1.8.9 sends 0-5 or 255)";
            } else if ((e >> 16 & 0xFF) > 16 || (e >> 8 & 0xFF) > 16 || (e & 0xFF) > 16) {
                bad = String.format("clicked a block with cursor %d, %d, %d sixteenths (C08; at most 16)",
                        e >> 16 & 0xFF, e >> 8 & 0xFF, e & 0xFF);
            }
        } else if (kind == ConnectionEvents.RAW_SPECTATE) {
            judgeSpectate(player);
            return;
        } else if (kind == ConnectionEvents.RAW_ENTITY_ACTION) {
            int self = player.selfEntityId();
            if (self != -1 && b != self) {
                bad = "sent entity action " + a + " (C0B) for entity " + b + ", not its own " + self;
            } else if (a != 5 && c != 0) {
                bad = "sent entity action " + a + " (C0B) with jump boost " + c + " (1.8.9 sends 0)";
            }
        } else {
            return;
        }
        count(CheckType.BADPACKETS_T);
        if (bad == null) {
            pass(CheckType.BADPACKETS_T);
        } else {
            judge(player, CheckType.BADPACKETS_T, bad);
        }
    }

    /**
     * W: the 1.8.9 client sends {@code C18} only from the spectator menu ({@code GuiSpectator}: teleport to a player or
     * team), which takes input only while the player is a spectator. A game-mode change in flight keeps spectator
     * possible ({@link GameModeTracker#possibly}); an unknown game mode is not judged.
     */
    private void judgeSpectate(PlayerContext player) {
        GameModeTracker mode = player.gameMode();
        if (!mode.known()) {
            return;
        }
        count(CheckType.BADPACKETS_W);
        if (mode.possibly(GameModeTracker.SPECTATOR)) {
            pass(CheckType.BADPACKETS_W);
        } else {
            judge(player, CheckType.BADPACKETS_W, "spectated (C18) in game mode " + mode.latest()
                    + " (1.8.9 sends it only from the spectator menu)");
        }
    }

    /**
     * T: {@code PlayerControllerMP.clickBlock} aborts the old block with the new block's face and sends the new START
     * with that face right after it, from the same method; {@code resetBlockRemoving} aborts with DOWN. So an ABORT
     * with any other face is followed by a START with that face as the very next main-thread packet (only a keep-alive
     * answer, sent from the network thread, can come between; it is not counted). Returns a failure or null.
     */
    private String abortOrder(PlayerContext player, int action, int face) {
        String bad = null;
        if (abortFace >= 0) {
            if (action != ConnectionEvents.DIG_START || face != abortFace
                    || player.clientPackets() != abortPacket + 1) {
                bad = String.format("aborted digging with face %d without starting the next block on that face right "
                        + "after it (then %s face %d; 1.8.9 aborts with DOWN or right before that START)", abortFace,
                        action == ConnectionEvents.DIG_START ? "START" : "action " + action, face);
            }
            abortFace = -1;
        }
        if (action == ConnectionEvents.DIG_ABORT && face >= 1 && face <= 5) {
            abortFace = face;
            abortPacket = player.clientPackets();
        }
        return bad;
    }

    /** T: an ABORT with a face still waiting for its START when the tick ends (the START never came). */
    private void abortUnfollowed(PlayerContext player) {
        if (abortFace >= 0) {
            count(CheckType.BADPACKETS_T);
            judge(player, CheckType.BADPACKETS_T, "aborted digging with face " + abortFace + " and sent no START on that face after it "
                    + "(1.8.9 aborts with DOWN or right before that START)");
            abortFace = -1;
        }
    }

    @Override
    public void onRemovedTarget(PlayerContext player, int entityId, boolean attack, long nanos) {
        judge(player, CheckType.BADPACKETS_U, (attack ? "attacked" : "right-clicked") + " player " + entityId
                + ", which its client had already removed from the world (S13 processed)");
    }

    @Override
    public void onUnspawnedTarget(PlayerContext player, int entityId, boolean spawnWritten, long nanos) {
        judge(player, CheckType.BADPACKETS_C, "clicked entity " + entityId + (spawnWritten ? " before its client processed the spawn"
                : " before it was spawned to its client"));
    }

    @Override
    public void onHorseInventory(PlayerContext player, long nanos) {
        judgeRiding(player, "opened a horse inventory (C0B)");
    }

    private static float[] steerValues() {
        float[] out = new float[9];
        int n = 0;
        out[n++] = 0.0F;
        for (float key : new float[]{1.0F, -1.0F}) {
            for (int sneak = 0; sneak < 2; sneak++) {
                for (int item = 0; item < 2; item++) {
                    float v = key;
                    if (sneak == 1) {
                        v = (float) ((double) v * 0.3D);
                    }
                    if (item == 1) {
                        v *= 0.2F;
                    }
                    out[n++] = v * 0.98F;
                }
            }
        }
        return out;
    }

    /** BadPacketsP: whether a 1.8.9 keyboard can produce this {@code C0C} value. */
    static boolean validSteer(float v) {
        for (float ok : STEER_VALUES) {
            if (Float.floatToIntBits(v) == Float.floatToIntBits(ok) || (v == 0.0F && ok == 0.0F)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void onSteerVehicle(PlayerContext player, long nanos, float strafe, float forward, boolean jump,
                               boolean unmount) {
        judgeRiding(player, "steered a vehicle (C0C)");
        count(CheckType.BADPACKETS_P);
        boolean strafeOk = validSteer(strafe);
        if (strafeOk && validSteer(forward)) {
            pass(CheckType.BADPACKETS_P);
        } else {
            judge(player, CheckType.BADPACKETS_P, String.format("steered a vehicle with %s %s, which no key gives",
                    strafeOk ? "forward" : "strafe", Float.toString(strafeOk ? forward : strafe)));
        }
    }

    @Override
    public void onRidingJump(PlayerContext player, long nanos, int boost) {
        judgeRiding(player, "jumped a horse (C0B)");
    }
}
