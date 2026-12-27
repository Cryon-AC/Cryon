package com.rajozost.anticheat.core.check.lag.lift;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.lag.lift.FightHistoryTest.Session;
import com.rajozost.anticheat.core.profile.Suspicion;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import java.util.function.Consumer;
import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/** BacktrackJ: what a player's sessions show together. */
class FightSessionsTest {

    private static final int SEEDS = 4;
    private static final long MINUTE = 60_000L;
    private static final long DAY = 24L * 60L * MINUTE;

    /** A player that comes back again and again. */
    private static final class Player {
        final int seed;
        Suspicion suspicion = Suspicion.NONE;
        long now = DAY;
        int sessions;
        /** Times it failed for a session by itself, and for its sessions together. */
        int alone;
        int together;
        private Consumer<NetworkSimulation.Link> download = link -> { };

        Player(int seed) {
            this.seed = seed;
        }

        /** On a line that is 40 ms slower for {@code onSeconds} of {@code everySeconds}. */
        Player download(int onSeconds, int everySeconds) {
            download = link -> {
                link.shareDepthMs = 40;
                link.shareOnMs = onSeconds * 1_000;
                link.shareEveryMs = everySeconds * 1_000;
            };
            return this;
        }

        /** Plays for {@code minutes}, with a Backtrack of {@code ms} in every {@code nth} fight, and is away then. */
        Player play(int minutes, int ms, int nth, long away) {
            Session s = new Session(1_000L * seed + sessions++, minutes);
            download.accept(s.config.down);
            IntUnaryOperator held = second -> s.fight(second) % nth == 0 ? ms : 0;
            s.held(held).after(suspicion.at(now)).run();
            alone += s.failed.size();
            together += s.together.size();
            Suspicion.Session showed = s.showed(now);
            now += minutes * MINUTE;
            suspicion = showed == null ? suspicion : suspicion.with(showed);
            now += away;
            return this;
        }
    }

    @Test
    void aCheatTooSeldomForOneSessionFailsOverSeveral() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            Player player = new Player(seed);
            while (player.together == 0 && player.alone == 0 && player.sessions < 15) {
                player.play(20, 20, 4, DAY);
            }
            assertTrue(player.sessions < 15, "seed " + seed + ": " + player.suspicion.earlier);
        }
    }

    /** Whoever leaves after every few fights loses nothing of it. */
    @Test
    void aRelogDoesNotHideTheCheat() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            Player player = new Player(seed);
            while (player.together == 0 && player.alone == 0 && player.sessions < 20) {
                player.play(5, 30, 2, MINUTE);
            }
            assertTrue(player.sessions < 20, "seed " + seed + ": " + player.suspicion.last);
        }
    }

    @Test
    void honestSessionsNeverFailAndLeaveNoSuspicion() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            Player player = new Player(seed);
            for (int i = 0; i < 20; i++) {
                player.play(20, 0, 1, i % 3 == 0 ? MINUTE : DAY / 4);
                assertEquals(0, player.alone + player.together, "seed " + seed);
                assertTrue(player.suspicion.at(player.now + DAY).earlier < 1.0D, "seed " + seed);
            }
        }
    }

    /** Each time the line is not known yet, and the first fights of all those sessions add up. These players failed. */
    @Test
    void honestRelogsOnALineWithADownloadNeverFail() {
        for (int seed : new int[]{14, 17, 21, 23}) {
            Player player = new Player(seed).download(20, 40);
            while (player.sessions < 40) {
                player.play(5, 0, 1, MINUTE);
            }
            assertEquals(0, player.alone + player.together, "seed " + seed);
        }
    }

    /** The most suspicion there can be does not make an honest session fail, nor the ones after it. */
    @Test
    void whoeverStoppedDoesNotFailForOldSuspicion() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            Player player = new Player(seed);
            player.suspicion = new Suspicion(6.0D, 6.0D, 0L);
            for (int i = 0; i < 12; i++) {
                player.play(20, 0, 1, DAY / 2);
            }
            assertEquals(0, player.alone + player.together, "seed " + seed);
            assertTrue(player.suspicion.at(player.now).earlier < 4.0D, "seed " + seed);
        }
    }

    /** After a failure the evidence starts from nothing, in this session and in the next. */
    @Test
    void aFailureUsesUpTheSuspicion() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            Player player = new Player(seed);
            player.suspicion = new Suspicion(6.0D, 0.0D, 0L);
            player.play(30, 50, 1, DAY);
            assertTrue(player.alone > 0, "seed " + seed);
            assertEquals(0.0D, player.suspicion.earlier, "seed " + seed);
        }
    }
}
