package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBundle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCloseWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.version.Protocols;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.kyori.adventure.text.TextComponent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** ClientJ's question on the wire: one bundle with an anvil in it, and answers that never reach the server. */
class ModProbeTest {

    private static final Pattern MARK = Pattern.compile("\"text\":\"([a-z]{8}(\\d+\\|)?)\"");

    private final List<PacketWrapper<?>> sent = new ArrayList<>();

    @AfterEach
    void otherTestsHaveTheirOwnServer() {
        ModernWire.Api.silent = packet -> { };
        PacketEventsForTests.install();
    }

    /** {@code menu}: {@code MenuType.ANVIL} of that release. */
    @ParameterizedTest
    @CsvSource({"763, 7", "765, 8", "766, 8", "774, 8", "778, 9"})
    void theQuestionIsOneBundleAndItsAnswerStaysHere(int protocol, int anvil) {
        ModernWire wire = new ModernWire(protocol, protocol, 1, violation -> { });
        ModernWire.Api.silent = sent::add;
        long now = System.nanoTime();
        for (int tick = 0; tick < 40 && sent.isEmpty(); tick++) {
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
        }
        assertEquals(Arrays.asList(WrapperPlayServerBundle.class, WrapperPlayServerOpenWindow.class,
                WrapperPlayServerSetSlot.class, WrapperPlayServerCloseWindow.class),
                sent.stream().map(Object::getClass).distinct().collect(Collectors.toList()));
        assertEquals(WrapperPlayServerBundle.class, sent.get(sent.size() - 1).getClass());
        assertEquals(anvil, ((WrapperPlayServerOpenWindow) sent.get(1)).getType());
        assertFalse(named(wire, now, "Excalibur"), "the player's own");
        for (PacketWrapper<?> packet : sent) {
            if (packet instanceof WrapperPlayServerSetSlot) {
                assertTrue(named(wire, now, mark(((WrapperPlayServerSetSlot) packet).getItem(), protocol)));
            }
        }
        String summary = wire.session.check(ClientChecks.class).summary();
        assertTrue(summary.contains("forbidden mods: none"), summary);
    }

    /** What the item's name begins with. */
    private static String mark(ItemStack item, int protocol) {
        if (protocol >= Protocols.V1_20_5) {
            return ((TextComponent) item.getComponentOr(ComponentTypes.CUSTOM_NAME, null)).content();
        }
        Matcher m = MARK.matcher(item.getNBT().getCompoundTagOrNull("display").getStringTagValueOrNull("Name"));
        assertTrue(m.find());
        return m.group(1);
    }

    private static boolean named(ModernWire wire, long now, String name) {
        return wire.receive(PacketType.Play.Client.NAME_ITEM, now, b -> {
            ByteBufHelper.writeVarInt(b, name.length());
            b.writeBytes(name.getBytes(StandardCharsets.UTF_8));
        }).isCancelled();
    }
}
