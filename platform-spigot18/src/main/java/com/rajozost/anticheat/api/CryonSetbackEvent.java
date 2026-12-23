package com.rajozost.anticheat.api;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;

/**
 * Cryon is about to teleport a player back after a failed movement check. Main thread. Cancelled, the player stays
 * where the cheat got it, and the flag stands; to keep the check from judging a move of your own plugin, use
 * {@link CryonApi#exempt} instead.
 */
public final class CryonSetbackEvent extends PlayerEvent implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final String check;
    private final Location to;
    private boolean cancelled;

    public CryonSetbackEvent(Player player, String check, Location to) {
        super(player);
        this.check = check;
        this.to = to.clone();
    }

    /** The check that asked for the setback last, such as {@code Movement}. */
    public String getCheck() {
        return check;
    }

    /** Where the player is put (a copy). */
    public Location getTo() {
        return to.clone();
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancel) {
        cancelled = cancel;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
