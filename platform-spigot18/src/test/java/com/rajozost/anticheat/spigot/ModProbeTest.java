package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** ClientJ's question on the wire: one bundle with an anvil in it, and answers that never reach the server. */
class ModProbeTest {

    private static final Pattern MARK = Pattern.compile("text(?:\\x00\\x08|\":\")([a-z]{8})");

    private final List<Integer> ids = new ArrayList<>();
    private String mark;
    private int window;
    private int menu;

    @AfterEach
    void otherTestsHaveTheirOwnServer() {
        PacketEventsForTests.install();
    }

    /** {@code menu}: {@code MenuType.ANVIL} of that release. */
    @ParameterizedTest
    @CsvSource({"763, 7", "765, 8", "766, 8", "774, 8", "778, 9"})
    void theQuestionIsOneBundleAndItsAnswerStaysHere(int protocol, int anvil) {
        ModernWire wire = new ModernWire(protocol, protocol, 1, violation -> { });
        wire.channel.outboundMessages().clear();
        long now = System.nanoTime();
        for (int tick = 0; tick < 40 && mark == null; tick++) {
            float yaw = tick;
            now += 50_000_000L;
            wire.receive(PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION, now, b -> {
                b.writeDouble(0.5D);
                b.writeDouble(64.0D);
                b.writeDouble(0.5D);
                b.writeFloat(yaw);
                b.writeFloat(0.0F);
                b.writeByte(1);
            });
            if (Protocols.sendsTickEnd(protocol)) {
                wire.receive(PacketType.Play.Client.CLIENT_TICK_END, now, b -> { });
            }
            read(wire);
        }
        List<Integer> expected = new ArrayList<>();
        for (PacketTypeCommon type : Arrays.asList(PacketType.Play.Server.BUNDLE, PacketType.Play.Server.OPEN_WINDOW,
                PacketType.Play.Server.SET_SLOT, PacketType.Play.Server.CLOSE_WINDOW, PacketType.Play.Server.BUNDLE)) {
            expected.add(type.getId(wire.serverVersion.toClientVersion()));
        }
        assertEquals(expected, ids);
        assertEquals(119, window);
        assertEquals(anvil, menu);
        assertFalse(named(wire, now, "Excalibur"), "the player's own");
        assertTrue(named(wire, now, mark));
        String summary = wire.session.check(ClientChecks.class).summary();
        assertTrue(summary.contains("forbidden mods: none"), summary);
    }

    private static boolean named(ModernWire wire, long now, String name) {
        return wire.receive(PacketType.Play.Client.NAME_ITEM, now, b -> {
            ByteBufHelper.writeVarInt(b, name.length());
            b.writeBytes(name.getBytes(StandardCharsets.UTF_8));
        }).isCancelled();
    }

    private void read(ModernWire wire) {
        for (ByteBuf packet; (packet = wire.channel.readOutbound()) != null; ) {
            int id = ByteBufHelper.readVarInt(packet);
            ids.add(id);
            if (id == PacketType.Play.Server.OPEN_WINDOW.getId(wire.serverVersion.toClientVersion())) {
                window = ByteBufHelper.readVarInt(packet);
                menu = ByteBufHelper.readVarInt(packet);
            }
            Matcher m = MARK.matcher(packet.toString(StandardCharsets.ISO_8859_1));
            if (m.find()) {
                mark = m.group(1);
            }
        }
    }
}
