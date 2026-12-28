package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A packet the modern bridges fail to read is logged, and one from the server holds bans, as on 1.8.8. */
class ModernReadFailureTest {

    private final List<LogRecord> logged = new ArrayList<>();
    private ModernWire wire;

    @BeforeEach
    void connect() {
        PacketEventsForTests.install();
        wire = new ModernWire(Protocols.V1_21_11, Protocols.V1_21_11, 1, violation -> { });
        wire.log.setUseParentHandlers(false);
        wire.log.addHandler(new Handler() {
            @Override
            public void publish(LogRecord line) {
                logged.add(line);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
    }

    @Test
    void aBrokenServerPacketIsLoggedAndMarksTheSession() {
        wire.sendListed(PacketType.Play.Server.KEEP_ALIVE, empty -> { });
        assertLogged("Reading the server's KEEP_ALIVE failed");
        assertTrue(wire.session.missed.holdsBans(System.nanoTime()));
    }

    @Test
    void aBrokenClientPacketIsLoggedButHoldsNoBan() {
        wire.receiveListed(PacketType.Play.Client.KEEP_ALIVE, empty -> { });
        assertLogged("Reading a client's KEEP_ALIVE failed");
        assertFalse(wire.session.missed.holdsBans(System.nanoTime()), "a client could hold its own ban");
    }

    private void assertLogged(String line) {
        assertEquals(1, logged.size());
        assertEquals(line, logged.get(0).getMessage());
        assertNotNull(logged.get(0).getThrown());
    }
}
