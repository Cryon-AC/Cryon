package com.rajozost.anticheat.core.self;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The facts behind {@code ItemUseFix}: an attack in a use the server goes on with, and nothing else. */
class StaleUseTest {
    private static final int USING = 16;
    private static final int TARGET = 7;

    private PlayerContext player;
    private long now;

    @BeforeEach
    void join() {
        player = new PlayerContext(new UUID(0L, 1L), "Tester");
        now = 1L;
    }

    private void eat() {
        player.traceItemUse(++now, ConnectionEvents.USE_CONSUME);
        player.clientBlockPlace(++now, 255);
    }

    private void attack() {
        player.clientSwing(++now);
        player.clientAttack(++now, TARGET);
    }

    @Test
    void anAttackInAMealTheServerGoesOnWithIsTakenOnce() {
        eat();
        player.serverSelfFlags(++now, USING);
        player.clientHeldItemChange(++now, 1);
        player.clientSwing(++now);
        player.clientHeldItemChange(++now, 0);
        player.clientAttack(++now, TARGET);
        assertTrue(player.hand().staleUse().take());
        assertFalse(player.hand().staleUse().take(), "one end per attack");
    }

    @Test
    void aSecondUseOfTheSameStackKeepsTheAttack() {
        // The server's use still runs from the first C08: the second one starts nothing.
        eat();
        player.serverSelfFlags(++now, USING);
        attack();
        eat();
        assertTrue(player.hand().staleUse().take());
    }

    @Test
    void anAttackBeforeOrAfterTheMealIsNone() {
        attack();
        eat();
        player.serverSelfFlags(++now, USING);
        assertFalse(player.hand().staleUse().take(), "attacked, then ate");
        player.serverSelfFlags(++now, 0); // eaten
        attack();
        assertFalse(player.hand().staleUse().take(), "ate, then attacked");
        eat();
        player.serverSelfFlags(++now, USING);
        assertFalse(player.hand().staleUse().take(), "the attack was before this meal");
    }

    @Test
    void aReleaseEndsTheUseForBothSides() {
        // The server's flag byte still says "using" until its next tick.
        eat();
        player.serverSelfFlags(++now, USING);
        player.clientDigging(++now, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        attack();
        assertFalse(player.hand().staleUse().take());
        eat();
        assertFalse(player.hand().staleUse().take(), "a new meal in the same tick");
        attack();
        assertTrue(player.hand().staleUse().take());
    }
}
