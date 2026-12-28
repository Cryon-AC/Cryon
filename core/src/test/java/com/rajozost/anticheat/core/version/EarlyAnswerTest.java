package com.rajozost.anticheat.core.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 1.21.2/1.21.3 answer a teleport with the position first and the confirmation after it. */
class EarlyAnswerTest {

    private final EarlyAnswer early = new EarlyAnswer();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "p");
    private final List<Long> ticks = new ArrayList<>();

    EarlyAnswerTest() {
        player.serverVersion(0L, Protocols.V1_21_2);
        player.clientVersion(0L, Protocols.V1_21_2);
        player.addTickListener((p, nanos) -> ticks.add(nanos));
        player.serverTeleport(0L, 1, 5.0D, 64.0D, 0.0D, 0.0D, 0.0D, 0.0D, 0.0F, 0.0F, 0);
    }

    private boolean held(int protocol, long nanos, boolean look, boolean onGround) {
        return early.offer(protocol, player.pendingTeleports(), nanos, true, 5.0D, 64.0D, 0.0D, look, 0.0F, 0.0F,
                onGround);
    }

    @Test
    void theAnswerWaitsForItsConfirmation() {
        assertTrue(held(Protocols.V1_21_2, 1L, true, false));
        assertTrue(early.held());
        early.confirmed(1, player);
        assertFalse(early.held());
        assertEquals(0, ticks.size());
        assertEquals(1, player.teleportAnswers());
        assertEquals(0, player.unansweredTeleports());
        assertFalse(held(Protocols.V1_21_2, 2L, true, false), "no teleport is on its way");
    }

    @Test
    void aTickThatOnlyLooksLikeOneIsPassedOnWithTheTimeItCame() {
        assertTrue(held(Protocols.V1_21_2, 1L, true, false));
        early.release(player);
        assertFalse(early.held());
        assertEquals(Arrays.asList(1L), ticks);
        assertEquals(1, player.pendingTeleports());
    }

    @Test
    void whatIsNoAnswerIsNotHeld() {
        assertFalse(held(Protocols.V1_21_2, 1L, true, true));
        assertFalse(held(Protocols.V1_21_2, 1L, false, false));
        assertFalse(held(Protocols.V1_21_4, 1L, true, false));
        assertFalse(held(Protocols.V1_21, 1L, true, false));
    }
}
