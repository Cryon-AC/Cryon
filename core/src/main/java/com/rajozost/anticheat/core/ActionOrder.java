package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * The order of a client's packets within a tick: which action came first and whether a server packet was answered after
 * it, and what it did that a dead client or one with a screen open cannot.
 */
public final class ActionOrder {

    /** Kinds for {@link #postActionThisTick()}. */
    public static final int ORDER_SWING = 0;
    public static final int ORDER_DIG = 1;
    public static final int ORDER_PLACE = 2;
    public static final int ORDER_ENTITY_ACTION = 3;
    public static final int ORDER_HELD_ITEM = 4;
    public static final int ORDER_WINDOW_CLICK = 5;
    public static final int ORDER_INTERACT = 6;
    /** A click with a spear (1.21.11+); from 26.4 without a swing. */
    public static final int ORDER_STAB = 7;

    private final PlayerContext player;
    private final LatencyTracker latency;
    private final WindowState window;
    /**
     * Packet order (BadPacketsJ): the first in-tick action packet since the last tick-ending flying packet, with the
     * acknowledged transaction and teleport answer count at its arrival; and, during tick listeners, the action
     * that turned out to be sent after its tick's flying packet ({@link #postActionThisTick()}).
     */
    private int orderKind = -1;
    /** Action packets ({@code ORDER_*}) since the previous tick-ending flying packet. */
    private int actionsThisTick;
    private long orderAcked;
    private long orderAnswers;
    private int postActionThisTick = -1;
    /** The first action since the previous tick-ending flying packet that came in that packet's tick, or -1. */
    private int afterMovement = -1;
    /** The first dig or right click behind its tick's key packet, or -1. */
    private int afterKeys = -1;
    /** First world action ({@code WORLD_*}) of this span sent while the client was certainly dead, or -1. */
    private int deadActionThisTick = -1;
    /** A sneak/sprint C0B arrived in the current client tick. */
    private boolean entityActionThisTick;
    /** {@link PlayerContext#clientPackets} of the last arm swing, and what the first swing of its row found here. */
    private long swingPacket = -1L;
    private int actionsBefore;
    private int orderKindBefore;
    private int afterMovementBefore;

    ActionOrder(PlayerContext player, LatencyTracker latency, WindowState window) {
        this.player = player;
        this.latency = latency;
        this.window = window;
    }

    /**
     * An action packet ({@code ORDER_*}). 1.7.10's {@code updateController} sends a changed slot before it handles the
     * server's packets, so an answer after that {@code C09} says nothing.
     */
    void action(int kind) {
        action(kind, kind != ORDER_HELD_ITEM || !player.legacyClient());
    }

    /** A {@code C07}: an answer after an abort that came between two ticks says nothing. */
    void dig(int action) {
        action(ORDER_DIG, action != ConnectionEvents.DIG_ABORT || !Protocols.abortsBetweenTicks(player.protocol()));
    }

    /** {@code inTick}: the client sends it nowhere but in its tick, before the tick's movement packet. */
    private void action(int kind, boolean inTick) {
        actionsThisTick++;
        if (kind == ORDER_ENTITY_ACTION && sprintsLast()) {
            return;
        }
        if (afterMovement < 0 && player.ends().moved()) {
            afterMovement = kind;
        }
        if (afterKeys < 0 && (kind == ORDER_DIG || kind == ORDER_PLACE || kind == ORDER_INTERACT)
                && player.keys().sentInTick() && !player.ends().moved()) {
            afterKeys = kind;
        }
        if (orderKind < 0 && inTick) {
            orderKind = kind;
            orderAcked = latency.ackedSequence();
            orderAnswers = player.packetAnswers();
        }
    }

    /** An arm swing. */
    void swing() {
        if (swingPacket != player.clientPackets() - 1L) {
            actionsBefore = actionsThisTick;
            orderKindBefore = orderKind;
            afterMovementBefore = afterMovement;
            window.beforeSwing();
        }
        swingPacket = player.clientPackets();
        action(ORDER_SWING);
        worldAction(PlayerContext.WORLD_SWING);
    }

    /** A window click: the swings right before it were its items' ({@link Protocols#menuDropsSwing}). */
    void windowClick() {
        if (swingPacket == player.clientPackets() - 1L && Protocols.menuDropsSwing(player.protocol())) {
            actionsThisTick = actionsBefore;
            orderKind = orderKindBefore;
            afterMovement = afterMovementBefore;
            window.dropSwings();
        }
    }

    /**
     * LocalPlayer.tick since 1.19.3: a rider sends its look, its vehicle's place and only then its sprint, so that one
     * belongs to the tick before. Also while it is not known whether the client still rides.
     */
    public boolean sprintsLast() {
        return player.protocol() >= Protocols.V1_19_3 && player.selfPossiblyRiding();
    }

    /**
     * A sneak or sprint {@code C0B}: sent from onUpdateWalkingPlayer, after every click of the tick (reference M3). A
     * rider's sprint comes after the look that ended its tick here: the clicks after it are the next tick's.
     */
    void entityAction(boolean sprint) {
        if (!sprint || !sprintsLast()) {
            entityActionThisTick = true;
        }
    }

    /** What the client had answered when it last said that it sprints, or no longer does. */
    private long sprintAcked = Long.MAX_VALUE;

    void sprintAction() {
        sprintAcked = latency.ackedSequence();
    }

    public long sprintAcked() {
        return sprintAcked;
    }

    boolean entityActionThisTick() {
        return entityActionThisTick;
    }

    /** An action on the world ({@code WORLD_*}), which a dead client or one with a screen open cannot make. */
    void worldAction(int kind) {
        deadAction(kind);
        window.worldAction(kind);
    }

    void deadAction(int kind) {
        if (deadActionThisTick < 0 && player.certainlyDead()) {
            deadActionThisTick = kind;
        }
    }

    /**
     * The first action of the span so far that came right behind the last tick's flying packet, or -1: a transaction or
     * teleport answer followed it, and the client handles server packets only at the start of a frame, before its ticks.
     * Where the client's own tick ends are read, no answer is needed to know ({@link TickEnds}).
     */
    int behindLastTick() {
        return afterMovement >= 0 ? afterMovement : orderKind >= 0
                && (latency.ackedSequence() != orderAcked || player.packetAnswers() != orderAnswers) ? orderKind : -1;
    }

    /** The tick ended, before its listeners. */
    void endTick() {
        postActionThisTick = behindLastTick();
        afterMovement = -1;
        orderKind = -1;
        actionsThisTick = 0;
        entityActionThisTick = false;
    }

    /** After the tick listeners. */
    void nextTick() {
        postActionThisTick = -1;
        afterKeys = -1;
        deadActionThisTick = -1;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: the first action packet ({@code ORDER_*}: C0A, C07,
     * C08, C0B, C09, C0E, C02 interact) of the span this tick closed that was followed by a transaction or teleport
     * answer before the flying packet, or by its tick's own end ({@link TickEnds}), i.e. sent after the previous tick's
     * flying packet ("post"); -1 for none. The
     * 1.8.9 client sends all of them from {@code runTick} key/screen handling or {@code onUpdateWalkingPlayer}, before
     * the tick's flying packet, and answers server packets only at the start of a frame (client reference T3, T4, M1,
     * M3).
     */
    public int postActionThisTick() {
        return postActionThisTick;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: the first dig or right click ({@code ORDER_*}) that a
     * 1.21.2+ client whose tick ends are read sent after the {@code PLAYER_INPUT} of its tick, or -1.
     */
    public int clickAfterKeysThisTick() {
        return afterKeys;
    }

    /**
     * Action packets ({@code ORDER_*}: C0A, C07, C08, C0B, C09, C0E, C02 interact; attacks not counted) since the
     * previous tick-ending flying packet, the one being handled included.
     */
    public int actionsThisTick() {
        return actionsThisTick;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: the first world action of this span
     * ({@code WORLD_ATTACK}, {@code WORLD_SWING}, {@code WORLD_DIG} start, {@code WORLD_USE} block/item click, or
     * {@code WORLD_INTERACT}) sent while {@link PlayerContext#certainlyDead()}, or -1. A dead 1.8.9 client has
     * {@code GuiGameOver} open from the first tick after the death, and no screen passes clicks or keys to the world.
     */
    public int deadActionThisTick() {
        return deadActionThisTick;
    }
}
