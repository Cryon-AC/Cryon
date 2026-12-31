package com.rajozost.anticheat.core.check.hitselect;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;

/**
 * HitSelectC: hits that were taken away while their swing was sent. {@code Minecraft.clickMouse} swings and then attacks
 * the entity the mouse-over holds, whatever that one's hurt time, so a tick with a click and without an attack never
 * comes while every look the client may have had held a player ({@link PlayerContext#clickPickedProbe}).
 *
 * <p>Asked for the player it hit last, and counted only when it hits that one again soon after: a player who turned
 * spectator or whose body the client has already removed is no longer hit. However many swings there were between two
 * hits, they are one failure. A block in the way sends a dig instead, but not in adventure mode, which is not judged. O(1)
 * per tick; one geometry test per tick with a click ({@link PlayerContext#probePick}).
 */
final class CancelledHits {

    /** Ticks after a hit in which swings at the same player are looked at, and after a swing in which a hit counts it. */
    private static final int WATCHED = 40;
    private static final int AGAIN = 20;

    private final SubCheck check;
    private int target = -1;
    private long hitAt;
    private int swings;
    private long swungAt;
    private long cancelled;

    CancelledHits(SubCheck check) {
        this.check = check;
    }

    /** The player the next tick's click is tested against, -1 for none. */
    int probe(long tick) {
        return tick - hitAt <= WATCHED ? target : -1;
    }

    /** A tick with a click that certainly held {@link #probe} and attacked nobody. */
    void swung(PlayerContext player, long tick) {
        if (player.modernSelf() == null && !player.gameMode().possibly(GameModeTracker.ADVENTURE)) {
            swings++;
            swungAt = tick;
        }
    }

    /** A tick with an attack on player {@code id}. */
    void hit(PlayerContext player, CheckSettings s, ViolationSink sink, int id, long tick) {
        boolean again = id == target && swings > 0 && tick - swungAt <= AGAIN;
        int count = swings;
        target = id;
        hitAt = tick;
        swings = 0;
        if (!again) {
            check.pass(s);
            return;
        }
        cancelled += count;
        if (s.enabled) {
            check.failWeighted(player, s, sink, 1.0D, 0.0D, String.format("swung %d time%s at the player in its crosshair"
                    + " without hitting it, between two hits on it", count, count == 1 ? "" : "s"));
        }
    }

    /** Ticks that swung without the hit. */
    long cancelled() {
        return cancelled;
    }
}
