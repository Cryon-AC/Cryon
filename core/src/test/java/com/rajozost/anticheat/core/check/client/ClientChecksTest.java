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

    /** What 1.8.9's handleJoinGame writes before the brand: en_US, 12 chunks, every skin part. */
    private void settings() {
        checks.onSettings(ctx, "en_US", 12, 0x7F);
    }

    @Test
    void vanillaIsClean() {
        settings();
        brand("vanilla");
        ticks(300);
        assertTrue(raised.isEmpty(), raised.toString());
        assertTrue(checks.summary().startsWith("Vanilla/OptiFine"), checks.summary());
        assertFalse(checks.takeForgeProbe());
    }

    @Test
    void forgeIsCleanAndProbedOnce() {
        register("FML|HS\0FML\0FML|MP\0FML\0FORGE");
        settings();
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
    void everyForbiddenModIsNamedOnce() {
        register("FML|HS");
        settings();
        brand("fml,forge");
        byte[] mods = modList("mcp", "9.19", "FreeCam", "2.1", "OldAnimations", "1.0", "autoclicker", "3");
        checks.onPluginMessage(ctx, "FML|HS", mods);
        checks.onPluginMessage(ctx, "FML|HS", mods);
        ticks(300);
        assertEquals(2, count(CheckType.CLIENT_B), raised.toString());
        assertTrue(raised.get(0).detail.startsWith("Forge mod FreeCam 2.1 (matches 'freecam')"), raised.get(0).detail);
        assertEquals(1, count(CheckType.CLIENT_I), "each reaches the score alone: one alert");
        assertEquals(3, raised.size(), raised.toString());
    }

    @Test
    void theServersOwnModListDecides() {
        ClientRules own = new ClientRules(null, java.util.Arrays.asList("minimap"), null, true);
        checks = new ClientChecks(CheckConfig::defaults, () -> own, raised::add, true);
        checks.onPluginMessage(ctx, "FML|HS", modList("XRayMod", "1.8.9", "VoxelMiniMap", "1.7"));
        assertEquals(1, count(CheckType.CLIENT_B));
        assertTrue(raised.get(0).detail.contains("VoxelMiniMap 1.7 (matches 'minimap')"), raised.get(0).detail);
    }

    @Test
    void forbiddenChannelsAreFoundAnywhereInTheList() {
        register("FML|HS\0FML|MP\0WECUI\0LiquidBounce\0WDL|CONTROL\0WDL|INIT");
        register("WDL|INIT");
        assertEquals(3, count(CheckType.CLIENT_C), raised.toString());
        assertEquals(1, count(CheckType.CLIENT_I), "each reaches the score alone: one alert");
    }

    @Test
    void identicalBrandResendIsClean() {
        brand("lunarclient:72ec502/canary");
        brand("lunarclient:72ec502/canary");
        brand("lunarclient:72ec502/canary");
        assertEquals(0, count(CheckType.CLIENT_D), raised.toString());
        brand("lunarclient:72ec502/Canary");
        assertEquals(1, count(CheckType.CLIENT_D), "a changed brand still flags");
    }

    /** Packet fuzzer (#266): a second brand whose bytes are no string threw on the network thread. */
    @Test
    void unreadableSecondBrandIsASecondBrand() {
        brand("vanilla");
        checks.onPluginMessage(ctx, "MC|Brand", new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 1});
        checks.onPluginMessage(ctx, "MC|Brand", null);
        assertEquals(1, count(CheckType.CLIENT_D), raised.toString()); // one report per kind
    }

    @Test
    void secondBrandThatIsNoStringFlagsInsteadOfThrowing() {
        brand("vanilla");
        // Declares 5 bytes and carries 1: readString gives null.
        checks.onPluginMessage(ctx, "MC|Brand", new byte[]{5, 'a'});
        assertEquals(1, count(CheckType.CLIENT_D), raised.toString());
    }

    @Test
    void malformedBrandResentIsOneFlag() {
        checks.onPluginMessage(ctx, "MC|Brand", new byte[]{5, 'a'});
        checks.onPluginMessage(ctx, "MC|Brand", new byte[]{5, 'a'});
        assertEquals(1, count(CheckType.CLIENT_D), raised.toString());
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

    // ---- ClientG/H/I: settings, borrowed brand, score -------------------------------------------------------------

    @Test
    void realSettingsAreClean() {
        for (String locale : new String[]{"en_US", "da_DK", "fil_PH", "qya_AA", "en_us", "LOL_US"}) {
            checks.onSettings(ctx, locale, 2, 0);
            checks.onSettings(ctx, locale, 32, 0x7F);
        }
        brand("vanilla");
        ticks(300);
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void tamperedSettingsEachReportedOnce() {
        checks.onSettings(ctx, "", 12, 0x7F);
        checks.onSettings(ctx, "english", 12, 0x7F);
        checks.onSettings(ctx, "en_US", 0, 0x7F);
        checks.onSettings(ctx, "en_US", 64, 0x7F);
        checks.onSettings(ctx, "en_US", 12, 0xFF);
        assertEquals(3, count(CheckType.CLIENT_G), raised.toString());
        assertEquals(1, count(CheckType.CLIENT_I), "three tampered fields reach the score");
    }

    @Test
    void missingSettingsOnlyForNativeClients() {
        brand("vanilla");
        ticks(ClientChecks.SETTLE_TICKS + 2);
        assertEquals(1, count(CheckType.CLIENT_G));
        checks = new ClientChecks(CheckConfig::defaults, () -> ClientRules.DEFAULTS, raised::add, false);
        checks.onSettings(ctx, "??", -1, 0xFF);
        brand("vanilla");
        ticks(300);
        assertEquals(1, count(CheckType.CLIENT_G), "a Via client's settings are Via's");
    }

    @Test
    void lunarBrandNeedsLunarChannel() {
        settings();
        register("lunar:apollo");
        brand("lunarclient:72ec502/master");
        ticks(300);
        assertTrue(raised.isEmpty(), raised.toString());

        checks = new ClientChecks(CheckConfig::defaults, () -> ClientRules.DEFAULTS, raised::add, true);
        settings();
        brand("lunarclient:72ec502/master");
        ticks(ClientChecks.SETTLE_TICKS);
        assertEquals(0, count(CheckType.CLIENT_H));
        ticks(2);
        assertEquals(1, count(CheckType.CLIENT_H));
        assertEquals(0, count(CheckType.CLIENT_I), "2 points alone stay below 3");
    }

    @Test
    void theServersOwnPairsNameTheBorrowedBrand() {
        ClientRules own = new ClientRules(null, null, null, true, java.util.Arrays.asList("badlion=badlion"), 3);
        for (String channel : new String[]{"badlion:mods", "LMC"}) {
            checks = new ClientChecks(CheckConfig::defaults, () -> own, raised::add, true);
            settings();
            register(channel);
            brand("Badlion Client");
            ticks(300);
            register("badlion:mods"); // too late: judged once, 100 ticks after the brand
            ticks(300);
        }
        assertEquals(1, count(CheckType.CLIENT_H), "another client's channel is not Badlion's: " + raised);
        assertEquals(1, raised.size(), raised.toString());
    }

    @Test
    void borrowedBrandPlusTamperedSettingsReachTheScoreOnce() {
        checks.onSettings(ctx, "xx", 12, 0x7F);
        brand("lunarclient:abc");
        ticks(300);
        assertEquals(1, count(CheckType.CLIENT_G));
        assertEquals(1, count(CheckType.CLIENT_H));
        assertEquals(1, count(CheckType.CLIENT_I));
        Violation i = raised.stream().filter(v -> v.check == CheckType.CLIENT_I).findFirst().get();
        assertTrue(i.detail.contains("ClientG") && i.detail.contains("ClientH"), i.detail);
        brand("vanilla");
        assertEquals(1, count(CheckType.CLIENT_I), "once per session");
    }

    @Test
    void forbiddenNameAloneReachesTheScoreAndThresholdZeroTurnsItOff() {
        settings();
        brand("Vape v4");
        assertEquals(1, count(CheckType.CLIENT_I));
        ClientRules off = new ClientRules(ClientRules.DEFAULT_BRANDS, null, null, false,
                ClientRules.DEFAULT_BRAND_CHANNELS, 0);
        checks = new ClientChecks(CheckConfig::defaults, () -> off, raised::add, true);
        brand("Vape v4");
        assertEquals(1, count(CheckType.CLIENT_I));
        assertEquals(2, count(CheckType.CLIENT_A));
    }

    @Test
    void viaClientVersionAloneScoresNothing() {
        join(110, "1.9.4");
        checks.onClientTick(ctx, 0L);
        assertEquals(1, count(CheckType.CLIENT_E));
        assertEquals(0, checks.score());
    }

    @Test
    void languageCodes() {
        assertTrue(ClientChecks.languageCode("en_US"));
        assertTrue(ClientChecks.languageCode("tlh_AA"));
        assertFalse(ClientChecks.languageCode("en"));
        assertFalse(ClientChecks.languageCode("e_US"));
        assertFalse(ClientChecks.languageCode("en_U"));
        assertFalse(ClientChecks.languageCode("en_US1"));
        assertFalse(ClientChecks.languageCode("en-US"));
        assertFalse(ClientChecks.languageCode(null));
    }

    // ---- ClientE/F: version ------------------------------------------------------------------------------------

    private void join(int protocol, String name) {
        checks = new ClientChecks(CheckConfig::defaults, () -> ClientRules.DEFAULTS, raised::add, protocol, name);
    }

    @Test
    void nativeClientIsNotClientE() {
        join(47, "1.8.9");
        for (int i = 0; i < 5; i++) {
            checks.onClientTick(ctx, 0L);
        }
        assertEquals(0, count(CheckType.CLIENT_E));
    }

    @Test
    void viaClientIsReportedOnce() {
        join(340, "1.12.2");
        for (int i = 0; i < 300; i++) {
            checks.onClientTick(ctx, 0L);
        }
        assertEquals(1, count(CheckType.CLIENT_E));
        // Via clients are not judged for a missing brand.
        assertEquals(0, count(CheckType.CLIENT_D));
    }

    @Test
    void legacyClientIsNotClientE() {
        // 1.7 through ViaRewind gets every check (1.7.10 movement and packets): nothing left behind to report.
        join(5, "1.7.10");
        for (int i = 0; i < 300; i++) {
            checks.onClientTick(ctx, 0L);
        }
        assertEquals(0, count(CheckType.CLIENT_E));
        assertEquals(0, count(CheckType.CLIENT_D));
    }

    @Test
    void unknownVersionIsReportedButNotJudgedByForge() {
        // Not judged like a 1.8 client, so staff see it (client-version.kick-unknown keeps it out by default).
        join(-1, null);
        checks.onClientTick(ctx, 0L);
        checks.onClientTick(ctx, 0L);
        checks.onPluginMessage(ctx, "FML|HS", modList("mcp", "9.19", "FML", "8.0.99.99", "Forge", "11.15.1.1722"));
        assertEquals(1, count(CheckType.CLIENT_E));
        assertTrue(raised.get(0).detail.contains("unknown version through ViaVersion: only ReachA/B"),
                raised.get(0).detail);
        assertEquals(0, count(CheckType.CLIENT_F));
    }

    @Test
    void versionNamedLaterByTheProxyIsReported() {
        // Behind a proxy with ViaVersion: the server sees 1.8 at the join, the proxy names 1.21.4 a moment later.
        join(47, "1.8.x");
        ticks(3);
        assertEquals(0, count(CheckType.CLIENT_E));
        checks.onVersion(ctx, 769, null, "through ViaVersion on the proxy: kicked");
        ticks(ClientChecks.SETTLE_TICKS + 2);
        assertEquals(1, count(CheckType.CLIENT_E));
        assertTrue(raised.get(0).detail.contains("1.21.4 (protocol 769) through ViaVersion on the proxy"),
                raised.get(0).detail);
        // A Via client's brand and settings are Via's: not judged once its version is known.
        assertEquals(0, count(CheckType.CLIENT_D));
        assertEquals(0, count(CheckType.CLIENT_G));
        // Also after the brand checks settled.
        checks.onVersion(ctx, 340, "1.12.2", null);
        ticks(1);
        assertEquals(2, count(CheckType.CLIENT_E));
    }

    @Test
    void forge189SentInAsOtherVersionIsClientF() {
        join(5, "1.7.10");
        checks.onPluginMessage(ctx, "FML|HS", modList("mcp", "9.19", "FML", "8.0.99.99", "Forge", "11.15.1.1722"));
        assertEquals(1, count(CheckType.CLIENT_F));
        join(110, "1.9.4");
        checks.onPluginMessage(ctx, "FML|HS", modList("Forge", "11.15.1.2318"));
        assertEquals(2, count(CheckType.CLIENT_F));
        // A 1.7 mod list on a 1.8 connection.
        join(47, "1.8.9");
        checks.onPluginMessage(ctx, "FML|HS", modList("Forge", "10.13.4.1614"));
        assertEquals(3, count(CheckType.CLIENT_F));
    }

    @Test
    void forgeOfItsOwnVersionIsNotClientF() {
        join(5, "1.7.10");
        checks.onPluginMessage(ctx, "FML|HS", modList("Forge", "10.13.4.1614"));
        join(47, "1.8.9");
        checks.onPluginMessage(ctx, "FML|HS", modList("Forge", "11.15.1.1722"));
        join(47, "1.8");
        checks.onPluginMessage(ctx, "FML|HS", modList("Forge", "11.14.4.1577"));
        join(340, "1.12.2");
        checks.onPluginMessage(ctx, "FML|HS", modList("Forge", "14.23.5.2859"));
        // No Forge entry or an unknown version: not judged.
        join(5, "1.7.10");
        checks.onPluginMessage(ctx, "FML|HS", modList("mcp", "9.19"));
        join(5, "1.7.10");
        checks.onPluginMessage(ctx, "FML|HS", modList("Forge", "custom"));
        assertEquals(0, count(CheckType.CLIENT_F));
    }

    /** Behind a proxy with ViaRewind the server sees 1.8 at the join; the mod list is judged by the version named since. */
    @Test
    void forgeIsJudgedByTheVersionTheProxyNamed() {
        join(47, "1.8.x");
        checks.onVersion(ctx, 5, "1.7.10", "through ViaRewind on the proxy: every check judges it");
        checks.onPluginMessage(ctx, "FML|HS", modList("mcp", "9.05", "Forge", "10.13.4.1614"));
        assertEquals(0, count(CheckType.CLIENT_F), "the Forge of the version it named");
        join(47, "1.8.x");
        checks.onVersion(ctx, 5, "1.7.10", "through ViaRewind on the proxy: every check judges it");
        checks.onPluginMessage(ctx, "FML|HS", modList("mcp", "9.19", "Forge", "11.15.1.1722"));
        assertEquals(1, count(CheckType.CLIENT_F));
        assertTrue(raised.get(0).detail.contains("for Minecraft 1.8, but the client joined as 1.7.10"),
                raised.get(0).detail);
    }

    @Test
    void aVersionSwitcherAloneReachesTheScore() {
        join(47, "1.8.9");
        byte[] mods = modList("mcp", "9.42", "Forge", "14.23.5.2859");
        checks.onPluginMessage(ctx, "FML|HS", mods);
        checks.onPluginMessage(ctx, "FML|HS", mods); // answered again after a server switch
        assertEquals(1, count(CheckType.CLIENT_F));
        assertEquals(1, count(CheckType.CLIENT_I), raised.toString());
    }

    @Test
    void forgeFamilies() {
        assertEquals(ClientChecks.FAMILY_1_7, ClientChecks.forgeFamily("10.12.2.1161"));
        assertEquals(ClientChecks.FAMILY_1_8, ClientChecks.forgeFamily("11.15"));
        assertEquals(ClientChecks.FAMILY_NEWER, ClientChecks.forgeFamily("12.18.3.2511"));
        assertEquals(0, ClientChecks.forgeFamily("9.11.1.965"));
        assertEquals(0, ClientChecks.forgeFamily("x"));
        assertEquals(ClientChecks.FAMILY_1_7, ClientChecks.protocolFamily(4));
        assertEquals(ClientChecks.FAMILY_1_8, ClientChecks.protocolFamily(47));
        assertEquals(ClientChecks.FAMILY_NEWER, ClientChecks.protocolFamily(763));
        assertEquals(0, ClientChecks.protocolFamily(3));
    }

    // ---- edge cases of the wire format and bookkeeping ----------------------------------------------------------

    @Test
    void nullAndUnregisterMessagesAreIgnored() {
        checks.onPluginMessage(ctx, null, new byte[]{1});
        checks.onPluginMessage(ctx, "UNREGISTER", "WDL|INIT".getBytes(StandardCharsets.UTF_8));
        checks.onPluginMessage(ctx, "REGISTER", null);
        register("\0\0");
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals("no brand yet", checks.summary());
    }

    @Test
    void unregisteredChannelInUseCountsAndRepeatsOnce() {
        checks.onPluginMessage(ctx, "WDL|INIT", new byte[0]);
        checks.onPluginMessage(ctx, "WDL|INIT", new byte[0]);
        register("WDL|INIT");
        assertEquals(1, count(CheckType.CLIENT_C));
    }

    @Test
    void channelListIsBounded() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < ClientChecks.MAX_CHANNELS + 10; i++) {
            b.append("ch").append(i).append('\0');
        }
        register(b.toString());
        register("WDL|INIT");
        assertEquals(0, count(CheckType.CLIENT_C), "past the cap a channel is not read");
    }

    @Test
    void forgeChannelAfterVanillaBrandIsSpoofed() {
        brand("vanilla");
        register("FML|HS");
        assertEquals(1, count(CheckType.CLIENT_D));
        register("FML|HS");
        assertEquals(1, count(CheckType.CLIENT_D));
    }

    @Test
    void brandThatIsNoStringIsSpoofed() {
        checks.onPluginMessage(ctx, "MC|Brand", new byte[]{(byte) 0x80});
        assertEquals(1, count(CheckType.CLIENT_D));
        assertEquals("?", checks.brand());
        checks = new ClientChecks(CheckConfig::defaults, () -> ClientRules.DEFAULTS, raised::add, true);
        checks.onPluginMessage(ctx, "MC|Brand", null);
        assertEquals(2, count(CheckType.CLIENT_D));
        checks = new ClientChecks(CheckConfig::defaults, () -> ClientRules.DEFAULTS, raised::add, true);
        checks.onPluginMessage(ctx, "MC|Brand", new byte[]{5, 'a'});
        assertEquals(3, count(CheckType.CLIENT_D), "length past the data");
    }

    @Test
    void emptyAndTooLongBrands() {
        brand("");
        assertEquals(1, count(CheckType.CLIENT_D));
        checks = new ClientChecks(CheckConfig::defaults, () -> ClientRules.DEFAULTS, raised::add, true);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i <= ClientChecks.MAX_BRAND_LENGTH; i++) {
            b.append('x');
        }
        brand(b.toString());
        assertEquals(2, count(CheckType.CLIENT_D));
        assertTrue(checks.brand().endsWith("..."), "cut to " + ClientChecks.MAX_NAME);
        checks = new ClientChecks(CheckConfig::defaults, () -> ClientRules.DEFAULTS, raised::add, true);
        brand("vani\u007Flla");
        assertEquals(3, count(CheckType.CLIENT_D));
    }

    @Test
    void modListIsReadOnceAndTruncatedEntriesAreSpoofed() {
        register("FML|HS");
        brand("fml,forge");
        byte[] cut = modList("mcp", "9.19", "Forge", "11.15.1.2318");
        checks.onPluginMessage(ctx, "FML|HS", java.util.Arrays.copyOf(cut, cut.length - 3));
        assertEquals(1, count(CheckType.CLIENT_D));
        assertEquals(null, checks.mods());
        checks.onPluginMessage(ctx, "FML|HS", modList("mcp", "9.19"));
        assertEquals(1, checks.mods().size());
        checks.onPluginMessage(ctx, "FML|HS", modList("XRayMod", "1"));
        assertEquals(1, checks.mods().size(), "only the first full list counts");
        assertEquals(0, count(CheckType.CLIENT_B));
        checks.onPluginMessage(ctx, "FML|HS", new byte[0]);
        checks.onPluginMessage(ctx, "FML|HS", null);
        assertTrue(checks.summary().contains("1 Forge mods"), checks.summary());
    }

    @Test
    void unansweredProbeIsInTheSummaryAndRuleOffSkipsIt() {
        register("FML|HS");
        assertTrue(checks.takeForgeProbe());
        assertTrue(checks.summary().contains("Forge mod list not answered"), checks.summary());
        ClientRules noProbe = new ClientRules(ClientRules.DEFAULT_BRANDS, ClientRules.DEFAULT_MODS,
                ClientRules.DEFAULT_CHANNELS, false);
        checks = new ClientChecks(CheckConfig::defaults, () -> noProbe, raised::add, true);
        register("FML|HS");
        assertFalse(checks.takeForgeProbe());
    }

    @Test
    void clientLabels() {
        String[][] cases = {
                {"LMC", "vanilla", "LabyMod"},
                {"", "LabyMod", "LabyMod"},
                {"badlion:mods", "vanilla", "Badlion"},
                {"5zig_Set", "vanilla", "5zig"},
                {"", "Hyperium", "Hyperium"},
                {"", "fml,forge", "Forge"},
                {"", "somebrand", "other"},
                {"", "lunarclient:abc", "Lunar Client"},
        };
        for (String[] c : cases) {
            checks = new ClientChecks(CheckConfig::defaults, () -> ClientRules.DEFAULTS, raised::add, true);
            if (!c[0].isEmpty()) {
                register(c[0]);
            }
            brand(c[1]);
            assertTrue(checks.summary().startsWith(c[2]), c[1] + ": " + checks.summary());
        }
    }

    @Test
    void disabledChecksAreSilentAndScoreOffWhenClientIDisabled() {
        CheckConfig off = CheckConfig.defaults().with(CheckType.CLIENT_A,
                new com.rajozost.anticheat.core.check.CheckSettings(false, false, 2.5D, 0.05D, 0.0D));
        checks = new ClientChecks(() -> off, () -> ClientRules.DEFAULTS, raised::add, true);
        brand("Vape v4");
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(0, checks.score());

        CheckConfig noScore = CheckConfig.defaults().with(CheckType.CLIENT_I,
                new com.rajozost.anticheat.core.check.CheckSettings(false, false, 2.5D, 0.05D, 0.0D));
        checks = new ClientChecks(() -> noScore, () -> ClientRules.DEFAULTS, raised::add, true);
        brand("Vape v4");
        assertEquals(1, count(CheckType.CLIENT_A));
        assertEquals(0, count(CheckType.CLIENT_I));
        assertEquals(ClientChecks.POINTS_FORBIDDEN, checks.score());
    }

    @Test
    void failuresAndViolationsPerCheck() {
        brand("Vape v4");
        assertEquals(1, checks.failures(CheckType.CLIENT_A));
        assertEquals(1, checks.failures(CheckType.CLIENT_I));
        for (CheckType t : CheckType.values()) {
            if (ClientChecks.judges(t)) {
                assertTrue(checks.failures(t) >= 0);
                assertTrue(checks.violations(t) >= 0);
            }
        }
        assertFalse(ClientChecks.judges(CheckType.REACH_A));
        assertEquals(0, ClientChecks.points(CheckType.CLIENT_E));
        assertEquals(ClientChecks.POINTS_TAMPERED, ClientChecks.points(CheckType.CLIENT_G));
    }

    @Test
    void wireFormatHelpers() {
        assertEquals(-1, ClientChecks.readVarInt(new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80,
                (byte) 0x80, 1}, new int[]{0}));
        assertEquals(-1, ClientChecks.readVarInt(new byte[]{(byte) 0x80}, new int[]{0}));
        assertEquals(300, ClientChecks.readVarInt(new byte[]{(byte) 0xAC, 0x02}, new int[]{0}));
        assertEquals(null, ClientChecks.readString(null, new int[]{0}, 10));
        assertEquals(null, ClientChecks.readString(string("toolong"), new int[]{0}, 3));
        assertEquals("ok", ClientChecks.readString(string("ok"), new int[]{0}, 3));
        assertEquals(0, ClientChecks.forgeFamily("11"));
        assertEquals(0, ClientChecks.forgeFamily(".5"));
        assertEquals(0, ClientChecks.forgeFamily("11.x.1"));
        assertEquals(0, ClientChecks.forgeFamily("10.11"));
        assertEquals(0, ClientChecks.forgeFamily("11.13"));
        assertEquals(0, ClientChecks.forgeFamily("15.0"));
        assertEquals(ClientChecks.FAMILY_1_7, ClientChecks.protocolFamily(5));
    }
}
