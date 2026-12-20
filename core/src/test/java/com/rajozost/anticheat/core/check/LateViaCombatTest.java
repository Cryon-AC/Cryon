package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LateViaCombatTest {

    private static final long TICK = 50_000_000L;

    /**
     * Idle while the client counts as 1.8; once the proxy names 1.9+, 1.21.2+ attacks go straight through and
     * 1.9-1.21.1 attacks only after 20 steady ticks (the gate).
     */
    @Test
    void routesOnlyMisjudgedClientsByTheirRelease() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        boolean[] active = new boolean[1];
        int[] judged = new int[1];
        LateViaCombat route = new LateViaCombat(() -> active[0], (p, a) -> judged[0]++);
        AttackResult attack = new AttackResult();

        attack.arrivalNanos = TICK;
        route.onAttack(ctx, attack);
        assertEquals(0, judged[0]);

        active[0] = true;
        ctx.clientVersion(0, 769);
        route.onAttack(ctx, attack);
        assertEquals(1, judged[0]);

        ctx.clientVersion(0, 340);
        route.onAttack(ctx, attack);
        assertEquals(1, judged[0], "1.12.2 waits for 20 steady ticks");
        for (int i = 1; i <= 20; i++) {
            route.onClientTick(ctx, i * TICK);
        }
        attack.arrivalNanos = 20 * TICK + TICK / 2;
        route.onAttack(ctx, attack);
        assertEquals(2, judged[0]);
    }
}
