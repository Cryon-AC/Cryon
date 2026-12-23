package com.rajozost.anticheat.core.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** A check another plugin turns off for one player: all of its rules, nothing else, and only as long as asked. */
class ExemptionsTest {

    private CheckConfig server = CheckConfig.defaults();
    private long now = Long.MAX_VALUE - 50L; // System.nanoTime may wrap around
    private final Exemptions exemptions = new Exemptions(() -> server, () -> now);

    private void expect(Check... off) {
        for (Check check : Check.values()) {
            boolean exempt = java.util.Arrays.asList(off).contains(check);
            for (CheckType rule : check.rules()) {
                assertEquals(exempt, exemptions.covers(rule), rule.id());
                assertEquals(!exempt && server.get(rule).enabled, exemptions.config().get(rule).enabled, rule.id());
            }
        }
    }

    @Test
    void withoutAnExemptionThePlayerHasTheServersOwnSettings() {
        assertSame(server, exemptions.config());
        expect();
    }

    @Test
    void anExemptionTurnsOneCheckOffUntilItEnds() {
        exemptions.exempt(Check.MOVEMENT, 100L);
        expect(Check.MOVEMENT);
        now += 99L;
        expect(Check.MOVEMENT);
        now += 1L;
        assertSame(server, exemptions.config());
        expect();
    }

    @Test
    void exemptionsOfTwoChecksEndOnTheirOwn() {
        exemptions.exempt(Check.MOVEMENT, 100L);
        exemptions.exempt(Check.REACH, 200L);
        expect(Check.MOVEMENT, Check.REACH);
        now += 100L;
        expect(Check.REACH);
        now += 100L;
        expect();
    }

    @Test
    void aShorterExemptionNeverCutsALongerOneOff() {
        exemptions.exempt(Check.MOVEMENT, 100L);
        exemptions.exempt(Check.MOVEMENT, 10L);
        now += 50L;
        expect(Check.MOVEMENT);
        exemptions.exempt(Check.MOVEMENT, 100L);
        now += 99L;
        expect(Check.MOVEMENT);
        now += 1L;
        expect();
    }

    @Test
    void aConfigReloadDuringAnExemptionIsTakenOver() {
        exemptions.exempt(Check.MOVEMENT, 100L);
        CheckSettings reach = new CheckSettings(true, false, 9.0D, 0.5D, 0.25D);
        server = server.with(CheckType.REACH_A, reach);
        assertSame(reach, exemptions.config().get(CheckType.REACH_A));
        expect(Check.MOVEMENT);
        assertSame(exemptions.config(), exemptions.config());
        assertTrue(server.get(CheckType.PREDICTION_A).enabled);
        now += 100L;
        assertSame(server, exemptions.config());
        assertFalse(exemptions.covers(CheckType.PREDICTION_A));
    }
}
