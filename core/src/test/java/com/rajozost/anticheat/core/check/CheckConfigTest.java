package com.rajozost.anticheat.core.check;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CheckConfigTest {

    @Test
    void everyCheckHasUniqueIdDescriptionAndDefaultSettings() {
        Set<String> ids = new HashSet<>();
        CheckConfig defaults = CheckConfig.defaults();
        for (CheckType type : CheckType.values()) {
            String id = type.id();
            assertTrue(ids.add(id.toLowerCase(Locale.ROOT)), id);
            assertTrue(id.startsWith(type.family()), id);
            assertFalse(type.description().trim().isEmpty(), id);
            assertSame(type, CheckType.byId(id));
            assertSame(type, CheckType.byId(id.toLowerCase(Locale.ROOT)));
            assertSame(CheckConfig.defaultSettings(type), defaults.get(type));
        }
        assertNull(CheckType.byId(null));
        assertNull(CheckType.byId(""));
        assertNull(CheckType.byId("nonexistent-check"));
    }

    @Test
    void withReplacesOnlyTheSelectedCheckAndPreservesPreviousSnapshot() {
        CheckConfig original = CheckConfig.defaults();
        CheckType selected = CheckType.REACH_A;
        CheckSettings previous = original.get(selected);
        CheckSettings changed = previous.withEnabled(!previous.enabled).withAlerts(!previous.alerts);
        CheckConfig next = original.with(selected, changed);
        assertSame(previous, original.get(selected));
        assertSame(changed, next.get(selected));
        assertEquals(previous.threshold, changed.threshold);
        assertEquals(previous.decay, changed.decay);
        assertEquals(previous.margin, changed.margin);
        for (CheckType type : CheckType.values()) {
            if (type != selected) {
                assertSame(original.get(type), next.get(type), type.id());
            }
        }
    }

    @Test
    void composedConfigRemainsASnapshotWhenInputArraysChange() {
        CheckType[] types = CheckType.values();
        CheckSettings[][] variants = new CheckSettings[2][types.length];
        byte[] steps = new byte[types.length];
        for (CheckType type : types) {
            int i = type.ordinal();
            variants[0][i] = CheckConfig.defaultSettings(type);
            variants[1][i] = variants[0][i].withAlerts(!variants[0][i].alerts);
            steps[i] = (byte) (i % 2);
        }
        CheckConfig snapshot = CheckConfig.composed(variants, steps);
        for (CheckType type : types) {
            int i = type.ordinal();
            CheckSettings expected = variants[steps[i]][i];
            variants[steps[i]][i] = null;
            steps[i] = (byte) (1 - steps[i]);
            assertSame(expected, snapshot.get(type), type.id());
        }
    }

    @Test
    void invalidSettingsAreRejectedAndZeroDecayMarginAllowed() {
        assertThrows(IllegalArgumentException.class, () -> new CheckSettings(true, true, 2, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new CheckSettings(true, true, 3, -0.01, 0));
        assertThrows(IllegalArgumentException.class, () -> new CheckSettings(true, true, 3, 0, -0.01));
        assertDoesNotThrow(() -> new CheckSettings(true, true, 2.01, 0, 0));
    }
}
