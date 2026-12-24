package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.HitCrystals;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.TickSpans;

import java.util.function.Supplier;

/** PacketOrderA-E: what one 1.8.9 client tick can contain. See {@code docs/checks/packetorder.md}. */
public final class PacketOrderChecks extends CheckFamily implements PlayerContext.DigListener,
        PlayerContext.PlaceListener, PlayerContext.InteractListener, PlayerContext.FlagListener,
        PlayerContext.TickListener, PlayerContext.WindowListener {

    static final int NONE = 0;
    static final int ATTACK = 1;
    static final int INTERACT = 2;
    static final int DIG = 1;
    static final int PLACE = 2;

    private final CrosshairRule target = new CrosshairRule(sub(CheckType.PACKETORDER_A));
    private final SubCheck swing = sub(CheckType.PACKETORDER_B);
    private final SlotRule slot = new SlotRule(sub(CheckType.PACKETORDER_C));
    private final ScreenRules screen = new ScreenRules(sub(CheckType.PACKETORDER_D), sub(CheckType.PACKETORDER_E));
    private final TickSpans spans = new TickSpans();
    /** The dig whose position follows, else -1. */
    private int pendingDig = -1;
    // B: START/FINISH digs of the tick.
    private int digs;
    private int lastDig;
    private long judgedDigTicks;

    public PacketOrderChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.PACKETORDER_A, CheckType.PACKETORDER_B, CheckType.PACKETORDER_C,
                CheckType.PACKETORDER_D, CheckType.PACKETORDER_E);
    }

    // ---- packets ---------------------------------------------------------------------------------------------------

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int id) {
        if (cause == PlayerContext.FlagCause.ATTACK) {
            slot.onAction(player, "an attack", ATTACK);
            screen.onClick("an attack");
            screen.afterClose(player, "an attack", true);
            slot.onAttack();
            if (!target.empty() || !HitCrystals.opensUp(player, id)) {
                target.entity(ATTACK, id);
            }
        } else if (cause == PlayerContext.FlagCause.USE_ITEM) {
            use(player, "an item use", "an item use (C08)");
        } else if (cause == PlayerContext.FlagCause.HELD_ITEM) {
            slot.onSlotChange(player);
        }
    }

    /** A right click, by its name to the slot rule and to the screen rules. */
    private void use(PlayerContext player, String what, String name) {
        slot.onAction(player, what, INTERACT);
        screen.onClick(name);
        screen.afterClose(player, name, false);
        slot.onUse();
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int id, boolean at, float x, float y, float z) {
        use(player, "a right click", "an entity right click");
        target.entity(INTERACT, id);
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        pendingDig = -1;
        if (action == ConnectionEvents.DIG_DROP_ITEM || action == ConnectionEvents.DIG_DROP_STACK) {
            slot.close(player, "a drop (dropOneItem does not sync the slot)");
            screen.onDrop(player);
            return;
        }
        slot.onAction(player, "a dig", NONE);
        if (action == ConnectionEvents.DIG_RELEASE_USE_ITEM) {
            slot.synced(player, "an item release");
            screen.onClick("an item release");
            return;
        }
        screen.onClick("a dig");
        boolean breaks = action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH;
        if (breaks || action == ConnectionEvents.DIG_ABORT) {
            slot.onDig(player, action);
        }
        if (breaks) {
            screen.afterClose(player, "a dig", false);
            digs++;
            lastDig = action;
            pendingDig = action;
            // The position follows in digTarget (platform record); until then the block is unknown.
            target.block(DIG, false, 0, 0, 0);
        }
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (pendingDig < 0) {
            return;
        }
        pendingDig = -1;
        target.block(DIG, true, x, y, z);
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        use(player, "a block click", "a block click (C08)");
        pendingDig = -1;
        target.block(PLACE, false, 0, 0, 0);
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        target.block(PLACE, true, x, y, z);
    }

    @Override
    public void onOpenInventory(PlayerContext player, long nanos) {
        screen.onOpen(player);
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        screen.onWindowClick(player, slot, mode);
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        if (!fromServer) {
            screen.onWindowClose(player);
        }
    }

    // ---- tick ------------------------------------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean oneTick = spans.next(player);
        slot.onTick(player, oneTick, screen.clicked(), nanos);
        screen.onTick(player, oneTick);
        boolean ownCamera = !player.camera().cameraAwayThisTick()
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR);
        target.onTick(player, ownCamera && oneTick);
        int dug = digs;
        digs = 0;
        pendingDig = -1;
        if (dug > 0 && ownCamera) {
            judgeSwing(player, dug);
        }
    }

    /** B: every START and FINISH comes with a swing in its tick. */
    private void judgeSwing(PlayerContext player, int dug) {
        if (!swing.settings().enabled || player.clicks().swingMayBeDroppedInTick()) {
            return;
        }
        judgedDigTicks++;
        if (!player.clicks().swungInTick()) {
            swing.fail(player, 1.0D, String.format("sent %d dig %s without an arm swing in its tick"
                    + " (vanilla swings with every START/FINISH)", dug,
                    lastDig == ConnectionEvents.DIG_START ? "START" : "FINISH"));
        } else {
            swing.pass();
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    /** Ticks with two or more pickups and shift-clicks judged by PacketOrderE. */
    public long judgedClickTicks() {
        return screen.judgedClicks;
    }

    /** Ticks with an inventory open ({@code C16}), a window close ({@code C0D}) or a drop judged by PacketOrderD. */
    public long judgedOrderTicks() {
        return screen.judgedTicks;
    }

    /** Ticks with a slot change after other actions judged by PacketOrderC. */
    public long judgedSlotTicks() {
        return slot.judgedTicks;
    }

    /** Slot changes at the start of a tick judged by PacketOrderC (up to 1.12.2). */
    public long judgedFirstSlots() {
        return slot.judgedFirst;
    }

    /** Ticks with an attack, entity right click, dig or block click judged by PacketOrderA. */
    public long judgedTargetTicks() {
        return target.judged;
    }

    /** Ticks with a dig START/FINISH judged by PacketOrderB. */
    public long judgedDigTicks() {
        return judgedDigTicks;
    }
}
