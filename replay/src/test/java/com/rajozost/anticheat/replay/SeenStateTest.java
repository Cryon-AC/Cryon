package com.rajozost.anticheat.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import java.io.InputStream;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The plain state a recording starts from holds what the player's context works out, without working anything out. */
class SeenStateTest {

    /** The radius the context adds when it merges two ways to show a player. */
    private static final double SLACK = 0.1D;

    private final SeenState seen = new SeenState();
    private int compared;
    private int outside;
    private double widest;

    /** The last box written for an entity. */
    private double[] box(int id, long nanos) {
        double[][] out = new double[1][];
        seen.entity(id).write(new NoOpConnectionEvents() {
            @Override
            public void traceEntityView(long now, int entity, double x0, double y0, double z0, double x1, double y1,
                                        double z1) {
                out[0] = new double[] {x0, y0, z0, x1, y1, z1};
            }
        }, nanos, seen.epoch());
        return out[0];
    }

    private void compare(PlayerContext live, long nanos) {
        double[] want = new double[6];
        live.entities().forEach(p -> {
            if (seen.entity(p.entityId()) == null || !seen.entity(p.entityId()).player()) {
                return;
            }
            p.viewBounds(want);
            double[] own = box(p.entityId(), nanos);
            compared++;
            for (int axis = 0; axis < 3; axis++) {
                if (own[axis] > want[axis] + SLACK || own[axis + 3] < want[axis + 3] - SLACK) {
                    outside++;
                    break;
                }
            }
            widest = Math.max(widest, own[3] - own[0]);
        });
        assertEquals(live.selfEntityId(), seen.selfEntityId());
    }

    private void play(String trace) throws Exception {
        PlayerContext live = new PlayerContext(new UUID(0L, 1L), "live");
        NoOpConnectionEvents check = new NoOpConnectionEvents() {
            @Override
            public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook, float yaw,
                                     float pitch, boolean onGround) {
                compare(live, nanos);
            }
        };
        try (InputStream in = SeenStateTest.class.getResourceAsStream("/corpus/" + trace)) {
            new TraceReader(in).replay(new ConnectionEventsTee(new ConnectionEventsTee(seen, live), check));
        }
    }

    @Test
    void theBoxHoldsEveryPlaceTheClientMayShowAPlayer() throws Exception {
        play("reach-cheat-03.actrace");
        assertTrue(compared > 500, "compared " + compared);
        assertEquals(0, outside, "of " + compared + ", widest " + widest);
    }

    @Test
    void withoutAnswersItStaysSmallInMemoryAndGrowsInSpaceOnly() {
        seen.serverSpawnPlayer(0L, 7, 0, 64, 0);
        for (int i = 1; i <= 1000; i++) {
            seen.serverEntityRelativeMove(i, 7, 32, 0, 0, true);
            seen.clientFlying(i, false, 0.0D, 0.0D, 0.0D, false, 0.0F, 0.0F, true);
        }
        assertEquals(0.0D, box(7, 0L)[0]);
        assertEquals(1000.0D, box(7, 0L)[3]);
        seen.serverKeepAlive(0L, 5L);
        seen.clientKeepAlive(0L, 5L);
        walk();
        assertEquals(0.0D, box(7, 0L)[0], "the answer covers what came before the question's own epoch only");
        seen.serverKeepAlive(0L, 6L);
        seen.clientKeepAlive(0L, 6L);
        walk();
        assertEquals(1000.0D, box(7, 0L)[0]);
        assertEquals(1000.0D, box(7, 0L)[3]);
    }

    private void walk() {
        for (int i = 0; i < 5; i++) {
            seen.clientFlying(i, false, 0.0D, 0.0D, 0.0D, false, 0.0F, 0.0F, true);
        }
    }
}
