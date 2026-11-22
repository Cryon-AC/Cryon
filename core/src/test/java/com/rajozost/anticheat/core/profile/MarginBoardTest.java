package com.rajozost.anticheat.core.profile;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarginBoardTest {

    @Test
    void keepsTheHighestValueAndWho() {
        MarginBoard b = new MarginBoard();
        b.define("reach.ray", "ReachA", "blocks", 3.0D);
        b.offer("reach.ray", 2.91D, "Alice", 10L);
        b.offer("reach.ray", 2.97D, "Bob", 20L);
        b.offer("reach.ray", 2.95D, "Carl", 30L);
        b.offer("reach.ray", Double.NaN, "Dan", 40L);
        b.offer("reach.ray", -1.0D, "Eve", 50L);
        b.offer("unknown", 9.0D, "Eve", 50L);
        b.counted("reach.ray");
        b.counted("reach.ray");
        MarginBoard.Entry e = b.entries().get(0);
        assertEquals(2.97D, e.value, 0.0D);
        assertEquals("Bob", e.player);
        assertEquals(20L, e.millis);
        assertEquals(2L, e.players);
        assertEquals(0.99D, e.share(), 1e-9);
        assertEquals(1, b.entries().size());
    }

    @Test
    void savesAndLoadsAcrossRestarts() {
        MarginBoard b = new MarginBoard();
        b.define("reach.ray", "ReachA", "blocks", 3.0D);
        b.define("cps", "AutoClickerA", "cps", 22.0D);
        b.define("never", "FlyA", "blocks", Double.NaN);
        b.offer("reach.ray", 2.97D, "Bob", 20L);
        b.offer("cps", 14.5D, "Name;With;Semis", 30L);
        b.counted("cps");
        String text = b.save();

        MarginBoard c = new MarginBoard();
        c.define("reach.ray", "ReachA", "blocks", 3.0D);
        c.define("cps", "AutoClickerA", "cps", 22.0D);
        c.define("never", "FlyA", "blocks", Double.NaN);
        c.load(text + "broken\nreach.ray=x;1;2;Z\ngone=1;2;3;Q\n");
        List<MarginBoard.Entry> es = c.entries();
        assertTrue(Double.isNaN(es.get(0).value), "a broken line drops its value");
        assertEquals(14.5D, es.get(1).value, 0.0D);
        assertEquals("Name;With;Semis", es.get(1).player);
        assertEquals(1L, es.get(1).players);
        assertTrue(Double.isNaN(es.get(2).value));
        assertTrue(Double.isNaN(es.get(2).share()));
    }

    @Test
    void redefiningKeepsTheValueAndResetClears() {
        MarginBoard b = new MarginBoard();
        b.define("fly", "FlyA", "blocks", 0.01D);
        b.offer("fly", 0.004D, "A", 1L);
        b.define("fly", "FlyA", "blocks", 0.02D);
        assertEquals(0.004D, b.entries().get(0).value, 0.0D);
        assertEquals(0.02D, b.entries().get(0).limit, 0.0D);
        b.reset();
        assertTrue(Double.isNaN(b.entries().get(0).value));
    }
}
