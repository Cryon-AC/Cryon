package com.rajozost.anticheat.core.check.client;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.version.Protocols;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * ClientA-J: what the client says about itself in plugin messages ({@code C17 CustomPayload}) and when asked. See
 * {@code docs/checks/client.md}.
 */
public final class ClientChecks extends CheckFamily implements PlayerContext.TickListener {

    /** The 1.8 - 1.8.9 protocol. */
    public static final int PROTOCOL_1_8 = 47;
    /** Forge's handshake channel; Forge 1.8.9 registers it at login (NetworkDispatcher). */
    public static final String FML_HANDSHAKE = "FML|HS";
    /** The 1.8 brand channel. */
    public static final String BRAND = "MC|Brand";
    /** Client ticks after the first one for the brand to arrive, and after the brand for Forge's channels. */
    static final int SETTLE_TICKS = 100;
    static final int MAX_BRAND_LENGTH = 128;
    static final int MAX_MODS = 512;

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
    // How ClientE describes the version and what judges it, unless onVersion says it.
    private static final String VIA_HOW = "through ViaVersion: judged by its own version's rules";
    private static final String UNKNOWN_HOW = "through ViaVersion: only ReachA/B and HitboxA/B judge this client";

    private final Supplier<ClientRules> rules;
    private final ClientIdentity client = new ClientIdentity();
    private final ClientScore score;
    private final SubCheck brandCheck = sub(CheckType.CLIENT_A);
    private final SubCheck modCheck = sub(CheckType.CLIENT_B);
    private final SubCheck channelCheck = sub(CheckType.CLIENT_C);
    private final SubCheck spoofCheck = sub(CheckType.CLIENT_D);
    private final SubCheck versionCheck = sub(CheckType.CLIENT_E);
    private final SubCheck versionSpoofCheck = sub(CheckType.CLIENT_F);
    private final SubCheck settingsCheck = sub(CheckType.CLIENT_G);
    private final SubCheck borrowedCheck = sub(CheckType.CLIENT_H);
    private final SubCheck textCheck = sub(CheckType.CLIENT_J);
    private final ClientQuestions questions = new ClientQuestions();
    /** The client must send a brand and its settings: a 1.8 one, or a 1.20.2+ one that joined under this instance. */
    private boolean expectBrand;
    /** On a modern server: another version is no news, Forge has no mod list here, and the options have other values. */
    private boolean modern;
    /** The protocol the client joined with (47 = 1.8.x), or -1 when unknown. */
    private int protocol;
    private String versionName;
    /** The end of ClientE's text as onVersion gave it, else null. */
    private String versionHow;
    private boolean versionReported;

    /** The first brand exactly as sent (null when it was not a string), to tell a resend from a new brand. */
    private String firstBrand;
    private int brands;
    private final Set<String> flaggedChannels = new LinkedHashSet<>();
    private String forgeVersion;
    private boolean probeWanted;
    private boolean probeSent;
    private int ticks;
    private int brandTick = -1;
    private int reported;
    private int reportedSettings;
    private boolean settings;
    private boolean settled;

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
        super(config, sink, CheckType.CLIENT_A, CheckType.CLIENT_B, CheckType.CLIENT_C, CheckType.CLIENT_D,
                CheckType.CLIENT_E, CheckType.CLIENT_F, CheckType.CLIENT_G, CheckType.CLIENT_H, CheckType.CLIENT_I,
                CheckType.CLIENT_J);
        this.rules = rules;
        this.score = new ClientScore(sub(CheckType.CLIENT_I), rules);
        this.expectBrand = protocol == PROTOCOL_1_8;
        this.protocol = protocol;
        this.versionName = versionName == null ? Protocols.name(protocol) : versionName;
    }

    /**
     * For a client on a modern server, whose own channels come by their 1.8 names. {@code joined}: it joined while the
     * server listened. A 1.20.2+ client then told its brand and settings before the session began.
     */
    public static ClientChecks onModernServer(Supplier<CheckConfig> config, Supplier<ClientRules> rules,
                                              ViolationSink sink, int protocol, boolean joined) {
        ClientChecks checks = new ClientChecks(config, rules, sink, protocol, null);
        checks.modern = true;
        checks.versionReported = true;
        checks.expectBrand = joined && protocol >= Protocols.V1_20_2;
        return checks;
    }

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
        if (channel.equals(ModList.CHANNEL)) {
            onOwnModList(player, data);
            return;
        }
        // A message on a channel it never registered counts like a registration (the channel is in use).
        channel(player, channel);
    }

    /**
     * The client's settings ({@code C15}): locale, view distance and the raw skin-part byte. Vanilla 1.8.9 writes them
     * in {@code handleJoinGame} (before the brand) and again whenever an option changes. Judged for 1.8 clients only;
     * a Via translation writes its own values. On a modern server a resource pack may bring languages and a mod longer
     * views, so there only the skin parts are judged, which are still seven.
     */
    public void onSettings(PlayerContext player, String locale, int viewDistance, int skinParts) {
        settings = true;
        if (!expectBrand) {
            return;
        }
        if (!modern && !PayloadText.languageCode(locale)) {
            settings(player, G_LOCALE, "locale '" + (locale == null ? "" : PayloadText.cut(PayloadText.clean(locale)))
                    + "' is no language code (1.8.9 sends e.g. 'en_US')");
        }
        if (!modern && (viewDistance < MIN_VIEW || viewDistance > MAX_VIEW)) {
            settings(player, G_VIEW, "view distance " + viewDistance + " outside the 1.8.9 slider (" + MIN_VIEW + "-"
                    + MAX_VIEW + ")");
        }
        if ((skinParts & ~SKIN_PARTS) != 0) {
            settings(player, G_SKIN, "skin parts 0x" + Integer.toHexString(skinParts & 0xFF)
                    + " has a bit no release has");
        }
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
        if (!client.addChannel(name)) {
            return;
        }
        if (name.equals(FML_HANDSHAKE)) {
            probeWanted = true;
        }
        if ("vanilla".equals(client.brand())) {
            judgeVanilla(player);
        }
        String hit = rules.get().forbiddenChannel(name);
        String shown = PayloadText.cut(name);
        if (hit != null && flaggedChannels.add(shown)) {
            report(player, channelCheck, "channel '" + shown + "' (matches '" + hit + "')");
        }
    }

    private void onBrand(PlayerContext player, byte[] data) {
        String b = PayloadText.readString(data, 0, MAX_BRAND_LENGTH * 4);
        brands++;
        if (brands > 1) {
            // The client sends its brand on every JoinGame (handleJoinGame); a proxy that sends JoinGame again on a
            // server switch (Velocity) makes it repeat the same bytes. Only a changed brand is a second identity.
            if (b == null ? firstBrand == null : b.equals(firstBrand)) {
                return;
            }
            spoof(player, D_TWICE, "sent a second brand '" + PayloadText.cut(PayloadText.clean(b)) + "' (first '"
                    + client.brand() + "')");
            return;
        }
        brandTick = ticks;
        firstBrand = b;
        if (b == null) {
            client.brand("?");
            spoof(player, D_TEXT, "brand is not a 1.8 string (" + (data == null ? 0 : data.length) + " bytes)");
            return;
        }
        String brand = PayloadText.cut(PayloadText.clean(b));
        client.brand(brand);
        if (b.isEmpty() || b.length() > MAX_BRAND_LENGTH || !PayloadText.printable(b)) {
            spoof(player, D_TEXT, "brand '" + brand + "' is empty, too long or has control/color characters");
        } else if (!b.equals("vanilla") && b.trim().equalsIgnoreCase("vanilla")) {
            spoof(player, D_CASE, "brand '" + brand + "' is not vanilla's exact 'vanilla'");
        }
        if (b.equals("vanilla")) {
            judgeVanilla(player);
        }
        String hit = rules.get().forbiddenBrand(b);
        if (hit != null) {
            report(player, brandCheck, "brand '" + brand + "' (matches '" + hit + "')");
        }
    }

    /** The brand of a client without mods. */
    private void judgeVanilla(PlayerContext player) {
        if (client.forgeChannel()) {
            spoof(player, D_VANILLA_FORGE, "brand 'vanilla' but registered Forge's FML|HS");
        } else if (modern && client.loaderChannel() != null) {
            spoof(player, D_VANILLA_FORGE, "brand 'vanilla' but registered " + client.loaderChannel()
                    + ", which only a mod loader does");
        }
    }

    /** The list a 26.4.1 client sends unasked. */
    private void onOwnModList(PlayerContext player, byte[] data) {
        List<String> ids = ModList.read(data);
        if (ids == null) {
            spoof(player, D_MODLIST, "malformed mod list");
            return;
        }
        if (ids.isEmpty() || client.mods() != null) {
            return;
        }
        List<String> shown = new ArrayList<>(ids.size());
        for (String id : ids) {
            shown.add(PayloadText.cut(PayloadText.clean(id)));
        }
        client.mods(Collections.unmodifiableList(shown));
        for (int i = 0; i < shown.size(); i++) {
            String hit = rules.get().forbiddenMod(ids.get(i));
            if (hit != null) {
                report(player, modCheck, "mod " + shown.get(i) + " (matches '" + hit + "')");
            }
        }
        if ("vanilla".equals(client.brand())) {
            spoof(player, D_VANILLA_FORGE, "brand 'vanilla' but a list of " + shown.size() + " mods");
        }
    }

    private void onModList(PlayerContext player, byte[] data) {
        if (client.mods() != null) {
            return;
        }
        int[] pos = {1};
        int count = PayloadText.readVarInt(data, pos);
        if (count < 0 || count > MAX_MODS) {
            spoof(player, D_MODLIST, "malformed Forge mod list (" + count + " mods)");
            return;
        }
        List<String> list = new ArrayList<>(count);
        ClientRules r = rules.get();
        List<String> forbidden = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String id = PayloadText.readString(data, pos, 256);
            String version = PayloadText.readString(data, pos, 256);
            if (id == null || version == null) {
                spoof(player, D_MODLIST, "malformed Forge mod list (entry " + (i + 1) + " of " + count + ")");
                return;
            }
            String shown = PayloadText.cut(PayloadText.clean(id)) + " " + PayloadText.cut(PayloadText.clean(version));
            list.add(shown);
            if (id.equals("Forge") && forgeVersion == null) {
                forgeVersion = PayloadText.cut(PayloadText.clean(version));
            }
            String hit = r.forbiddenMod(id);
            if (hit != null) {
                forbidden.add(shown + " (matches '" + hit + "')");
            }
        }
        client.mods(Collections.unmodifiableList(list));
        for (String f : forbidden) {
            report(player, modCheck, "Forge mod " + f);
        }
        String forge = forgeVersion;
        if (forge != null && protocol >= 0) {
            int family = VersionFamily.ofForge(forge);
            if (family != 0 && family != VersionFamily.ofProtocol(protocol)) {
                report(player, versionSpoofCheck, "Forge " + forge + " is for Minecraft " + VersionFamily.name(family)
                        + ", but the client joined as " + versionName + " (version switcher, e.g. ViaMCP)");
            }
        }
    }

    /**
     * The questions the platform sends now, together and in this order, for forbidden mods (ClientJ) or the debug modifier
     * key; empty: none. After each tick, on the network thread. Not for a client that takes no such name (before 1.19.4),
     * nor a Bedrock one, which would show the window.
     */
    public List<ModQuestion> takeModQuestions(PlayerContext player) {
        List<ModQuestion> now = questions.take(player, rules.get());
        if (!now.isEmpty() && questions.mods.asked() && !questions.mods.done()) {
            client.asked("not answered");
        }
        return now;
    }

    /** The client names an item on an anvil: true if that answers our question, which the server never asked. */
    public boolean onItemName(PlayerContext player, String name) {
        if (!questions.answer(player, name)) {
            return false;
        }
        if (questions.modsTold()) {
            client.asked(questions.mods.names());
            for (String[] text : questions.mods.found()) {
                report(player, textCheck, "has " + text[0] + " (" + ModQuestions.describe(text) + ")");
            }
        }
        return true;
    }

    private boolean mayBeAsked() {
        String brand = client.brand();
        return modern && protocol >= Protocols.V1_19_4 && brand != null && !brand.regionMatches(true, 0, "geyser", 0, 6)
                && textCheck.settings().enabled && rules.get().modTexts.length > 0;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        questions.after(player, mayBeAsked());
        if (!versionReported) {
            versionReported = true;
            if (protocol == Protocols.UNKNOWN) {
                // PacketEvents does not know it (a snapshot, or a release newer than it): not judged like 1.8.
                report(player, versionCheck, "joined with an unknown version "
                        + (versionHow == null ? UNKNOWN_HOW : versionHow));
            } else if (protocol != PROTOCOL_1_8 && VersionFamily.ofProtocol(protocol) != VersionFamily.V1_7) {
                report(player, versionCheck, "joined as " + versionName + " (protocol " + protocol + ") "
                        + (versionHow == null ? VIA_HOW : versionHow));
            }
        }
        if (settled) {
            return;
        }
        ticks++;
        String brand = client.brand();
        if (brand == null) {
            if (ticks > SETTLE_TICKS) {
                if (expectBrand) {
                    spoof(player, D_NO_BRAND, "no brand" + (modern ? " " : " (MC|Brand) ") + SETTLE_TICKS + " ticks after joining");
                }
                settle(player);
            }
            return;
        }
        if (ticks - brandTick > SETTLE_TICKS) {
            if (brand.startsWith("fml,") && !client.forgeChannel()) {
                spoof(player, D_FORGE_NO_CHANNEL, "brand '" + brand + "' but never registered Forge's FML|HS");
            }
            String[] expected = expectBrand && !modern ? rules.get().expectedChannel(brand) : null;
            if (expected != null && !client.hasChannel(expected[1])) {
                report(player, borrowedCheck, "brand '" + brand + "' (matches '" + expected[0]
                        + "') but no channel with '" + expected[1] + "' " + SETTLE_TICKS
                        + " ticks after it: the brand is borrowed");
            }
            settle(player);
        }
    }

    private void settle(PlayerContext player) {
        if (expectBrand && !settings) {
            settings(player, G_NONE, "no settings" + (modern ? " " : " (C15) ") + SETTLE_TICKS + " ticks after joining");
        }
        settled = true;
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
        client.probed();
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
        if (!check.settings().enabled) {
            return;
        }
        check.fail(player, 0.0D, detail + "; client: " + client.summary());
        score.add(player, check.type, detail, client.summary());
    }

    // ---- results (any thread) -----------------------------------------------------------------------------------

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type.family().equals("Client");
    }

    /** One line about the client: guess, brand, Forge mods, channels. Any thread. */
    public String summary() {
        return client.summary();
    }

    /** ClientI's points so far. Network thread. */
    public int score() {
        return score.score();
    }

    /** The brand as sent (cleaned), or null. Network thread. */
    public String brand() {
        return client.brand();
    }

    /** The Forge mod list ("id version") or a 26.4.1 client's own (ids), or null when none arrived. Network thread. */
    public List<String> mods() {
        return client.mods();
    }
}
