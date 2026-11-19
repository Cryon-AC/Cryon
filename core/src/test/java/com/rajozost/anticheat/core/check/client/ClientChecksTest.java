package com.rajozost.anticheat.core.check.client;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ClientA-D on hand-written plugin messages of the 1.8.9 join. */
class ClientChecksTest {

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private ClientChecks checks = new ClientChecks(CheckConfig::defaults, () -> ClientRules.DEFAULTS, raised::add, true);

    private static byte[] string(String s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeString(out, s);
        return out.toByteArray();
    }

    private static void writeVarInt(ByteArrayOutputStream out, int v) {
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
    }

    private static void writeString(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, b.length);
        out.write(b, 0, b.length);
    }

    private static byte[] modList(String... idVersion) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(2);
        writeVarInt(out, idVersion.length / 2);
        for (String s : idVersion) {
            writeString(out, s);
        }
        return out.toByteArray();
    }

    private void brand(String b) {
        checks.onPluginMessage(ctx, "MC|Brand", string(b));
    }

    private void register(String channels) {
        checks.onPluginMessage(ctx, "REGISTER", channels.getBytes(StandardCharsets.UTF_8));
    }

    private void ticks(int n) {
        for (int i = 0; i < n; i++) {
            checks.onClientTick(ctx, i);
        }
    }

    private long count(CheckType type) {
        return raised.stream().filter(v -> v.check == type).count();
    }

    @Test
    void vanillaIsClean() {
        brand("vanilla");
        ticks(300);
        assertTrue(raised.isEmpty(), raised.toString());
        assertTrue(checks.summary().startsWith("Vanilla/OptiFine"), checks.summary());
        assertFalse(checks.takeForgeProbe());
    }

    @Test
    void forgeIsCleanAndProbedOnce() {
        register("FML|HS\0FML\0FML|MP\0FML\0FORGE");
        brand("fml,forge");
        assertTrue(checks.takeForgeProbe());
        assertFalse(checks.takeForgeProbe());
        checks.onPluginMessage(ctx, "FML|HS", new byte[]{1, 2});
        checks.onPluginMessage(ctx, "FML|HS", modList("mcp", "9.19", "FML", "8.0.99.99", "Forge", "11.15.1.2318",
                "OldAnimations", "1.0"));
        ticks(300);
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(4, checks.mods().size());
        assertTrue(checks.summary().startsWith("Forge"), checks.summary());
    }

    @Test
    void forbiddenModChannelAndBrand() {
        register("FML|HS\0WDL|INIT");
        brand("fml,forge");
        checks.onPluginMessage(ctx, "FML|HS", modList("mcp", "9.19", "XRayMod", "1.8.9"));
        checks.onPluginMessage(ctx, "WDL|INIT", new byte[0]);
        assertEquals(1, count(CheckType.CLIENT_B));
        assertEquals(1, count(CheckType.CLIENT_C));
        brand("Wurst 2.0");
        assertEquals(1, count(CheckType.CLIENT_D), "second brand");
        assertEquals(0, count(CheckType.CLIENT_A), "only the first brand is judged");
    }

    @Test
    void cheatBrand() {
        brand("LiquidBounce b73");
        assertEquals(1, count(CheckType.CLIENT_A));
        assertFalse(raised.get(0).confirmed, "evidence, never confirmed alone");
    }

    @Test
    void vanillaBrandWithForgeChannelsIsSpoofed() {
        register("FML|HS\0FML");
        brand("vanilla");
        assertEquals(1, count(CheckType.CLIENT_D));
    }

    @Test
    void forgeBrandWithoutForgeChannelsIsSpoofed() {
        brand("fml,forge");
        ticks(ClientChecks.SETTLE_TICKS);
        assertEquals(0, count(CheckType.CLIENT_D));
        ticks(2);
        assertEquals(1, count(CheckType.CLIENT_D));
    }

    @Test
    void otherSpellingOfVanillaAndColors() {
        brand("Vanilla");
        assertEquals(1, count(CheckType.CLIENT_D));
        checks = new ClientChecks(CheckConfig::defaults, () -> ClientRules.DEFAULTS, raised::add, true);
        brand("van§cilla");
        assertEquals(2, count(CheckType.CLIENT_D));
        assertFalse(checks.brand().contains("§"));
    }

    @Test
    void missingBrandOnlyForNativeClients() {
        ticks(ClientChecks.SETTLE_TICKS + 1);
        assertEquals(1, count(CheckType.CLIENT_D));
        checks = new ClientChecks(CheckConfig::defaults, () -> ClientRules.DEFAULTS, raised::add, false);
        ticks(300);
        assertEquals(1, count(CheckType.CLIENT_D));
    }

    @Test
    void malformedModListAndHugeCount() {
        register("FML|HS");
        brand("fml,forge");
        checks.onPluginMessage(ctx, "FML|HS", new byte[]{2, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x0F});
        assertEquals(1, count(CheckType.CLIENT_D));
        assertEquals(null, checks.mods());
    }

    @Test
    void knownPvpClientsAreLabelled() {
        register("Lunar-Client");
        brand("vanilla");
        assertTrue(checks.summary().startsWith("Lunar Client"), checks.summary());
        assertTrue(raised.isEmpty());
    }

    @Test
    void rulesMatchAnyCase() {
        ClientRules r = new ClientRules(java.util.Arrays.asList(" Vape "), null, null, false);
        assertNotNull(r.forbiddenBrand("VAPE v4"));
        assertEquals(null, r.forbiddenMod("vape"));
    }
}
