package com.rajozost.anticheat.api;

import org.bukkit.entity.Player;

import java.util.List;

/**
 * Cryon for other plugins: {@code Bukkit.getServicesManager().load(CryonApi.class)}, null while Cryon is not running.
 * Every method may be called from any thread.
 *
 * <p>A check is named as in {@code /ac checks} and {@code config.yml} ({@code Movement}, {@code Reach}), in any case;
 * an unknown name throws {@link IllegalArgumentException}. Do not implement this interface: it may get more methods.
 */
public interface CryonApi {

    /** The longest exemption one call gives: a minute. */
    int MAX_EXEMPT_TICKS = 1200;

    /** The names of all checks. */
    List<String> getChecks();

    /**
     * Turns one check off for one player for a moment, because your plugin does something with the player that the
     * check cannot know: call it right before that. The check then judges nothing, so nothing is flagged, set back or
     * counted. The exemption lasts {@code ticks} server ticks, plus what the player's connection needs to deliver the
     * moves made in them. A shorter one never cuts a longer one off, and a respawn or a world change does not end it.
     *
     * <p>Not needed for {@code Player.setVelocity}, teleports, potion effects, walk speed or flight: Cryon follows
     * them. Keep it short, a cheater is exempt too.
     *
     * @param ticks 1 to {@link #MAX_EXEMPT_TICKS}; anything else throws {@link IllegalArgumentException}
     * @return false if Cryon does not follow the player (offline)
     */
    boolean exempt(Player player, String check, int ticks);

    /** The check's confirmed flags for the player since the join; 0 if Cryon does not follow the player. */
    int getConfirmedFlags(Player player, String check);

    /**
     * The player's ping in milliseconds, or -1 if it is not known yet. Measured by Cryon every tick (the median of the
     * last answers), so it is newer than the ping in the tab list.
     */
    int getPing(Player player);
}
