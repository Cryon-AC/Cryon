package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.sim.VanillaClientRun;
import com.rajozost.anticheat.core.sim.VanillaRecording;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real clients of eleven releases, recorded in {@link VanillaClientRun} (their packets and positions, none of their
 * code) and played back against the movement checks: on land, on slime, in water, lava and cobwebs, with a bow, with
 * Depth Strider, knocked back and teleported. A vanilla client flags nothing; one whose blocks were changed under it
 * (solid or missing liquid, no cobweb) or that is 5% faster in water is caught. See {@code docs/CLIENT-1.9.md}.
 */
class VanillaRecordingsTest {

    @ParameterizedTest
    @ValueSource(strings = {"1.12.2", "1.14.4", "1.16.5", "1.17.1", "1.18.2", "1.19.4", "1.20.4", "1.21.1", "1.21.4",
            "1.21.5", "1.21.11"})
    void vanillaFlagsNothing(String release) throws IOException {
        int runs = 0;
        int ticks = 0;
        long judged = 0;
        long liquid = 0;
        long liquidJudged = 0;
        try (DataInputStream in = open(release)) {
            for (VanillaRecording r = VanillaRecording.next(in); r != null; r = VanillaRecording.next(in)) {
                VanillaClientRun run = new VanillaClientRun(r, r.features, r.seed, r.ticks).run();
                String name = release + " " + r.features + ":" + r.seed;
                assertTrue(run.flags.isEmpty(), () -> name + " " + run.flags + " " + run.details.get(0));
                runs++;
                ticks += r.ticks;
                judged += run.judged();
                liquid += run.liquidTicks;
                liquidJudged += run.liquidJudged;
            }
        }
        assertTrue(runs >= 4, "runs " + runs);
        // From 1.20 on the block that held it up is known, so also beside slime: 0.62 to 0.74 before, 0.70 to 0.77 now.
        double share = release.startsWith("1.2") ? 0.68D : 0.5D;
        assertTrue(judged >= ticks * share, "judged " + judged + " of " + ticks);
        // Every packet of a run is sent with its tick, as at 20 fps: a tick may hide another, so 0.58 and not 0.6.
        assertTrue(liquidJudged >= liquid * 0.58D, "judged " + liquidJudged + " of " + liquid + " in liquid");
    }

    /**
     * 1.19+ in a protected area: it digs under and around itself, the server refuses it, and the client is put back where
     * it dug each time a block comes back around it. Each of these runs failed a check once.
     */
    @ParameterizedTest
    @ValueSource(strings = {"1.19.4", "1.21.1", "1.21.5", "1.21.11"})
    void refusedDigsFlagNothing(String release) throws IOException {
        int runs = 0;
        long judged = 0;
        try (DataInputStream in = open("refused-" + release)) {
            for (VanillaRecording r = VanillaRecording.next(in); r != null; r = VanillaRecording.next(in)) {
                VanillaClientRun run = new VanillaClientRun(r, r.features, r.seed, r.ticks).run();
                String name = release + " " + r.features + ":" + r.seed;
                assertTrue(run.flags.isEmpty(), () -> name + " " + run.flags + " " + run.details.get(0));
                runs++;
                judged += run.judged();
            }
        }
        assertTrue(runs == ("1.21.5".equals(release) ? 7 : 6) && judged >= 2000, "runs " + runs + " judged " + judged);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.12.2", "1.16.5", "1.21.11"})
    void changedClientsAreCaught(String release) throws IOException {
        int runs = 0;
        try (DataInputStream in = open("cheats-" + release)) {
            for (VanillaRecording r = VanillaRecording.next(in); r != null; r = VanillaRecording.next(in)) {
                VanillaClientRun run = new VanillaClientRun(r, r.features, r.seed, r.ticks).run();
                runs++;
                assertTrue(run.flags.getOrDefault("PredictionA", 0) >= 3,
                        release + " run " + runs + " " + r.features + ":" + r.seed + " " + run.flags);
            }
        }
        // 1.21+: also with Depth Strider boots, which its client may or may not have as an attribute.
        assertTrue(runs == ("1.21.11".equals(release) ? 6 : 5), "runs " + runs);
    }

    private static DataInputStream open(String name) throws IOException {
        return new DataInputStream(new BufferedInputStream(new GZIPInputStream(
                VanillaRecordingsTest.class.getResourceAsStream("/vanilla/" + name + ".gz"))));
    }
}
