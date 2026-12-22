package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.TickSpans;

import java.util.function.Supplier;

/**
 * PacketOrderA-E: what one 1.8.9 client tick can contain. See {@code docs/checks/packetorder.md}.
 *
 * <p>{@code Minecraft.runTick} picks what the crosshair is on once ({@code objectMouseOver}) and every click of the
 * tick uses that pick: {@code clickMouse} attacks the picked entity or digs the picked block, {@code rightClickMouse}
 * right-clicks the picked entity ({@code C02} INTERACT) or block ({@code C08} with its position), and the held button
 * ({@code sendClickBlockToController}) keeps digging the picked block.
 * <ul>
 *   <li><b>PacketOrderA</b>: one tick names two different things: an entity and a block (attack or entity right click
 *       next to a dig START/FINISH or a block click), two different entities across attack and right click, or two
 *       different blocks across dig and block click. Two attacks are KillAuraB's, two digs NukerA's, two block clicks
 *       FastPlaceB's. Multi-aura, Nuker with aura, Scaffold or AutoBlock that click a block while the aura hits.</li>
 *   <li><b>PacketOrderB</b>: a dig START or FINISH in a tick without an arm swing ({@code C0A}). {@code clickMouse}
 *       swings before {@code clickBlock} sends START; the held button sends START or FINISH from
 *       {@code onPlayerDamageBlock}, which returns true and swings right after; {@code EntityPlayerSP.swingItem} always
 *       sends {@code C0A}. Packet Nuker/FastBreak/GhostHand that send digs without the click.</li>
 *   <li><b>PacketOrderC</b>: a {@code C09} slot change that {@code syncCurrentPlayItem} cannot send. It sends only from
 *       {@code updateController} at the start of {@code runTick} (before any other action of the tick) and directly
 *       before the action that called it ({@code C02} attack/right click, {@code C07} release/dig, {@code C08}); the
 *       one exception is {@code onPlayerDamageBlock} while the attack button is held on a block, and it syncs before it
 *       digs, last of all in the tick: never after that tick's FINISH (AutoTool switching back). NoSlow and AutoBlock
 *       "switch" modes that send {@code C09} to another slot and straight back keep the server's item use and
 *       bypass the slowdown.</li>
 *   <li><b>PacketOrderD</b>: the inventory key, the drop key and the clicks in the wrong order. {@code runTick} lets
 *       an open screen handle all mouse and keyboard events first ({@code C0E}/{@code C0D}), then handles the
 *       inventory key ({@code C16} and the screen), the drop key ({@code C07} drop), and only then releases, attacks,
 *       uses and digs (with their {@code C0A}); a screen opened in the tick takes input from the next tick. So a
 *       {@code C16} after a swing, attack, right click, {@code C08}, release, dig, drop or window click/close of its
 *       tick, a drop after a swing, attack, right click, {@code C08}, release, dig or window click/close, and a window
 *       click or close after the tick's {@code C16} are impossible (1.8.9 and 1.7.10 {@code runTick}). AutoArmor,
 *       InventoryCleaner and AutoPot modules that open the inventory and click at once, or drop and open around their
 *       own clicks.</li>
 *   <li><b>PacketOrderE</b>: a pickup ({@code C0E} mode 0 on a slot, or the double click's mode 6) and a shift-click
 *       (mode 1) in one tick. {@code GuiContainer.mouseClicked}/{@code mouseReleased} send mode 1 with shift down and
 *       mode 0 or 6 without, reading {@code Keyboard.isKeyDown}, which only changes when the frame polls the keyboard;
 *       an open screen handles every queued mouse event in one {@code handleInput}, so all clicks of a tick see the
 *       same shift state. A held stack dropped outside the window (slot -999) is mode 0 with either state and does not
 *       count. AutoArmor, InventoryCleaner, Refill and ChestStealer modules that mix both. Not judged in creative (its
 *       inventory screen makes up its own clicks).</li>
 * </ul>
 * Exact: no margin. Not judged in a tick the camera may have been on another entity or spectator mode is possible.
 * 1.9+ (version branches, {@code docs/CLIENT-1.9.md}): a span between two flying packets may hold several ticks of a
 * client that skips idle ticks, each with its own pick and its own {@code updateController}, so A and C are judged only
 * on spans of one tick ({@link TickSpans}); B is not judged in a tick ViaVersion may have dropped the swing in
 * ({@link PlayerContext#swingMayBeDroppedInTick}), and waits for the swing past the translator's idle filler: these
 * clients swing right after each START/FINISH, and the filler can come between. O(1) per packet, no allocation unless
 * it reports.
 */
public final class PacketOrderChecks implements PlayerContext.DigListener, PlayerContext.PlaceListener,
        PlayerContext.InteractListener, PlayerContext.FlagListener, PlayerContext.TickListener,
        PlayerContext.WindowListener {

    private static final int NONE = 0;
    private static final int ATTACK = 1;
    private static final int INTERACT = 2;
    private static final int DIG = 1;
    private static final int PLACE = 2;
    private static final String[] ENTITY_NAMES = {"", "attacked", "right-clicked"};
    private static final String[] BLOCK_NAMES = {"", "dug", "clicked"};

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck target = new SubCheck(CheckType.PACKETORDER_A);
    private final SubCheck swing = new SubCheck(CheckType.PACKETORDER_B);
    private final SubCheck slot = new SubCheck(CheckType.PACKETORDER_C);
    private final TickSpans spans = new TickSpans();
    private final SubCheck order = new SubCheck(CheckType.PACKETORDER_D);
    private final SubCheck shiftMix = new SubCheck(CheckType.PACKETORDER_E);
    // E: clicks of the current tick made with shift up (mode 0 on a slot, mode 6) and with shift down (mode 1).
    private int tickPickups;
    private int tickQuickMoves;
    private long judgedClickTicks;

    // D: what the current tick sent so far (D_* bits), the first click's name, and the first order failure.
    private static final int D_CLICK = 1;
    private static final int D_DROP = 2;
    private static final int D_WINDOW = 4;
    private static final int D_OPEN = 8;
    private int tickSent;
    private String clickName;
    private String orderFailure;
    private boolean orderSeen;
    private long judgedOrderTicks;

    // C: the latest C09 that must be followed directly by its action (client packet number), else -1.
    private long loneSlotPacket = -1;
    private int loneSlot;
    private boolean attackedThisTick;
    private int slotChecks;
    private String slotFailure;
    private boolean finishedThisTick;
    /** A slot change after the tick's FINISH: no exception applies. */
    private String afterFinish;
    private long judgedSlotTicks;
    /** Client ticks since the latest dig START, ABORT or FINISH. */
    private int ticksSinceDig = Integer.MAX_VALUE;
    /** onPlayerDamageBlock's blockHitDelay after a break is 5 ticks; one more for the tick of the break. */
    private static final int DIG_HOLD_TICKS = 6;

    // A: the first entity and block of the tick, and the first conflict found.
    private int entityKind;
    private int entityId;
    private int blockKind;
    private boolean blockKnown;
    private int blockX;
    private int blockY;
    private int blockZ;
    private String conflict;
    private int pendingDig = -1;
    // B: START/FINISH digs of the tick.
    private int digs;
    private int lastDig;
    // B: START/FINISH digs whose swing had not come when the translator's idle filler closed their span.
    private int openDigs;
    private int openDig;
    private boolean openSwingDropped;
    private boolean openUnswung;

    private long judgedTargetTicks;
    private long judgedDigTicks;

    public PacketOrderChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    // ---- packets ---------------------------------------------------------------------------------------------------

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int id) {
        if (cause == PlayerContext.FlagCause.ATTACK) {
            openDigPassed(player);
            syncAction(player, "an attack");
            clickPhase("an attack");
            attackedThisTick = true;
            entity(ATTACK, id);
        } else if (cause == PlayerContext.FlagCause.USE_ITEM) {
            syncAction(player, "an item use");
        } else if (cause == PlayerContext.FlagCause.HELD_ITEM) {
            closeLoneSlot(player, "another slot change");
            if (finishedThisTick && afterFinish == null) {
                afterFinish = String.format("switched to slot %d after finishing a block in the same tick (vanilla syncs"
                        + " the slot before it digs)", player.heldSlot());
            }
            if (player.actionsThisTick() > 1 || attackedThisTick) {
                // Not updateController's: must be the sync of the action right after it.
                loneSlotPacket = player.clientPackets();
                loneSlot = player.heldSlot();
            }
        }
    }

    /** An action that syncs the slot first: a C09 directly before it is that sync. */
    private void syncAction(PlayerContext player, String what) {
        if (loneSlotPacket >= 0) {
            if (player.clientPackets() == loneSlotPacket + 1) {
                slotChecks++;
                loneSlotPacket = -1;
            } else {
                closeLoneSlot(player, what + " with other packets between");
            }
        }
    }

    private void closeLoneSlot(PlayerContext player, String next) {
        if (loneSlotPacket < 0) {
            return;
        }
        slotChecks++;
        if (slotFailure == null && player.slotSyncedByHiddenAttack() != loneSlotPacket) {
            slotFailure = String.format("switched to slot %d after other actions of its tick, followed by %s (vanilla"
                    + " sends C09 only at the tick start or directly before its attack, dig or use)", loneSlot, next);
        }
        loneSlotPacket = -1;
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int id, boolean at, float x, float y, float z) {
        syncAction(player, "a right click");
        clickPhase("an entity right click");
        entity(INTERACT, id);
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        if (action == ConnectionEvents.DIG_DROP_ITEM || action == ConnectionEvents.DIG_DROP_STACK) {
            closeLoneSlot(player, "a drop (dropOneItem does not sync the slot)");
            drop(player);
        } else {
            syncAction(player, "a dig");
            clickPhase(action == ConnectionEvents.DIG_RELEASE_USE_ITEM ? "an item release" : "a dig");
        }
        if (action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_ABORT
                || action == ConnectionEvents.DIG_FINISH) {
            ticksSinceDig = 0;
        }
        pendingDig = -1;
        if (action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH) {
            openDigPassed(player);
            finishedThisTick |= action == ConnectionEvents.DIG_FINISH;
            digs++;
            lastDig = action;
            pendingDig = action;
            // The position follows in digTarget (platform record); until then the block is unknown.
            block(DIG, false, 0, 0, 0);
        }
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (pendingDig < 0) {
            return;
        }
        pendingDig = -1;
        block(DIG, true, x, y, z);
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        syncAction(player, "a block click");
        clickPhase("a block or item click (C08)");
        pendingDig = -1;
        block(PLACE, false, 0, 0, 0);
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        block(PLACE, true, x, y, z);
    }

    // ---- D ---------------------------------------------------------------------------------------------------------

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
    }

    @Override
    public void onOpenInventory(PlayerContext player, long nanos) {
        orderSeen = true;
        String before = (tickSent & D_CLICK) != 0 ? clickName : player.swungThisTick() ? "an arm swing"
                : (tickSent & D_DROP) != 0 ? "a drop" : (tickSent & D_WINDOW) != 0 ? "a window click or close" : null;
        if (before != null && orderFailure == null) {
            orderFailure = "opened the inventory (C16) after " + before + " in the same tick (runTick handles the"
                    + " inventory key before the drop key and the clicks, and an open screen takes every key)";
        }
        tickSent |= D_OPEN;
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        windowAction("clicked in a window (C0E)");
        if (mode == 1) {
            tickQuickMoves++;
        } else if (mode == 6 || mode == 0 && slot != -999) {
            tickPickups++;
        }
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        if (!fromServer) {
            windowAction("closed a window (C0D)");
        }
    }

    private void windowAction(String what) {
        if ((tickSent & D_OPEN) != 0 && orderFailure == null) {
            orderFailure = what + " in the tick it opened the inventory (C16): a screen takes input from the next"
                    + " tick";
        }
        tickSent |= D_WINDOW;
    }

    /** A {@code C07} drop: {@code runTick}'s drop key comes after the screen's input and before every click. */
    private void drop(PlayerContext player) {
        orderSeen = true;
        String before = (tickSent & D_CLICK) != 0 ? clickName : player.swungThisTick() ? "an arm swing"
                : (tickSent & D_WINDOW) != 0 ? "a window click or close" : null;
        if (before != null && orderFailure == null) {
            orderFailure = "dropped an item (C07) after " + before + " in the same tick (runTick handles the drop key"
                    + " before the clicks, and an open screen takes every key)";
        }
        tickSent |= D_DROP;
    }

    /** A release, attack, right click, {@code C08} or dig: {@code runTick}'s click handling. */
    private void clickPhase(String name) {
        if ((tickSent & D_CLICK) == 0) {
            clickName = name;
        }
        tickSent |= D_CLICK;
    }

    /** PacketOrderE: one tick's clicks share one shift state. A single click says nothing and drains no buffer. */
    private void judgeShift(PlayerContext player) {
        int pickups = tickPickups;
        int quickMoves = tickQuickMoves;
        tickPickups = 0;
        tickQuickMoves = 0;
        if (pickups + quickMoves < 2 || player.protocol() > Protocols.V1_8 || player.postActionThisTick() >= 0
                || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            return;
        }
        CheckSettings e = config.get().get(CheckType.PACKETORDER_E);
        if (!e.enabled) {
            return;
        }
        judgedClickTicks++;
        if (pickups > 0 && quickMoves > 0) {
            shiftMix.fail(player, e, sink, 1.0D, String.format("sent %d pickup and %d shift-click window clicks in one"
                    + " tick (all clicks of a tick see the same shift key)", pickups, quickMoves));
        } else {
            shiftMix.pass(e);
        }
    }

    private void judgeOrder(PlayerContext player) {
        boolean seen = orderSeen || (tickSent & D_OPEN) != 0;
        String failure = orderFailure;
        tickSent = 0;
        clickName = null;
        orderFailure = null;
        orderSeen = false;
        // Not judged: a tick an action came after the previous flying packet (BadPacketsK's), a camera on another
        // entity, possible spectator mode (the hotbar keys and middle click drive the spectator menu).
        if (!seen || player.protocol() > Protocols.V1_8 || player.postActionThisTick() >= 0
                || player.cameraAwayThisTick() || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        CheckSettings d = config.get().get(CheckType.PACKETORDER_D);
        if (!d.enabled) {
            return;
        }
        judgedOrderTicks++;
        if (failure != null) {
            order.fail(player, d, sink, 1.0D, failure);
        } else {
            order.pass(d);
        }
    }

    private void entity(int kind, int id) {
        if (conflict == null) {
            if (blockKind != NONE) {
                conflict = String.format("%s entity %d and %s block %s in one tick (vanilla: one crosshair pick)",
                        ENTITY_NAMES[kind], id, BLOCK_NAMES[blockKind], blockText());
            } else if (entityKind != NONE && id != entityId && kind != entityKind) {
                conflict = String.format("%s entity %d and %s entity %d in one tick (vanilla: one crosshair pick)",
                        ENTITY_NAMES[entityKind], entityId, ENTITY_NAMES[kind], id);
            }
        }
        if (entityKind == NONE) {
            entityKind = kind;
            entityId = id;
        }
    }

    private void block(int kind, boolean known, int x, int y, int z) {
        if (conflict == null) {
            if (entityKind != NONE) {
                conflict = String.format("%s entity %d and %s block %s in one tick (vanilla: one crosshair pick)",
                        ENTITY_NAMES[entityKind], entityId, BLOCK_NAMES[kind],
                        known ? x + "," + y + "," + z : "?");
            } else if (known && blockKnown && kind != blockKind && (x != blockX || y != blockY || z != blockZ)) {
                conflict = String.format("%s block %d,%d,%d and %s block %d,%d,%d in one tick (vanilla: one pick)",
                        BLOCK_NAMES[blockKind], blockX, blockY, blockZ, BLOCK_NAMES[kind], x, y, z);
            }
        }
        if (blockKind == NONE) {
            blockKind = kind;
        }
        if (known && !blockKnown) {
            blockKnown = true;
            blockX = x;
            blockY = y;
            blockZ = z;
        }
    }

    private String blockText() {
        return blockKnown ? blockX + "," + blockY + "," + blockZ : "?";
    }

    // ---- tick ------------------------------------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean oneTick = spans.next(player);
        closeLoneSlot(player, "the tick's movement packet");
        judgeSlot(player, oneTick);
        judgeOrder(player);
        judgeShift(player);
        boolean hadTarget = entityKind != NONE || blockKind != NONE;
        String failedTarget = conflict;
        int dug = digs;
        int dig = lastDig;
        entityKind = NONE;
        blockKind = NONE;
        blockKnown = false;
        conflict = null;
        pendingDig = -1;
        digs = 0;
        if (!hadTarget && openDigs == 0) {
            return;
        }
        if (player.cameraAwayThisTick() || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            openDigs = 0;
            return;
        }
        CheckConfig cfg = config.get();
        judgeSwing(player, cfg.get(CheckType.PACKETORDER_B), dug, dig);
        if (!hadTarget) {
            return;
        }
        CheckSettings a = cfg.get(CheckType.PACKETORDER_A);
        if (a.enabled && oneTick) {
            judgedTargetTicks++;
            if (failedTarget != null) {
                target.fail(player, a, sink, 1.0D, failedTarget);
            } else {
                target.pass(a);
            }
        }
    }

    /** B: the tick's digs, and those that still waited for their swing when the filler came. */
    private void judgeSwing(PlayerContext player, CheckSettings b, int dug, int dig) {
        boolean swung = player.swungInTick();
        boolean dropped = player.swingMayBeDroppedInTick();
        if (openDigs > 0) {
            if (openUnswung) {
                // Another click came first, so these digs had no swing.
                judgeSwing(player, b, openDigs, openDig, false, openSwingDropped || dropped);
            } else {
                if (dug == 0) {
                    dig = openDig;
                }
                dug += openDigs;
                dropped |= openSwingDropped;
            }
            openDigs = 0;
        }
        if (dug > 0 && !swung && player.tickIdlePacket()) {
            openDigs = dug;
            openDig = dig;
            openSwingDropped = dropped;
            openUnswung = false;
        } else if (dug > 0) {
            judgeSwing(player, b, dug, dig, swung, dropped);
        }
    }

    private void judgeSwing(PlayerContext player, CheckSettings b, int dug, int dig, boolean swung, boolean dropped) {
        if (!b.enabled || dropped) {
            return;
        }
        judgedDigTicks++;
        if (!swung) {
            swing.fail(player, b, sink, 1.0D, String.format("sent %d dig %s without an arm swing in its tick"
                    + " (vanilla swings with every START/FINISH)", dug,
                    dig == ConnectionEvents.DIG_START ? "START" : "FINISH"));
        } else {
            swing.pass(b);
        }
    }

    /** B: an attack or a new dig while an earlier dig still waits for its swing: that one had none. */
    private void openDigPassed(PlayerContext player) {
        if (openDigs > 0 && !player.swungThisTick()) {
            openUnswung = true;
        }
    }

    private void judgeSlot(PlayerContext player, boolean oneTick) {
        int checks = slotChecks;
        String failure = slotFailure;
        String switched = afterFinish;
        slotChecks = 0;
        slotFailure = null;
        afterFinish = null;
        finishedThisTick = false;
        attackedThisTick = false;
        // onPlayerDamageBlock syncs without a packet while the button is held on a block; adventure mode may refuse
        // the dig after the sync (clickBlock), spectator mode has no hotbar.
        boolean holdOnBlock = player.digging() || player.mayResumeDig() || ticksSinceDig <= DIG_HOLD_TICKS;
        if (ticksSinceDig < Integer.MAX_VALUE) {
            ticksSinceDig++;
        }
        if (switched != null && !player.cameraAwayThisTick() && !player.rotationForcedThisTick()) {
            failure = switched;
        } else if (holdOnBlock) {
            return;
        }
        if (checks == 0 && switched == null || !oneTick || player.gameMode().possibly(GameModeTracker.ADVENTURE)
                || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        CheckSettings c = config.get().get(CheckType.PACKETORDER_C);
        if (!c.enabled) {
            return;
        }
        judgedSlotTicks++;
        if (failure != null) {
            slot.fail(player, c, sink, 1.0D, failure);
        } else {
            slot.pass(c);
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.PACKETORDER_A || type == CheckType.PACKETORDER_B || type == CheckType.PACKETORDER_C
                || type == CheckType.PACKETORDER_D || type == CheckType.PACKETORDER_E;
    }

    private SubCheck check(CheckType type) {
        return type == CheckType.PACKETORDER_A ? target : type == CheckType.PACKETORDER_B ? swing
                : type == CheckType.PACKETORDER_C ? slot : type == CheckType.PACKETORDER_D ? order : shiftMix;
    }

    /** Ticks with two or more pickups and shift-clicks judged by PacketOrderE. */
    public long judgedClickTicks() {
        return judgedClickTicks;
    }

    /** Ticks with an inventory open ({@code C16}) or a drop judged by PacketOrderD. */
    public long judgedOrderTicks() {
        return judgedOrderTicks;
    }

    /** Ticks with a slot change after other actions judged by PacketOrderC. */
    public long judgedSlotTicks() {
        return judgedSlotTicks;
    }

    /** Ticks with an attack, entity right click, dig or block click judged by PacketOrderA. */
    public long judgedTargetTicks() {
        return judgedTargetTicks;
    }

    /** Ticks with a dig START/FINISH judged by PacketOrderB. */
    public long judgedDigTicks() {
        return judgedDigTicks;
    }

    public long failures(CheckType type) {
        return check(type).failures();
    }

    public int violations(CheckType type) {
        return check(type).violations();
    }

    public double buffer(CheckType type) {
        return check(type).buffer();
    }
}
