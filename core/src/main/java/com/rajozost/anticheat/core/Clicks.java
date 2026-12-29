package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * The arm swings ({@code C0A}) and attacks of a client, and which swings are clicks: a swing also comes with a dig, a
 * placed block or a used item, and every attack has one.
 */
public final class Clicks {

    /** blockHitDelay (5) plus one tick of packet order slack. */
    private static final int DIG_SWING_TICKS = 6;

    private final PlayerContext player;
    private final ContextListeners listeners;
    private final AttackQueue attacks;
    private final DigState digs;
    private final LeftClicks leftClicks = new LeftClicks();

    /** A C0A arrived and nothing has broken the vanilla C0A, (C09,) C02 order since (flying, C0B, C07, C08, a C02). */
    private boolean swingArmed;
    /**
     * 1.9+ ({@link Protocols#swingsAfterAttack}): an attack arrived and waits for the swing that must follow it as the
     * next packet; {@link PlayerContext#clientPackets} at it, and packets since that may come between (see
     * {@link #swingFollows}).
     */
    private boolean swingDue;
    private long swingDuePacket;
    private long swingDuePassed;
    private boolean swingDueQueued;
    private int swingDueTarget;
    private long attacksWithoutSwing;
    private int noSwingTarget = -1;
    /** Swing packets ({@code C0A}) so far. */
    private long swings;
    /** {@link PlayerContext#clientPackets} of the last {@code C0A}. */
    private long swingPacket = -1L;
    /**
     * {@link PlayerContext#clientPackets} of an item use ({@code C08} face 255) that may swing: a swing directly after it
     * is the use's, not a click. In 1.9+ every use that succeeds swings ({@code startUseItem}), in 1.7 and 1.8 the
     * fishing rod ({@code ItemFishingRod.onItemRightClick}); held down, one every 4 ticks.
     */
    private long useSwingPacket = -1L;
    /** {@link PlayerContext#clientPackets} at the last {@code C07} drop of a 1.9+ client; -1 for none. */
    private long dropPacket = -1L;
    private boolean placeSwingPending;
    /** Left clicks (arm swings that are not part of digging or placing) since the previous tick-ending flying. */
    private int clicksThisTick;
    /** {@link #leftClicksThisTick()}, set at the flying packet that ends the span. */
    private int leftClicksThisTick;
    /** Attack packets since the previous tick-ending flying. */
    private int attacksThisTick;
    private int hiddenAttacksThisTick;
    private int ignoredAttacksThisTick;
    /** A C0A arrived since the previous flying packet. */
    private boolean swungThisTick;
    /** Valid during {@link PlayerEvents.TickListener} callbacks: a C0A arrived in the tick that just ended. */
    private boolean swungInTick;
    /**
     * ViaVersion (1.16+, {@code cancel-swing-in-inventory}) drops arm swings while a window the server opened is open
     * in its own view: from the {@code S2D} it wrote until an {@code S2E} or {@code C0D}, before the client may even
     * have processed it. Live, latched for the tick ({@link #swingDropThisTick}), and the latch of the tick that ended.
     */
    private boolean translatorWindowOpen;
    private boolean swingDropThisTick;
    private boolean swingDropInTick;
    /** An arm swing that is not counted ({@link #ignoredSwing}): this tick, and the one that ended. */
    private boolean swingIgnoredThisTick;
    private boolean swingIgnoredInTick;

    Clicks(PlayerContext player, ContextListeners listeners, AttackQueue attacks, DigState digs) {
        this.player = player;
        this.listeners = listeners;
        this.attacks = attacks;
        this.digs = digs;
    }

    // ---- attacks -----------------------------------------------------------------------------------------------

    /** A {@code C02} attack arrived; whether its swing came right before it (1.8, 1.7). */
    boolean attack(boolean swingsAfter) {
        // 1.8.9 clickMouse() sends C0A directly before every C02; a 1.9+ client sends it directly after (swingFollows).
        boolean swung = !swingsAfter && swingArmed;
        swingArmed = false;
        attacksThisTick++;
        return swung;
    }

    /** An attack on an entity only the client has ({@link ConnectionEvents#clientHiddenAttack}). */
    void hiddenAttack(int entityId) {
        // The client swung for it (clickMouse): its C0A is not the swing of a later C02.
        swingArmed = false;
        if (Protocols.swingsAfterAttack(player.protocol())) {
            expectSwing(entityId, false);
        }
        hiddenAttacksThisTick++;
    }

    /**
     * A 1.9+ attack: the swing must be the next packet ({@link #swingFollows}). One still waiting had none. A 1.21.11+
     * spectator swings for no attack.
     */
    void expectSwing(int entityId, boolean queued) {
        if (swingDue) {
            attackWithoutSwing();
        }
        if (Protocols.spectatorAttacksWithoutSwing(player.protocol())
                && player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        swingDue = true;
        swingDuePacket = player.clientPackets();
        swingDuePassed = 0L;
        swingDueQueued = queued;
        swingDueTarget = entityId;
    }

    /**
     * Whether this swing is the one a 1.9+ attack waits for: the next packet after it, but for the packets that may
     * come between (a transaction answer). Else the attack had none.
     */
    private boolean swingFollows() {
        if (!swingDue) {
            return false;
        }
        if (player.clientPackets() - 1L - swingDuePassed != swingDuePacket) {
            attackWithoutSwing();
            return false;
        }
        swingDue = false;
        if (swingDueQueued) {
            attacks.markSwung();
        }
        return true;
    }

    private void attackWithoutSwing() {
        swingDue = false;
        attacksWithoutSwing++;
        noSwingTarget = swingDueTarget;
    }

    /** A 1.8 attack without its swing: a fact for the KillAura checks. */
    void unswungAttack() {
        attacksWithoutSwing++;
    }

    /** A transaction answer: it goes out whenever the client handles the request, so it may come before a due swing. */
    void answered() {
        if (swingDue) {
            swingDuePassed++;
        }
    }

    // ---- swings ------------------------------------------------------------------------------------------------

    /** A {@code C0A} arrived; whether it is the one a 1.9+ attack waited for. */
    boolean swing() {
        swingPacket = player.clientPackets();
        boolean ofAttack = swingFollows();
        swingArmed = true;
        swungThisTick = true;
        swings++;
        return ofAttack;
    }

    /** An attack that is not judged, for the same reason as {@link #ignoredSwing}: it may still have slowed the client. */
    void ignoredAttack() {
        ignoredAttacksThisTick++;
    }

    /** A {@code C0A} that is not counted: the server had killed the player, whose ticks may not come any more. */
    void ignoredSwing() {
        swingIgnoredThisTick = true;
    }

    /** Counts the {@code C0A} just taken by {@link #swing} as a click, unless something else swung. */
    void countSwing(boolean ofAttack, long nanos) {
        long packet = player.clientPackets();
        if (placeSwingPending) {
            // rightClickMouse() swings right after a successful C08 placement.
            placeSwingPending = false;
        } else if (useSwingPacket == packet - 1L) {
            // An item use, or a 1.15+ right click on an entity, that succeeded swings right after it.
            useSwingPacket = -1L;
        } else {
            if (dropPacket != packet - 1L) {
                leftClicks.swing(digs.digging());
            }
            if (ofAttack && player.modernSelf() != null || !digs.digging() && digs.ticksSinceDig() > DIG_SWING_TICKS) {
                clicksThisTick++;
                listeners.onLeftClick(-1, false, nanos);
            }
        }
    }

    /** A packet came that vanilla never sends between clickMouse's {@code C0A} and its {@code C02}. */
    void disarm() {
        swingArmed = false;
    }

    /** The packet just counted is a use the client may swing for right after it. */
    void mayUseSwing() {
        useSwingPacket = player.clientPackets();
    }

    /** A {@code C08} on a block. */
    void placed() {
        placeSwingPending = Protocols.useSwings(player.protocol());
    }

    /** The off hand's turn comes only when the main hand's use did nothing: no swing of that one follows. */
    void offhandUsed() {
        placeSwingPending = false;
        useSwingPacket = -1L;
    }

    /** {@code C07}; {@code dropPacket}: from 1.15 Q swings right after a drop (Minecraft.handleKeybinds). */
    void onDig(int action) {
        // No vanilla C07 comes between clickMouse's C0A and C02.
        swingArmed = false;
        if (action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_ABORT
                || action == ConnectionEvents.DIG_FINISH) {
            leftClicks.dig(action, player.gameMode().possibly(GameModeTracker.CREATIVE));
        } else if (action == ConnectionEvents.DIG_DROP_STACK || action == ConnectionEvents.DIG_DROP_ITEM) {
            dropPacket = Protocols.newerThan18(player.protocol()) ? player.clientPackets() : -1L;
        }
    }

    void newController() {
        leftClicks.newController();
    }

    /** ViaVersion has a window of the server open in its own view from now on, or no more. */
    void translatorWindow(boolean open) {
        translatorWindowOpen = open;
        swingDropThisTick |= open;
    }

    // ---- ticks -------------------------------------------------------------------------------------------------

    /** A flying packet arrived: no swing of an earlier 1.9+ attack can follow. */
    void onFlying() {
        if (swingDue) {
            attackWithoutSwing();
        }
    }

    /** The tick that ends had this look: which of its swings were clicks. */
    void countTick(float yaw, float pitch) {
        int hits = attacksThisTick + hiddenAttacksThisTick;
        int leftClicksOfSpan = leftClicks.end(player, digs.resumed(), hits, yaw, pitch);
        clicksThisTick = digs.resumed().clicks(player, clicksThisTick, hits, yaw, pitch);
        // On a modern server the end of a dig is only inferred (DigState.endUnseenDig): there the clicks clear of a dig
        // count.
        leftClicksThisTick = player.modernSelf() == null ? leftClicksOfSpan : clicksThisTick;
    }

    /** The tick ended, before its listeners. */
    void endTick() {
        swungInTick = swungThisTick;
        swingDropInTick = swingDropThisTick;
        swingDropThisTick = translatorWindowOpen;
        swingIgnoredInTick = swingIgnoredThisTick;
        swingIgnoredThisTick = false;
        // Not at an answer: it may come after the actions of an idle tick, and the span goes on.
        swungThisTick = false;
    }

    /** After the tick listeners. */
    void nextTick() {
        clicksThisTick = 0;
        attacksThisTick = 0;
        hiddenAttacksThisTick = 0;
        ignoredAttacksThisTick = 0;
        placeSwingPending = false;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: left clicks of this tick, without digging and placing
     * swings.
     */
    public int clicksThisTick() {
        return clicksThisTick;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: every left click of this tick, also those on a block
     * and right after a release or a dig ({@link LeftClicks}), which {@link #clicksThisTick()} leaves out.
     */
    public int leftClicksThisTick() {
        return leftClicksThisTick;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: attack packets of this tick, with or without an arm
     * swing.
     */
    public int attacksThisTick() {
        return attacksThisTick;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: every hit that may have slowed the client's sprint this
     * tick, the {@link #attacksThisTick} plus {@link PlayerContext#clientHiddenAttack}s on entities only this client
     * has and those of a player the server had killed.
     */
    public int movementAttacksThisTick() {
        return attacksThisTick + hiddenAttacksThisTick + ignoredAttacksThisTick;
    }

    /**
     * Attacks that arrived without their arm swing: for 1.8 directly before them (a {@code C0A} with no flying packet,
     * sneak/sprint action or other attack in between), for 1.9+ as the next packet after them
     * ({@link Protocols#swingsAfterAttack}; a transaction answer may come between). A 1.9+ attack is
     * counted when the packet after it arrives.
     */
    public long attacksWithoutSwing() {
        return attacksWithoutSwing;
    }

    /** The target of the last 1.9+ attack counted in {@link #attacksWithoutSwing}, or -1. */
    public int noSwingTarget() {
        return noSwingTarget;
    }

    /** Swing packets ({@code C0A}) received so far: a 1.9+ client swings once in every tick it digs. */
    public long swings() {
        return swings;
    }

    /** {@link PlayerContext#clientPackets()} of the last {@code C0A}, -1 before the first. */
    public long lastSwingPacket() {
        return swingPacket;
    }

    /**
     * True if a {@code C0A} arrived since the previous flying packet. {@code clickMouse} swings before its
     * {@code C02} or {@code C07} START; holding the button swings after the START it sends.
     */
    public boolean swungThisTick() {
        return swungThisTick;
    }

    /** Valid during {@link PlayerEvents.TickListener} callbacks: a {@code C0A} arrived in the tick that just ended. */
    public boolean swungInTick() {
        return swungInTick;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: ViaVersion may have dropped an arm swing of the tick
     * that just ended, because a window the server opened was open in its view
     * ({@link Protocols#swingDroppedInWindow}), or one was not counted ({@link #ignoredSwing}).
     */
    public boolean swingMayBeDroppedInTick() {
        return swingIgnoredInTick
                || swingDropInTick && player.modernSelf() == null && Protocols.swingDroppedInWindow(player.protocol());
    }

    /**
     * Between flying packets: ViaVersion may have dropped an arm swing since the last one
     * ({@link #swingMayBeDroppedInTick}).
     */
    public boolean swingMayBeDropped() {
        return swingIgnoredThisTick
                || swingDropThisTick && player.modernSelf() == null && Protocols.swingDroppedInWindow(player.protocol());
    }
}
