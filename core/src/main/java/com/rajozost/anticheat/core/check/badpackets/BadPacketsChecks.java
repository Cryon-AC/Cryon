package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.TickSpans;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * BadPacketsA and BadPacketsB: the answers to the anti-cheat's own transactions are not what a 1.8.9 client gives.
 * BadPacketsC, D and E: movement, slot and attack packets a 1.8.9 client never sends. See
 * {@code docs/checks/badpackets.md}.
 *
 * <p>The 1.8.9 client answers every {@code S32} for window 0 that is not accepted, in a game frame, in the order it
 * read them ({@code NetHandlerPlayClient.handleConfirmTransaction}). So the answers come back one by one, oldest
 * first, and a client that keeps ticking keeps answering. Checks that read transactions (Reach's entity model,
 * Velocity, KnockbackDelay, the lag checks) all trust that.
 * <ul>
 *   <li><b>BadPacketsA</b>: an answer that passes over pending transactions (a cheat that drops answers, or cancels
 *       them while it holds or "disables" the connection) or answers one that is not pending (never sent, answered
 *       twice). Exact protocol facts, no timing: each failure adds 2, every answer in order removes {@code decay}.</li>
 *   <li><b>BadPacketsB</b>: the oldest unanswered transaction is more than {@value #UNANSWERED_MS} ms (+
 *       {@code margin}) older than the fastest recent round trip, while the client's flying packets kept arriving at
 *       least every {@value #SMOOTH_GAP_MS} ms the whole time. The client was running and its uplink worked, but it did
 *       not answer: it cancels or holds transactions (a "transaction disabler" that blinds every check above, or a
 *       Backtrack/Blink-In hold of 10 s or more). Fails once per unanswered transaction; a failure adds
 *       {@code 1 + min(1, excess / 2 s)}, each tick removes {@code decay}.</li>
 * </ul>
 * Not judged after pending transactions had to be dropped ({@link LatencyTracker#hasOverflowed()}).
 *
 * <p>C, D and E are exact rules from {@code EntityPlayerSP.onUpdateWalkingPlayer} and
 * {@code PlayerControllerMP.syncCurrentPlayItem}, judged on tick-ending flying packets (teleport answers are sent
 * from the packet handler and follow none of them):
 * <ul>
 *   <li><b>BadPacketsC</b>, a value the client cannot hold: a pitch beyond +-90 (the mouse clamps it in every frame; only a
 *       server teleport can set one, so the pitch of the last teleport answer is not judged), a {@code C09} slot
 *       outside 0-8, or an attack or right click on its own entity (the mouse-over never returns the camera entity;
 *       not judged while the camera may be another entity or spectator mode is possible). For 1.9+ clients also a
 *       click on an entity id before its first spawn was written, or before the client can have processed it
 *       ({@code UnspawnedTargets}): a crosshair only picks what is in the client's world. Crystal auras that attack
 *       the id the next crystal will get.</li>
 *   <li><b>BadPacketsD</b>, a repeat: a {@code C05}/{@code C06} rotation equal to the last one sent (the client sends
 *       a rotation only when it differs from {@code lastReportedYaw/Pitch}), or a {@code C09} to the slot of the last
 *       {@code C09}. Not judged while riding (a {@code C06} every tick) or in a tick where a teleport or respawn may
 *       have applied (a new player entity reports from 0/0). 1.17+: a rotation repeating one that came in a packet
 *       shaped like a use rotation is not judged ({@link PlayerContext#tickMaybeUse}: a use never moves
 *       {@code yRotLast}, so the tick after a use ViaVersion cancelled reports the same rotation).</li>
 *   <li><b>BadPacketsE</b>, {@value #MAX_NO_POSITION_TICKS}+ tick-ending flying packets in a row without a position:
 *       {@code positionUpdateTicks >= 20} forces one (Freecam and packet modes that send only {@code C03}). Not
 *       judged while riding; a teleport or respawn restarts the count. 1.21.2+: nor in ticks only the tick end
 *       may have sent ({@link PlayerContext#tickEndAlone}).</li>
 * </ul>
 * <p><b>BadPacketsV</b>, a yaw wrapped by whole turns: {@code EntityPlayerSP.setAngles} adds mouse turns to
 * {@code rotationYaw} without bound, and only a teleport sets it to {@code yaw % 360}. A turn of more than
 * {@value #WRAP_MIN_TURN} degrees within {@value #WRAP_RESIDUE} of a whole multiple of 360, from a tick that turned less
 * than {@value #WRAP_RESIDUE} and to a yaw within one turn of 0, is a rotation computed in +-180 ({@code atan2}) and
 * sent without adding it to the client's yaw (auras, silent rotations). The most a hand turned in one tick in 266
 * traces is 178 degrees. Not judged while riding, in a teleport or respawn tick, or while the camera may be elsewhere.
 * <p><b>BadPacketsW</b>, a spectate outside spectator mode: the 1.8.9 client sends {@code C18} only from the spectator
 * menu, which takes input only while the player is a spectator. Exact (a game-mode change in flight keeps spectator
 * possible).
 * <p>G and H are exact rules from {@code EntityPlayerSP.onLivingUpdate} and {@code Minecraft.displayGuiScreen}:
 * <ul>
 *   <li><b>BadPacketsG</b>, sprinting while blocking with a sword: a used item scales {@code moveForward} by 0.2, below
 *       the 0.8 sprinting needs, so the client stops sprinting ({@code C0B STOP_SPRINTING}) in the tick it starts
 *       blocking and cannot start again until it releases. Only a slot change (its {@code C09} is sent at the start of
 *       the next tick), or from 1.9 a click on the slot in hand, ends the block without a packet, so a sprinting
 *       tick-end while blocking fails unless the next tick brings one. Swords only: a bow is only drawn with arrows
 *       the client may not have yet.
 *       Not judged while riding (no 0.2 scaling). One failure per block. Catches NoSlow modes that keep sprint.</li>
 *   <li><b>BadPacketsH</b>, a world action (attack, arm swing, dig start, block or item click) while a window is
 *       proven open (C16 or a click sent after the client processed the last server close): opening a screen
 *       releases every key binding and mouse input goes to the screen. Inventory KillAura, AutoArmor/ChestStealer
 *       that keeps fighting. After a failure the window must be proven again (a screen closed without a packet, such
 *       as by a portal, fails at most once).</li>
 * </ul>
 * <p><b>BadPacketsI</b>, a {@code C07 RELEASE_USE_ITEM} with no {@code C08} item use since the last release: the
 * client releases only from {@code PlayerControllerMP.onStoppedUsingItem}, which runs only while {@code isUsingItem()},
 * and only {@code sendUseItem} starts a use, right after it sends the {@code C08}. Exact. Catches auras that send an
 * unblock before every hit without blocking, and NoSlow modes that spam releases. A 1.9+ client also starts a use by the
 * server's flag byte ({@link PlayerContext.ItemUseListener#onServerUseFlag}): when a tap was shorter than the round trip
 * that byte finds the key up, and the client releases a second time. One release per such byte is not judged.
 * <p><b>BadPacketsJ</b>, a teleport answer with a rotation the teleport did not set: {@code handlePlayerPosLook} sets
 * {@code yaw % 360} and {@code pitch % 360} (a relative axis adds the client's own) and answers at once with a
 * {@code C06} carrying exactly that rotation. NoRotate keeps the client's camera and answers with it. Exact; an axis
 * the S08 sets relatively is not judged, and repeated S08s at one position before an answer accept any of their
 * rotations.
 * <p><b>BadPacketsK</b>, packet order ("post"): an arm swing, dig, block/item click, sprint/sneak action, slot change
 * or window click followed by a transaction or teleport answer before the flying packet that closes its span. The
 * client sends all of them from {@code runTick} or {@code onUpdateWalkingPlayer}, before its tick's flying packet,
 * and answers server packets only at the start of a frame; a cheat that acts in the post-motion event sends them
 * after it (Scaffold, AutoBlock, AutoPot, AutoArmor). Attacks are KillAuraA's. Not judged in a tick where a teleport
 * or respawn may have applied, or while the camera may be on another entity. Exact.
 * <p><b>BadPacketsL</b>, a position the client would have left out: {@code onUpdateWalkingPlayer} includes it only
 * when {@code dx*dx + dy*dy + dz*dz > 9.0E-4} from the last position it sent (the same doubles that go on the wire;
 * {@code y} is the box's {@code minY} in both) or when {@code positionUpdateTicks >= 20}. So a tick-ending
 * {@code C04}/{@code C06} within 0.03 of the last one, fewer than {@value #FORCED_POSITION_TICKS} ticks later, was not
 * made by a 1.8.9 client: NoFall and GroundSpoof modes that resend the position with {@code onGround}, packet
 * Criticals/Step/Phase offsets of 1.0E-5 and the like, and position-spamming Regen. CriticalsA judges the same rule
 * next to attacks; this one judges every tick. A teleport answer does not change the client's last sent position, but
 * the history restarts on a teleport or respawn tick (a respawn makes a new player that reports from 0, 0, 0) and while
 * riding. Exact.
 * <p><b>BadPacketsM</b>, a teleport the client ignored: {@code handlePlayerPosLook} applies every {@code S08} and
 * answers it at once with a {@code C06} at the new position, before it reads the next packet. So once the client
 * answers a transaction written after an {@code S08} without having answered the {@code S08}, it dropped it
 * (AntiSetback/NoTeleport, disablers that cancel {@code S08}, Phase modes that keep moving). Setbacks rely on the
 * client taking the teleport. Exact; judged on the next tick-ending flying packet, one failure per ignored teleport.
 * <p><b>BadPacketsN</b>, a world action while dead: an attack, arm swing, dig start, block/item click or entity right
 * click sent after the client answered a transaction written after its death packet and before it answered the one
 * before its respawn ({@link PlayerContext#certainlyDead()}). The 1.8.9 client opens {@code GuiGameOver} in the first
 * tick after the death, and with a screen open no click reaches the world (KillAura and other modules that keep acting
 * on the death screen). Exact; one failure per tick.
 * <p><b>BadPacketsO</b>, abilities without flight: {@code EntityPlayerSP.sendPlayerAbilities} ({@code C13}) runs only
 * when the client toggles flying (double jump, needs {@code allowFlying}), enters spectator flight, or lands while
 * flying, and the client flies only when the server's {@code S39} allowed or set it. A {@code C13} while every
 * {@code S39} the client may have processed denied both is a Fly module that set {@code isFlying} itself (it sends
 * the packet when it lands or toggles). Exact; judged once an {@code S39} was seen.
 * <p><b>BadPacketsP</b>, steering a client cannot send: while riding, {@code EntityPlayerSP.onUpdate} sends
 * {@code C0C} with {@code moveStrafing} and {@code moveForward}, which {@code MovementInputFromOptions} sets to 0 or
 * ±1 per key pair, {@code (float) (v * 0.3D)} while sneaking, and {@code EntityLivingBase.onLivingUpdate} multiplies
 * by {@code 0.98F} before the packet. Any other value (a speed or vehicle module scaling the input, NaN, ±∞) cannot
 * come from a keyboard. The item-use slowdown ({@code ×0.2F}) is not applied while riding but is allowed too. Exact
 * float comparison; one failure per packet.
 * <p><b>BadPacketsQ</b>, a transaction answer the client never gives: {@code handleConfirmTransaction} answers only an
 * {@code S32} that was not accepted, for window 0 or the open window, and always with {@code accepted = true}. The
 * anti-cheat writes canaries that look like its own pings (window 0, the next id of the same sequence) but are
 * accepted, so a vanilla client reads and ignores them. A client that makes its own answers (disablers, ping spoof,
 * backtrack and blink modes that answer at once to keep lag compensation blind) answers the canary too. Also an
 * answer with {@code accepted = false}, and an answer to a server transaction that was accepted (the server's
 * confirmation of a window click) or never written. Exact: a canary is only judged while the client has not read past
 * it, so an answer to it cannot be a late answer to something else.
 * <p><b>BadPacketsR</b>, riding packets without riding: {@code EntityPlayerSP.onUpdate} sends {@code C0C} only while
 * {@code isRiding()}, and {@code C0B RIDING_JUMP}/{@code OPEN_INVENTORY} only while {@code isRidingHorse()}. The
 * client mounts only when an {@code S1B} names it, so a riding packet once every attach, dismount and respawn
 * written for it has been processed and none left it riding is a disabler or vehicle module sending them itself.
 * Exact.
 * <p><b>BadPacketsS</b>, a window click with an action number the client's counter cannot give:
 * {@code PlayerControllerMP.windowClick} takes it from {@code openContainer.getNextTransactionID} ({@code ++} on a
 * short), and a new container starts at 0. Window 0 is the player's own container, new with every player entity
 * (respawn); every {@code S2D} makes a new one for its window. So each click is the last one in its container + 1,
 * the first one 1. Modules that build their own {@code C0E} (InvManager, ChestStealer, AutoArmor sending packets
 * instead of clicking) do not keep the counter. Until the client has read a respawn or {@code S2D} (a transaction
 * written after it is answered), the old container's next number is allowed too. Not judged while creative is
 * possible ({@code GuiContainerCreative} clicks window 0 with its own container's counter), and the first click
 * after a join or trace start, or after a click CrasherB dropped (the client counted it), only learns the counter.
 * Exact.
 * <p><b>BadPacketsT</b>, a field the 1.8.9 client fills with a constant: a {@code C07} drop or release at
 * {@code BlockPos.ORIGIN} with {@code DOWN}, a {@code C08} item use at -1, -1, -1 with cursor 0, a block click face
 * 0-5 with a cursor of at most 16 sixteenths ({@code (int) (f * 16)} of a hit inside the block), and a {@code C0B}
 * for its own entity with aux 0 (only a riding jump carries a value). Also an item use with the held stack (never
 * without an item) and a {@code C07} ABORT with DOWN or right before a START on its face ({@code clickBlock}).
 * Modules that build these packets themselves (NoSlow, AutoBlock, AutoPot, packet miners, disablers) often fill them
 * differently. Exact.
 * <p><b>BadPacketsU</b>, an attack or right click on a player the client has removed: {@code handleDestroyEntities}
 * removes it from the world before the next tick's mouse-over, and entity ids are never reused, so once a transaction
 * written after the {@code S13} is answered (and no new spawn came) no click can reach it. KillAura with a kept target
 * id, backtrack modes that keep removed entities. Exact.
 * <p><b>BadPacketsX</b>, a dig stopped that was never started: {@code PlayerControllerMP} sends {@code C07 ABORT}
 * ({@code clickBlock} before a new START, {@code resetBlockRemoving}) only while {@code isHittingBlock}, which only a
 * START sets and every ABORT and FINISH clears, in every release. FINISH after an ABORT is vanilla: a held button goes
 * on with the block the crosshair left and came back to, without a new START. FINISH after a FINISH is not, up to
 * 1.13.2 and outside adventure mode. Disablers and packet miners that send ABORT or FINISH on their own (CivBreak-style
 * rebreaks). Learned from the first C07 START, ABORT or FINISH after a join or trace start. Exact.
 * <p>Each failure adds 2 (threshold 2.5: the second one within 10 judged packets is confirmed). O(1) per answer and per
 * tick (the round-trip scan only runs once the age is already over the limit); allocates only when it reports.
 */
public final class BadPacketsChecks implements PlayerContext.TransactionListener, PlayerContext.TickListener,
        PlayerContext.FlagListener, PlayerContext.ItemUseListener, PlayerContext.TeleportAnswerListener,
        PlayerContext.VehicleListener, PlayerContext.WindowListener, PlayerContext.PacketFieldListener,
        PlayerContext.InteractListener {

    /** BadPacketsE: {@code positionUpdateTicks >= 20} sends a position, so at most 20 ticks in a row omit it. */
    static final int MAX_NO_POSITION_TICKS = 21;
    private static final int A = 0;
    private static final int B = 1;
    private static final int C = 2;
    private static final int D = 3;
    private static final int E = 4;
    private static final int F = 5;
    private static final int G = 6;
    private static final int H = 7;
    private static final int I = 8;
    private static final int J = 9;
    private static final int K = 10;
    private static final int L = 11;
    private static final int M = 12;
    private static final int N = 13;
    private static final int O = 14;
    private static final int P = 15;
    private static final int Q = 16;
    private static final int R = 17;
    private static final int S = 18;
    private static final int T = 19;
    private static final int U = 20;
    private static final int V = 21;
    private static final int W = 22;
    private static final int X = 23;
    private static final int Y = 24;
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
    /** BadPacketsS: a counter not known yet (first click after a join or trace start, or in a window opened unseen). */
    private static final int UNKNOWN = Integer.MIN_VALUE;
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

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private final SubCheck[] checks = SubCheck.of(TYPES);
    private long judged;
    private long judgedTicks;
    private long judgedSlots;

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
    private long judgedTurns;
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
    private long judgedPositions;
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
    private long judgedBlockTicks;
    // H: a failure needs a new proof of the open window before the next.
    private boolean windowArmed = true;
    private long judgedWindowActions;
    // I: whether a C08 item use came since the last C07 release (unknown until the first of either).
    private int useState = USE_UNKNOWN;
    /** 1.9+: transaction written before the last flag byte that may start a use on the client, or -1 (none left). */
    private long useFlagSeq = -1;
    private long judgedReleases;
    private long postTicks;
    private long judgedTeleports;
    private long judgedSteers;
    private long judgedRidingPackets;
    // S: the client's container counters. Window 0 (the player's own container) lives as long as the player entity;
    // another window gets a new container at every S2D. A reset (respawn, S2D) is certain once a transaction written
    // after it is answered; until then the old container may still be clicked.
    private final ClickCounter inventoryCounter = new ClickCounter();
    private final ClickCounter windowCounter = new ClickCounter();
    private int winId = -1;
    private int seenRespawns;
    private int seenRespawnsOnly;
    private long judgedClicks;
    private long judgedFields;
    /** W: {@code C18} spectate packets judged (game mode known). */
    private long judgedSpectates;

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
    private long longestSilence;
    private int tickRespawns;
    private int tickChunkX = Integer.MIN_VALUE;
    private int tickChunkZ = Integer.MIN_VALUE;
    private int overtakenTicks;
    private long maxExcessNanos;

    public BadPacketsChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        judged++;
        CheckSettings s = config.get().get(CheckType.BADPACKETS_A);
        checks[0].pass(s);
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
                || player.selfPossiblyRiding() || player.cameraMayBeAway()) {
            silenceArmed = false;
            return;
        }
        silenceFailed++;
        longestSilence = Math.max(longestSilence, proven);
        judge(player, Y, String.format("answered transactions for %.1f s without a movement packet", proven / 1e9));
    }

    /** Y: a flying packet of the client's own tick (ViaVersion's filler never gets here). */
    private void endSilence(PlayerContext player) {
        pass(Y);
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

    /** BadPacketsY: the longest failed stretch of answers without a flying packet. */
    public long longestSilenceMs() {
        return longestSilence / MS;
    }

    @Override
    public void onTransactionAnomaly(PlayerContext player, int skipped, short actionId, long nanos) {
        CheckSettings s = config.get().get(CheckType.BADPACKETS_A);
        if (!s.enabled || player.latency().hasOverflowed()) {
            return;
        }
        String detail = skipped == LatencyTracker.UNKNOWN_ANSWER
                ? "answered transaction " + actionId + ", which is not pending (never sent or answered before)"
                : "answered transaction " + actionId + " and skipped " + skipped + " older pending";
        // Seen on a legit player stuck in a block: logged, no evidence.
        double weight = skipped != LatencyTracker.UNKNOWN_ANSWER && player.setbackBurstLost() ? 0.0D : 2.0D;
        fail(player, 0, s, weight, skipped == LatencyTracker.UNKNOWN_ANSWER ? 0 : skipped, detail);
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
                    judge(player, I, "released an item use without using an item since its last release");
                }
            } else if (useState == USE_SENT) {
                pass(I);
            }
            if (useState != USE_UNKNOWN) {
                judgedReleases++;
            }
            useState = USE_RELEASED;
            return;
        }
        if (cause != PlayerContext.FlagCause.HELD_ITEM) {
            return;
        }
        heldItemThisTick = true;
        judgedSlots++;
        int slot = player.slotPacket();
        if (slot < 0 || slot > 8) {
            judge(player, C, "held item slot " + slot + " (the hotbar is 0-8)");
        } else if (player.slotRepeated()) {
            judge(player, D, "held item change to slot " + slot + ", the slot it already sent");
        } else {
            pass(D);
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
        int dead = player.deadActionThisTick();
        if (dead > 0) {
            judge(player, N, DEAD_NAMES[dead] + " while dead (the death screen was open)");
        }
        int strayDig = player.strayDigThisTick();
        if (strayDig >= 0) {
            judge(player, X, strayDig == ConnectionEvents.DIG_ABORT
                    ? "aborted digging (C07 ABORT) with no dig started since its last ABORT or FINISH"
                    : "finished digging (C07 FINISH) twice with no dig started in between");
        }
        int abilities = player.illegalAbilitiesThisTick();
        if (abilities >= 0) {
            judge(player, O, String.format("sent abilities (flying %b, may fly %b) without being allowed to fly",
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
                judge(player, M, player.modernSelf() == null
                        ? "ignored a teleport (answered a later transaction without answering the S08)"
                        : "ignored a teleport or a rotation (answered a later ping without answering it)");
            }
        }
        CheckSettings s = config.get().get(CheckType.BADPACKETS_B);
        checks[1].pass(s);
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
        maxExcessNanos = Math.max(maxExcessNanos, excess);
        if (excess <= limit) {
            return;
        }
        failedAtAcked = latency.ackedSequence();
        fail(player, 1, s, 1.0D + Math.min(1.0D, excess / (B_FULL_WEIGHT_MS * MS)), excess / 1e6,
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
            fail(player, 1, s, 2.0D, overtakenTicks, "transaction unanswered " + overtakenTicks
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
        boolean silentEnd = heldItemThisTick || player.handClicksThisTick() > 0;
        heldItemThisTick = false;
        if (sprintBlockPending) {
            sprintBlockPending = false;
            if (!silentEnd && !blockFailed) {
                blockFailed = true;
                judge(player, G, "kept sprinting while blocking with a sword (" + (tickIndex - blockTick)
                        + " ticks after the block started)");
            }
        }
        if (player.handClicksThisTick() > 0 || player.latency().ackedSequence() >= blockEndSeq) {
            // A click on the slot in hand may move the sword away, which ends the block without a packet; so does the
            // server packet that replaced it once the client may have processed it.
            blocking = false;
        }
        // 1.14+ keep sprinting while they use an item (Protocols.itemUseStopsSprint); a 1.9-1.13.2 client only blocks
        // when ViaVersion's shield-blocking put a shield in its off hand, which the server does not see.
        if (blocking && !player.selfPossiblyRiding() && player.self().sprintKnown()
                && !Protocols.newerThan18(player.protocol())) {
            judgedBlockTicks++;
            if (player.self().sprinting()) {
                sprintBlockPending = true;
            } else {
                pass(G);
            }
        }
        tickIndex++;
    }

    /** H: world actions while a window was certainly open; a failure waits for a new proof of the window. */
    private void judgeWindowActions(PlayerContext player) {
        int actions = player.windowWorldActionsThisTick();
        boolean proven = player.windowProofsThisTick() > 0;
        if (actions == 0) {
            if (proven) {
                windowArmed = true;
            }
            return;
        }
        judgedWindowActions += actions;
        if (!windowArmed && !proven) {
            return;
        }
        windowArmed = false;
        int kind = player.windowWorldAction();
        String what = kind == PlayerContext.WORLD_ATTACK ? "attacked" : kind == PlayerContext.WORLD_SWING
                ? "swung its arm" : kind == PlayerContext.WORLD_DIG ? "started digging" : "clicked a block or item";
        judge(player, H, what + " with window " + player.openWindow() + " open"
                + (actions > 1 ? " (" + actions + " actions this tick)" : ""));
    }

    private void judgePackets(PlayerContext player, boolean oneTick, boolean maybeUse) {
        judgedTicks++;
        judgeSprintBlock(player);
        judgeWindowActions(player);
        pass(C);
        pass(E);
        // BadPacketsF: onUpdateWalkingPlayer compares isSprinting()/isSneaking() with the last state it sent once a
        // tick and sends at most one action for each.
        // Several ticks may lie in a span of a client that skips idle ticks: each may send one of each.
        if (oneTick && (sprintActions > 1 || sneakActions > 1)) {
            judge(player, F, sprintActions > 1 ? sprintActions + " sprint actions in one tick (sprint reset without"
                    + " stopping)" : sneakActions + " sneak actions in one tick");
        } else if (oneTick) {
            pass(F);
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
        int post = player.postActionThisTick();
        if (oneTick && post >= 0 && !forced && !player.cameraAwayThisTick()) {
            postTicks++;
            judge(player, K, ORDER_NAMES[post] + " sent after its tick's movement packet");
        } else if (oneTick) {
            pass(K);
        }
        if (selfAttacks > 0) {
            if (!player.cameraAwayThisTick() && !spectator) {
                judge(player, C, "attacked itself (#" + player.selfEntityId() + ")");
            }
            selfAttacks = 0;
        }
        if (selfInteracts > 0) {
            if (!player.cameraAwayThisTick() && !spectator) {
                judge(player, C, "right-clicked itself (#" + player.selfEntityId() + ")");
            }
            selfInteracts = 0;
        }
        // BadPacketsE: positionUpdateTicks forces a position every 21st tick at the latest.
        if (player.self().positionExact() || riding || forced || player.tickEndAlone()) {
            noPositionRun = 0;
        } else if (++noPositionRun >= MAX_NO_POSITION_TICKS) {
            noPositionRun = 0;
            judge(player, E, MAX_NO_POSITION_TICKS + " movement packets in a row without a position");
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
                    judgedPositions++;
                    double dx = x - sentX;
                    double dy = y - sentY;
                    double dz = z - sentZ;
                    double moved = dx * dx + dy * dy + dz * dz;
                    double threshold = Protocols.movementThresholdSquared(player.protocol());
                    if (!(moved > threshold) && ticksSinceSent < FORCED_POSITION_TICKS) {
                        judge(player, L, String.format("sent a position %.6f from the last one after %d ticks (the"
                                + " client leaves out moves within %s for %d ticks)", Math.sqrt(moved),
                                ticksSinceSent, Protocols.movementThreshold(player.protocol()),
                                FORCED_POSITION_TICKS));
                    } else {
                        pass(L);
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
                judge(player, C, String.format("pitch %.3f (the mouse clamps it to +-90)", pitch));
            }
            if (yaw == lastYaw && pitch == lastPitch) {
                if (!lastMaybeUse) {
                    judge(player, D, String.format("rotation %.3f/%.3f sent again unchanged", yaw, pitch));
                }
            } else {
                pass(D);
            }
        }
        // BadPacketsV: the mouse adds to rotationYaw without bound and nothing in 1.8.9 wraps it outside a teleport,
        // so a whole-turn jump from a quiet tick is a rotation computed in [-180, 180] (atan2) and sent as is. A frame
        // that hangs is the exception: MouseHelper adds up the mouse meanwhile and one tick gets all of it.
        double turn = (double) yaw - lastYaw;
        if (rotationKnown && !forced && !riding && !player.cameraAwayThisTick()) {
            if (turnKnown && !afterGap) {
                judgedTurns++;
                double turns = Math.rint(turn / 360.0D);
                double residue = turn - turns * 360.0D;
                if (Math.abs(turn) > WRAP_MIN_TURN && Math.abs(residue) < WRAP_RESIDUE
                        && Math.abs(lastTurn) < WRAP_RESIDUE && Math.abs(yaw) < WRAP_MAX_YAW) {
                    judge(player, V, String.format("yaw jumped %.3f to %.3f (%.0f whole turns, %.3f left), the"
                            + " client never wraps its yaw", turn, yaw, turns, residue));
                } else {
                    pass(V);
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

    private void pass(int i) {
        CheckSettings s = config.get().get(TYPES[i]);
        checks[i].pass(s);
    }

    private void judge(PlayerContext player, int i, String detail) {
        CheckSettings s = config.get().get(TYPES[i]);
        if (s.enabled) {
            fail(player, i, s, 2.0D, 1.0D, detail);
        }
    }

    private void fail(PlayerContext player, int i, CheckSettings s, double weight, double magnitude, String detail) {
        checks[i].failWeighted(player, s, sink, weight, magnitude, detail);
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    private static int index(CheckType type) {
        for (int i = 0; i < TYPES.length; i++) {
            if (TYPES[i] == type) {
                return i;
            }
        }
        throw new IllegalArgumentException(type.id() + " is not a BadPackets check");
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type.family().equals("BadPackets");
    }

    /** Tick-ending flying packets judged by C, D and E. */
    public long judgedTicks() {
        return judgedTicks;
    }

    /** {@code C09} held item changes judged by C and D. */
    public long judgedSlots() {
        return judgedSlots;
    }

    /** G: client ticks judged while blocking with a sword and the sprint state known. */
    public long judgedBlockTicks() {
        return judgedBlockTicks;
    }

    /** H: world actions that arrived while a window was certainly open. */
    public long judgedWindowActions() {
        return judgedWindowActions;
    }

    /** I: item releases judged (a release or use seen before them). */
    /** BadPacketsV: yaw turns judged (tick-ending flying packets after a known turn). */
    public long judgedTurns() {
        return judgedTurns;
    }

    /** BadPacketsK: ticks with an action sent after the flying packet. */
    public long postTicks() {
        return postTicks;
    }

    public long judgedReleases() {
        return judgedReleases;
    }

    @Override
    public void onTeleportAnswer(PlayerContext player, long nanos, boolean judged, boolean matched, float yaw,
                                 float pitch, float expectedYaw, float expectedPitch, int relativeFlags) {
        pass(M);
        silenceArmed = false; // the chunk at the new place may not be there yet
        teleportPitch = pitch;
        if (!judged) {
            return;
        }
        judgedTeleports++;
        if (matched) {
            pass(J);
        } else {
            judge(player, J, String.format("answered a teleport to yaw %.2f pitch %.2f with yaw %.2f pitch %.2f",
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
        judge(player, Q, what);
    }

    private void judgeRiding(PlayerContext player, String what) {
        if (player.selfEntityId() == -1) {
            return;
        }
        judgedRidingPackets++;
        if (player.selfCertainlyNotRiding()) {
            judge(player, R, what + " while certainly riding nothing");
        } else {
            pass(R);
        }
    }

    /** One client container's action counter, and the one it replaces until the client has read the reset. */
    private static final class ClickCounter {
        int last = UNKNOWN;
        int old = UNKNOWN;
        long resetSeq = Long.MIN_VALUE;
        /** The replaced container has the same window id, so a click until the reset is read may be on it. */
        boolean sameId;

        void forget() {
            last = UNKNOWN;
            old = UNKNOWN;
            resetSeq = Long.MIN_VALUE;
        }

        /** A new container from 0, written after own transaction {@code seq}. */
        void reset(long seq, boolean sameId) {
            this.sameId = sameId;
            old = resetSeq == Long.MIN_VALUE ? last : UNKNOWN;
            last = 0;
            resetSeq = seq;
        }
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        syncRespawns(player);
        boolean sameId = windowId == winId;
        if (!sameId) {
            windowCounter.forget();
            winId = windowId;
        }
        windowCounter.reset(player.latency().sentSequence(), sameId);
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        int action = player.clickAction();
        if (action == PlayerContext.NO_ACTION || !Protocols.clickCarriesCounter(player.protocol())) {
            // 1.17+: the click carries a state id; ViaVersion writes 0 as its number.
            return;
        }
        syncRespawns(player);
        if (player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            // GuiContainerCreative clicks window 0 with the counter of its own ContainerCreative.
            inventoryCounter.forget();
            windowCounter.forget();
            return;
        }
        if (player.clickDropped()) {
            // A click dropped by CrasherB moved the counter of a window not known here: this click learns it again.
            inventoryCounter.forget();
            windowCounter.forget();
        }
        if (windowId != 0 && slot == -999 && button == 2 && mode == 5
                && Protocols.translatorClicksForTrades(player.protocol())) {
            // A drag end, or ViaVersion's trade resync with a random number in its shape: the next click learns the
            // window's counter again.
            windowCounter.forget();
            return;
        }
        ClickCounter c;
        if (windowId == 0) {
            c = inventoryCounter;
        } else {
            if (windowId != winId) {
                // A window whose S2D was not seen (trace start), or the previous one before the client read the new
                // S2D: learn its counter.
                winId = windowId;
                windowCounter.forget();
            }
            c = windowCounter;
        }
        if (c.resetSeq != Long.MIN_VALUE && player.latency().ackedSequence() > c.resetSeq) {
            c.resetSeq = Long.MIN_VALUE;
            c.old = UNKNOWN;
        }
        if (c.last == UNKNOWN) {
            if (c.resetSeq == Long.MIN_VALUE) {
                c.last = action;
            } // else the click may be on the container that is on its way out
            return;
        }
        int expected = (short) (c.last + 1);
        if (action == expected) {
            if (c.resetSeq != Long.MIN_VALUE && c.sameId && (c.old == UNKNOWN || action == (short) (c.old + 1))) {
                // The first click on the new container or the first on the old one.
                c.last = UNKNOWN;
                return;
            }
            c.last = action;
            c.resetSeq = Long.MIN_VALUE;
            c.old = UNKNOWN;
            judgedClicks++;
            pass(S);
            return;
        }
        if (c.resetSeq != Long.MIN_VALUE) {
            // The client may not have read the reset yet: a click on the container it replaces.
            if (c.old == UNKNOWN) {
                c.old = action;
                return;
            }
            if (action == (short) (c.old + 1)) {
                c.old = action;
                judgedClicks++;
                pass(S);
                return;
            }
        }
        judgedClicks++;
        String detail = "clicked window " + windowId + " with action number " + action
                + ", but the client's counter gives " + expected
                + (c.resetSeq != Long.MIN_VALUE ? " or " + (short) (c.old + 1) : "");
        c.last = action;
        c.resetSeq = Long.MIN_VALUE;
        c.old = UNKNOWN;
        judge(player, S, detail);
    }

    /** A respawn gives the client a new player entity with a new window-0 container; a join, an unknown one. */
    private void syncRespawns(PlayerContext player) {
        if (player.respawns() == seenRespawns) {
            return;
        }
        int respawnsOnly = player.respawnsOnly() - seenRespawnsOnly;
        int joins = player.respawns() - seenRespawns - respawnsOnly;
        seenRespawns = player.respawns();
        seenRespawnsOnly = player.respawnsOnly();
        winId = -1;
        windowCounter.forget();
        if (joins > 0 || respawnsOnly > 1) {
            inventoryCounter.forget();
            if (respawnsOnly > 0) {
                inventoryCounter.resetSeq = player.lastRespawnSeq();
            }
        } else {
            inventoryCounter.reset(player.lastRespawnSeq(), true);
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
                judgedFields++;
                judge(player, T, bad);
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
        judgedFields++;
        if (bad == null) {
            pass(T);
        } else {
            judge(player, T, bad);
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
        judgedSpectates++;
        if (mode.possibly(GameModeTracker.SPECTATOR)) {
            pass(W);
        } else {
            judge(player, W, "spectated (C18) in game mode " + mode.latest()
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
            judgedFields++;
            judge(player, T, "aborted digging with face " + abortFace + " and sent no START on that face after it "
                    + "(1.8.9 aborts with DOWN or right before that START)");
            abortFace = -1;
        }
    }

    @Override
    public void onRemovedTarget(PlayerContext player, int entityId, boolean attack, long nanos) {
        judge(player, U, (attack ? "attacked" : "right-clicked") + " player " + entityId
                + ", which its client had already removed from the world (S13 processed)");
    }

    @Override
    public void onUnspawnedTarget(PlayerContext player, int entityId, boolean spawnWritten, long nanos) {
        judge(player, C, "clicked entity " + entityId + (spawnWritten ? " before its client processed the spawn"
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
        judgedSteers++;
        boolean strafeOk = validSteer(strafe);
        if (strafeOk && validSteer(forward)) {
            pass(P);
        } else {
            judge(player, P, String.format("steered a vehicle with %s %s, which no key gives",
                    strafeOk ? "forward" : "strafe", Float.toString(strafeOk ? forward : strafe)));
        }
    }

    @Override
    public void onRidingJump(PlayerContext player, long nanos, int boost) {
        judgeRiding(player, "jumped a horse (C0B)");
    }

    /** T: C07/C08/C0B packets whose raw fields were judged. */
    public long judgedFields() {
        return judgedFields;
    }

    /** BadPacketsW: {@code C18} spectate packets judged. */
    public long judgedSpectates() {
        return judgedSpectates;
    }

    /** S: window clicks judged (the container's counter was known). */
    public long judgedClicks() {
        return judgedClicks;
    }

    /** R: riding packets ({@code C0C}, horse jump, horse inventory) judged with the own entity known. */
    public long judgedRidingPackets() {
        return judgedRidingPackets;
    }

    /** P: {@code C0C} steering packets judged. */
    public long judgedSteers() {
        return judgedSteers;
    }

    /** L: tick-ending positions judged (the last sent position was known). */
    public long judgedPositions() {
        return judgedPositions;
    }

    /** J: teleport answers judged (the teleport set yaw or pitch absolutely). */
    public long judgedTeleports() {
        return judgedTeleports;
    }

    /** Transaction answers in order. */
    public long judged() {
        return judged;
    }

    /** BadPacketsB: largest unanswered age above the round trip seen while ticking, once it passed the limit's age. */
    public long maxExcessNanos() {
        return maxExcessNanos;
    }

    public double buffer(CheckType type) {
        return checks[index(type)].buffer();
    }

    public int violations(CheckType type) {
        return checks[index(type)].violations();
    }

    public long failures(CheckType type) {
        return checks[index(type)].failures();
    }
}
