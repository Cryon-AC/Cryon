package com.rajozost.anticheat.api;

import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/**
 * Cryon is about to ban a player: an auto-ban, at once or when its ban wave runs, or a ban staff put in the wave by
 * hand. Main thread; the player may be offline. Cancelled, the player is not banned (and is out of the wave), for
 * example because your plugin does something else.
 */
public final class CryonBanEvent extends Event implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID playerId;
    private final String playerName;
    private final String check;
    private final String reason;
    private boolean cancelled;

    public CryonBanEvent(UUID playerId, String playerName, String check, String reason) {
        this.playerId = playerId;
        this.playerName = playerName;
        this.check = check;
        this.reason = reason;
    }

    public UUID getPlayerId() {
        return playerId;
    }

    public String getPlayerName() {
        return playerName;
    }

    /** The check that decided the ban, such as {@code Reach}, or null if staff put the player in the ban wave. */
    public String getCheck() {
        return check;
    }

    /** What the ban is for, written for people. */
    public String getReason() {
        return reason;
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
