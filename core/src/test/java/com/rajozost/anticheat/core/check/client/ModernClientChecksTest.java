package com.rajozost.anticheat.core.check.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What a client on a modern server says of itself. */
class ModernClientChecksTest {

    private static final String VIEW = "de_de";

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private ClientChecks checks;

    private void join(int protocol, boolean joined) {
        checks = ClientChecks.onModernServer(CheckConfig::defaults, () -> ClientRules.DEFAULTS, raised::add, protocol,
                joined);
    }

    private void brand(String brand) {
        byte[] text = brand.getBytes(StandardCharsets.UTF_8);
        byte[] data = new byte[text.length + 1];
        data[0] = (byte) text.length;
        System.arraycopy(text, 0, data, 1, text.length);
        checks.onPluginMessage(ctx, ClientChecks.BRAND, data);
    }

    private void registers(String... channels) {
        checks.onPluginMessage(ctx, "REGISTER", String.join("\0", channels).getBytes(StandardCharsets.UTF_8));
    }

    private void plays() {
        for (int i = 0; i < 2 * ClientChecks.SETTLE_TICKS + 5; i++) {
            checks.onClientTick(ctx, i * 50_000_000L);
        }
    }

    private void expect(CheckType... types) {
        List<CheckType> got = new ArrayList<>();
        raised.forEach(v -> got.add(v.check));
        assertEquals(java.util.Arrays.asList(types), got, () -> raised.toString());
    }

    @Test
    void whatVanillaAndTheModLoadersSayIsFine() {
        String[][] clients = {{"vanilla"}, {"fabric", "c:version", "c:register", "fabric:registry/sync"},
                {"neoforge", "neoforge:network", "c:version"}, {"forge", "forge:handshake"},
                {"lunarclient:v2.18.0-2450"}, {"vanilla", "bungeecord:main", "xaeroworldmap:main"}};
        for (String[] client : clients) {
            join(Protocols.V1_21_11, true);
            brand(client[0]);
            checks.onSettings(ctx, VIEW, 64, 0x7F); // a view that a mod draws
            registers(java.util.Arrays.copyOfRange(client, 1, client.length));
            plays();
        }
        expect();
        assertFalse(checks.takeForgeProbe());
    }

    @Test
    void anOlderClientsVersionIsNoNews() {
        join(Protocols.V1_12, true); // through ViaBackwards: it says it in its own time
        plays();
        expect();
    }

    @Test
    void aSessionThatBeganLateHeardNothing() {
        join(Protocols.V1_21_11, false);
        plays();
        expect();
    }

    @Test
    void aForbiddenBrandOrChannelIsReported() {
        join(Protocols.V1_21_11, true);
        brand("LiquidBounce");
        checks.onSettings(ctx, VIEW, 12, 0x7F);
        registers("wdl:init");
        plays();
        assertTrue(raised.stream().anyMatch(v -> v.check == CheckType.CLIENT_A));
        assertTrue(raised.stream().anyMatch(v -> v.check == CheckType.CLIENT_C));
    }

    @Test
    void aBorrowedVanillaBrandIsReportedOnce() {
        join(Protocols.V1_21_11, true);
        brand("vanilla");
        checks.onSettings(ctx, VIEW, 12, 0x7F);
        registers("fabric-screen-handler-api-v1:open_screen", "fabric:attachment_sync_v1");
        plays();
        expect(CheckType.CLIENT_D);
        assertTrue(raised.get(0).detail.contains("fabric-screen-handler-api-v1"), raised.get(0).detail);
    }

    @Test
    void aClientThatSaysNothingIsReported() {
        join(Protocols.V1_21_11, true);
        plays();
        expect(CheckType.CLIENT_D, CheckType.CLIENT_G);
    }

    @Test
    void aSkinPartThatNoReleaseHasIsReported() {
        join(Protocols.V1_21_11, true);
        brand("fabric");
        checks.onSettings(ctx, VIEW, 12, 0xFF);
        plays();
        expect(CheckType.CLIENT_G);
    }

    /** What a 26.4.1 client sends: each mod with one property. */
    private void lists(String... mods) {
        StringBuilder data = new StringBuilder().append((char) mods.length);
        for (String mod : mods) {
            data.append((char) mod.length()).append(mod).append("\1\7version\0031.0");
        }
        checks.onPluginMessage(ctx, "minecraft:mod_list", data.toString().getBytes(StandardCharsets.US_ASCII));
    }

    @Test
    void theModListOfA2641ClientIsRead() {
        join(Protocols.V26_4, false);
        brand("vanilla");
        lists();
        expect();
        join(Protocols.V26_4, false);
        brand("fabric");
        lists("fabric:sodium", "fabric:lithium");
        expect();
        assertTrue(checks.summary().contains("2 mods"), checks.summary());
        join(Protocols.V26_4, false);
        brand("fabric");
        lists("fabric:sodium", "fabric:meteor-client");
        assertEquals(CheckType.CLIENT_B, raised.get(0).check);
        raised.clear();
        join(Protocols.V26_4, false);
        brand("vanilla");
        lists("fabric:sodium");
        expect(CheckType.CLIENT_D);
        raised.clear();
        join(Protocols.V26_4, false);
        checks.onPluginMessage(ctx, "minecraft:mod_list", new byte[] {5, 1});
        expect(CheckType.CLIENT_D);
    }
}
