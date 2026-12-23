package com.rajozost.anticheat.api;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/**
 * A rule failed a player. Called on the main thread in the tick after, for information: it cannot be cancelled
 * ({@link CryonApi#exempt} keeps a check from judging, {@link CryonSetbackEvent} and {@link CryonBanEvent} stop what
 * Cryon does about it). The player may have left. A cheat can fail many times a second, also when staff get no alert
 * for it; if thousands fail in one tick, the rest are left out.
 */
public final class CryonFlagEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID playerId;
    private final String playerName;
    private final String check;
    private final String rule;
    private final boolean confirmed;
    private final int count;
    private final String detail;
    private final int ping;

    public CryonFlagEvent(UUID playerId, String playerName, String check, String rule, boolean confirmed, int count,
                          String detail, int ping) {
        this.playerId = playerId;
        this.playerName = playerName;
        this.check = check;
        this.rule = rule;
        this.confirmed = confirmed;
        this.count = count;
        this.detail = detail;
        this.ping = ping;
    }

    public UUID getPlayerId() {
        return playerId;
    }

    public String getPlayerName() {
        return playerName;
    }

    /** The check, such as {@code Movement}. */
    public String getCheck() {
        return check;
    }

    /** The rule of the check that failed, such as {@code PredictionA}. Later versions may have other rules. */
    public String getRule() {
        return rule;
    }

    /**
     * True if the player failed the rule often enough to count as cheating; false for a single failure, which a legit
     * player may have too. Never punish for an unconfirmed flag.
     */
    public boolean isConfirmed() {
        return confirmed;
    }

    /** How often the player has failed this rule since the join, this time included. */
    public int getCount() {
        return count;
    }

    /** The evidence, written for people: the wording may change in any version. */
    public String getDetail() {
        return detail;
    }

    /** The player's ping in milliseconds, or -1 if unknown. */
    public int getPing() {
        return ping;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
