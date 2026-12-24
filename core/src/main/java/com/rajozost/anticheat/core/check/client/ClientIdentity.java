package com.rajozost.anticheat.core.check.client;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** What the client said it is: brand, plugin channels and Forge mods, and the one line about them. */
final class ClientIdentity {

    static final int MAX_CHANNELS = 64;

    private final Set<String> channels = new LinkedHashSet<>();
    private String brand;
    private List<String> mods;
    private boolean forgeChannel;
    private boolean probed;
    private volatile String summary = "no brand yet";

    /** The brand as sent (cleaned), or null. */
    String brand() {
        return brand;
    }

    void brand(String brand) {
        this.brand = brand;
        update();
    }

    /** The Forge mod list ("id version"), or null when none arrived. */
    List<String> mods() {
        return mods;
    }

    void mods(List<String> mods) {
        this.mods = mods;
        update();
    }

    /** False when the channel is known already, or there are too many. */
    boolean addChannel(String name) {
        if (channels.size() >= MAX_CHANNELS || channels.contains(name)) {
            return false;
        }
        forgeChannel |= name.equals(ClientChecks.FML_HANDSHAKE);
        channels.add(PayloadText.cut(name));
        update();
        return true;
    }

    /** It registered Forge's handshake channel. */
    boolean forgeChannel() {
        return forgeChannel;
    }

    boolean hasChannel(String part) {
        for (String c : channels) {
            if (c.toLowerCase(Locale.ROOT).contains(part)) {
                return true;
            }
        }
        return false;
    }

    /** The server asked for the Forge mod list. */
    void probed() {
        probed = true;
        update();
    }

    /** One line about the client: guess, brand, Forge mods, channels. Any thread. */
    String summary() {
        return summary;
    }

    private void update() {
        StringBuilder b = new StringBuilder();
        b.append(label());
        b.append(", brand '").append(brand == null ? "-" : brand).append('\'');
        if (mods != null) {
            b.append(", ").append(mods.size()).append(" Forge mods");
        } else if (probed) {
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
}
