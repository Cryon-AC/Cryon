package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove;
import com.rajozost.anticheat.core.version.Protocols;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** TriggerBotC's trap on the wire. */
class TriggerBaitTest {

    @AfterEach
    void nobodyListens() {
        ModernWire.Api.silent = packet -> { };
    }

    /** What the client is sent as the trap goes; {@code phase}: what the server has sent the client to. */
    private static List<Class<?>> goes(ConnectionState phase) throws ReflectiveOperationException {
        ModernWire wire = new ModernWire(Protocols.V1_21_11, Protocols.V1_21_11, 1, v -> { });
        TriggerBait bait = wire.session.triggerBait;
        set(CopyIdentity.class, null, "entityIds", (IntSupplier) () -> 7); // no server to ask
        set(TriggerBait.class, bait, "shown", new UnseenPlayer());
        set(TriggerBait.class, bait, "left", 1);
        List<Class<?>> sent = new ArrayList<>();
        ModernWire.Api.silent = packet -> sent.add(packet.getClass());
        wire.session.user().setEncoderState(phase);
        bait.begin(true);
        return sent;
    }

    private static void set(Class<?> of, Object in, String field, Object value) throws ReflectiveOperationException {
        Field f = of.getDeclaredField(field);
        f.setAccessible(true);
        f.set(in, value);
    }

    @Test
    void itLeavesTheListAndTheWorld() throws ReflectiveOperationException {
        assertEquals(Arrays.asList(WrapperPlayServerPlayerInfoRemove.class, WrapperPlayServerDestroyEntities.class),
                goes(ConnectionState.PLAY));
    }

    /** The configuration phase has no such packets, and a client that gets one there loses its connection. */
    @Test
    void aClientSentToConfigurationIsLeftAlone() throws ReflectiveOperationException {
        assertEquals(Collections.emptyList(), goes(ConnectionState.CONFIGURATION));
    }
}
