package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.ClientSpeed;
import com.rajozost.anticheat.core.version.Protocols;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The scale, both reaches and the step height of the new player after a respawn that keeps no attributes. */
class OwnAttributesTest {

    private static final int SELF = 1;

    private static PlayerContext player(int protocol) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
        ctx.serverVersion(0L, Protocols.V1_21_11);
        ctx.clientVersion(0L, protocol);
        ctx.serverJoinGame(0L, SELF);
        return ctx;
    }

    private static void set(OwnAttributes own, PlayerContext ctx, int attribute, double value, double plain) {
        own.set(attribute, value, plain);
        ctx.serverEntityAttribute(1L, SELF, attribute, value);
    }

    private static double range(PlayerContext ctx) {
        ctx.serverTransaction(3L, 0, (short) -1, false);
        ctx.clientTransaction(4L, 0, (short) -1, true);
        return ctx.modernSelf().entityRange(-1L);
    }

    @Test
    void from121TheValueWithoutModifiersStays() {
        PlayerContext ctx = player(Protocols.V1_21_11);
        OwnAttributes own = new OwnAttributes();
        set(own, ctx, ConnectionEvents.ATTRIBUTE_ENTITY_RANGE, 6.0D, 4.0D); // a base of 4 and a modifier
        assertEquals(true, own.respawn(ctx, 2L, SELF, Protocols.V1_21_11, false));
        assertEquals(4.0D, range(ctx));
        assertEquals(false, own.respawn(ctx, 5L, SELF, Protocols.V1_21_11, false));
    }

    @Test
    void theReachToBlocksFollowsTheSameRules() {
        PlayerContext ctx = player(Protocols.V1_21_11);
        OwnAttributes own = new OwnAttributes();
        set(own, ctx, ConnectionEvents.ATTRIBUTE_BLOCK_RANGE, 8.0D, 5.0D); // a base of 5 and a modifier
        assertEquals(true, own.respawn(ctx, 2L, SELF, Protocols.V1_21_11, false));
        assertEquals(3.0D, range(ctx)); // answers the respawn's transaction
        assertEquals(5.0D, ctx.modernSelf().blockRange());

        ctx = player(Protocols.V1_20_5);
        own = new OwnAttributes();
        set(own, ctx, ConnectionEvents.ATTRIBUTE_BLOCK_RANGE, 8.0D, 5.0D);
        assertEquals(true, own.respawn(ctx, 2L, SELF, Protocols.V1_20_5, false));
        assertEquals(3.0D, range(ctx));
        assertEquals(4.5D, ctx.modernSelf().blockRange());
        assertEquals(false, own.respawn(ctx, 5L, SELF, Protocols.V1_20_5, false));
    }

    @Test
    void before121TheDefaultsAreBack() {
        PlayerContext ctx = player(Protocols.V1_20_5);
        OwnAttributes own = new OwnAttributes();
        set(own, ctx, ConnectionEvents.ATTRIBUTE_ENTITY_RANGE, 6.0D, 4.0D);
        set(own, ctx, ConnectionEvents.ATTRIBUTE_SCALE, 2.0D, 2.0D);
        set(own, ctx, ConnectionEvents.ATTRIBUTE_STEP_HEIGHT, 1.0D, 0.6D);
        assertEquals(true, own.respawn(ctx, 2L, SELF, Protocols.V1_20_5, false));
        assertEquals(3.0D, range(ctx));
        assertEquals(0.6D, ctx.modernSelf().stepHeight().latest());
        assertEquals(1.0D, ctx.modernSelf().scale().latest());
    }

    @Test
    void nothingToSayWithoutModifiers() {
        PlayerContext ctx = player(Protocols.V1_21);
        OwnAttributes own = new OwnAttributes();
        set(own, ctx, ConnectionEvents.ATTRIBUTE_SCALE, 2.0D, 2.0D);
        assertEquals(false, own.respawn(ctx, 2L, SELF, Protocols.V1_21, false));
        assertEquals(2.0D, ctx.modernSelf().scale().latest());
    }

    @Test
    void anAttributeItDoesNotKnowIsNone() {
        assertEquals(-1, OwnAttributes.of(null));
        assertEquals(-1, OwnAttributes.of(Attributes.LUCK));
        assertEquals(ConnectionEvents.ATTRIBUTE_GRAVITY, OwnAttributes.of(Attributes.GRAVITY));
    }

    /** The core takes a new player's speed for the default: the bridge tells it again what the client really has. */
    @Test
    void theSpeedThatIsLeftIsToldAgain() {
        List<String> told = new ArrayList<>();
        ConnectionEvents sink = (ConnectionEvents) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, a) -> {
                    told.add(a[1] + " " + Arrays.toString((long[]) a[2]) + Arrays.toString((double[]) a[4])
                            + Arrays.toString((int[]) a[5]));
                    return null;
                });
        OwnAttributes own = new OwnAttributes();
        own.speed(sink, 1L, new WrapperPlayServerUpdateAttributes.Property(Attributes.MOVEMENT_SPEED, 0.2D,
                Arrays.asList(modifier("sprinting", 0.3D), modifier("effect.speed", 0.2D))));
        String all = "0.2 [" + ClientSpeed.SPRINT.getMostSignificantBits() + ", 0][0.3, 0.2][2, 2]";
        assertEquals(true, own.respawn(sink, 2L, SELF, Protocols.V1_21_11, true)); // another world: it keeps them
        assertEquals(true, own.respawn(sink, 3L, SELF, Protocols.V1_21_11, false)); // a death
        assertEquals(false, own.respawn(sink, 4L, SELF, Protocols.V1_20_5, false));
        assertEquals(Arrays.asList(all, all, "0.2 [][][]"), told);
    }

    private static WrapperPlayServerUpdateAttributes.PropertyModifier modifier(String name, double amount) {
        return new WrapperPlayServerUpdateAttributes.PropertyModifier(ResourceLocation.minecraft(name), amount,
                WrapperPlayServerUpdateAttributes.PropertyModifier.Operation.MULTIPLY_TOTAL);
    }
}
