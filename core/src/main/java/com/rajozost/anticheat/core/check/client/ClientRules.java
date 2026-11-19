package com.rajozost.anticheat.core.check.client;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * What ClientA-C look for: forbidden brands, Forge mod ids and plugin channels, each a list of case-insensitive
 * substrings, plus whether Forge clients are asked for their mod list. Immutable; read from {@code config.yml} section
 * {@code client}. See {@code docs/checks/client.md}.
 */
public final class ClientRules {

    /**
     * Names of public 1.8 cheat clients. A brand is plain text, so this only catches clients that send their own name;
     * vanilla always sends {@code vanilla} and Forge {@code fml,forge}.
     */
    public static final List<String> DEFAULT_BRANDS = Collections.unmodifiableList(Arrays.asList(
            "wurst", "liquidbounce", "sigma", "jigsaw", "huzuni", "wolfram", "aristois", "novoline", "vape"));
    /** Forge mod ids of cheat mods (X-ray, freecam, aura, aim, clickers). Any part of the id matches. */
    public static final List<String> DEFAULT_MODS = Collections.unmodifiableList(Arrays.asList(
            "xray", "freecam", "killaura", "aimbot", "aimassist", "autoclick", "triggerbot", "wurst", "liquidbounce",
            "vape", "cheat"));
    /** Plugin channels: World Downloader ({@code WDL|INIT}, {@code WDL|CONTROL}) and cheat-client names. */
    public static final List<String> DEFAULT_CHANNELS = Collections.unmodifiableList(Arrays.asList(
            "wdl|", "wurst", "liquidbounce", "vape"));

    public static final ClientRules DEFAULTS = new ClientRules(DEFAULT_BRANDS, DEFAULT_MODS, DEFAULT_CHANNELS, true);

    private final String[] brands;
    private final String[] mods;
    private final String[] channels;
    /** Ask clients that register {@code FML|HS} for their mod list (Forge handshake reset + server hello). */
    public final boolean forgeModList;

    public ClientRules(List<String> brands, List<String> mods, List<String> channels, boolean forgeModList) {
        this.brands = clean(brands);
        this.mods = clean(mods);
        this.channels = clean(channels);
        this.forgeModList = forgeModList;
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
