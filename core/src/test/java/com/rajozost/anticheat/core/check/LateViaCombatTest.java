package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LateViaCombatTest {

    private static final class Counter implements AttackListener, PlayerContext.TickListener {
        int attacks;
        int ticks;

        @Override
        public void onAttack(PlayerContext player, AttackResult attack) {
            attacks++;
        }

        @Override
        public void onClientTick(PlayerContext player, long nanos) {
            ticks++;
        }
    }

    /**
     * Idle while the client counts as 1.8; once the proxy names 1.9+, every attack and tick goes through, also for a
     * client that may skip idle ticks (the entity model covers its skipped ticks, nothing is dropped).
     */
    @Test
    void routesOnlyMisjudgedClients() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        boolean[] active = new boolean[1];
        Counter judged = new Counter();
        LateViaCombat route = new LateViaCombat(() -> active[0], judged);
        AttackResult attack = new AttackResult();

        route.onAttack(ctx, attack);
        route.onClientTick(ctx, 0L);
        assertEquals(0, judged.attacks);
        assertEquals(0, judged.ticks);

        active[0] = true;
        ctx.clientVersion(0, 769);
        route.onAttack(ctx, attack);
        route.onClientTick(ctx, 0L);
        assertEquals(1, judged.attacks, "a client that may skip ticks is judged at once");
        assertEquals(1, judged.ticks);
    }
}
