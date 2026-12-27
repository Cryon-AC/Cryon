package com.rajozost.anticheat.core.check.lag.lift;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.profile.Suspicion;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.IntUnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Long sessions in which something changes on the way: the cheat, the world or the line. What was before the change must
 * neither hide a cheat nor count against a player that stopped.
 */
class FightHistoryTest {

    private static final int SEEDS = 4;

    /** One session with a fight about twice a minute. */
    static final class Session implements PlayerContext.TickListener {
        final NetworkSimulation.Config config = new NetworkSimulation.Config();
        final Random random;
        /** Minutes at which it failed. */
        final List<Double> failed = new ArrayList<>();
        /** Minutes at which BacktrackJ failed. */
        final List<Double> together = new ArrayList<>();
        private Suspicion earlier = Suspicion.NONE;
        private FightLiftChecks checks;
        private IntUnaryOperator heldMs = second -> 0;
        private IntUnaryOperator pingMs = second -> 40;
        private long first = -1L;
        private double minute;

        Session(long seed, int minutes) {
            random = new Random(seed * 31L);
            config.seed = seed;
            config.movingTarget = true;
            config.durationMs = minutes * 60_000L;
            config.down.jitterMs = config.up.jitterMs = 10;
            config.postTransaction = true;
            fights(8_000, 23_000);
        }

        final Session fights(int fromMs, int toMs) {
            List<long[]> fights = new ArrayList<>();
            for (long at = 20_000L; at < config.durationMs - 30_000L; ) {
                long end = at + fromMs + random.nextInt(toMs - fromMs);
                fights.add(new long[]{at, end});
                at = end + 10_000L + random.nextInt(15_000);
            }
            config.fights = fights.toArray(new long[0][]);
            return this;
        }

        /** The number of the fight that {@code second} is in or comes before. */
        int fight(int second) {
            int fight = 0;
            while (fight < config.fights.length && config.fights[fight][1] / 1_000L + 2 < second) {
                fight++;
            }
            return fight;
        }

        /** How much a Backtrack holds, by the second. */
        Session held(IntUnaryOperator ms) {
            heldMs = ms;
            return this;
        }

        Session ping(IntUnaryOperator ms) {
            pingMs = ms;
            return this;
        }

        /** What the player's earlier sessions showed. */
        Session after(Suspicion sessions) {
            earlier = sessions;
            return this;
        }

        Suspicion.Session showed(long began) {
            return checks.session(began, began + config.durationMs);
        }

        Session run() {
            set(0);
            PlayerContext player = new PlayerContext(UUID.randomUUID(), "sim");
            player.addTickListener(this);
            checks = new FightLiftChecks(CheckConfig::defaults, this::failed);
            checks.goOnFrom(earlier);
            player.addListeners(checks);
            new NetworkSimulation(config, player).run();
            return this;
        }

        private void failed(Violation violation) {
            (violation.check == CheckType.BACKTRACK_J ? together : failed).add(minute);
        }

        @Override
        public void onClientTick(PlayerContext player, long nanos) {
            first = first < 0L ? nanos : first;
            minute = (nanos - first) / 60e9;
            set((int) (minute * 60.0D));
        }

        private void set(int second) {
            config.cheatMs = heldMs.applyAsInt(second);
            config.cheat = config.cheatMs == 0 ? NetworkSimulation.Cheat.NONE : NetworkSimulation.Cheat.BACKTRACK;
            config.down.baseMs = config.up.baseMs = pingMs.applyAsInt(second) / 2.0D;
        }

        long between(double from, double to) {
            return failed.stream().filter(minute -> minute >= from && minute < to).count();
        }
    }

    /** The same evidence failed with every fight, for up to 25 minutes after the last hold. */
    @Test
    void aPlayerThatStoppedFailsForItAtMostOnceMore() {
        for (int ms : new int[]{20, 100}) {
            for (int seed = 1; seed <= SEEDS; seed++) {
                Session s = new Session(seed, 30).held(second -> second < 600 ? ms : 0).run();
                String what = ms + " ms, seed " + seed + ": " + s.failed;
                assertTrue(s.between(0, 10) >= 2 && s.between(0, 10) <= 6, what);
                assertTrue(s.between(10, 11.5) <= 1, what);
                assertEquals(0, s.between(11.5, 30), what);
            }
        }
    }

    /** The fight that was on when a check failed for it counted again once it was over. */
    @Test
    void aReportedFightDoesNotCountAgain() {
        Pattern lift = Pattern.compile("^fast keep-alives (-?\\d+)");
        for (int ms : new int[]{20, 100}) {
            for (int seed = 1; seed <= SEEDS; seed++) {
                Session s = new Session(seed, 10);
                int[] most = {0};
                s.held(second -> {
                    if (s.failed.isEmpty()) {
                        return ms;
                    }
                    Matcher now = lift.matcher(s.checks.evidence());
                    assertTrue(now.find());
                    most[0] = Math.max(most[0], Integer.parseInt(now.group(1)));
                    return 0;
                }).run();
                assertEquals(1, s.failed.size(), ms + " ms, seed " + seed);
                assertTrue(most[0] < ms / 2, ms + " ms, seed " + seed + ": " + most[0] + " ms after it stopped");
            }
        }
    }

    /** Honest play was credit: after 40 minutes of it no 10 ms hold failed within the next 20. */
    @Test
    void honestPlayDoesNotHideTheCheatThatFollows() {
        for (int honest : new int[]{10, 40}) {
            for (int ms : new int[]{10, 30}) {
                for (int seed = 1; seed <= SEEDS; seed++) {
                    Session s = new Session(seed, honest + 12).held(second -> second < honest * 60 ? 0 : ms).run();
                    String what = honest + " honest minutes, then " + ms + " ms, seed " + seed + ": " + s.failed;
                    assertEquals(0, s.between(0, honest), what);
                    assertTrue(s.between(honest, honest + 12) > 0, what);
                }
            }
        }
    }

    @Test
    void aCheatThatComesAndGoesFailsEveryTimeAndOnlyThen() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            Session s = new Session(seed, 60).held(second -> second / 600 % 2 == 1 ? 30 : 0).run();
            for (int from = 0; from < 60; from += 20) {
                String what = "from minute " + from + ", seed " + seed + ": " + s.failed;
                assertEquals(0, s.between(from + (from == 0 ? 0 : 1.5), from + 10), what);
                assertTrue(s.between(from + 10, from + 21.5) > 0, what);
            }
        }
    }

    /** Every fight in a world of its own, as duels are: the client stands still while it loads, and the chunks fill the line. */
    private static Session duels(int seed, int minutes) {
        Session s = new Session(seed, minutes);
        long[][] fights = s.config.fights;
        long[][] loads = new long[2 * fights.length][];
        for (int i = 0; i < fights.length; i++) {
            long into = fights[i][0] - 4_000L + s.random.nextInt(3_000);
            loads[2 * i] = new long[]{into, into + 700L + s.random.nextInt(1_500)};
            long back = fights[i][1] + 1_500L + s.random.nextInt(2_000);
            loads[2 * i + 1] = new long[]{back, back + 700L + s.random.nextInt(1_500)};
        }
        s.config.freezes = loads;
        return s.ping(second -> {
            for (long[] load : loads) {
                if (second >= load[0] / 1_000L && second <= load[1] / 1_000L) {
                    return 240;
                }
            }
            return 40;
        });
    }

    @Test
    void aNewWorldForEveryFightNeverFails() {
        for (int seed = 1; seed <= 3 * SEEDS; seed++) {
            assertEquals(new ArrayList<>(), duels(seed, 40).run().failed, "seed " + seed);
        }
    }

    @Test
    void aNewWorldForEveryFightDoesNotHideTheCheat() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            Session s = duels(seed, 24).held(second -> second < 600 ? 0 : 20).run();
            assertEquals(0, s.between(0, 10), "seed " + seed + ": " + s.failed);
            assertTrue(s.between(10, 24) > 0, "seed " + seed);
        }
    }

    /** Another route, a phone that takes over from the Wi-Fi: the ping of the line steps at any time, in fights too. */
    private static IntUnaryOperator routes(int seed) {
        Random random = new Random(seed * 77L);
        int[] ping = new int[400];
        int now = 60;
        for (int i = 0; i < ping.length; i++) {
            now = random.nextInt(18) == 0 ? 20 + random.nextInt(140) : now;
            ping[i] = now;
        }
        return second -> ping[second / 10];
    }

    @Test
    void aLineWhosePingStepsNeverFails() {
        for (int seed = 1; seed <= 3 * SEEDS; seed++) {
            assertEquals(new ArrayList<>(), new Session(seed, 60).ping(routes(seed)).run().failed, "seed " + seed);
        }
    }

    @Test
    void aLineWhosePingStepsDoesNotHideTheCheat() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            Session s = new Session(seed, 30).ping(routes(seed)).held(second -> second < 600 ? 0 : 30).run();
            assertEquals(0, s.between(0, 10), "seed " + seed + ": " + s.failed);
            assertTrue(s.between(10, 30) > 0, "seed " + seed);
        }
    }

    /** In a mean over all fights one held fight in three does not show. */
    @Test
    void aCheatInSomeOfTheFightsFails() {
        for (int nth : new int[]{2, 3}) {
            for (int ms : new int[]{20, 50}) {
                for (int seed = 1; seed <= SEEDS; seed++) {
                    Session s = new Session(seed, 30);
                    s.held(second -> s.fight(second) % nth == 0 ? ms : 0).run();
                    assertTrue(s.between(0, 30) > 0, ms + " ms in every " + nth + ". fight, seed " + seed);
                }
            }
        }
    }

    /** Fights that are earlier than a held calm play say nothing about the ones that are later. */
    @Test
    void aHeldCalmPlayDoesNotHideTheCheat() {
        for (int seed = 1; seed <= SEEDS; seed++) {
            Session s = new Session(seed, 40);
            s.ping(second -> {
                int fight = s.fight(second);
                boolean calm = fight < s.config.fights.length && second < s.config.fights[fight][0] / 1_000L - 1;
                return calm && fight % 4 == 1 ? 100 : 40;
            }).held(second -> s.fight(second) % 4 > 1 ? 30 : 0).run();
            assertTrue(s.between(0, 40) > 0, "seed " + seed);
        }
    }

    /** A chunk of a stream, or of an upload, makes all of a short fight slower, and never all of a calm play. */
    @Test
    void shortFightsOnALineWithAStreamNeverFail() {
        int[][] streams = {{40, 3, 10}, {40, 4, 12}, {40, 6, 20}, {100, 4, 20}};
        for (int[] fights : new int[][]{{800, 3_000}, {4_000, 8_000}}) {
            for (int[] stream : streams) {
                for (int seed = 1; seed <= SEEDS; seed++) {
                    streamNeverFails(seed, fights, stream);
                }
            }
        }
    }

    /** It is on for longer than a fight, and as often in one as in the calm play around the next. These sessions failed. */
    @Test
    void aDownloadHalfOfTheTimeNeverFails() {
        for (int seed : new int[]{5, 8, 9}) {
            streamNeverFails(seed, new int[]{8_000, 20_000}, new int[]{40, 20, 40});
        }
        for (int seed : new int[]{10, 16}) {
            streamNeverFails(seed, new int[]{8_000, 20_000}, new int[]{40, 30, 60});
        }
    }

    /** An hour on a line that a stream makes slower by {@code stream[0]} ms for {@code [1]} of {@code [2]} seconds. */
    private static void streamNeverFails(int seed, int[] fights, int[] stream) {
        Session s = new Session(seed, 60).fights(fights[0], fights[1]);
        NetworkSimulation.Link link = seed % 2 == 0 ? s.config.up : s.config.down;
        link.shareDepthMs = stream[0];
        link.shareOnMs = stream[1] * 1_000;
        link.shareEveryMs = stream[2] * 1_000;
        assertEquals(new ArrayList<>(), s.run().failed, "fights of " + fights[0] + " ms and more, " + stream[0]
                + " ms for " + stream[1] + " of " + stream[2] + " s, seed " + seed);
    }

    @Test
    void aCheatInShortFightsFails() {
        for (int ms : new int[]{20, 50}) {
            for (int seed = 1; seed <= SEEDS; seed++) {
                Session s = new Session(seed, 30).fights(800, 3_000).held(second -> ms).run();
                assertTrue(s.between(0, 30) > 0, ms + " ms, seed " + seed);
            }
        }
    }
}
