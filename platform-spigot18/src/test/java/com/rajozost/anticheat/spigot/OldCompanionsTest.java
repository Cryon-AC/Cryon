package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class OldCompanionsTest {

    @Test
    void anOldProtocolLibIsNamedWithWhatToInstall() {
        String said = OldCompanions.refusal("4.8.0", null);
        assertTrue(said.contains("ProtocolLib 4.8.0") && said.contains("ProtocolLib 5.2.0") && said.contains("restart"),
                said);
        assertTrue(OldCompanions.refusal("4.7.1-SNAPSHOT-b500", "5.13.1").contains("ProtocolLib 4.7.1"));
    }

    @Test
    void newOnesAndNoneAreLeftAlone() {
        assertNull(OldCompanions.refusal(null, null));
        assertNull(OldCompanions.refusal("5.0.0", "4.5.0"));
        assertNull(OldCompanions.refusal("5.2.0-SNAPSHOT-679", "5.13.1"));
        assertNull(OldCompanions.refusal("dev", "5.13.3-SNAPSHOT"));
    }

    @Test
    void anOldViaVersionIsNamed() {
        assertTrue(OldCompanions.refusal(null, "4.4.2").contains("ViaVersion 4.4.2"));
        assertTrue(OldCompanions.refusal("5.2.0", "3.2.1").contains("ViaVersion 3.2.1"));
    }
}
