package com.rajozost.anticheat.core.check.noslow;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link SureUse} for a client whose release a proxy names after the join. */
class SureUseTest {

    private final PlayerContext player = new PlayerContext(new UUID(0, 7), "tester");
    private final SureUse use = new SureUse(0);

    /** A 1.9+ client behind a proxy whose ViaVersion gives it no shield walks on after a click with a sword. */
    @Test
    void aSwordClickBeforeTheReleaseWasNamedProvesNoBlockAfterIt() {
        use.start(player, ConnectionEvents.USE_BLOCK);
        assertTrue(use.surely(player, 1));
        player.clientVersion(0, Protocols.V1_9);
        assertFalse(use.surely(player, 1));
        // Nor does the next click: whether the sword blocks is not known behind a proxy.
        use.start(player, ConnectionEvents.USE_BLOCK);
        assertFalse(use.surely(player, 1));
    }

    @Test
    void aBowIsDrawnOnEveryRelease() {
        use.start(player, ConnectionEvents.USE_BOW);
        player.clientVersion(0, Protocols.V1_9);
        assertTrue(use.surely(player, 1));
    }

    @Test
    void aClientThatIsNamedBeforeItBlocksKeepsItsUse() {
        player.clientVersion(0, Protocols.V1_7_6);
        use.start(player, ConnectionEvents.USE_BLOCK);
        assertTrue(use.surely(player, 1));
    }
}
