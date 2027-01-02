package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.refill.ModernRefillChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.logging.Logger;

/** A modern server behind a proxy with ViaVersion on it: every client joins as one of the server's own release. */
class ProxyNamedReleaseTest {

    private static final int SERVER = Protocols.V1_21_4;
    private static final long TICK = 50_000_000L;

    private final ClientVersions versions = new ClientVersions(Logger.getAnonymousLogger(), null, null, true, false);
    private long now = System.nanoTime();

    private ModernWire join() {
        return join(SERVER);
    }

    private ModernWire join(int server) {
        return new ModernWire(server, server, 1, violation -> { }, versions);
    }

    /** What ViaVersion on Velocity sends, or a client that writes the same. */
    private static byte[] details(int protocol) {
        return ("{\"version\":" + protocol + ",\"versionName\":\"" + Protocols.name(protocol) + "\"}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static void name(ModernWire wire, int protocol) {
        wire.receive(PacketType.Play.Client.PLUGIN_MESSAGE, System.nanoTime(), out -> {
            byte[] channel = ClientVersions.VIA_DETAILS.getBytes(StandardCharsets.UTF_8);
            ByteBufHelper.writeVarInt(out, channel.length);
            out.writeBytes(channel);
            out.writeBytes(details(protocol));
        });
    }

    private void ticks(ModernWire wire, long nanos) {
        for (long end = now + nanos; now < end; now += TICK) {
            double x = (now / TICK & 1L) * 0.1D; // before 1.21.2 a client that stands still sends nothing
            wire.receive(PacketType.Play.Client.PLAYER_POSITION, now, out -> {
                out.writeDouble(x);
                out.writeDouble(64.0D);
                out.writeDouble(0.0D);
                out.writeByte(1);
            });
            wire.receive(PacketType.Play.Client.CLIENT_TICK_END, now, out -> { });
        }
    }

    private static boolean admits(ModernWire wire) {
        return wire.session.admit(new Violation(CheckType.REACH_A, UUID.randomUUID(), "p", 1, false, 1.0D, 0.1D, "x",
                -1L));
    }

    @Test
    void anOlderReleaseIsJudgedByItsOwnChecksOnceNothingIsLeftOfTheOthers() {
        ModernWire wire = join();
        assertFalse(admits(wire), "not before the proxy has had its time");
        wire.receive(PacketType.Play.Client.PLAYER_INPUT, now, out -> out.writeByte(1));
        ticks(wire, 5 * TICK);
        assertTrue(wire.session.context().keys().inputReported() && wire.session.context().ends().read());
        name(wire, Protocols.V1_20_3);
        assertFalse(wire.session.context().keys().inputReported() || wire.session.context().ends().read(),
                "ViaBackwards makes both up for it");
        assertEquals(Protocols.V1_20_3, wire.session.protocol());
        assertEquals(Protocols.name(Protocols.V1_20_3), wire.session.versionName());
        assertNull(wire.session.check(InventoryWalkChecks.class), "the keys it judges by are a 1.21.2+ client's");
        assertNotNull(wire.session.check(AutoClickerChecks.class));
        assertFalse(wire.session.versionPending());
        assertFalse(admits(wire));
        name(wire, SERVER);
        assertEquals(Protocols.V1_20_3, wire.session.protocol(), "named once");

        now = System.nanoTime();
        wire.session.sink().serverTransaction(now, 0, (short) -1, false);
        ticks(wire, 2 * VersionHold.STALE_NANOS);
        assertFalse(admits(wire), "what was sent before it was named may be under way");
        wire.session.sink().clientTransaction(now, 0, (short) -1, true);
        ticks(wire, TICK);
        assertTrue(admits(wire));
    }

    /** The session begins with the join event: after JOIN_GAME, which is what the proxy waits for. */
    @Test
    void whatTheProxySaysBeforeTheSessionCounts() {
        ModernWire wire = join();
        versions.beforeSession(wire.session.user(), details(Protocols.V1_20_3));
        ticks(wire, TICK);
        assertEquals(Protocols.V1_20_3, wire.session.protocol());
        assertFalse(wire.session.context().ends().read());
    }

    /** ViaBackwards tells a 1.21.6+ server on a timer when such a client sneaks: its eye may be at either height. */
    @Test
    void whenItSneaksIsNotSureWhereTheProxyTellsItLate() {
        ModernWire late = join(Protocols.V1_21_11);
        assertFalse(late.session.context().self().eyeHeightUncertain());
        name(late, Protocols.V1_21);
        assertTrue(late.session.context().self().eyeHeightUncertain());
        for (int i = 0; i < 40; i++) {
            ticks(late, TICK);
            int shift = i % 2 << 5;
            short ping = (short) -(i + 1);
            late.session.sink().serverTransaction(now - TICK, 0, ping, false);
            late.receive(PacketType.Play.Client.PLAYER_INPUT, now - TICK / 2, out -> out.writeByte(shift));
            late.session.sink().clientTransaction(now - TICK / 2, 0, ping, true);
            assertEquals(shift != 0, late.session.context().self().sneaking());
        }
        assertEquals(0L, late.session.check(BadPacketsChecks.class).failures(CheckType.BADPACKETS_K),
                "what the timer sends is no packet of its tick");

        ModernWire told = join();
        name(told, Protocols.V1_21);
        assertFalse(told.session.context().self().eyeHeightUncertain());
    }

    /** An older client would show what the look-alike really is. */
    @Test
    void noLookAlikesBeforeItIsKnownToShowThemRight() {
        ModernWire wire = join();
        wire.engine.copyable = new int[41];
        wire.engine.copyable[3] = 64;
        wire.engine.mainHand = 426;
        wire.session.setHeldSlot(0);
        CrystalBait bait = wire.session.check(CrystalBait.class);
        ItemStack crystals = ItemStack.builder().type(ItemTypes.END_CRYSTAL).amount(64).build();
        assertNull(wire.rewritten(new WrapperPlayServerSetSlot(0, 7, CrystalBait.HOTBAR_SLOT + 3, crystals), now));
        assertFalse(bait.deal(false));
        name(wire, SERVER);
        assertTrue(bait.deal(false));

        ModernWire older = join();
        name(older, Protocols.V1_21);
        assertNull(older.session.check(CrystalBait.class));
        assertNull(older.session.check(TotemBait.class));
    }

    @Test
    void theServersOwnReleaseIsJudgedAsItWasFromTheStart() {
        ModernWire wire = join();
        ticks(wire, 5 * TICK);
        name(wire, SERVER);
        assertNotNull(wire.session.check(ModernRefillChecks.class));
        assertTrue(admits(wire));
    }

    /** ViaVersion gives 26.4.1 (779) a number of its own; PacketEvents calls such a server 26.4. */
    @Test
    void aPatchThatPlaysAlikeIsTheServersOwnRelease() {
        ModernWire wire = join(Protocols.V26_4);
        ticks(wire, 5 * TICK);
        name(wire, 779);
        assertEquals(Protocols.V26_4, wire.session.protocol());
        assertNotNull(wire.session.check(ModernRefillChecks.class));
        assertTrue(admits(wire));
    }

    /** Without ViaVersion on the proxy nobody is named, and what a client says of itself is its own word. */
    @Test
    void aProxyThatNamesNobodyNamesNoOtherReleaseForOne() {
        ModernWire honest = join();
        ticks(honest, ClientVersions.PENDING_NANOS + 3 * TICK);
        assertTrue(admits(honest));
        assertEquals(SERVER, honest.session.protocol());

        ModernWire posing = join();
        ticks(posing, 5 * TICK);
        name(posing, Protocols.V1_20_3);
        name(posing, Protocols.V1_20_3);
        assertEquals(SERVER, posing.session.protocol());
        assertNotNull(posing.session.check(CombatChecks.class));
        assertTrue(admits(posing));
    }
}
