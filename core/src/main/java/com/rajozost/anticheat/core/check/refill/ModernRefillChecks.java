package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Supplier;

/**
 * RefillA and RefillB for 1.12+ clients. They send nothing when they open their own inventory
 * ({@link Protocols#announcesInventory}), so {@link RefillChecks}' {@code C16} is missing; the keys (A, 1.21.2+) and
 * the tick order replace it. Decompiled 1.21.11: only {@code Minecraft.handleKeybinds} opens an
 * {@code InventoryScreen}, inside a tick and before the player's own tick, and only a screen's mouse and key callbacks
 * (between ticks) click in window 0. So the last tick before such a click ran with the screen open:
 *
 * <ul>
 *   <li><b>RefillA</b>, where the keys are reported ({@code PlayerContext.inputKeys}): {@code setScreen} lets go of
 *       every key ({@code KeyMapping.releaseAll}), so that tick sent them up ({@code LocalPlayer.tick}). A click in
 *       window 0 with movement keys still down, closed again ({@code C0D}) before the next tick, was never behind a
 *       screen: AutoTotem, AutoArmor and Refill modules that click while the player runs or fights. A window left open
 *       with keys down is InventoryWalkC's. Not judged when that tick sent no position (riding, or before 1.21.4 a
 *       chunk not loaded: the player's tick may not have run).</li>
 *   <li><b>RefillB</b>: the screen opened no earlier than the tick of the last attack, use or dig, or the last tick the
 *       mouse turned the player ({@code MouseHandler.turnPlayer} needs a grabbed mouse), as if a {@code C16} had come
 *       then. An armour slot, or a second slot, clicked within {@value RefillChecks#FAST_TICKS} tick and
 *       {@value RefillChecks#FAST_MS} ms of that is faster than a hand. One click alone may be a fight's click that
 *       landed on the new screen, where the cursor starts in the middle of the inventory (never on armour). For a
 *       client that skips idle ticks (1.12-1.21.1) every tick it may have run without a packet counts
 *       ({@link PlayerContext#tickGap}, {@link PlayerContext#ticksEndedBeforeClick}): packets that arrive bunched after
 *       a stall prove nothing.</li>
 * </ul>
 * O(1) per packet, no allocation unless it reports.
 */
public final class ModernRefillChecks implements PlayerContext.WindowListener, PlayerContext.TickListener,
        PlayerContext.FlagListener, PlayerContext.InteractListener, PlayerContext.DigListener,
        PlayerContext.PlaceListener {

    private static final long MS = 1_000_000L;
    private static final int OWN_INVENTORY = 0;
    /** The action's own tick may be the one that opened the screen, or the next one. */
    private static final int FAST_TICKS_SINCE_ACTION = RefillChecks.FAST_TICKS + 1;
    private static final int NO_SLOT = Integer.MIN_VALUE;
    private static final int MODE_DRAG = 5;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck unopened = new SubCheck(CheckType.REFILL_A);
    private final SubCheck reaction = new SubCheck(CheckType.REFILL_B);

    /** A click showed window 0 open and nothing closed it since. */
    private boolean open;
    /** The last tick-ending flying packet had a position: the player's own tick ran. */
    private boolean playerTicked;
    /** RefillA: keys down at a click since the last tick, reported if the client closes before the next one. */
    private int heldKeys;
    private int heldItem;
    private int heldSlot;
    private int heldMode;
    /**
     * RefillB: tick-ending flying packets since the last tick with a world action (1: only its own), and that one's
     * time. A turn is known to come before its tick's keys, so it counts as an action of the tick before. A boat
     * turns its passenger behind a screen too.
     */
    private int ticksSinceAction = Integer.MAX_VALUE;
    /** RefillB: the most ticks without a flying packet since that action. */
    private int hiddenTicks;
    private long actionTickNanos;
    private long lastTickNanos;
    private float lastYaw;
    private float lastPitch;
    /** RefillB: the first slot clicked so soon after an action, else {@link #NO_SLOT}. */
    private int fastSlot = NO_SLOT;
    private long clicksJudged;
    private long opensJudged;

    public ModernRefillChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    // ---- world actions ---------------------------------------------------------------------------------------------

    private void action() {
        ticksSinceAction = 0;
        hiddenTicks = 0;
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.ATTACK || cause == PlayerContext.FlagCause.USE_ITEM) {
            action();
        }
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z) {
        action();
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        // An aborted dig and a released item come from the opened screen itself (continueAttack, isUsingItem).
        if (action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH) {
            action();
        }
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        action();
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (Protocols.announcesInventory(player.protocol())) {
            // Attached before a proxy named the version: RefillChecks judges this client.
            return;
        }
        playerTicked = player.self().positionExact();
        heldKeys = 0;
        if (ticksSinceAction <= FAST_TICKS_SINCE_ACTION) {
            hiddenTicks += player.tickGap();
            if (++ticksSinceAction == 1) {
                actionTickNanos = nanos;
            }
        }
        float yaw = player.self().yaw();
        float pitch = player.self().pitch();
        if (ticksSinceAction > 1 && (yaw != lastYaw || pitch != lastPitch) && !player.rotationForcedThisTick()
                && player.selfCertainlyNotRiding()) {
            // A client that skips ticks may hide one more before the click: there the turn's own tick counts.
            ticksSinceAction = player.skipsTicks() ? 1 : FAST_TICKS_SINCE_ACTION;
            hiddenTicks = 0;
            actionTickNanos = nanos;
        }
        lastTickNanos = nanos;
        lastYaw = yaw;
        lastPitch = pitch;
    }

    // ---- window 0 --------------------------------------------------------------------------------------------------

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        closed();
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        if (!fromServer && heldKeys != 0) {
            CheckSettings s = config.get().get(CheckType.REFILL_A);
            if (s.enabled) {
                unopened.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, RefillChecks.describe(heldItem, heldSlot,
                        heldMode) + " in the inventory and closed it in one tick with " + InputKeys.names(heldKeys)
                        + " still down (an open screen lets go of every key)");
            }
        }
        closed();
    }

    private void closed() {
        open = false;
        heldKeys = 0;
        fastSlot = NO_SLOT;
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        if (windowId != OWN_INVENTORY || Protocols.announcesInventory(player.protocol())
                || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            return;
        }
        boolean opened = !open;
        open = true;
        if (player.inputReported()) {
            judgeKeys(player, slot, mode, opened);
        }
        if (heldKeys == 0) {
            judgeReaction(player, slot, mode, opened, nanos);
        }
    }

    private void judgeKeys(PlayerContext player, int slot, int mode, boolean opened) {
        int keys = player.inputKeys() & InventoryWalkChecks.screenReleases(player.protocol());
        if (opened && playerTicked) {
            clicksJudged++;
            if (keys != 0) {
                heldKeys = keys;
                heldItem = player.clickedItem();
                heldSlot = slot;
                heldMode = mode;
            } else {
                unopened.pass(config.get().get(CheckType.REFILL_A));
            }
        }
    }

    private void judgeReaction(PlayerContext player, int slot, int mode, boolean opened, long nanos) {
        if (mode == MODE_DRAG) {
            // Sends its slots at once when the button is let go.
            return;
        }
        CheckSettings s = config.get().get(CheckType.REFILL_B);
        if (!s.enabled) {
            return;
        }
        // No flying packet since the action: its tick has not ended, or was one a skipping client sent none for.
        long elapsed = ticksSinceAction > 0 ? nanos - actionTickNanos
                : player.skipsTicks() ? nanos - lastTickNanos : 0L;
        boolean soon = ticksSinceAction <= FAST_TICKS_SINCE_ACTION && elapsed <= RefillChecks.FAST_MS * MS;
        boolean fast = soon && ticksSinceAction + hiddenTicks + player.ticksEndedBeforeClick(nanos)
                <= FAST_TICKS_SINCE_ACTION;
        if (opened) {
            if (soon && !fast) {
                // Ticks may be hidden: neither fast nor slow for sure.
                return;
            }
            opensJudged++;
            if (!fast) {
                reaction.pass(s);
                return;
            }
            fastSlot = slot;
        }
        if (fast && fastSlot != NO_SLOT && (slot != fastSlot
                || slot >= RefillChecks.FIRST_ARMOR_SLOT && slot <= RefillChecks.LAST_ARMOR_SLOT)) {
            fastSlot = NO_SLOT;
            reaction.fail(player, s, sink, 0.0D, String.format("%s %.0f ms after a tick that %s, with no time to"
                    + " open the inventory", RefillChecks.describe(player.clickedItem(), slot, mode), elapsed / 1e6,
                    ticksSinceAction == FAST_TICKS_SINCE_ACTION ? "still turned or acted" : "acted on the world"));
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    /** First clicks in window 0 judged by the keys (RefillA). */
    public long clicksJudged() {
        return clicksJudged;
    }

    /** First clicks in window 0 judged by the last world action (RefillB). */
    public long opensJudged() {
        return opensJudged;
    }

    private SubCheck check(CheckType type) {
        return type == CheckType.REFILL_A ? unopened : reaction;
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
