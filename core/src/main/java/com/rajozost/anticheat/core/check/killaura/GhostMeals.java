package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * Food and potions the client dropped while the server went on eating them. One such meal is luck (a slot flicked out
 * and back within one server tick, an inventory update in the ticks in which the use key came up); most of a player's
 * meals never.
 */
final class GhostMeals {

    /** Transactions and client ticks after the client's end by which the server's flag byte shows its own end. */
    private static final int GHOST_TICKS = 6;
    /** Meals with attacks behind the client's back, and their share of all meals (1 / this), before they fail. */
    private static final int GHOST_MEALS = 3;
    private static final int GHOST_SHARE = 2;
    /** Transactions after its {@code C08} from which a meal counts. */
    private static final int MEAL_TRANSACTIONS = 10;
    private static final int MEALS_KEPT = 32;

    /** The client eats; until it processed the server packet after this transaction (none: {@link Long#MAX_VALUE}). */
    private boolean eating;
    private long untilSeq;
    /** Last transaction written at the last meal's {@code C08}, or -1. */
    private long mealSeq = -1;
    /** Last transaction written when the client's meal ended without the server's word for it, or -1; and the tick. */
    private long ghostSeq = -1;
    private long ghostTick;
    private boolean mealCounted;
    private boolean ghostCounted;
    private int meals;
    private int ghosts;

    /** A new item use; {@code meal}: surely of food or a potion. */
    void start(PlayerContext player, boolean meal) {
        eating = meal;
        untilSeq = Long.MAX_VALUE;
        mealSeq = meal ? player.latency().sentSequence() : -1;
        ghostSeq = -1;
    }

    void end(PlayerContext player, boolean fromServer, long tick) {
        if (!fromServer) {
            ended(player, tick);
        } else if (untilSeq == Long.MAX_VALUE) {
            untilSeq = player.latency().sentSequence();
        }
    }

    private void ended(PlayerContext player, long tick) {
        if (eating) {
            eating = false;
            ghostSeq = player.latency().sentSequence();
            ghostTick = tick;
        }
    }

    /** An attack in the current tick: true if it came in one of too many meals that only the server still eats. */
    boolean ghost(PlayerContext player, long tick) {
        if (ghostSeq < 0 || !player.hand().serverUsesItem() || tick - ghostTick < GHOST_TICKS
                || player.latency().sentSequence() - ghostSeq < GHOST_TICKS) {
            return false;
        }
        if (!ghostCounted) {
            // A server that ends the meal soon after: it is one of the meals all the same.
            countMeal();
            ghostCounted = true;
            ghosts++;
        }
        return ghosts >= GHOST_MEALS && ghosts * GHOST_SHARE >= meals;
    }

    /** Counts the server's meals: one from its flag's start to its end, however many {@code C08}s it holds. */
    void onTick(PlayerContext player, long tick) {
        if (player.window().handClicksThisTick() > 0 || player.latency().ackedSequence() >= untilSeq) {
            ended(player, tick);
        }
        if (!player.hand().serverUsesItem()) {
            mealCounted = false;
            ghostCounted = false;
        } else if (mealSeq >= 0 && player.latency().sentSequence() - mealSeq >= MEAL_TRANSACTIONS) {
            countMeal();
        }
    }

    private void countMeal() {
        if (mealCounted) {
            return;
        }
        mealCounted = true;
        if (++meals > MEALS_KEPT) {
            meals /= 2;
            ghosts /= 2;
        }
    }

    String text() {
        return " while the server still eats or drinks what the client dropped (" + ghosts + " of " + meals + " meals)";
    }
}
