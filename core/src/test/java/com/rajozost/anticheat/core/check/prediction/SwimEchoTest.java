package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.Body;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A 1.13+ client swims on a 1.8.8 server, which says now and then that it does not sprint. That byte of flags takes the
 * swim away too, for the one tick that begins both again. The real 1.21.11 client did it in the pool of the live test.
 */
class SwimEchoTest {

    private static final int TICKS = 600;
    private static final int[] RELEASES = {Protocols.V1_14, Protocols.V1_17_1, Protocols.V1_21, Protocols.V1_21_11};

    private static final ClientHasteTest.World POOL = new ClientHasteTest.World() {
        @Override
        public int state(int x, int y, int z) {
            return y < 0 ? 1 << 4 : y < 60 ? 9 << 4 : 0;
        }
    };

    private final List<String> failures = new ArrayList<>();
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.PREDICTION_A) {
            failures.add(v.detail);
        }
    });
    private final PlayerContext ctx = new PlayerContext(new UUID(0, 1), "t");
    private int echoes;

    /** {@code told}: the server's word reaches the checks, too. {@code late}: a tick later than they may expect it. */
    private void swim(int protocol, long seed, boolean told, boolean late) {
        ctx.clientVersion(0L, protocol);
        ctx.addListeners(checks);
        ctx.addTickListener((pc, n) -> checks.drain(POOL));
        if (Protocols.sendsTickEnd(protocol)) {
            ctx.clientTickEnd(0L);
        }
        ctx.serverSelfFlags(0L, -1);
        ctx.serverJoinGame(0L, 1);
        Random r = new Random(seed);
        PlayerPhysics p = new PlayerPhysics();
        p.x = 8.5D;
        p.y = 30.0D;
        p.z = 8.5D;
        p.sprinting = true;
        p.moveSpeed = (float) (0.1D * 1.3D);
        long nanos = 1_000_000_000L;
        short id = -1;
        ctx.clientEntityAction(nanos, ConnectionEvents.ACTION_START_SPRINTING);
        boolean before = false;
        for (int i = 0; i < TICKS; i++) {
            ctx.serverTransaction(nanos, 0, id, false);
            boolean echo = i > 40 && r.nextInt(12) == 0;
            boolean sprints = r.nextInt(4) == 0;
            if (echo && told) {
                ctx.serverSelfFlags(nanos, sprints ? 8 : 0);
            }
            ctx.serverTransaction(nanos, 0, (short) (id - 1), false);
            ctx.clientTransaction(nanos + 1L, 0, id, true);
            ctx.clientTransaction(nanos + 1L, 0, (short) (id - 1), true);
            id -= 2;
            boolean now = late ? before : echo;
            before = echo;
            if (now) {
                echoes++;
                p.body &= ~Body.SWIMS;
            }
            p.airSprinting = !now || sprints;
            p.yaw += (float) (r.nextGaussian() * 10.0D);
            p.pitch = 10.0F * (float) Math.sin(i * 0.1D);
            p.tick(new ModernBlocks().of(POOL, protocol, 0), 1, 0, false, false);
            nanos += 50_000_000L;
            ctx.clientFlying(nanos, true, p.x, p.y, p.z, true, p.yaw, p.pitch, p.onGround);
            if (Protocols.sendsTickEnd(protocol)) {
                ctx.clientTickDone(nanos + 1L);
            }
        }
    }

    private static SwimEchoTest run(int protocol, long seed, boolean told, boolean late) {
        SwimEchoTest t = new SwimEchoTest();
        t.swim(protocol, seed, told, late);
        assertTrue(t.checks.judged() > TICKS * 0.8D, protocol + ": judged " + t.checks.judged());
        assertTrue(t.echoes > 20, protocol + ": " + t.echoes);
        return t;
    }

    @Test
    void theTickAfterTheServersWordDoesNotSwim() {
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 4; seed++) {
                SwimEchoTest t = run(protocol, seed, true, false);
                assertEquals(0, t.failures.size(), protocol + ": " + t.failures);
            }
            assertTrue(run(protocol, 1L, false, false).failures.size() > 0, protocol + ": the word changed nothing");
        }
    }

    @Test
    void noOtherTickMaySwimLess() {
        for (int protocol : RELEASES) {
            assertTrue(run(protocol, 1L, true, true).failures.size() > 0, protocol + "");
        }
    }
}
