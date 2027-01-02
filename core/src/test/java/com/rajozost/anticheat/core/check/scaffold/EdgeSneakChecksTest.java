package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** ScaffoldJ ({@link EdgeSneakChecks}): a bridge walked backwards towards +x, one block per edge. */
class EdgeSneakChecksTest {

    private static final long MS = 1_000_000L;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final EdgeSneakChecks checks = new EdgeSneakChecks(CheckConfig::defaults, violations::add);
    private long t;
    private double x = 0.5D;
    private boolean sneak;
    private double walk = 0.2D;
    /** The bridge's last block: x of the block at y 63, z 0. */
    private int last;

    EdgeSneakChecksTest() {
        player.addListeners(checks);
    }

    /** One client tick: the sneak key as it is held in it, then a step of {@code dx}. */
    private void tick(boolean sneaking, double dx) {
        t += 50 * MS;
        if (sneaking != sneak) {
            sneak = sneaking;
            player.clientEntityAction(t, sneaking ? ConnectionEvents.ACTION_START_SNEAKING
                    : ConnectionEvents.ACTION_STOP_SNEAKING);
        }
        x += dx;
        player.clientFlying(t, true, x, 64.0D, 0.5D, true, 90.0F, 80.0F, true);
    }

    private void click() {
        player.clientBlockPlace(t, 5);
        player.placeTarget(t, last, 63, 0, 16, 8, 8);
        last++;
    }

    /**
     * One block: walks until the feet are {@code past} ticks over the gap, sneaks, clicks the east face of the last block
     * two ticks later and lets go {@code after} ticks after the click's tick.
     */
    private void block(int past, int after) {
        while (x + walk <= last + 1.0D) {
            tick(false, walk);
        }
        for (int i = 0; i < past; i++) {
            tick(false, i == 0 ? walk : 0.01D);
        }
        tick(true, 0.06D);
        tick(true, 0.03D);
        click();
        for (int i = 0; i < after; i++) {
            tick(true, 0.0D);
        }
        tick(false, walk);
    }

    private int confirmed() {
        int n = 0;
        for (Violation v : violations) {
            n += v.confirmed ? 1 : 0;
        }
        return n;
    }

    @Test
    void sneakFromTheFirstTickOverTheGapToThePlacedBlockIsConfirmed() {
        for (int i = 0; i < 40; i++) {
            block(1, 0);
        }
        assertEquals(39L, checks.timed()); // the first block only sets the release tick
        assertEquals(8, violations.size()); // from the 32nd such block on
        assertEquals(8, confirmed());
        assertEquals(CheckType.SCAFFOLD_J, violations.get(0).check);
    }

    @Test
    void sneakAheadOfTheEdgePasses() {
        for (int i = 0; i < 40; i++) {
            block(0, 0);
        }
        assertEquals(40L, checks.judged());
        assertEquals(0, violations.size());
    }

    @Test
    void sneakATickLaterOverTheGapPasses() {
        for (int i = 0; i < 40; i++) {
            block(2, 0);
        }
        assertEquals(0, violations.size());
    }

    @Test
    void sneakHeldAfterTheBlockPasses() {
        for (int i = 0; i < 40; i++) {
            block(1, 2);
        }
        assertEquals(0, violations.size());
    }

    @Test
    void aHandThatIsOnTheTickFourTimesInFiveIsNotConfirmed() {
        for (int i = 0; i < 400; i++) {
            block(i % 5 == 4 ? 0 : 1, 0);
        }
        assertEquals(319L, checks.timed());
        assertEquals(0, violations.size());
    }

    @Test
    void aSlowWalkOverTheEdgeIsNoEvidence() {
        walk = 0.08D;
        for (int i = 0; i < 40; i++) {
            block(1, 0);
        }
        assertEquals(40L, checks.judged());
        assertEquals(0, violations.size());
    }
}
