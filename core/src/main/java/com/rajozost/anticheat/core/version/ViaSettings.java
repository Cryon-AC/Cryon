package com.rajozost.anticheat.core.version;

/**
 * The options of ViaVersion's {@code config.yml} that change what a 1.9+ client sends a 1.8 server or what it sees,
 * one bit each ({@code ConnectionEvents.clientViaSettings}). Defaults are ViaVersion 5.13's; a server without
 * ViaVersion reports nothing and the checks assume them. See {@code docs/research/modern-clients.md}, section 3.
 */
public final class ViaSettings {

    /** {@code use-1_8-hitbox-margin} (5.7.0+): 1.21.11+ items carry {@code attack_range} with a 0.1 margin. */
    public static final int HITBOX_MARGIN = 1;
    /** {@code shield-blocking}: up to 1.21.3 a sword block is an off-hand shield. */
    public static final int SHIELD_BLOCKING = 1 << 1;
    /** {@code no-delay-shield-blocking}: the main-hand use goes through at once. */
    public static final int NO_DELAY_SHIELD_BLOCKING = 1 << 2;
    /** {@code show-shield-when-sword-in-hand}. */
    public static final int SHIELD_WITH_SWORD = 1 << 3;
    /** {@code cancel-swing-in-inventory}: 1.16+ swings with a container open never arrive. */
    public static final int CANCEL_SWING_IN_INVENTORY = 1 << 4;
    /** {@code change-1_9-hitbox}: the server's own box of a sneaking 1.9+ player is 1.6 high. */
    public static final int CHANGE_1_9_HITBOX = 1 << 5;
    /** {@code change-1_14-hitbox}: the server's own box of a sneaking 1.14+ player is 1.5 high. */
    public static final int CHANGE_1_14_HITBOX = 1 << 6;
    /** {@code fix-low-snow-collision}: one snow layer has a box. */
    public static final int LOW_SNOW_COLLISION = 1 << 7;
    /** {@code vine-climb-fix}. */
    public static final int VINE_CLIMB_FIX = 1 << 8;
    /** {@code serverside-blockconnections}: ViaVersion computes fence, pane and wall joins. */
    public static final int BLOCK_CONNECTIONS = 1 << 9;
    /** {@code prevent-collision}: 1.9+ players are not pushed by others. */
    public static final int PREVENT_COLLISION = 1 << 10;
    /** {@code emulate-negative-jump-boost}: 1.20.5+. */
    public static final int NEGATIVE_JUMP_BOOST = 1 << 11;
    /** {@code fix-1_21-placement-rotation}: the {@code C06} before each 1.21+ use-item packet. */
    public static final int PLACEMENT_ROTATION = 1 << 12;
    /** {@code simulate-pt}: idle filler packets. */
    public static final int SIMULATE_PT = 1 << 13;
    /** {@code nms-player-ticking}: the server ticks an idle 1.9+ player itself. */
    public static final int NMS_PLAYER_TICKING = 1 << 14;
    /** {@code use-1_15-instant-respawn}: 1.15+ clients respawn at once, without the death screen. */
    public static final int INSTANT_RESPAWN = 1 << 15;
    /** Not an option: ViaVersion runs on the proxy that named the client, and nothing here reads what it drops. */
    public static final int ON_PROXY = 1 << 16;

    /** The {@code config.yml} key of each bit, in bit order. */
    private static final String[] KEYS = {
            "use-1_8-hitbox-margin", "shield-blocking", "no-delay-shield-blocking", "show-shield-when-sword-in-hand",
            "cancel-swing-in-inventory", "change-1_9-hitbox", "change-1_14-hitbox", "fix-low-snow-collision",
            "vine-climb-fix", "serverside-blockconnections", "prevent-collision", "emulate-negative-jump-boost",
            "fix-1_21-placement-rotation", "simulate-pt", "nms-player-ticking", "use-1_15-instant-respawn"};

    /** ViaVersion 5.13's defaults. */
    public static final int DEFAULTS = HITBOX_MARGIN | SHIELD_BLOCKING | CANCEL_SWING_IN_INVENTORY | BLOCK_CONNECTIONS
            | PREVENT_COLLISION | NEGATIVE_JUMP_BOOST | PLACEMENT_ROTATION | SIMULATE_PT | NMS_PLAYER_TICKING;

    /** On a proxy: no server's player to tick there. */
    public static final int PROXIED = ON_PROXY | DEFAULTS & ~NMS_PLAYER_TICKING;

    /** Every bit. */
    public static final int ALL = (1 << KEYS.length) - 1 | ON_PROXY;

    private ViaSettings() {
    }

    /** How many options there are (bits 0 to {@code count() - 1}). */
    public static int count() {
        return KEYS.length;
    }

    /** The {@code config.yml} key of bit {@code index}. */
    public static String key(int index) {
        return KEYS[index];
    }

    /**
     * With these options ViaVersion's idle filler never reaches the server: the server ticks an idle player itself, or
     * no one does.
     */
    public static boolean hidesIdleFiller(int settings) {
        return (settings & NMS_PLAYER_TICKING) != 0 || (settings & SIMULATE_PT) == 0;
    }

    /** The options that differ from {@link #DEFAULTS} as {@code key=value}, comma separated, or "defaults". */
    public static String differences(int settings) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < KEYS.length; i++) {
            int bit = 1 << i;
            if ((settings & bit) != (DEFAULTS & bit)) {
                if (out.length() > 0) {
                    out.append(", ");
                }
                out.append(KEYS[i]).append('=').append((settings & bit) != 0);
            }
        }
        return out.length() == 0 ? "defaults" : out.toString();
    }
}
