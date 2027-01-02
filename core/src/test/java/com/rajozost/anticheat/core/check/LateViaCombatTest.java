package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.killaura.LateViaKillAura;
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

    /** AutoBlockC through the proxy's route: silent before the client is named, then on what the flag byte proves. */
    @Test
    void attacksWhileEatingReachKillAuraOnceNamed() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        boolean[] active = new boolean[1];
        int[] flags = new int[1];
        ctx.addListeners(new LateViaKillAura(() -> active[0], () -> new KillAuraChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.AUTOBLOCK_C) {
                flags[0]++;
            }
        })));
        long nanos = eatAndHit(ctx, 1_000_000_000L);
        assertEquals(0, flags[0]);

        active[0] = true;
        ctx.clientVersion(nanos, 769);
        eatAndHit(ctx, nanos);
        assertEquals(5, flags[0]);
    }

    private static long eatAndHit(PlayerContext ctx, long nanos) {
        ctx.traceItemUse(nanos, ConnectionEvents.USE_CONSUME);
        ctx.clientBlockPlace(nanos, ConnectionEvents.PLACE_FACE_USE_ITEM);
        for (int i = 1; i <= 5; i++) {
            long t = nanos + i * 50_000_000L;
            ctx.clientFlying(t, true, i, 64, 0, false, 0F, 0F, true);
            ctx.clientAttack(t + 1, 2);
            ctx.clientSwing(t + 1);
        }
        ctx.clientFlying(nanos + 300_000_000L, true, 6, 64, 0, false, 0F, 0F, true);
        ctx.clientDigging(nanos + 300_000_001L, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        ctx.clientFlying(nanos + 350_000_000L, true, 7, 64, 0, false, 0F, 0F, true);
        return nanos + 400_000_000L;
    }
}
