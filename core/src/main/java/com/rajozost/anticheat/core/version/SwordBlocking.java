package com.rajozost.anticheat.core.version;

/**
 * What a sword block ({@code C08} face 255 with a sword in hand) is on the client that sent it. The 1.8 server only
 * knows the 1.8 block; a 1.9+ client has no sword block of its own and blocks through what ViaVersion gives it
 * (ViaVersion {@code WorldPacketRewriter1_9} {@code USE_ITEM}, {@code BlockItemPacketRewriter1_21_4} and
 * {@code 1_21_5}; {@code docs/CLIENT-1.9.md}, "Sword blocking").
 */
public final class SwordBlocking {

    /** 1.7 and 1.8: the sword in the main hand blocks from its {@code C08} on. */
    public static final int VANILLA = 0;
    /**
     * 1.9-1.21.3 (and 1.21.4 before ViaVersion 5.2.1) with ViaVersion's shield patch: ViaVersion puts a shield in the
     * client's off hand, and the client blocks with that shield. Which of the client's two {@code USE_ITEM}s becomes
     * the 1.8 {@code C08} depends on {@code no-delay-shield-blocking}; the shield is taken away at a release and given
     * back with the next block, each with a packet of ViaVersion's own the server never sees.
     */
    public static final int VIA_SHIELD = 1;
    /**
     * 1.21.4+ with ViaVersion 5.2.1+: the sword itself blocks on the client (1.21.4: a consumable with the block
     * animation, 1.21.5+: the {@code blocks_attacks} component), in the main hand, as on 1.8.
     */
    public static final int VIA_SWORD = 2;
    /**
     * A sword {@code C08} starts nothing the server can rely on: ViaVersion's {@code shield-blocking} is off (the client
     * sends one every 4 ticks while the key is held), or ViaVersion is not on this server and its settings are unknown.
     */
    public static final int NONE = 3;

    /** Feature bit: ViaVersion on this server has {@code shield-blocking} on (its default). */
    public static final int SHIELD_PATCH = 1;
    /** Feature bit: ViaVersion on this server is 5.2.1 or newer (blocking swords for 1.21.4+, no shield for them). */
    public static final int SWORD_ITEM = 2;

    private SwordBlocking() {
    }

    /**
     * The sword block of a client of {@code protocol} behind this server's ViaVersion with the {@code via} feature
     * bits ({@link #SHIELD_PATCH}, {@link #SWORD_ITEM}; 0 when unknown).
     */
    public static int of(int protocol, int via) {
        if (!Protocols.newerThan18(protocol)) {
            return VANILLA;
        }
        if (protocol >= Protocols.V1_21_4 && (via & SWORD_ITEM) != 0) {
            return VIA_SWORD;
        }
        return (via & SHIELD_PATCH) != 0 ? VIA_SHIELD : NONE;
    }
}
