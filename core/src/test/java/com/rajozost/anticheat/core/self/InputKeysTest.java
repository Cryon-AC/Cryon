package com.rajozost.anticheat.core.self;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.ViaSettings;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InputKeysTest {

    @Test
    void impulsesFollowKeyboardInput() {
        assertEquals(0, InputKeys.forward(0));
        assertEquals(1, InputKeys.forward(InputKeys.FORWARD));
        assertEquals(-1, InputKeys.forward(InputKeys.BACKWARD));
        assertEquals(0, InputKeys.forward(InputKeys.FORWARD | InputKeys.BACKWARD));
        assertEquals(1, InputKeys.strafe(InputKeys.LEFT | InputKeys.JUMP));
        assertEquals(-1, InputKeys.strafe(InputKeys.RIGHT | InputKeys.SPRINT));
        assertEquals(0, InputKeys.strafe(InputKeys.LEFT | InputKeys.RIGHT));
        assertEquals("none", InputKeys.names(0));
        assertEquals("forward+jump+sprint", InputKeys.names(InputKeys.FORWARD | InputKeys.JUMP | InputKeys.SPRINT));
        assertEquals(0x7F, InputKeys.FORWARD | InputKeys.BACKWARD | InputKeys.LEFT | InputKeys.RIGHT | InputKeys.JUMP
                | InputKeys.SHIFT | InputKeys.SPRINT);
    }

    @Test
    void contextHoldsTheLastKeysAndCountsOnlyPackets() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        assertFalse(ctx.inputReported());
        assertEquals(0, ctx.inputKeys());

        ctx.clientInput(1L, InputKeys.STATE);
        assertTrue(ctx.inputReported());
        assertEquals(0, ctx.inputKeys());
        assertEquals(0, ctx.inputPackets());

        ctx.clientInput(2L, InputKeys.FORWARD | InputKeys.SPRINT);
        assertEquals(InputKeys.FORWARD | InputKeys.SPRINT, ctx.inputKeys());
        assertEquals(1, ctx.inputPackets());

        // A byte with the unused high bit: the keys keep their bits, the packet still counts.
        ctx.clientInput(3L, 0x80 | InputKeys.JUMP);
        assertEquals(InputKeys.JUMP, ctx.inputKeys());
        assertEquals(2, ctx.inputPackets());

        // A trace's start: the keys held then, no packet.
        ctx.clientInput(4L, InputKeys.STATE | InputKeys.LEFT);
        assertEquals(InputKeys.LEFT, ctx.inputKeys());
        assertEquals(2, ctx.inputPackets());
    }

    @Test
    void viaSettingsDefaultUntilReported() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        assertFalse(ctx.viaSettingsReported());
        assertEquals(ViaSettings.DEFAULTS, ctx.viaSettings());
        ctx.clientViaSettings(1L, ViaSettings.DEFAULTS & ~ViaSettings.HITBOX_MARGIN | ViaSettings.CHANGE_1_9_HITBOX);
        assertTrue(ctx.viaSettingsReported());
        assertEquals(0, ctx.viaSettings() & ViaSettings.HITBOX_MARGIN);
        assertEquals("use-1_8-hitbox-margin=false, change-1_9-hitbox=true",
                ViaSettings.differences(ctx.viaSettings()));
        assertEquals("defaults", ViaSettings.differences(ViaSettings.DEFAULTS));
        assertEquals(15, ViaSettings.count());
        assertEquals(ViaSettings.ALL, (1 << ViaSettings.count()) - 1);
    }
}
