package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * The tick around a screen: PacketOrderD, the order in which one tick opens, uses and closes a window, drops and
 * clicks, and E, whose window clicks all see one shift key.
 */
final class ScreenRules {

    // What a tick sent (tickSent).
    private static final int CLICK = 1;
    private static final int DROP = 2;
    private static final int WINDOW = 4;
    private static final int OPEN = 8;
    private static final int CLOSE = 16;
    private static final int SLOT = 32;

    private final SubCheck order;
    private final SubCheck shiftMix;
    // D: what the current tick sent so far, the first click's name, and the first order failure.
    private int tickSent;
    private String clickName;
    private String orderFailure;
    private boolean orderSeen;
    /** The first action after the tick's C0D that its client cannot send. */
    private String closeFailure;
    /** Up to 1.21.1 null: what the tick did with its own inventory behind a close. */
    private String ownFailure;
    private boolean ownClosed;
    private boolean swungBeforeClose;
    // E: clicks of the current tick made with shift up (mode 0 on a slot, mode 6) and with shift down (mode 1).
    private int tickPickups;
    private int tickQuickMoves;
    /** Ticks with an inventory open ({@code C16}), a window close ({@code C0D}) or a drop (D). */
    long judgedTicks;
    /** Ticks with two or more pickups and shift-clicks (E). */
    long judgedClicks;

    ScreenRules(SubCheck order, SubCheck shiftMix) {
        this.order = order;
        this.shiftMix = shiftMix;
    }

    /** This tick held an action of the click handling. */
    boolean clicked() {
        return (tickSent & CLICK) != 0;
    }

    void onTick(PlayerContext player, boolean oneTick) {
        judgeOrder(player, oneTick);
        judgeShift(player);
    }

    void onOpen(PlayerContext player) {
        orderSeen = true;
        String before = (tickSent & CLICK) != 0 ? clickName : player.clicks().swungThisTick() ? "an arm swing"
                : (tickSent & DROP) != 0 ? "a drop" : (tickSent & WINDOW) != 0 ? "a window click or close" : null;
        if (before != null && orderFailure == null) {
            orderFailure = "opened the inventory (C16) after " + before + " in the same tick (runTick handles the"
                    + " inventory key before the drop key and the clicks, and an open screen takes every key)";
        }
        tickSent |= OPEN;
    }

    void onWindowClick(PlayerContext player, int window, int slot, int mode) {
        if (window == 0 && (tickSent & CLOSE) != 0 && player.ends().read()) {
            ownFailure = "clicked in its own inventory in the tick it closed a window: only the next tick's keys open it";
        }
        windowAction(player, "clicked in a window (C0E)");
        tickSent |= SLOT;
        if (mode == 1) {
            tickQuickMoves++;
        } else if (mode == 6 || mode == 0 && slot != -999) {
            tickPickups++;
        }
    }

    void onWindowClose(PlayerContext player, int window) {
        if (window == 0 && player.ends().read()) {
            if (ownClosed) {
                ownFailure = "closed its own inventory twice in one tick: only the next tick's keys open it again";
            }
            ownClosed = true;
        }
        windowAction(player, "closed a window (C0D)");
        if ((tickSent & CLOSE) == 0) {
            swungBeforeClose = player.clicks().swungThisTick();
        }
        tickSent |= CLOSE;
    }

    private void windowAction(PlayerContext player, String what) {
        if (orderFailure == null) {
            if ((tickSent & OPEN) != 0) {
                orderFailure = what + " in the tick it opened the inventory (C16): a screen takes input from the next"
                        + " tick";
            } else if ((tickSent & CLICK) != 0 || player.clicks().swungThisTick()) {
                orderSeen = true;
                orderFailure = what + " after " + ((tickSent & CLICK) != 0 ? clickName : "an arm swing")
                        + " in the same tick (an open screen takes its input before runTick handles the clicks)";
            }
        }
        tickSent |= WINDOW;
    }

    /** An action behind the tick's {@code C0D}, if there was one; {@code attack}: judged on 1.9+ clients too. */
    void afterClose(PlayerContext player, String what, boolean attack) {
        if ((tickSent & CLOSE) != 0 && closeFailure == null
                && (attack || player.protocol() <= Protocols.V1_8)) {
            closeFailure = "sent " + what + " in the tick it closed a window (C0D): the closing screen takes every key"
                    + " and click of that tick";
        }
    }

    /** A {@code C07} drop: {@code runTick}'s drop key comes after the screen's input and before every click. */
    void onDrop(PlayerContext player) {
        orderSeen = true;
        String before = (tickSent & CLICK) != 0 ? clickName : player.clicks().swungThisTick() ? "an arm swing"
                : (tickSent & WINDOW) != 0 ? "a window click or close" : null;
        if (before != null && orderFailure == null) {
            orderFailure = "dropped an item (C07) after " + before + " in the same tick (runTick handles the drop key"
                    + " before the clicks, and an open screen takes every key)";
        }
        tickSent |= DROP;
    }

    /** A release, attack, right click, {@code C08} or dig: {@code runTick}'s click handling. */
    void onClick(String name) {
        if ((tickSent & CLICK) == 0) {
            clickName = name;
        }
        tickSent |= CLICK;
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
        if (!shiftMix.settings().enabled) {
            return;
        }
        judgedClicks++;
        if (pickups > 0 && quickMoves > 0) {
            shiftMix.fail(player, 1.0D, String.format("sent %d pickup and %d shift-click window clicks in one"
                    + " tick (all clicks of a tick see the same shift key)", pickups, quickMoves));
        } else {
            shiftMix.pass();
        }
    }

    /** PacketOrderD: the order of the tick's keys, clicks and screen. */
    private void judgeOrder(PlayerContext player, boolean oneTick) {
        int protocol = player.protocol();
        boolean closed = (tickSent & CLOSE) != 0;
        boolean seen;
        String failure;
        if (protocol <= Protocols.V1_8) {
            seen = closed || orderSeen || (tickSent & OPEN) != 0;
            if (closed && !swungBeforeClose && player.clicks().swungInTick()) {
                // The swing comes with every attack and dig: name those first.
                afterClose(player, "an arm swing", false);
            }
            failure = orderFailure != null ? orderFailure : closeFailure;
        } else {
            // From 1.13 the keys come between the ticks, and only Minecraft.missTime stops a click behind the closed
            // screen. Mods for 1.8 fights take that away, so the tick must hold a window click too.
            seen = ownFailure != null || closed && (Protocols.windowClicksInTick(protocol) || (tickSent & SLOT) != 0);
            failure = ownFailure != null ? ownFailure : closeFailure;
        }
        tickSent = 0;
        clickName = null;
        orderFailure = null;
        orderSeen = false;
        closeFailure = null;
        ownFailure = null;
        ownClosed = false;
        // Not judged: a tick an action came after the previous flying packet (BadPacketsK's), a camera on another
        // entity, possible spectator mode (the hotbar keys and middle click drive the spectator menu), a span that may
        // hold skipped ticks.
        if (!seen || !oneTick || player.order().postActionThisTick() >= 0
                || player.camera().cameraAwayThisTick() || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        if (!order.settings().enabled) {
            return;
        }
        judgedTicks++;
        if (failure != null) {
            order.fail(player, 1.0D, failure);
        } else {
            order.pass();
        }
    }
}
