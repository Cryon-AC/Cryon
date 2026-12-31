package com.rajozost.anticheat.core.check.client;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * What ClientA-C look for: forbidden brands, Forge mod ids and plugin channels, each a list of case-insensitive
 * substrings, plus what clients are asked for (Forge's mod list, ClientJ's texts). Immutable; read from {@code config.yml} section
 * {@code client}. See {@code docs/checks/client.md}.
 */
public final class ClientRules {

    /**
     * Names of public 1.8 cheat clients. A brand is plain text, so this only catches clients that send their own name;
     * vanilla always sends {@code vanilla} and Forge {@code fml,forge}.
     */
    public static final List<String> DEFAULT_BRANDS = Collections.unmodifiableList(Arrays.asList(
            "wurst", "liquidbounce", "sigma", "jigsaw", "huzuni", "wolfram", "aristois", "novoline", "vape"));
    /** Ids of cheat mods (X-ray, freecam, aura, aim, clickers). Any part of the id matches. */
    public static final List<String> DEFAULT_MODS = Collections.unmodifiableList(Arrays.asList(
            "xray", "freecam", "killaura", "aimbot", "aimassist", "autoclick", "triggerbot", "wurst", "liquidbounce",
            "vape", "cheat", "meteor-client", "thunderhack", "autoaim", "autototem", "cheststealer"));
    /** Plugin channels: World Downloader ({@code WDL|INIT}, from 1.13 {@code wdl:init}) and cheat-client names. */
    public static final List<String> DEFAULT_CHANNELS = Collections.unmodifiableList(Arrays.asList(
            "wdl|", "wdl:", "wurst", "liquidbounce", "vape"));

    /**
     * ClientH: a brand (part, case-insensitive) and the channel part the real client registers at every join.
     * Lunar Client registers {@code lunar:apollo} (older builds {@code Lunar-Client}, {@code lunarclient:pm}).
     */
    public static final List<String> DEFAULT_BRAND_CHANNELS = Collections.unmodifiableList(Arrays.asList(
            "lunarclient=lunar"));
    /**
     * ClientJ: {@code name=key}, a mod and the key of a text in its own language file ({@code en_us.json}), which a client
     * without it does not know; {@code name=bind:key}, a mod and the name of a key binding it registers. Read from the mods' files of 2026-12-31.
     */
    public static final List<String> DEFAULT_MOD_TEXTS = Collections.unmodifiableList(Arrays.asList(
            "Meteor Client=key.meteor-client.open-gui",
            "ThunderHack=descriptions.combat.aura",
            "AutoAim=key.autoaim.toggle",
            "Midnight Assist=key.midnight-assist.toggle",
            "Motor Assistance=key.motorassistancemod.toggle",
            "AutoTotem=key.autototem.toggle",
            "AutoTotem=key.auto_totem.toggle",
            "AutoTotem=key.auto-totem.toggle",
            "ChestStealer=key.cheststealer.toggle",
            "AutoClicker=key.simpleautoclicker.toggle",
            "AutoClicker=key.autoclicker-rinf.toggleacf",
            "AutoClicker=auto_clicker.key.toggle-functionality",
            "AutoAttack=key.auto_attack.toggleAttack",
            "AutoAttack=key.autoattack.auto_attack_toggle",
            "FastPlace=key.fastplace_extras.toggle_fastplace",
            "FastPlace=key.fastplace.cycle_delay",
            "XRay=xray.config.toggle",
            "XRay=key.xtoxray.toggle",
            "XRay=key.xray-orevision.toggle",
            "Freecam=key.freecam.toggle",
            "Freecam=key.easy-freecam.toggle_freecam",
            "Spear Helper=key.spearhelper.swap_click",
            "Auto TNT Cart=key.autotntcart.trigger",
            "UI Utils=bind:Restore Screen",
            "AutoClicker=bind:key.autoclick.toggle",
            "AutoClicker=bind:key.blokmacro.toggle",
            "AutoClicker=bind:key.afkautoclicker.toggle",
            "AutoAttack=bind:key.autoattack.toggle",
            "AutoTotem=bind:key.autototem.toggle",
            "FastPlace=bind:Fast Block Placement"));
    /** ClientI: points at which the client tells together become one alert. */
    public static final int DEFAULT_SCORE_THRESHOLD = 3;

    public static final ClientRules DEFAULTS = new ClientRules(DEFAULT_BRANDS, DEFAULT_MODS, DEFAULT_CHANNELS, true);

    private final String[] brands;
    private final String[] mods;
    private final String[] channels;
    /** Ask clients that register {@code FML|HS} for their mod list (Forge handshake reset + server hello). */
    public final boolean forgeModList;
    /** ClientH pairs: {@code brandChannels[i][0]} in the brand needs a channel containing {@code [i][1]}. */
    private final String[][] brandChannels;
    /** ClientI: score (sum of the tells' points) that raises the alert; 0 or less turns ClientI off. */
    public final int scoreThreshold;
    /** ClientJ: {@code {mod, key}}; empty: no client is asked. */
    final String[][] modTexts;

    public ClientRules(List<String> brands, List<String> mods, List<String> channels, boolean forgeModList) {
        this(brands, mods, channels, forgeModList, DEFAULT_BRAND_CHANNELS, DEFAULT_SCORE_THRESHOLD, DEFAULT_MOD_TEXTS);
    }

    public ClientRules(List<String> brands, List<String> mods, List<String> channels, boolean forgeModList,
                       List<String> brandChannels, int scoreThreshold, List<String> modTexts) {
        this.brands = clean(brands);
        this.mods = clean(mods);
        this.channels = clean(channels);
        this.forgeModList = forgeModList;
        this.brandChannels = pairs(Arrays.asList(clean(brandChannels)));
        this.scoreThreshold = scoreThreshold;
        this.modTexts = pairs(modTexts);
    }

    /** What {@code from} asks no client for. */
    private ClientRules(ClientRules from) {
        this.brands = from.brands;
        this.mods = from.mods;
        this.channels = from.channels;
        this.forgeModList = false;
        this.brandChannels = from.brandChannels;
        this.scoreThreshold = from.scoreThreshold;
        this.modTexts = new String[0][];
    }

    /** The same rules, without asking any client for its mods. */
    public ClientRules withoutQuestions() {
        return new ClientRules(this);
    }

    /** The {@code left=right} ones of them. */
    private static String[][] pairs(List<String> in) {
        List<String[]> pairs = new ArrayList<>();
        for (String s : in == null ? Collections.<String>emptyList() : in) {
            int eq = s == null ? -1 : s.indexOf('=');
            if (eq > 0 && eq < s.length() - 1) {
                pairs.add(new String[]{s.substring(0, eq).trim(), s.substring(eq + 1).trim()});
            }
        }
        return pairs.toArray(new String[0][]);
    }

    /**
     * ClientH: the channel part the client named by this brand always registers, or null when the brand names no
     * such client. {@code [0]} is the brand pattern, {@code [1]} the channel part.
     */
    public String[] expectedChannel(String brand) {
        if (brand == null) {
            return null;
        }
        String b = brand.toLowerCase(Locale.ROOT);
        for (String[] p : brandChannels) {
            if (b.contains(p[0])) {
                return p;
            }
        }
        return null;
    }

    private static String[] clean(List<String> in) {
        List<String> out = new ArrayList<>();
        if (in != null) {
            for (String s : in) {
                if (s != null && !s.trim().isEmpty()) {
                    out.add(s.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        return out.toArray(new String[0]);
    }

    /** The first forbidden pattern found in the brand, or null. */
    public String forbiddenBrand(String brand) {
        return match(brands, brand);
    }

    /** The first forbidden pattern found in the mod id, or null. */
    public String forbiddenMod(String modId) {
        return match(mods, modId);
    }

    /** The first forbidden pattern found in the channel name, or null. */
    public String forbiddenChannel(String channel) {
        return match(channels, channel);
    }

    private static String match(String[] patterns, String value) {
        if (value == null || patterns.length == 0) {
            return null;
        }
        String v = value.toLowerCase(Locale.ROOT);
        for (String p : patterns) {
            if (v.contains(p)) {
                return p;
            }
        }
        return null;
    }
}
