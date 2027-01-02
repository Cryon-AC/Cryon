package com.rajozost.anticheat.core.shield;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DrawnScoresTest {

    private static final int SIDEBAR = 1;

    private final DrawnScores scores = new DrawnScores();

    @Test
    void theLineBelowANameIsVanillas() {
        assertNull(scores.line("Other"));
        scores.created("hp", "\u00a7c\u2764");
        scores.score("hp", "Other", 13, true);
        scores.displayed(DrawnScores.BELOW_NAME, "hp");
        assertEquals("13 \u00a7c\u2764", scores.line("Other"));
        assertEquals("0 \u00a7c\u2764", scores.line("Nobody"), "the client makes a score up");
        scores.updated("hp", "HP");
        assertEquals("13 HP", scores.line("Other"));
        scores.displayed(DrawnScores.BELOW_NAME, "");
        assertNull(scores.line("Other"));
    }

    @Test
    void theTabListHasItsOwn() {
        scores.created("kills", "Kills");
        scores.displayed(DrawnScores.LIST, "kills");
        assertNull(scores.inList("Other"));
        scores.score("kills", "Other", 4, true);
        assertEquals(4, scores.inList("Other"));
        scores.scoreRemoved("", "Other");
        assertNull(scores.inList("Other"));
        scores.removed("kills");
        assertNull(scores.list());
        assertFalse(scores.any());
    }

    @Test
    void nothingIsKeptOfASidebar() {
        scores.created("side", "Side");
        scores.score("side", "Other", 4, true);
        scores.displayed(SIDEBAR, "side");
        assertFalse(scores.any());
        scores.displayed(DrawnScores.LIST, "side");
        assertTrue(scores.any());
        assertNull(scores.inList("Other"));
        scores.score("side", "Other", 5, true);
        assertEquals(5, scores.inList("Other"), "in both");
        scores.displayed(DrawnScores.LIST, "");
        scores.score("side", "Other", 6, true);
        scores.displayed(DrawnScores.LIST, "side");
        assertNull(scores.inList("Other"));
    }

    @Test
    void theScoresOfPlayersWhoAreAwayAreBounded() {
        scores.created("kills", "Kills");
        scores.displayed(DrawnScores.LIST, "kills");
        for (int i = 0; i < 5_000; i++) {
            scores.score("kills", "Away" + i, i, false);
        }
        assertEquals(3, scores.inList("Away3"));
        assertNull(scores.inList("Away4999"));
        scores.score("kills", "Here", 9, true);
        assertEquals(9, scores.inList("Here"));
        scores.left("Here");
        assertNull(scores.inList("Here"));
        scores.left("Away3");
        assertEquals(3, scores.inList("Away3"));
    }
}
