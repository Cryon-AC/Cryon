package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.punish.BanRules;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClaudeConfigTest {

    @Test
    void neverLooserThanTheDefaults() {
        for (CheckType t : CheckType.values()) {
            CheckSettings d = CheckConfig.defaultSettings(t);
            CheckSettings c = ClaudeConfig.settings(t);
            assertTrue(c.threshold <= d.threshold, t.id());
            assertTrue(c.decay <= d.decay, t.id());
            assertEquals(d.margin, c.margin, t.id() + " margin");
            assertEquals(d.alerts, c.alerts, t.id() + " alerts");
            assertEquals(BanRules.defaultBanVl(t) == 0, ClaudeConfig.banVl(t) == 0, t.id() + " ban-vl");
        }
    }

    @Test
    void reachConfirmsOnTwoHitsAndRemembersLong() {
        CheckSettings s = ClaudeConfig.settings(CheckType.REACH_A);
        assertEquals(0.0D, s.margin, "reach limit stays exactly 3.0");
        assertEquals(2.01D, s.threshold);
        assertEquals(0.01D, s.decay);
        assertEquals(10, ClaudeConfig.banVl(CheckType.REACH_A));
        assertEquals(BanRules.Mode.ADVANCED, ClaudeConfig.banRules().mode);
    }
}
