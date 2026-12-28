package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** Several attacks on one target in a tick are judged once; the later ones get the same geometry. */
class RepeatedTargetTest {

    private static final int NEAR = 7;
    private static final int FAR = 8;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Map<String, Object>> results = new ArrayList<>();
    private long t = 10;

    RepeatedTargetTest() {
        ctx.addAttackListener((p, a) -> results.add(snapshot(a)));
        ctx.serverJoinGame(0, 1);
        ctx.serverPlayerPosLook(0, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(1, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.serverSpawnPlayer(2, NEAR, 80, 64 * 32, 16);
        ctx.serverSpawnPlayer(2, FAR, 112, 64 * 32, 24);
        ctx.serverTransaction(2, 0, (short) -2, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        ctx.clientTransaction(3, 0, (short) -2, true);
        tick();
        tick();
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, -90F, 0F, true);
    }

    private void attack(int id) {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, id);
    }

    private static Map<String, Object> snapshot(AttackResult a) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (Field f : AttackResult.class.getFields()) {
            // The attack's own: its serial, arrival and charge (a later attack of the tick has a reset one).
            if (Modifier.isStatic(f.getModifiers()) || f.getName().equals("serial")
                    || f.getName().equals("arrivalNanos") || f.getName().equals("charge")) {
                continue;
            }
            try {
                Object v = f.get(a);
                m.put(f.getName(), v != null && v.getClass().isArray() ? java.util.Arrays.deepToString(new Object[]{v}) : v);
            } catch (IllegalAccessException e) {
                throw new AssertionError(e);
            }
        }
        return m;
    }

    @Test
    void repeatsMatchTheFirstJudgement() {
        attack(NEAR);
        attack(FAR);
        attack(NEAR);
        attack(NEAR);
        tick();
        attack(NEAR);
        tick();
        assertEquals(5, results.size());
        assertEquals(AttackResult.Status.OK, results.get(0).get("status"));
        assertNotEquals(results.get(0), results.get(1), "two targets differ");
        // Same tick, same target: after another target, and directly after itself.
        assertEquals(results.get(0), results.get(2));
        assertEquals(results.get(0), results.get(3));
        // Judged on its own in the next tick, with the same position and look: the same answer apart from the tick.
        Map<String, Object> next = new LinkedHashMap<>(results.get(4));
        Map<String, Object> first = new LinkedHashMap<>(results.get(0));
        for (String ofTheTick : new String[] {"clientTick", "tickNanos"}) {
            next.remove(ofTheTick);
            first.remove(ofTheTick);
        }
        assertEquals(first, next);
    }
}
