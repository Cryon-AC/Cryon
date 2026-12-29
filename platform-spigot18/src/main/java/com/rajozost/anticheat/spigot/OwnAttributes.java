package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.attribute.Attribute;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.ClientSpeed;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.List;
import java.util.UUID;

/**
 * The attributes a modern server told its client about itself, with the values they have without modifiers: a respawn
 * that keeps no attributes ({@link ConnectionEvents#RESPAWN_KEEPS_ATTRIBUTES}, a death) gives the client a new player
 * with those, and the server repeats only what differs on its own new player. Network thread.
 */
final class OwnAttributes {

    private static final ResourceLocation SPRINTING = ResourceLocation.minecraft("sprinting");
    private static final ResourceLocation POWDER_SNOW = ResourceLocation.minecraft("powder_snow");
    /** The id of a modifier no check asks for by its id. */
    private static final UUID OTHER = new UUID(0L, 0L);
    private static final long[] NO_LONGS = {};
    private static final double[] NO_DOUBLES = {};
    private static final int[] NO_INTS = {};

    /** By {@code ConnectionEvents.ATTRIBUTE_}. */
    private static final Attribute[] KNOWN = new Attribute[ConnectionEvents.ATTRIBUTES];

    static {
        KNOWN[ConnectionEvents.ATTRIBUTE_ENTITY_RANGE] = Attributes.ENTITY_INTERACTION_RANGE;
        KNOWN[ConnectionEvents.ATTRIBUTE_BLOCK_RANGE] = Attributes.BLOCK_INTERACTION_RANGE;
        KNOWN[ConnectionEvents.ATTRIBUTE_SCALE] = Attributes.SCALE;
        KNOWN[ConnectionEvents.ATTRIBUTE_STEP_HEIGHT] = Attributes.STEP_HEIGHT;
        KNOWN[ConnectionEvents.ATTRIBUTE_SNEAKING_SPEED] = Attributes.SNEAKING_SPEED;
        KNOWN[ConnectionEvents.ATTRIBUTE_WATER_EFFICIENCY] = Attributes.WATER_MOVEMENT_EFFICIENCY;
        KNOWN[ConnectionEvents.ATTRIBUTE_MOVEMENT_EFFICIENCY] = Attributes.MOVEMENT_EFFICIENCY;
        KNOWN[ConnectionEvents.ATTRIBUTE_GRAVITY] = Attributes.GRAVITY;
        KNOWN[ConnectionEvents.ATTRIBUTE_JUMP_STRENGTH] = Attributes.JUMP_STRENGTH;
        KNOWN[ConnectionEvents.ATTRIBUTE_AIR_DRAG] = Attributes.AIR_DRAG_MODIFIER;
        KNOWN[ConnectionEvents.ATTRIBUTE_FRICTION] = Attributes.FRICTION_MODIFIER;
        KNOWN[ConnectionEvents.ATTRIBUTE_BOUNCINESS] = Attributes.BOUNCINESS;
        KNOWN[ConnectionEvents.ATTRIBUTE_ATTACK_SPEED] = Attributes.ATTACK_SPEED;
        KNOWN[ConnectionEvents.ATTRIBUTE_BLOCK_BREAK_SPEED] = Attributes.BLOCK_BREAK_SPEED;
        KNOWN[ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY] = Attributes.MINING_EFFICIENCY;
        KNOWN[ConnectionEvents.ATTRIBUTE_SUBMERGED_MINING_SPEED] = Attributes.SUBMERGED_MINING_SPEED;
    }

    private final double[] values = new double[ConnectionEvents.ATTRIBUTES];
    private final double[] plain = new double[ConnectionEvents.ATTRIBUTES];
    /** The last {@code movement_speed}, which the client changes itself: its base and modifiers, or none told yet. */
    private double speedBase = ClientSpeed.DEFAULT_BASE;
    private long[] speedMost = NO_LONGS;
    private long[] speedLeast = NO_LONGS;
    private double[] speedAmounts = NO_DOUBLES;
    private int[] speedOperations = NO_INTS;

    OwnAttributes() {
        for (int i = 0; i < plain.length; i++) {
            values[i] = plain[i] = ModernSelf.plain(i);
        }
    }

    /** The {@code ATTRIBUTE_} number, or -1 for one no check needs. */
    static int of(Attribute attribute) {
        for (int i = 0; i < KNOWN.length && attribute != null; i++) {
            if (KNOWN[i] == attribute) {
                return i;
            }
        }
        return -1;
    }

    void set(int attribute, double value, double plain) {
        values[attribute] = value;
        this.plain[attribute] = plain;
    }

    /** The server's {@code movement_speed} for the client. Rare: arrays are fine. */
    void speed(ConnectionEvents sink, long now, WrapperPlayServerUpdateAttributes.Property speed) {
        List<WrapperPlayServerUpdateAttributes.PropertyModifier> modifiers = speed.getModifiers();
        int n = modifiers.size();
        speedBase = speed.getValue();
        speedMost = new long[n];
        speedLeast = new long[n];
        speedAmounts = new double[n];
        speedOperations = new int[n];
        for (int i = 0; i < n; i++) {
            WrapperPlayServerUpdateAttributes.PropertyModifier m = modifiers.get(i);
            UUID id = id(m);
            speedMost[i] = id.getMostSignificantBits();
            speedLeast[i] = id.getLeastSignificantBits();
            speedAmounts[i] = m.getAmount();
            speedOperations[i] = m.getOperation().ordinal();
        }
        tellSpeed(sink, now);
    }

    /** The two modifiers the client sets itself, by the ids they had before 1.21 gave them names. */
    private static UUID id(WrapperPlayServerUpdateAttributes.PropertyModifier modifier) {
        ResourceLocation name = modifier.getName();
        if (SPRINTING.equals(name) || ClientSpeed.SPRINT.equals(modifier.getUUID())) {
            return ClientSpeed.SPRINT;
        }
        return POWDER_SNOW.equals(name) || ClientSpeed.FROST.equals(modifier.getUUID()) ? ClientSpeed.FROST : OTHER;
    }

    private void tellSpeed(ConnectionEvents sink, long now) {
        sink.serverMovementSpeed(now, speedBase, speedMost, speedLeast, speedAmounts, speedOperations);
    }

    /**
     * The client's new player. One that keeps no attributes has none of the modifiers: 1.21+ hand the values without
     * them over ({@code AttributeMap.assignBaseValues}), 1.20.5 and 1.20.6 start from the defaults. The core takes a new
     * player's speed for the default: what it has instead is told again. Returns whether anything was.
     */
    boolean respawn(ConnectionEvents sink, long now, int self, int protocol, boolean keeps) {
        boolean told = !keeps && dropModifiers(sink, now, self, protocol < Protocols.V1_21);
        if (speedMost.length > 0 || speedBase != ClientSpeed.DEFAULT_BASE) {
            tellSpeed(sink, now);
            told = true;
        }
        return told;
    }

    private boolean dropModifiers(ConnectionEvents sink, long now, int self, boolean defaults) {
        speedBase = defaults ? ClientSpeed.DEFAULT_BASE : speedBase;
        speedMost = NO_LONGS;
        speedLeast = NO_LONGS;
        speedAmounts = NO_DOUBLES;
        speedOperations = NO_INTS;
        boolean told = false;
        for (int i = 0; i < values.length; i++) {
            plain[i] = defaults ? ModernSelf.plain(i) : plain[i];
            if (values[i] != plain[i]) {
                values[i] = plain[i];
                sink.serverEntityAttribute(now, self, i, values[i]);
                told = true;
            }
        }
        return told;
    }
}
