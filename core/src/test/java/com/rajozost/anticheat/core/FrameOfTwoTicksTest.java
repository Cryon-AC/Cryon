package com.rajozost.anticheat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

import org.junit.jupiter.api.Test;

import java.util.UUID;

/**
 * A client that sends nothing for an idle tick, at 20 fps: one frame may run two ticks, and a swing right behind the
 * last tick's packet shows that it did. The player it hits next is a tick further on its way then.
 */
class FrameOfTwoTicksTest {

    private static final long MS = 1_000_000L;
    private static final int TARGET = 2;
    /** The target walks this far in a tick, in 1/32 block. */
    private static final int STEP = 8;

    private PlayerContext player;
    private double furthest;
    private long now;
    private int sent;
    private int answered;
    private float yaw;

    @Test
    void theTargetMayBeATickFurther() {
        double onTime = fight(false);
        assertEquals(onTime + STEP / 32.0D, fight(true), 0.01D);
    }

    /** Where the target the client hit may have been at most. */
    private double fight(boolean swings) {
        player = new PlayerContext(new UUID(0L, 1L), "t");
        now = MS;
        sent = 0;
        answered = 0;
        furthest = Double.NEGATIVE_INFINITY;
        player.clientVersion(0L, Protocols.V1_16);
        player.serverJoinGame(0L, 1);
        player.serverSpawnPlayer(now, TARGET, 0, 64 * 32, 0);
        player.addAttackListener((p, attack) -> {
            TrackedPlayer target = p.entities().get(TARGET);
            for (int i = 0; i < target.branchCount(); i++) {
                furthest = Math.max(furthest, target.branchBox(i, new Aabb()).maxX);
            }
        });
        for (int i = 0; i < 60; i++) {
            frame();
            tick();
        }
        if (swings) {
            player.clientSwing(now);
        }
        frame();
        player.clientAttack(now, TARGET);
        player.clientSwing(now);
        tick();
        return furthest;
    }

    /** 50 ms later the client handles what the server wrote since, and answers. */
    private void frame() {
        player.serverTransaction(now + 10L * MS, 0, (short) --sent, false);
        player.serverEntityRelativeMove(now + 10L * MS, TARGET, STEP, 0, 0, true);
        player.serverTransaction(now + 10L * MS, 0, (short) --sent, false);
        now += 50L * MS;
        player.clientTransaction(now, 0, (short) --answered, true);
        player.clientTransaction(now, 0, (short) --answered, true);
    }

    private void tick() {
        yaw += 3.0F;
        player.clientFlying(now, true, 0.5D, 64.0D, 0.5D, true, yaw, 0.0F, true);
    }
}
