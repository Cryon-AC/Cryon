package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** The Jump Boost a client holds between its transaction answers ({@link ClientJumpBoost}). */
class ClientJumpBoostTest {

    private final ClientJumpBoost jump = new ClientJumpBoost();

    private void holds(long acked, int levels, int level, int alt) {
        jump.tick(acked);
        assertEquals(levels, jump.levels(), "levels at " + acked);
        assertEquals(level, jump.level(), "level at " + acked);
        if (levels <= 2) {
            assertEquals(alt, jump.alt(), "alt at " + acked);
        }
    }

    @Test
    void oneChangeIsEitherUntilTheNextTransactionIsAnswered() {
        jump.server(4, 2, 7);
        holds(6, 1, 0, 0);
        holds(7, 2, 0, 2);
        holds(8, 1, 2, 2);
    }

    /** A kit clears the effects (S1E) and gives its own a tick later, both within one round trip. */
    @Test
    void theLevelBetweenTwoChangesIsKept() {
        jump.server(0, 2, 1);
        holds(2, 1, 2, 2);
        jump.server(2, 0, 7);
        jump.server(2, 3, 8);
        holds(7, 2, 2, 0);
        holds(8, 2, 0, 3);
        holds(9, 1, 3, 3);
    }

    @Test
    void severalChangesInOneTickAreNotToldApart() {
        jump.server(0, 2, 5);
        jump.server(0, 3, 5);
        holds(5, 3, 0, 0);
        holds(6, 1, 3, 3);
        jump.server(6, 0, 7);
        jump.server(6, 3, 7);
        holds(7, 2, 3, 0);
        holds(8, 1, 3, 3);
    }

    @Test
    void aForgottenChangeIsNotKnownUntilAllAreAnswered() {
        for (int i = 1; i <= 12; i++) {
            jump.server(0, i, i);
        }
        holds(3, 3, 0, 0);
        holds(13, 1, 12, 12);
    }

    /** {@code PotionEffect.combine}: before 1.16 the stronger one stays, until it is removed. */
    @Test
    void aWeakerEffectDoesNotReplaceAStrongerOneBefore116() {
        jump.effect(0, 1, 1, 47);
        jump.effect(0, 0, 2, 47);
        holds(2, 1, 2, 2);
        holds(3, 1, 2, 2);
        jump.effect(3, -1, 4, 47);
        jump.effect(3, 0, 5, 47);
        holds(4, 2, 2, 0);
        holds(6, 1, 1, 1);
        jump.effect(6, 2, 7, 47);
        holds(8, 1, 3, 3);
    }

    @Test
    void aWeakerEffectReplacesAStrongerOneFrom116() {
        jump.effect(0, 1, 1, 735);
        jump.effect(0, 0, 2, 735);
        holds(2, 2, 2, 1);
        holds(3, 1, 1, 1);
    }

    @Test
    void theHighestIsABoundAlsoWhenChangesWereForgotten() {
        jump.server(0, 20, 1);
        for (int i = 2; i <= 12; i++) {
            jump.server(0, 1, i);
        }
        assertEquals(20, jump.highest(0));
        assertEquals(1, jump.highest(13));
    }
}
