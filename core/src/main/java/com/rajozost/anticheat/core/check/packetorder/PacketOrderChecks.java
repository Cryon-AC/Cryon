package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.HitCrystals;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.TickSpans;

import java.util.function.Supplier;

/** PacketOrderA-E: what one 1.8.9 client tick can contain. See {@code docs/checks/packetorder.md}. */
public final class PacketOrderChecks extends CheckFamily implements PlayerContext.DigListener,
        PlayerContext.PlaceListener, PlayerContext.InteractListener, PlayerContext.FlagListener,
        PlayerContext.TickListener, PlayerContext.WindowListener {

    private static final int NONE = 0;
    private static final int ATTACK = 1;
    private static final int INTERACT = 2;
    private static final int DIG = 1;
    private static final int PLACE = 2;
    private static final String[] ENTITY_NAMES = {"", "attacked", "right-clicked"};
    private static final String[] BLOCK_NAMES = {"", "dug", "clicked"};

    private final SubCheck target = sub(CheckType.PACKETORDER_A);
    private final SubCheck swing = sub(CheckType.PACKETORDER_B);
    private final SubCheck slot = sub(CheckType.PACKETORDER_C);
    private final TickSpans spans = new TickSpans();
    private final SubCheck order = sub(CheckType.PACKETORDER_D);
    private final SubCheck shiftMix = sub(CheckType.PACKETORDER_E);
    // E: clicks of the current tick made with shift up (mode 0 on a slot, mode 6) and with shift down (mode 1).
    private int tickPickups;
    private int tickQuickMoves;
    private long judgedClickTicks;

    // D: what the current tick sent so far (D_* bits), the first click's name, and the first order failure.
    private static final int D_CLICK = 1;
    private static final int D_DROP = 2;
    private static final int D_WINDOW = 4;
    private static final int D_OPEN = 8;
    private static final int D_CLOSE = 16;
    private static final int D_SLOT = 32;
    private int tickSent;
    private String clickName;
    private String orderFailure;
    private boolean orderSeen;
    /** The first action after the tick's C0D that its client cannot send. */
    private String closeFailure;
    private boolean swungBeforeClose;
    private long judgedOrderTicks;

    // C: the latest C09 that must be followed directly by its action (client packet number), else -1.
    private long loneSlotPacket = -1;
    private int loneSlot;
    private boolean attackedThisTick;
    private int slotChecks;
    private String slotFailure;
    /** A slot change between two clicks of the tick, whatever is being dug. */
    private String clickSlotFailure;
    private boolean usedThisTick;
    private boolean finishedThisTick;
    /** A slot change after the tick's FINISH: no exception applies. */
    private String afterFinish;
    private long judgedSlotTicks;
    // C, across two ticks: the click of this tick that synced the slot last, that of the last tick (null: none), when
    // that tick ended, and what the client had answered by the click.
    private String syncedBy;
    private String syncedLastTick;
    private long syncedTickEnd;
    private long syncAcked;
    /** The packet of a slot change at the start of a tick, else -1. */
    private long firstSlotPacket = -1;
    private int firstSlot;
    private long firstSlotAcked;
    private long judgedFirstSlots;
    /** The flying packets of two ticks in a row come no further apart than this: a stalled client may skip them. */
    private static final long NEXT_TICK_NANOS = 75_000_000L;
    /** Client ticks since the latest dig START, ABORT or FINISH. */
    private int ticksSinceDig = Integer.MAX_VALUE;
    /** onPlayerDamageBlock's blockHitDelay after a break is 5 ticks; one more for the tick of the break. */
    private static final int DIG_HOLD_TICKS = 6;
    /** {@code blockHitDelay} after a break. */
    private static final int BLOCK_HIT_DELAY = 5;
    /**
     * The most {@code blockHitDelay} may still be: it counts down only in the ticks the held button is on a block
     * ({@code onPlayerDamageBlock}), each of which syncs the slot and swings, however long ago the break. Every slot
     * change let through for it takes one.
     */
    private int hitDelayLeft;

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

    private long judgedTargetTicks;
    private long judgedDigTicks;

    public PacketOrderChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.PACKETORDER_A, CheckType.PACKETORDER_B, CheckType.PACKETORDER_C,
                CheckType.PACKETORDER_D, CheckType.PACKETORDER_E);
    }

    // ---- packets ---------------------------------------------------------------------------------------------------

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int id) {
        if (cause == PlayerContext.FlagCause.ATTACK) {
            syncAction(player, "an attack", ATTACK);
            clickPhase("an attack");
            afterClose(player, "an attack", true);
            attackedThisTick = true;
            if (entityKind != NONE || blockKind != NONE || !HitCrystals.opensUp(player, id)) {
                entity(ATTACK, id);
            }
        } else if (cause == PlayerContext.FlagCause.USE_ITEM) {
            syncAction(player, "an item use", INTERACT);
            clickPhase("an item use (C08)");
            afterClose(player, "an item use (C08)", false);
            usedThisTick = true;
        } else if (cause == PlayerContext.FlagCause.HELD_ITEM) {
            closeLoneSlot(player, "another slot change");
            if (finishedThisTick && afterFinish == null) {
                afterFinish = String.format("switched to slot %d after finishing a block in the same tick (vanilla syncs"
                        + " the slot before it digs)", player.hand().heldSlot());
            }
            if (player.order().actionsThisTick() > 1 || attackedThisTick) {
                // Not updateController's: must be the sync of the action right after it.
                loneSlotPacket = player.clientPackets();
                loneSlot = player.hand().heldSlot();
            } else {
                firstSlotPacket = player.clientPackets();
                firstSlot = player.hand().heldSlot();
                firstSlotAcked = syncAcked;
            }
        }
    }

    /** An action that syncs the slot first: a C09 directly before it is that sync. */
    private void syncAction(PlayerContext player, String what, int click) {
        if (click != NONE) {
            synced(player, what);
        }
        if (loneSlotPacket >= 0) {
            if (player.clientPackets() == loneSlotPacket + 1) {
                slotChecks++;
                loneSlotPacket = -1;
                if (click != NONE && clickSlotFailure == null
                        && (usedThisTick || attackedThisTick && (click == ATTACK
                        || player.protocol() >= Protocols.V1_21_4))) {
                    clickSlotFailure = String.format("switched to slot %d between %s and %s of one tick (the client reads"
                            + " the hotbar keys before its clicks)", loneSlot, usedThisTick ? "a use" : "an attack", what);
                }
            } else {
                closeLoneSlot(player, what + " with other packets between");
            }
        }
    }

    /** The client's slot and the server's are the same now, and no key or wheel comes after this in its tick. */
    private void synced(PlayerContext player, String what) {
        syncedBy = what;
        syncAcked = player.latency().ackedSequence();
    }

    private void closeLoneSlot(PlayerContext player, String next) {
        if (loneSlotPacket < 0) {
            return;
        }
        slotChecks++;
        if (slotFailure == null && player.hand().slotSyncedByHiddenAttack() != loneSlotPacket && !delayedDig(player)) {
            slotFailure = String.format("switched to slot %d after other actions of its tick, followed by %s (vanilla"
                    + " sends C09 only at the tick start or directly before its attack, dig or use)", loneSlot, next);
        }
        loneSlotPacket = -1;
    }

    /** The held button back on a block with {@code blockHitDelay} left: the sync, its swing, no dig, no click before. */
    private boolean delayedDig(PlayerContext player) {
        if (hitDelayLeft == 0 || attackedThisTick || usedThisTick
                || player.clicks().lastSwingPacket() != loneSlotPacket + 1L) {
            return false;
        }
        hitDelayLeft--;
        return true;
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int id, boolean at, float x, float y, float z) {
        syncAction(player, "a right click", INTERACT);
        clickPhase("an entity right click");
        afterClose(player, "an entity right click", false);
        usedThisTick = true;
        entity(INTERACT, id);
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        if (action == ConnectionEvents.DIG_DROP_ITEM || action == ConnectionEvents.DIG_DROP_STACK) {
            closeLoneSlot(player, "a drop (dropOneItem does not sync the slot)");
            drop(player);
        } else {
            syncAction(player, "a dig", NONE);
            if (action == ConnectionEvents.DIG_RELEASE_USE_ITEM) {
                synced(player, "an item release");
            }
            clickPhase(action == ConnectionEvents.DIG_RELEASE_USE_ITEM ? "an item release" : "a dig");
        }
        if (action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_ABORT
                || action == ConnectionEvents.DIG_FINISH) {
            ticksSinceDig = 0;
        }
        pendingDig = -1;
        if (action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH) {
            afterClose(player, "a dig", false);
            finishedThisTick |= action == ConnectionEvents.DIG_FINISH;
            // (In creative the START breaks it and sets the delay.)
            if (action == ConnectionEvents.DIG_FINISH || !player.digs().digging()) {
                hitDelayLeft = BLOCK_HIT_DELAY;
            }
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
        syncAction(player, "a block click", INTERACT);
        clickPhase("a block click (C08)");
        afterClose(player, "a block click (C08)", false);
        usedThisTick = true;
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
        String before = (tickSent & D_CLICK) != 0 ? clickName : player.clicks().swungThisTick() ? "an arm swing"
                : (tickSent & D_DROP) != 0 ? "a drop" : (tickSent & D_WINDOW) != 0 ? "a window click or close" : null;
        if (before != null && orderFailure == null) {
            orderFailure = "opened the inventory (C16) after " + before + " in the same tick (runTick handles the"
                    + " inventory key before the drop key and the clicks, and an open screen takes every key)";
        }
        tickSent |= D_OPEN;
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        windowAction(player, "clicked in a window (C0E)");
        tickSent |= D_SLOT;
        if (mode == 1) {
            tickQuickMoves++;
        } else if (mode == 6 || mode == 0 && slot != -999) {
            tickPickups++;
        }
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        if (!fromServer) {
            windowAction(player, "closed a window (C0D)");
            if ((tickSent & D_CLOSE) == 0) {
                swungBeforeClose = player.clicks().swungThisTick();
            }
            tickSent |= D_CLOSE;
        }
    }

    private void windowAction(PlayerContext player, String what) {
        if (orderFailure == null) {
            if ((tickSent & D_OPEN) != 0) {
                orderFailure = what + " in the tick it opened the inventory (C16): a screen takes input from the next"
                        + " tick";
            } else if ((tickSent & D_CLICK) != 0 || player.clicks().swungThisTick()) {
                orderSeen = true;
                orderFailure = what + " after " + ((tickSent & D_CLICK) != 0 ? clickName : "an arm swing")
                        + " in the same tick (an open screen takes its input before runTick handles the clicks)";
            }
        }
        tickSent |= D_WINDOW;
    }

    /** An action behind the tick's {@code C0D}, if there was one; {@code attack}: judged on 1.9+ clients too. */
    private void afterClose(PlayerContext player, String what, boolean attack) {
        if ((tickSent & D_CLOSE) != 0 && closeFailure == null
                && (attack || player.protocol() <= Protocols.V1_8)) {
            closeFailure = "sent " + what + " in the tick it closed a window (C0D): the closing screen takes every key and click"
                    + " of that tick";
        }
    }

    /** A {@code C07} drop: {@code runTick}'s drop key comes after the screen's input and before every click. */
    private void drop(PlayerContext player) {
        orderSeen = true;
        String before = (tickSent & D_CLICK) != 0 ? clickName : player.clicks().swungThisTick() ? "an arm swing"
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
        if (pickups + quickMoves < 2 || player.protocol() > Protocols.V1_8 || player.order().postActionThisTick() >= 0
                || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            return;
        }
        CheckSettings e = settings(CheckType.PACKETORDER_E);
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

    private void judgeOrder(PlayerContext player, boolean oneTick) {
        int protocol = player.protocol();
        boolean closed = (tickSent & D_CLOSE) != 0;
        boolean seen;
        String failure;
        if (protocol <= Protocols.V1_8) {
            seen = closed || orderSeen || (tickSent & D_OPEN) != 0;
            if (closed && !swungBeforeClose && player.clicks().swungInTick()) {
                // The swing comes with every attack and dig: name those first.
                afterClose(player, "an arm swing", false);
            }
            failure = orderFailure != null ? orderFailure : closeFailure;
        } else {
            // From 1.13 the keys come between the ticks, and only Minecraft.missTime stops a click behind the closed
            // screen. Mods for 1.8 fights take that away, so the tick must hold a window click too.
            seen = closed && (Protocols.windowClicksInTick(protocol) || (tickSent & D_SLOT) != 0);
            failure = closeFailure;
        }
        tickSent = 0;
        clickName = null;
        orderFailure = null;
        orderSeen = false;
        closeFailure = null;
        // Not judged: a tick an action came after the previous flying packet (BadPacketsK's), a camera on another
        // entity, possible spectator mode (the hotbar keys and middle click drive the spectator menu), a span that may
        // hold skipped ticks.
        if (!seen || !oneTick || player.order().postActionThisTick() >= 0
                || player.camera().cameraAwayThisTick() || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        CheckSettings d = settings(CheckType.PACKETORDER_D);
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
        judgeFirstSlot(player, oneTick, nanos);
        judgeSlot(player, oneTick);
        judgeOrder(player, oneTick);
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
        if (!hadTarget || player.camera().cameraAwayThisTick()
                || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        CheckConfig cfg = config.get();
        CheckSettings a = cfg.get(CheckType.PACKETORDER_A);
        if (a.enabled && oneTick) {
            judgedTargetTicks++;
            if (failedTarget != null) {
                target.fail(player, a, sink, 1.0D, failedTarget);
            } else {
                target.pass(a);
            }
        }
        CheckSettings b = cfg.get(CheckType.PACKETORDER_B);
        if (b.enabled && dug > 0 && !player.clicks().swingMayBeDroppedInTick()) {
            judgedDigTicks++;
            if (!player.clicks().swungInTick()) {
                swing.fail(player, b, sink, 1.0D, String.format("sent %d dig %s without an arm swing in its tick"
                        + " (vanilla swings with every START/FINISH)", dug,
                        dig == ConnectionEvents.DIG_START ? "START" : "FINISH"));
            } else {
                swing.pass(b);
            }
        }
    }

    /** C, across two ticks: a slot change alone in the tick after a click. */
    private void judgeFirstSlot(PlayerContext player, boolean oneTick, long nanos) {
        long packet = firstSlotPacket;
        String before = syncedLastTick;
        boolean next = nanos - syncedTickEnd <= NEXT_TICK_NANOS;
        boolean plain = oneTick && Protocols.wheelInTick(player.protocol()) && !player.camera().cameraAwayThisTick()
                && !player.rotationForcedThisTick();
        firstSlotPacket = -1;
        syncedLastTick = plain ? syncedBy : null;
        syncedTickEnd = nanos;
        syncedBy = null;
        if (packet < 0 || !plain || slotFailure != null || player.gameMode().possibly(GameModeTracker.CREATIVE)
                || player.gameMode().possibly(GameModeTracker.ADVENTURE)
                || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        CheckSettings c = settings(CheckType.PACKETORDER_C);
        if (!c.enabled) {
            return;
        }
        if (before == null) {
            judgedFirstSlots++;
            slot.pass(c);
        } else if (next && (tickSent & D_CLICK) == 0 && !player.clicks().swungInTick()
                && player.hand().slotSyncedByHiddenAttack() != packet
                && !player.hand().serverMayHaveChangedSlotAfter(firstSlotAcked)) {
            // (A click, dig or release behind it is what the slot was changed for; a held button syncs and swings.)
            judgedFirstSlots++;
            slot.fail(player, c, sink, 1.0D, String.format("switched to slot %d in the tick after %s, without a click of its"
                    + " own (a slot key or the wheel is sent by the next click or a tick later)", firstSlot, before));
        }
    }

    private void judgeSlot(PlayerContext player, boolean oneTick) {
        int checks = slotChecks;
        String failure = slotFailure;
        String clickFailure = clickSlotFailure;
        String switched = afterFinish;
        slotChecks = 0;
        slotFailure = null;
        clickSlotFailure = null;
        afterFinish = null;
        finishedThisTick = false;
        attackedThisTick = false;
        usedThisTick = false;
        // onPlayerDamageBlock syncs without a packet while the button is held on a block; adventure mode may refuse
        // the dig after the sync (clickBlock), spectator mode has no hotbar.
        boolean holdOnBlock = player.digs().digging() || player.digs().mayResumeDig()
                || ticksSinceDig <= DIG_HOLD_TICKS;
        if (ticksSinceDig < Integer.MAX_VALUE) {
            ticksSinceDig++;
        }
        // Neither a slot change between two clicks nor one after the tick's FINISH has an exception (a held button digs
        // after every click, and syncs before it digs). A teleport or an away camera can join two ticks into one span.
        String certain = clickFailure != null ? clickFailure : switched;
        if (certain != null && !player.camera().cameraAwayThisTick() && !player.rotationForcedThisTick()) {
            failure = certain;
        } else if (checks == 0 || holdOnBlock) {
            return;
        }
        if (!oneTick || player.gameMode().possibly(GameModeTracker.ADVENTURE)
                || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        CheckSettings c = settings(CheckType.PACKETORDER_C);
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

    /** Ticks with two or more pickups and shift-clicks judged by PacketOrderE. */
    public long judgedClickTicks() {
        return judgedClickTicks;
    }

    /** Ticks with an inventory open ({@code C16}), a window close ({@code C0D}) or a drop judged by PacketOrderD. */
    public long judgedOrderTicks() {
        return judgedOrderTicks;
    }

    /** Ticks with a slot change after other actions judged by PacketOrderC. */
    public long judgedSlotTicks() {
        return judgedSlotTicks;
    }

    /** Slot changes at the start of a tick judged by PacketOrderC (up to 1.12.2). */
    public long judgedFirstSlots() {
        return judgedFirstSlots;
    }

    /** Ticks with an attack, entity right click, dig or block click judged by PacketOrderA. */
    public long judgedTargetTicks() {
        return judgedTargetTicks;
    }

    /** Ticks with a dig START/FINISH judged by PacketOrderB. */
    public long judgedDigTicks() {
        return judgedDigTicks;
    }
}
