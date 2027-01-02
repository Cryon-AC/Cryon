package com.rajozost.anticheat.spigot.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import org.junit.jupiter.api.Test;

class PresetTest {

    @Test
    void normalIsTheReleaseAndTheOthersAreOnTheirSideOfIt() {
        for (CheckType type : CheckType.values()) {
            CheckSettings release = CheckConfig.defaultSettings(type);
            CheckSettings normal = Preset.DEFAULT.apply(type, release);
            assertEquals(release.threshold, normal.threshold, 0.0D, type.id());
            assertEquals(release.decay, normal.decay, 0.0D, type.id());
            assertEquals(Preset.DEFAULT, Preset.of(type, release), type.id());
            double strict = Preset.STRICT.apply(type, release).threshold;
            double mild = Preset.RELAXED.apply(type, release).threshold;
            assertTrue(strict <= release.threshold && strict >= ClaudeConfig.settings(type).threshold, type.id());
            assertTrue(mild > release.threshold, type.id());
            assertTrue(Preset.LENIENT.apply(type, release).threshold > mild, type.id());
        }
    }

    @Test
    void shiftClickReachesEveryPresetOfEveryRule() {
        for (CheckType type : CheckType.values()) {
            CheckSettings s = CheckConfig.defaultSettings(type);
            for (Preset expected : new Preset[] {Preset.RELAXED, Preset.LENIENT, Preset.STRICT}) {
                Preset next = Preset.next(type, s);
                assertEquals(expected, next, type.id());
                s = next.apply(type, s);
            }
        }
    }
}
