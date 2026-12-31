package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Supplier;

/**
 * RefillA and RefillB: the own inventory (window 0) used without opening it, or faster than a hand. See
 * {@code docs/checks/refill.md}.
 */
public final class RefillChecks extends CheckFamily implements PlayerContext.WindowListener,
        PlayerContext.TickListener {

    static final int FAST_TICKS = 1;
    static final int FAST_MS = 110;
    private static final long MS = 1_000_000L;
    /** A span without C16 ends this many client ticks after its failure. */
    static final int SPAN_TICKS = 20;
    private static final int OWN_INVENTORY = 0;
    /** Pixels a mouse in full flight gets from where the cursor starts in one tick, and those none does. */
    private static final double NEAR = 45.5D;
    private static final double FAR = 63.0D;
    /** Weight of a first click between the two: five in a row are confirmed instead of three. */
    private static final double FLICK = 0.6D;
    private static final int FIRST_MAIN = 9;
    private static final int FIRST_HOTBAR = 36;
    private static final int LAST_HOTBAR = 44;

    private final SubCheck unopened = sub(CheckType.REFILL_A);
    private final SubCheck reaction = sub(CheckType.REFILL_B);

    /** The state of window 0 is known (a C16 or a close was seen). */
    private boolean known;
    private boolean announced;
    /**
     * Client ticks since this span's RefillA failure, -1 for none: one failure per span without C16, and a span ends
     * at every close and {@value #SPAN_TICKS} client ticks after its failure (a module that never opens or closes).
     */
    private int ticksSinceFailure = -1;
    /** Client ticks since the C16, or -1 once the opening was judged. */
    private int ticksSinceOpen = -1;
    /** 1.9+: the most ticks without a flying packet since the C16. */
    private int hiddenTicks;
    private long openNanos;
    /** The first click was at once, on a slot the cursor starts by: a hand, unless a far slot follows as fast. */
    private boolean underCursor;
    /** Transaction written before the last server close, -1 for a client close. */
    private long serverCloseSeq = -1L;
    private long opensJudged;

    public RefillChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.REFILL_A, CheckType.REFILL_B);
    }

    @Override
    public void onOpenInventory(PlayerContext player, long nanos) {
        endOpening();
        known = true;
        announced = true;
        ticksSinceFailure = -1;
        ticksSinceOpen = 0;
        hiddenTicks = 0;
        openNanos = nanos;
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        closed(player, true);
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        closed(player, fromServer);
    }

    /** A server close counts once the client answered a transaction written after it (a click may cross it). */
    private void closed(PlayerContext player, boolean fromServer) {
        endOpening();
        known = true;
        announced = false;
        ticksSinceFailure = -1;
        ticksSinceOpen = -1;
        serverCloseSeq = fromServer ? player.latency().sentSequence() : -1L;
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        if (windowId != OWN_INVENTORY || !known || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            return;
        }
        if (!announced) {
            if (!Protocols.announcesInventory(player.protocol())) {
                // 1.12+: the own inventory opens without a packet.
                return;
            }
            if (serverCloseSeq >= 0 && player.latency().ackedSequence() <= serverCloseSeq) {
                return;
            }
            CheckSettings s = settings(CheckType.REFILL_A);
            if (s.enabled && ticksSinceFailure < 0) {
                ticksSinceFailure = 0;
                unopened.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT,
                        describe(player.window().clickedItem(), slot, mode)
                        + " in the inventory without opening it");
            }
            return;
        }
        if (ticksSinceOpen >= 0) {
            judgeReaction(player, slot, mode, nanos);
        }
    }

    /**
     * RefillB: the cursor starts in the middle of the inventory, so a hand may press the inventory key and a click or a
     * number key right after each other, on the slot there. A slot away from it takes a mouse that has moved.
     */
    private void judgeReaction(PlayerContext player, int slot, int mode, long nanos) {
        CheckSettings s = settings(CheckType.REFILL_B);
        int ticks = ticksSinceOpen;
        long elapsed = nanos - openNanos;
        boolean fast = ticks <= FAST_TICKS && elapsed <= FAST_MS * MS;
        // Ticks may have run without a flying packet: neither fast nor slow for sure.
        boolean unsure = fast && ticks + hiddenTicks + player.spans().ticksEndedBeforeClick(nanos) > FAST_TICKS;
        if (!s.enabled || unsure) {
            underCursor = false;
            ticksSinceOpen = -1;
            return;
        }
        if (!fast) {
            if (!underCursor) {
                opensJudged++;
                reaction.pass(s);
            }
            endOpening();
            ticksSinceOpen = -1;
            return;
        }
        // The screen reads its first click in the tick after the one that opened it.
        double way = ticks == 0 ? FAR : fromCursor(slot);
        if (way < NEAR) {
            underCursor = true;
            return;
        }
        underCursor = false;
        ticksSinceOpen = -1;
        opensJudged++;
        reaction.failWeighted(player, way < FAR ? FLICK : 1.0D, 0.0D, String.format("%s %d tick%s (%.0f ms) after"
                + " opening the inventory", describe(player.window().clickedItem(), slot, mode), ticks,
                ticks == 1 ? "" : "s", elapsed / 1e6));
    }

    /** An opening whose only fast clicks were under the cursor is a hand's. */
    private void endOpening() {
        if (underCursor) {
            underCursor = false;
            opensJudged++;
            reaction.pass(settings(CheckType.REFILL_B));
        }
    }

    /**
     * Pixels from where the cursor starts to the middle of a slot: {@code MouseHelper.ungrabMouseCursor} puts it in the
     * middle of the game's window, 88 by 83 into the inventory's 176 by 166. {@link #FAR} for the armour and crafting slots
     * and outside.
     */
    static double fromCursor(int slot) {
        if (slot < FIRST_MAIN || slot > LAST_HOTBAR) {
            return FAR;
        }
        return Math.hypot(16 + 18 * (slot % 9) - 88, (slot >= FIRST_HOTBAR ? 150 : 74 + 18 * (slot / 9)) - 83);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (ticksSinceOpen >= 0) {
            hiddenTicks += player.spans().tickGap();
            if (++ticksSinceOpen > FAST_TICKS && underCursor) {
                endOpening();
                ticksSinceOpen = -1;
            } else if (ticksSinceOpen > 200) {
                ticksSinceOpen = -1;
            }
        }
        if (ticksSinceFailure >= 0 && ++ticksSinceFailure >= SPAN_TICKS) {
            ticksSinceFailure = -1;
        }
    }

    // ---- module names ----------------------------------------------------------------------------------------------

    /** First and last 1.8 armour item id: leather, chainmail, iron, diamond, gold; helmet, chestplate, leggings, boots. */
    static final int FIRST_ARMOR = 298;
    static final int LAST_ARMOR = 317;
    static final int POTION = 373;
    static final int MUSHROOM_STEW = 282;
    /** Window 0's armour slots (helmet 5 to boots 8). */
    static final int FIRST_ARMOR_SLOT = 5;
    static final int LAST_ARMOR_SLOT = 8;
    private static final String[] MATERIALS = {"leather", "chainmail", "iron", "diamond", "gold"};
    private static final String[] PIECES = {"helmet", "chestplate", "leggings", "boots"};
    private static final String[] MODES = {"click", "shift-click", "number key", "middle click", "drop", "drag",
            "double click"};

    /** The module a click in window 0 belongs to: AutoArmor, Refill, InvManager, or Refill/AutoArmor without an item. */
    static String module(int item, int slot) {
        if (isArmor(item) || slot >= FIRST_ARMOR_SLOT && slot <= LAST_ARMOR_SLOT) {
            return "AutoArmor";
        }
        if (item == POTION || item == MUSHROOM_STEW) {
            return "Refill";
        }
        return item == PlayerContext.NO_ITEM ? "Refill/AutoArmor" : "InvManager";
    }

    static boolean isArmor(int item) {
        return item >= FIRST_ARMOR && item <= LAST_ARMOR;
    }

    /** "AutoArmor: shift-click on iron chestplate in slot 15", for the alert. */
    static String describe(int item, int slot, int mode) {
        StringBuilder b = new StringBuilder(64).append(module(item, slot)).append(": ")
                .append(mode >= 0 && mode < MODES.length ? MODES[mode] : "mode " + mode).append(" on ");
        if (isArmor(item)) {
            int i = item - FIRST_ARMOR;
            b.append(MATERIALS[i / 4]).append(' ').append(PIECES[i % 4]);
        } else if (item == POTION) {
            b.append("potion");
        } else if (item == MUSHROOM_STEW) {
            b.append("soup");
        } else if (item == -1) {
            b.append("empty slot");
        } else if (item == PlayerContext.NO_ITEM) {
            b.append("an item");
        } else {
            b.append("item ").append(item);
        }
        return b.append(" in slot ").append(slot).toString();
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public long opensJudged() {
        return opensJudged;
    }
}
