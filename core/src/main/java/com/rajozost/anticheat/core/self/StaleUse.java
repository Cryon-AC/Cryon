package com.rajozost.anticheat.core.self;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * An item use (eating, drinking, a drawn bow, a sword block) the server still goes on with although the client attacked
 * in it. Every client drops its attack clicks while it uses an item ({@code Minecraft.runTick}, 1.7.10 to 26.x), so an
 * attack after the {@code C08} without a {@code C07} RELEASE in between proves that the client's own use is over: a slot
 * flicked out and back within one server tick, or a resent inventory. The 1.8.8 server only ends a use when another
 * stack is in hand at its player tick, and feeds the player on. A fact for the platform, which ends the use; no verdict.
 */
public final class StaleUse {
    /** A {@code C08} started a use and no RELEASE came since. Netty thread only. */
    private boolean open;
    /** The server's own flag byte, bit 16. */
    private volatile boolean serverUses;
    private final AtomicBoolean attacked = new AtomicBoolean();

    public void onUse() {
        // A second C08 on the stack in use changes nothing on the server: the use, and an attack in it, still stand.
        if (!open || !serverUses) {
            open = true;
            attacked.set(false);
        }
    }

    public void onRelease() {
        open = false;
        attacked.set(false);
    }

    public void onAttack() {
        if (open) {
            attacked.set(true);
        }
    }

    /** The server's flag byte as it was written to the player ({@code S1C}). */
    public void onServerFlags(int flags) {
        serverUses = (flags & 16) != 0;
        if (!serverUses) {
            attacked.set(false);
        }
    }

    public boolean serverUses() {
        return serverUses;
    }

    /** Any thread: whether the server goes on with a use the client attacked in. True once per attack. */
    public boolean take() {
        return serverUses && attacked.getAndSet(false);
    }
}
