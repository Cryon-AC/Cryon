package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.movement.PredictionWorld;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A proxy with ViaVersion names a 1.9+ client's version on the network thread, while ticks from before it still wait
 * for the main thread or are being judged there. However the two meet: what those ticks failed is void from the first
 * tick after the naming on.
 */
class LateVersionTicksTest {

    /** Stone below y 0. */
    private static final PredictionWorld FLOOR = new PredictionWorld() {
        @Override
        public int state(int x, int y, int z) {
            return y < 0 ? 1 << 4 : 0;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    };
    /** Ticks from one failure to the next. */
    private static final int APART = 12;

    private final List<Violation> seen = new ArrayList<>();
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.PREDICTION_A) {
            seen.add(v);
        }
    });
    private final PlayerContext player = new PlayerContext(new UUID(0L, 1L), "p");
    private long nanos = 1_000_000_000L;
    private short transaction = -1;
    private double x = 0.5D;

    LateVersionTicksTest() {
        player.addListeners(checks);
        player.serverJoinGame(0L, 1);
    }

    private void ticks(int count) {
        for (int i = 0; i < count; i++) {
            short id = transaction--;
            player.serverTransaction(nanos, 0, id, false);
            player.clientTransaction(nanos, 0, id, true);
            player.clientFlying(nanos, true, x, 0.0D, 0.5D, true, 0.0F, 0.0F, true);
            nanos += 50_000_000L;
        }
    }

    /** {@code count} knockbacks the client does not take, or steps of a block. */
    private void cheat(int count, boolean knockback) {
        for (int i = 0; i < count; i++) {
            if (knockback) {
                player.serverEntityVelocity(nanos, 1, 3200, 3000, 0);
            } else {
                x += 1.0D;
            }
            ticks(APART);
        }
    }

    private void named() {
        player.clientVersion(nanos, 340);
    }

    /** Some ticks after the naming the client fails once more. */
    private void failsOnceMore(boolean knockback, String when) {
        ticks(APART);
        checks.drain(FLOOR);
        int before = seen.size();
        assertTrue(before >= 3 && seen.get(before - 1).confirmed, when + ": confirmed before the naming, " + seen);
        cheat(1, knockback);
        checks.drain(FLOOR);
        assertEquals(before + 1, seen.size(), when + ": " + seen);
        Violation v = seen.get(before);
        assertTrue(v.buffer <= 2.0D && !v.confirmed, when + ": counted from an empty buffer, " + v);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void afterTheTicksWereJudged(boolean knockback) {
        cheat(4, knockback);
        checks.drain(FLOOR);
        named();
        failsOnceMore(knockback, "judged");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void whileTheTicksWait(boolean knockback) {
        cheat(4, knockback);
        named();
        failsOnceMore(knockback, "waiting");
    }

    @ParameterizedTest
    @CsvSource({"false, 1", "false, 2", "false, 3", "true, 1", "true, 2", "true, 3"})
    void inTheMiddleOfAVerdict(boolean knockback, int verdict) {
        int[] verdicts = {0};
        checks.setMoveOwner((toX, toY, toZ) -> {
            if (++verdicts[0] == verdict) {
                named();
            }
            return false;
        });
        cheat(4, knockback);
        checks.drain(FLOOR);
        failsOnceMore(knockback, "verdict " + verdict);
    }

    /** The main thread hangs for so long that the first tick after the naming is lost. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void beforeAHangOfTheServer(boolean knockback) {
        cheat(4, knockback);
        checks.drain(FLOOR);
        ticks(TickQueue.MAX_QUEUED);
        named();
        ticks(1);
        checks.drain(FLOOR);
        failsOnceMore(knockback, "hang");
    }
}
