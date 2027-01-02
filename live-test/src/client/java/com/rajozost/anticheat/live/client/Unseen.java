package com.rajozost.anticheat.live.client;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * TriggerBotC's trap by the client's own code: another player with the invisible flag of the plugin's metadata is under the
 * crosshair for {@code Minecraft.hitResult}, which is what a triggerbot reads, and nothing of it is drawn for a survival
 * player, not even its name.
 */
final class Unseen {

    /** {@code Entity.FLAG_INVISIBLE}, bit 0x20 of the first byte of its data. */
    private static final int INVISIBLE = 5;

    private Unseen() {
    }

    static final String SAME = "same";

    /** What a player could see of it, or why a triggerbot would not; {@link #SAME} if nothing. */
    static List<String> compare(RealClient client) throws ReflectiveOperationException {
        client.spawn(0.5D, 64D, 0.5D);
        Object seen = client.rival();
        Object unseen = client.rival();
        client.reach.call(unseen, "setSharedFlag", INVISIBLE, true);
        List<String> wrong = new ArrayList<>();
        Predicate<Object> picks = picks(client);
        for (Object rival : new Object[] {seen, unseen}) {
            // In survival by the server's player list, as the client's own player here.
            Reach.set(rival, "playerInfo", client.field("playerInfo"));
            is(client, rival, "isPickable", true, wrong);
            is(client, rival, "isAlive", true, wrong);
            is(client, rival, "isSpectator", false, wrong);
            is(client, rival, "isAttackable", true, wrong);
            is(client, rival, "isInvisible", rival == unseen, wrong);
            if (!picks.test(rival)) {
                wrong.add("the crosshair passes through " + (rival == unseen ? "the unseen one" : "a player"));
            }
            // LivingEntityRenderer: no body, no name tag; EntityRenderDispatcher: no shadow and no hitbox for isInvisible.
            Object hidden = client.reach.call(rival, "isInvisibleTo", client.player);
            if (!hidden.equals(rival == unseen)) {
                wrong.add("isInvisibleTo is " + hidden);
            }
        }
        return wrong.isEmpty() ? List.of(SAME) : wrong;
    }

    /** {@code GameRenderer.pick}: whatever is no spectator and can be picked, from 1.20.5 on by {@code EntitySelector}. */
    @SuppressWarnings("unchecked")
    private static Predicate<Object> picks(RealClient client) throws ReflectiveOperationException {
        Class<?> selector = client.reach.type("world.entity.EntitySelector");
        Field field = Reach.field(selector, "CAN_BE_PICKED");
        return field != null ? (Predicate<Object>) field.get(null) : o -> true;
    }

    private static void is(RealClient client, Object rival, String getter, boolean wanted, List<String> wrong)
            throws ReflectiveOperationException {
        Object is = client.reach.call(rival, getter);
        if (!is.equals(wanted)) {
            wrong.add(getter + " is " + is);
        }
    }
}
