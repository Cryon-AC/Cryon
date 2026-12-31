package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.StackRelease;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * RefillE: potions and soup taken by the mouse passing over them, with no click of the player's for each. A clicker, by
 * hand or a program's, knows nothing of the slots: some of its clicks hit one twice, an empty one, or jump over one. See
 * {@code docs/checks/refill.md}.
 */
public final class RefillFillChecks extends CheckFamily implements PlayerContext.WindowListener,
        PlayerContext.TickListener {

    private static final int OWN_INVENTORY = 0;
    private static final int FIRST_SLOT = 9;
    private static final int SLOTS = 27;
    private static final int COLUMNS = 9;
    private static final int MODE_SHIFT = 1;
    private static final int SPLASH_POTION = 438;
    /** A click this many ticks after the last one starts anew. */
    private static final int APART = 20;

    /** One potion after another, each beside the last and within a tick of it. */
    private static final int NONE_WASTED = 0;
    private static final double FILL_CLEAN = 0.95D;
    /** A clicker at 25 a second over a mouse that keeps to its beat has 0.83 at most. */
    private static final double CLICKER_CLEAN = 0.75D;
    private static final double CLEAN = Math.log(FILL_CLEAN / CLICKER_CLEAN);
    private static final double WASTED = Math.log((1D - FILL_CLEAN) / (1D - CLICKER_CLEAN));

    /** A whole refill faster than any finger or common clicker: potions after the first for each tick it took. */
    private static final int TOO_FAST = 1;
    private static final double A_TICK = 1.6D;
    private static final int POTIONS = 5;
    private static final double FAST = Math.log(0.50D / 0.02D);
    private static final double SLOWER = Math.log(0.50D / 0.98D);
    /** More clicks than any finger or common clicker: in each of two ticks in a row, on whatever slot. */
    private static final int TOO_MANY = 2;
    private static final int CLICKS_A_TICK = 3;
    private static final int CLICKS = 5;
    /** A tick that came later than this may have read the presses of several. */
    private static final long HUNG_NANOS = 85_000_000L;

    private final SubCheck check = sub(CheckType.REFILL_E);
    private final Evidence evidence = new Evidence(3);
    private final StackRelease release = new StackRelease();

    private int tick;
    private long lastTickNanos = Long.MAX_VALUE;
    /** The slots taken since the inventory opened, one bit each. */
    private int taken;
    private int potions;
    private int firstTick;
    private int lastPotionTick;
    /** The slot clicked last (-1: none to go by) and its tick. */
    private int slot = -1;
    private int slotTick;
    private int clicksThisTick;
    private int clicks;
    private boolean crowdedBefore;
    private boolean crowded;
    private boolean hung;
    /** A double-click's release may have taken the potions. */
    private boolean unsure;

    public RefillFillChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.REFILL_E);
    }

    @Override
    public void onOpenInventory(PlayerContext player, long nanos) {
        endRefill(player);
        release.close();
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        endRefill(player);
    }

    @Override
    public void onWindowClose(PlayerContext player, boolean fromServer) {
        endRefill(player);
        if (!fromServer) {
            release.close();
        }
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int windowSlot, int button, int mode, long nanos) {
        release.click(windowSlot, mode);
        int stack = player.window().clickedItem();
        int clicked = windowSlot - FIRST_SLOT;
        if (windowId != OWN_INVENTORY || mode != MODE_SHIFT || clicked < 0 || clicked >= SLOTS
                || stack == PlayerContext.NO_ITEM || player.skipsTicks()
                || player.gameMode().possibly(GameModeTracker.CREATIVE)) {
            slot = -1;
            return;
        }
        clicksThisTick++;
        clicks++;
        boolean potion = stack == RefillChecks.POTION || stack == RefillChecks.MUSHROOM_STEW || stack == SPLASH_POTION;
        boolean fresh = potion && (taken & 1 << clicked) == 0;
        if (release.possible()) {
            unsure = true;
        } else if (slot >= 0 && tick - slotTick <= APART) {
            boolean clean = fresh && tick - slotTick <= 1 && beside(clicked, slot);
            evidence.add(NONE_WASTED, clean ? CLEAN : WASTED);
            settle(player);
        }
        if (fresh) {
            taken |= 1 << clicked;
            firstTick = potions == 0 ? tick : firstTick;
            lastPotionTick = tick;
            potions++;
        }
        slot = clicked;
        slotTick = tick;
    }

    private static boolean beside(int a, int b) {
        return Math.abs(a % COLUMNS - b % COLUMNS) <= 1 && Math.abs(a / COLUMNS - b / COLUMNS) <= 1;
    }

    private void endRefill(PlayerContext player) {
        if (clicks >= CLICKS && !hung) {
            evidence.add(TOO_MANY, crowded ? FAST : SLOWER);
        }
        if (potions >= POTIONS && !unsure && !hung) {
            boolean fast = potions - 1 >= A_TICK * (lastPotionTick - firstTick + 1);
            evidence.add(TOO_FAST, fast ? FAST : SLOWER);
        }
        if (clicks > 0) {
            settle(player);
        }
        clicks = 0;
        crowded = false;
        hung = false;
        taken = 0;
        potions = 0;
        slot = -1;
        unsure = false;
    }

    private void settle(PlayerContext player) {
        int result = evidence.settle();
        if (result == 0) {
            return;
        }
        CheckSettings s = check.settings();
        if (result < 0) {
            check.pass(s);
        } else if (s.enabled) {
            int kind = evidence.strongest();
            check.fail(player, s, sink, 1.0D, kind == TOO_MANY
                    ? String.format("Refill: clicked %d times and more a tick, for ticks on end", CLICKS_A_TICK)
                    : kind == TOO_FAST ? String.format("Refill: took %d potions in %d ticks, again and again", potions,
                            lastPotionTick - firstTick + 1)
                    : "Refill: took every potion the mouse passed, with no click beside or twice");
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        hung |= clicksThisTick > 0 && nanos - lastTickNanos > HUNG_NANOS;
        boolean many = clicksThisTick >= CLICKS_A_TICK;
        crowded |= many && crowdedBefore;
        crowdedBefore = many;
        clicksThisTick = 0;
        lastTickNanos = nanos;
        release.endTick();
        tick++;
    }

    /** What speaks against a clicker, reported from {@code Evidence.FIRST} on. */
    public double fillEvidence() {
        return evidence.value();
    }
}
