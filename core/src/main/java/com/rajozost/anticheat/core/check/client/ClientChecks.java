package com.rajozost.anticheat.core.check.client;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.version.Protocols;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;

/**
 * ClientA-F: what the client says about itself in plugin messages ({@code C17 CustomPayload}). See
 * {@code docs/checks/client.md}.
 *
 * <ul>
 *   <li>ClientA: the brand ({@code MC|Brand}, sent once by {@code NetHandlerPlayClient.handleJoinGame}) contains a
 *       forbidden name.</li>
 *   <li>ClientB: the Forge mod list ({@code FML|HS} ModList, answered to our handshake probe) has a forbidden mod.</li>
 *   <li>ClientC: a forbidden plugin channel was registered ({@code REGISTER}) or used.</li>
 *   <li>ClientD: the brand does not fit the client: {@code vanilla} with Forge's channels registered, {@code fml,forge}
 *       without them, vanilla in another spelling, two brands, unprintable text, a malformed mod list, or no brand at
 *       all from a 1.8 client (vanilla, Forge, OptiFine always send one).</li>
 *   <li>ClientE: the client joined as 1.9+ through ViaVersion, which most checks judge by its own release's rules but
 *       only with alerts, or with an unknown version, which only ReachA/B and HitboxA/B judge (1.8 and, from
 *       2026-12-13, 1.7 through ViaRewind get every check), so staff see every one;
 *       {@code client-version.kick} (on by default from 2026-12-16) keeps them out.</li>
 *   <li>ClientF: the Forge in the mod list belongs to another Minecraft version than the protocol the client joined
 *       with: a 1.8.9 Forge client that a built-in version switcher (ViaMCP) sends in as 1.7 or 1.9+ to escape the
 *       1.8 checks, or a mod list copied from another version.</li>
 *   <li>ClientG: the settings packet ({@code C15}) is not one the 1.8.9 client writes: a locale that is no language
 *       code, a view distance outside the slider (2-32), a skin-part bit 1.8.9 does not have, or no settings at all
 *       ({@code handleJoinGame} always sends them before the brand). A packet-level spoofer gives itself away here.</li>
 *   <li>ClientH: the brand names a client (Lunar) whose own channel never came: a cheat that borrows a legit client's
 *       brand to hide.</li>
 *   <li>ClientI: the tells above together reach {@code client.score-threshold} points; one alert with every reason,
 *       once per session; the platform sends it to Discord also with {@code confirmed-only}.</li>
 * </ul>
 *
 * <p>Everything here is the client's own word: a cheat can send any brand, mod list and channels. A hit is evidence,
 * never proof, so every finding is reported once and none is confirmed alone. Plugin messages are rare (a handful per
 * join); the tick hook costs one branch once the join is settled.
 */
public final class ClientChecks implements PlayerContext.TickListener {

    /** Forge's handshake channel; Forge 1.8.9 registers it at login (NetworkDispatcher). */
    public static final String FML_HANDSHAKE = "FML|HS";
    /** The 1.8 brand channel. */
    public static final String BRAND = "MC|Brand";
    /** Client ticks after the first one for the brand to arrive, and after the brand for Forge's channels. */
    static final int SETTLE_TICKS = 100;
    static final int MAX_BRAND_LENGTH = 128;
    static final int MAX_CHANNELS = 64;
    static final int MAX_MODS = 512;
    static final int MAX_NAME = 64;

    // ClientD reasons; each is reported once.
    private static final int D_CASE = 1;
    private static final int D_VANILLA_FORGE = 1 << 1;
    private static final int D_FORGE_NO_CHANNEL = 1 << 2;
    private static final int D_TWICE = 1 << 3;
    private static final int D_TEXT = 1 << 4;
    private static final int D_NO_BRAND = 1 << 5;
    private static final int D_MODLIST = 1 << 6;
    // ClientG reasons; each is reported once (own bit set).
    private static final int G_NONE = 1;
    private static final int G_LOCALE = 1 << 1;
    private static final int G_VIEW = 1 << 2;
    private static final int G_SKIN = 1 << 3;
    /** The 1.8.9 render distance slider: 2 to 16 chunks, 32 on a 64-bit JVM (OptiFine the same). */
    static final int MIN_VIEW = 2;
    static final int MAX_VIEW = 32;
    /** EnumPlayerModelParts in 1.8.9 has seven parts (bits 0-6). */
    static final int SKIN_PARTS = 0x7F;
    /** ClientI points per tell: a forbidden name or version switcher 3, a borrowed brand 2, a tampered field 1. */
    static final int POINTS_FORBIDDEN = 3;
    static final int POINTS_BORROWED = 2;
    static final int POINTS_TAMPERED = 1;
    static final int MAX_REASONS = 8;

    private final Supplier<CheckConfig> config;
    private final Supplier<ClientRules> rules;
    private final ViolationSink sink;
    private boolean expectBrand;
    private final SubCheck brandCheck = new SubCheck(CheckType.CLIENT_A);
    private final SubCheck modCheck = new SubCheck(CheckType.CLIENT_B);
    private final SubCheck channelCheck = new SubCheck(CheckType.CLIENT_C);
    private final SubCheck spoofCheck = new SubCheck(CheckType.CLIENT_D);
    private final SubCheck versionCheck = new SubCheck(CheckType.CLIENT_E);
    private final SubCheck versionSpoofCheck = new SubCheck(CheckType.CLIENT_F);
    private final SubCheck settingsCheck = new SubCheck(CheckType.CLIENT_G);
    private final SubCheck borrowedCheck = new SubCheck(CheckType.CLIENT_H);
    private final SubCheck scoreCheck = new SubCheck(CheckType.CLIENT_I);
    /** The protocol the client joined with (47 = 1.8.x), or -1 when unknown. */
    private int protocol;
    private String versionName;
    /** How ClientE describes the version and what judges it. */
    private String versionHow;
    private boolean versionReported;

    private String brand;
    /** The first brand exactly as sent (null when it was not a string), to tell a resend from a new brand. */
    private String firstBrand;
    private int brands;
    private final Set<String> channels = new LinkedHashSet<>();
    private final Set<String> flaggedChannels = new LinkedHashSet<>();
    private List<String> mods;
    private String forgeVersion;
    private boolean forgeChannel;
    private boolean probeWanted;
    private boolean probeSent;
    private int ticks;
    private int brandTick = -1;
    private int reported;
    private int reportedSettings;
    private boolean settings;
    private int score;
    private boolean scored;
    private final List<String> reasons = new ArrayList<>(MAX_REASONS);
    private boolean settled;
    private volatile String summary = "no brand yet";

    /**
     * @param expectBrand judge a missing brand: true for native 1.8 clients (ViaVersion/ViaRewind clients are not)
     */
    public ClientChecks(Supplier<CheckConfig> config, Supplier<ClientRules> rules, ViolationSink sink,
                        boolean expectBrand) {
        this(config, rules, sink, expectBrand ? PROTOCOL_1_8 : -1, null);
    }

    /**
     * @param protocol    the protocol the client joined with (47 = 1.8.x), or -1 when unknown (not judged by E/F)
     * @param versionName the client's version as text for alerts (e.g. "1.7.10"), or null
     */
    public ClientChecks(Supplier<CheckConfig> config, Supplier<ClientRules> rules, ViolationSink sink,
                        int protocol, String versionName) {
        this.config = config;
        this.rules = rules;
        this.sink = sink;
        this.expectBrand = protocol == PROTOCOL_1_8;
        this.protocol = protocol;
        this.versionName = versionName == null ? Protocols.name(protocol) : versionName;
    }

    private static final String VIA_HOW = "through ViaVersion: judged by its own version's rules, alerts only"
            + " except Reach and Hitbox";
    private static final String UNKNOWN_HOW = "through ViaVersion: only ReachA/B and HitboxA/B judge this client";

    /**
     * The client's real version became known after the join: behind a proxy the server first sees the proxy's 1.8
     * connection, and the proxy names the client's own version a moment later. ClientE/F and the brand rules use it
     * from now on; ClientE reports it at the next tick. {@code how} ends ClientE's text ("through ViaVersion on the
     * proxy: ...").
     */
    public void onVersion(PlayerContext player, int protocol, String versionName, String how) {
        this.protocol = protocol;
        this.versionName = versionName == null ? Protocols.name(protocol) : versionName;
        this.versionHow = how;
        this.expectBrand = protocol == PROTOCOL_1_8;
        this.versionReported = false;
    }

    /** The 1.8 - 1.8.9 protocol. */
    public static final int PROTOCOL_1_8 = 47;

    // ---- input (the connection's network thread) ----------------------------------------------------------------

    /** Any plugin message from the client: its channel and raw data. */
    public void onPluginMessage(PlayerContext player, String channel, byte[] data) {
        if (channel == null) {
            return;
        }
        if (channel.equals("REGISTER")) {
            onRegister(player, data);
            return;
        }
        if (channel.equals("UNREGISTER")) {
            return;
        }
        if (channel.equals(BRAND)) {
            onBrand(player, data);
            return;
        }
        if (channel.equals(FML_HANDSHAKE) && data != null && data.length > 0 && data[0] == 2) {
            onModList(player, data);
        }
        // A message on a channel it never registered counts like a registration (the channel is in use).
        channel(player, channel);
    }

    /**
     * The client's settings ({@code C15}): locale, view distance and the raw skin-part byte. Vanilla 1.8.9 writes them
     * in {@code handleJoinGame} (before the brand) and again whenever an option changes. Judged for 1.8 clients only;
     * a Via translation writes its own values.
     */
    public void onSettings(PlayerContext player, String locale, int viewDistance, int skinParts) {
        settings = true;
        if (!expectBrand) {
            return;
        }
        if (!languageCode(locale)) {
            settings(player, G_LOCALE, "locale '" + (locale == null ? "" : cut(clean(locale)))
                    + "' is no language code (1.8.9 sends e.g. 'en_US')");
        }
        if (viewDistance < MIN_VIEW || viewDistance > MAX_VIEW) {
            settings(player, G_VIEW, "view distance " + viewDistance + " outside the 1.8.9 slider (" + MIN_VIEW + "-"
                    + MAX_VIEW + ")");
        }
        if ((skinParts & ~SKIN_PARTS) != 0) {
            settings(player, G_SKIN, "skin parts 0x" + Integer.toHexString(skinParts & 0xFF)
                    + " has a bit 1.8.9 does not have");
        }
    }

    /** A 1.8.9 language code: 2-3 letters, '_', 2-3 letters ({@code en_US}, {@code fil_PH}, {@code qya_AA}). */
    static boolean languageCode(String s) {
        if (s == null) {
            return false;
        }
        int us = s.indexOf('_');
        if (us < 2 || us > 3 || s.length() - us - 1 < 2 || s.length() - us - 1 > 3) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (i != us && !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z')) {
                return false;
            }
        }
        return true;
    }

    private void onRegister(PlayerContext player, byte[] data) {
        if (data == null) {
            return;
        }
        String all = new String(data, StandardCharsets.UTF_8);
        int start = 0;
        for (int i = 0; i <= all.length(); i++) {
            if (i == all.length() || all.charAt(i) == '\0') {
                if (i > start) {
                    channel(player, all.substring(start, i));
                }
                start = i + 1;
            }
        }
    }

    private void channel(PlayerContext player, String name) {
        if (channels.size() >= MAX_CHANNELS || channels.contains(name)) {
            return;
        }
        String shown = cut(name);
        channels.add(shown);
        updateSummary();
        if (name.equals(FML_HANDSHAKE)) {
            forgeChannel = true;
            probeWanted = true;
            if (brand != null && brand.equals("vanilla")) {
                spoof(player, D_VANILLA_FORGE, "brand 'vanilla' but registered Forge's FML|HS");
            }
        }
        String hit = rules.get().forbiddenChannel(name);
        if (hit != null && flaggedChannels.add(shown)) {
            report(player, channelCheck, "channel '" + shown + "' (matches '" + hit + "')");
        }
    }

    private void onBrand(PlayerContext player, byte[] data) {
        String b = readString(data, 0, MAX_BRAND_LENGTH * 4);
        brands++;
        if (brands > 1) {
            // The client sends its brand on every JoinGame (handleJoinGame); a proxy that sends JoinGame again on a
            // server switch (Velocity) makes it repeat the same bytes. Only a changed brand is a second identity.
            if (b == null ? firstBrand == null : b.equals(firstBrand)) {
                return;
            }
            spoof(player, D_TWICE, "sent a second brand '" + (b == null ? "?" : cut(clean(b))) + "' (first '" + brand
                    + "')");
            return;
        }
        brandTick = ticks;
        firstBrand = b;
        if (b == null) {
            brand = "?";
            updateSummary();
            spoof(player, D_TEXT, "brand is not a 1.8 string (" + (data == null ? 0 : data.length) + " bytes)");
            return;
        }
        brand = cut(clean(b));
        updateSummary();
        if (b.isEmpty() || b.length() > MAX_BRAND_LENGTH || !printable(b)) {
            spoof(player, D_TEXT, "brand '" + brand + "' is empty, too long or has control/color characters");
        } else if (!b.equals("vanilla") && b.trim().equalsIgnoreCase("vanilla")) {
            spoof(player, D_CASE, "brand '" + brand + "' is not vanilla's exact 'vanilla'");
        }
        if (b.equals("vanilla") && forgeChannel) {
            spoof(player, D_VANILLA_FORGE, "brand 'vanilla' but registered Forge's FML|HS");
        }
        String hit = rules.get().forbiddenBrand(b);
        if (hit != null) {
            report(player, brandCheck, "brand '" + brand + "' (matches '" + hit + "')");
        }
    }

    private void onModList(PlayerContext player, byte[] data) {
        if (mods != null) {
            return;
        }
        int[] pos = {1};
        int count = readVarInt(data, pos);
        if (count < 0 || count > MAX_MODS) {
            spoof(player, D_MODLIST, "malformed Forge mod list (" + count + " mods)");
            return;
        }
        List<String> list = new ArrayList<>(count);
        ClientRules r = rules.get();
        List<String> forbidden = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String id = readString(data, pos, 256);
            String version = readString(data, pos, 256);
            if (id == null || version == null) {
                spoof(player, D_MODLIST, "malformed Forge mod list (entry " + (i + 1) + " of " + count + ")");
                return;
            }
            String shown = cut(clean(id)) + " " + cut(clean(version));
            list.add(shown);
            if (id.equals("Forge") && forgeVersion == null) {
                forgeVersion = cut(clean(version));
            }
            String hit = r.forbiddenMod(id);
            if (hit != null) {
                forbidden.add(shown + " (matches '" + hit + "')");
            }
        }
        mods = Collections.unmodifiableList(list);
        updateSummary();
        for (String f : forbidden) {
            report(player, modCheck, "Forge mod " + f);
        }
        String forge = forgeVersion;
        if (forge != null && protocol >= 0) {
            int family = forgeFamily(forge);
            if (family != 0 && family != protocolFamily(protocol)) {
                report(player, versionSpoofCheck, "Forge " + forge + " is for Minecraft " + familyName(family)
                        + ", but the client joined as " + versionName + " (version switcher, e.g. ViaMCP)");
            }
        }
    }

    // ClientF: Minecraft version families. 0 = unknown (not judged).
    static final int FAMILY_1_7 = 1;
    static final int FAMILY_1_8 = 2;
    static final int FAMILY_NEWER = 3;

    /**
     * The version family a Forge version belongs to (FML 1.7-1.12 send {@code Forge <version>} in the mod list):
     * 10.12/10.13 = 1.7.2-1.7.10, 11.14/11.15 = 1.8-1.8.9, 12-14 = 1.9-1.12. 0 for anything else.
     */
    static int forgeFamily(String version) {
        int dot = version.indexOf('.');
        if (dot <= 0) {
            return 0;
        }
        int dot2 = version.indexOf('.', dot + 1);
        int major;
        int minor;
        try {
            major = Integer.parseInt(version.substring(0, dot));
            minor = Integer.parseInt(version.substring(dot + 1, dot2 < 0 ? version.length() : dot2));
        } catch (NumberFormatException e) {
            return 0;
        }
        if (major == 10 && (minor == 12 || minor == 13)) {
            return FAMILY_1_7;
        }
        if (major == 11 && (minor == 14 || minor == 15)) {
            return FAMILY_1_8;
        }
        if (major >= 12 && major <= 14) {
            return FAMILY_NEWER;
        }
        return 0;
    }

    /** The family of a protocol number: 4/5 = 1.7, 47 = 1.8, above 47 = 1.9+ (0 otherwise). */
    static int protocolFamily(int protocol) {
        if (protocol == 4 || protocol == 5) {
            return FAMILY_1_7;
        }
        if (protocol == PROTOCOL_1_8) {
            return FAMILY_1_8;
        }
        return protocol > PROTOCOL_1_8 ? FAMILY_NEWER : 0;
    }

    private static String familyName(int family) {
        return family == FAMILY_1_7 ? "1.7" : family == FAMILY_1_8 ? "1.8" : "1.9-1.12";
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (!versionReported) {
            versionReported = true;
            if (protocol == Protocols.UNKNOWN) {
                // PacketEvents does not know it (a snapshot, or a release newer than it): not judged like 1.8.
                report(player, versionCheck, "joined with an unknown version "
                        + (versionHow == null ? UNKNOWN_HOW : versionHow));
            } else if (protocol != PROTOCOL_1_8 && protocolFamily(protocol) != FAMILY_1_7) {
                report(player, versionCheck, "joined as " + versionName + " (protocol " + protocol + ") "
                        + (versionHow == null ? VIA_HOW : versionHow));
            }
        }
        if (settled) {
            return;
        }
        ticks++;
        if (brand == null) {
            if (ticks > SETTLE_TICKS) {
                if (expectBrand) {
                    spoof(player, D_NO_BRAND, "no brand (MC|Brand) " + SETTLE_TICKS + " ticks after joining");
                }
                settle(player);
            }
            return;
        }
        if (ticks - brandTick > SETTLE_TICKS) {
            if (brand.startsWith("fml,") && !forgeChannel) {
                spoof(player, D_FORGE_NO_CHANNEL, "brand '" + brand + "' but never registered Forge's FML|HS");
            }
            String[] expected = expectBrand ? rules.get().expectedChannel(brand) : null;
            if (expected != null && !hasChannel(expected[1])) {
                report(player, borrowedCheck, "brand '" + brand + "' (matches '" + expected[0]
                        + "') but no channel with '" + expected[1] + "' " + SETTLE_TICKS
                        + " ticks after it: the brand is borrowed");
            }
            settle(player);
        }
    }

    private void settle(PlayerContext player) {
        if (expectBrand && !settings) {
            settings(player, G_NONE, "no settings (C15) " + SETTLE_TICKS + " ticks after joining");
        }
        settled = true;
    }

    private boolean hasChannel(String part) {
        for (String c : channels) {
            if (c.toLowerCase(Locale.ROOT).contains(part)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True once, on the first call after the client registered {@code FML|HS} with the mod list probe on: the platform
     * then sends Forge's handshake reset and server hello, which Forge answers with its mod list. Called on the
     * network thread with each client tick, so it always comes after the client handled the join game.
     */
    public boolean takeForgeProbe() {
        if (!probeWanted || probeSent || !rules.get().forgeModList) {
            return false;
        }
        probeSent = true;
        updateSummary();
        return true;
    }

    // ---- reporting ------------------------------------------------------------------------------------------------

    private void spoof(PlayerContext player, int reason, String detail) {
        if ((reported & reason) != 0) {
            return;
        }
        reported |= reason;
        report(player, spoofCheck, detail);
    }

    private void settings(PlayerContext player, int reason, String detail) {
        if ((reportedSettings & reason) != 0) {
            return;
        }
        reportedSettings |= reason;
        report(player, settingsCheck, detail);
    }

    private void report(PlayerContext player, SubCheck check, String detail) {
        CheckSettings s = config.get().get(check.type);
        if (!s.enabled) {
            return;
        }
        check.fail(player, s, sink, 0.0D, detail + "; client: " + summary());
        score(player, check.type, detail);
    }

    /** ClientI: adds the tell's points; at the threshold one alert with every reason so far. */
    private void score(PlayerContext player, CheckType type, String detail) {
        int points = points(type);
        if (points == 0 || scored) {
            return;
        }
        score += points;
        if (reasons.size() < MAX_REASONS) {
            reasons.add(type.id() + " (+" + points + "): " + detail);
        }
        int threshold = rules.get().scoreThreshold;
        if (threshold <= 0 || score < threshold) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.CLIENT_I);
        if (!s.enabled) {
            return;
        }
        scored = true;
        scoreCheck.fail(player, s, sink, 0.0D, "client score " + score + "/" + threshold + ": "
                + String.join(" | ", reasons) + "; client: " + summary());
    }

    static int points(CheckType type) {
        switch (type) {
            case CLIENT_A:
            case CLIENT_B:
            case CLIENT_C:
            case CLIENT_F:
                return POINTS_FORBIDDEN;
            case CLIENT_H:
                return POINTS_BORROWED;
            case CLIENT_D:
            case CLIENT_G:
                return POINTS_TAMPERED;
            default:
                return 0;
        }
    }

    /** ClientI's points so far. Network thread. */
    public int score() {
        return score;
    }

    private void updateSummary() {
        StringBuilder b = new StringBuilder();
        b.append(label());
        b.append(", brand '").append(brand == null ? "-" : brand).append('\'');
        if (mods != null) {
            b.append(", ").append(mods.size()).append(" Forge mods");
        } else if (probeSent) {
            b.append(", Forge mod list not answered");
        }
        if (!channels.isEmpty()) {
            b.append(", channels ").append(String.join(" ", channels));
        }
        summary = b.toString();
    }

    /** Best guess of the client from its brand and channels. */
    private String label() {
        String c = String.join(" ", channels).toLowerCase(Locale.ROOT);
        String br = brand == null ? "" : brand.toLowerCase(Locale.ROOT);
        if (c.contains("lunar") || br.startsWith("lunarclient")) {
            return "Lunar Client";
        }
        if (c.contains("lmc") || c.contains("labymod") || br.contains("labymod")) {
            return "LabyMod";
        }
        if (c.contains("badlion") || br.contains("badlion")) {
            return "Badlion";
        }
        if (c.contains("5zig")) {
            return "5zig";
        }
        if (c.contains("hyperium") || br.contains("hyperium")) {
            return "Hyperium";
        }
        if (forgeChannel || br.startsWith("fml,")) {
            return "Forge";
        }
        if (br.equals("vanilla")) {
            return "Vanilla/OptiFine";
        }
        return brand == null ? "unknown" : "other";
    }

    // ---- 1.8 wire format ------------------------------------------------------------------------------------------

    /** A {@code PacketBuffer.readStringFromBuffer} string (VarInt byte length, UTF-8) at {@code pos[0]}, or null. */
    static String readString(byte[] data, int[] pos, int maxBytes) {
        if (data == null) {
            return null;
        }
        int len = readVarInt(data, pos);
        if (len < 0 || len > maxBytes || pos[0] + len > data.length) {
            return null;
        }
        String s = new String(data, pos[0], len, StandardCharsets.UTF_8);
        pos[0] += len;
        return s;
    }

    private static String readString(byte[] data, int at, int maxBytes) {
        return readString(data, new int[]{at}, maxBytes);
    }

    /** VarInt at {@code pos[0]}, or -1 when it is cut off or longer than 5 bytes. */
    static int readVarInt(byte[] data, int[] pos) {
        int value = 0;
        for (int i = 0; i < 5; i++) {
            if (pos[0] >= data.length) {
                return -1;
            }
            byte b = data[pos[0]++];
            value |= (b & 0x7F) << (7 * i);
            if ((b & 0x80) == 0) {
                return value;
            }
        }
        return -1;
    }

    private static boolean printable(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F || c == '§') {
                return false;
            }
        }
        return true;
    }

    /**
     * Control and color characters as '?', so a brand cannot color or break an alert line; unreadable bytes (null) as
     * "?".
     */
    private static String clean(String s) {
        if (s == null) {
            return "?";
        }
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c < 0x20 || c == 0x7F || c == '§' ? '?' : c);
        }
        return b.toString();
    }

    private static String cut(String s) {
        return s.length() <= MAX_NAME ? s : s.substring(0, MAX_NAME) + "...";
    }

    // ---- results (any thread) -----------------------------------------------------------------------------------

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type.family().equals("Client");
    }

    /** One line about the client: guess, brand, Forge mods, channels. Any thread. */
    public String summary() {
        return summary;
    }

    /** The brand as sent (cleaned), or null. Network thread. */
    public String brand() {
        return brand;
    }

    /** The Forge mod list ("id version"), or null when none arrived. Network thread. */
    public List<String> mods() {
        return mods;
    }

    public long failures(CheckType type) {
        return sub(type).failures();
    }

    public int violations(CheckType type) {
        return sub(type).violations();
    }

    private SubCheck sub(CheckType type) {
        switch (type) {
            case CLIENT_A:
                return brandCheck;
            case CLIENT_B:
                return modCheck;
            case CLIENT_C:
                return channelCheck;
            case CLIENT_E:
                return versionCheck;
            case CLIENT_F:
                return versionSpoofCheck;
            case CLIENT_G:
                return settingsCheck;
            case CLIENT_H:
                return borrowedCheck;
            case CLIENT_I:
                return scoreCheck;
            default:
                return spoofCheck;
        }
    }
}
