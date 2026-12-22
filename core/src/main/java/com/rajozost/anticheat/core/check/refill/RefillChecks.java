package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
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
 *
 * <ul>
 *   <li><b>RefillA</b>: a click ({@code C0E}) in window 0 with no {@code C16} since the inventory was last closed
 *       ({@code C0D}, the server's {@code S2E}, another window opened, respawn). {@code Minecraft.runTick} sends
 *       {@code C16 OPEN_INVENTORY_ACHIEVEMENT} right before {@code displayGuiScreen(new GuiInventory)}, so every own
 *       inventory a 1.8.9 client clicks in was announced. Refill/InventoryFill modules that move potions or soup to
 *       the hotbar without opening the screen fail it. Exact; one failure (weight 2) per closed span, the
 *       second is confirmed; a span also ends at every close and {@value #SPAN_TICKS} client ticks after its failure,
 *       so an InvManager that never opens (with or without {@code C0D}) is confirmed at its second burst. A close by
 *       the server ({@code S2E}, another {@code S2D}) counts once the client answered a transaction written after it.
 *       Not judged before the first C16 or close of the session (a trace or a plugin reload may start with the
 *       inventory open), or in creative.</li>
 *   <li><b>RefillB</b>: the first click after {@code C16} came at most {@value #FAST_TICKS} client tick and
 *       {@value #FAST_MS} ms later (as ChestStealerA): the screen opens in the C16's tick, the mouse starts at its
 *       centre, and a human needs 150 ms or more to see it and reach a slot. A click pressed just before the screen
 *       appeared lands once, so a failure adds 1 and a slower first click removes {@code decay}: the third fast
 *       inventory in a row is confirmed.</li>
 * </ul>
 * 1.9+ clients (ViaVersion): 1.9-1.11.2 send the C16 as 1.8.9 does ({@link Protocols#announcesInventory}), so RefillA
 * judges them alike; 1.12+ open the own inventory without a packet ({@link ModernRefillChecks}). RefillB counts every
 * tick such a client may have run without a flying packet ({@link PlayerContext#tickGap}): a first click that may be
 * fast or slow is not judged.
 *
 * <p>The alert names the module from the item the click carries ({@link PlayerContext#clickedItem()}) and the slot:
 * armour or an armour slot (5-8) is AutoArmor, a potion or soup is Refill, anything else InvManager.
 * O(1) per packet, no allocation unless it reports.
 */
public final class RefillChecks implements PlayerContext.WindowListener, PlayerContext.TickListener {

    static final int FAST_TICKS = 1;
    static final int FAST_MS = 110;
    private static final long MS = 1_000_000L;
    /** A span without C16 ends this many client ticks after its failure. */
    static final int SPAN_TICKS = 20;
    private static final int OWN_INVENTORY = 0;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck unopened = new SubCheck(CheckType.REFILL_A);
    private final SubCheck reaction = new SubCheck(CheckType.REFILL_B);

    /** The state of window 0 is known (a C16 or a close was seen). */
    private boolean known;
    private boolean announced;
    /**
     * Client ticks since this span's RefillA failure, -1 for none: one failure per span without C16, and a span ends
     * at every close and {@value #SPAN_TICKS} client ticks after its failure (a module that never opens or closes).
     */
    private int ticksSinceFailure = -1;
    /** Client ticks since the C16, or -1 once the first click was judged. */
    private int ticksSinceOpen = -1;
    /** 1.9+: the most ticks without a flying packet since the C16. */
    private int hiddenTicks;
    private long openNanos;
    /** Transaction written before the last server close, -1 for a client close. */
    private long serverCloseSeq = -1L;
    private long clicksJudged;
    private long opensJudged;

    public RefillChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onOpenInventory(PlayerContext player, long nanos) {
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
        clicksJudged++;
        if (!announced) {
            if (!Protocols.announcesInventory(player.protocol())) {
                // 1.12+: the own inventory opens without a packet.
                return;
            }
            if (serverCloseSeq >= 0 && player.latency().ackedSequence() <= serverCloseSeq) {
                return;
            }
            CheckSettings s = config.get().get(CheckType.REFILL_A);
            if (s.enabled && ticksSinceFailure < 0) {
                ticksSinceFailure = 0;
                unopened.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, describe(player.clickedItem(), slot, mode)
                        + " in the inventory without opening it");
            }
            return;
        }
        if (ticksSinceOpen >= 0) {
            int ticks = ticksSinceOpen;
            ticksSinceOpen = -1;
            CheckSettings s = config.get().get(CheckType.REFILL_B);
            if (!s.enabled) {
                return;
            }
            long elapsed = nanos - openNanos;
            boolean fast = ticks <= FAST_TICKS && elapsed <= FAST_MS * MS;
            if (fast && ticks + hiddenTicks + player.ticksEndedBeforeClick(nanos) > FAST_TICKS) {
                // Ticks may have run without a flying packet: neither fast nor slow for sure.
                return;
            }
            opensJudged++;
            if (fast) {
                reaction.fail(player, s, sink, 0.0D, String.format("%s %d tick%s (%.0f ms) after opening the"
                        + " inventory", describe(player.clickedItem(), slot, mode), ticks, ticks == 1 ? "" : "s",
                        elapsed / 1e6));
            } else {
                reaction.pass(s);
            }
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (ticksSinceOpen >= 0) {
            hiddenTicks += player.tickGap();
            if (++ticksSinceOpen > 200) {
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

    public static boolean judges(CheckType type) {
        return type == CheckType.REFILL_A || type == CheckType.REFILL_B;
    }

    public long clicksJudged() {
        return clicksJudged;
    }

    public long opensJudged() {
        return opensJudged;
    }

    public long failures(CheckType type) {
        return sub(type).failures();
    }

    public int violations(CheckType type) {
        return sub(type).violations();
    }

    public double buffer(CheckType type) {
        return sub(type).buffer();
    }

    private SubCheck sub(CheckType type) {
        return type == CheckType.REFILL_A ? unopened : reaction;
    }
}
