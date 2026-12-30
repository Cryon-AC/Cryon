package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.movement.PlayerPhysics;
import java.io.PrintStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Plays every scene on one release's real client and on the movement engine, in a JVM of its own: the release's Java,
 * and its registries can only be filled once. {@code ClientOracleTest} reads the lines it prints.
 */
public final class ClientOracle {

    static final String RESULT = "RESULT ";
    static final String EXAMPLE = "EXAMPLE ";
    /** A scene against PredictionA. */
    static final String JUDGED = "JUDGED ";
    /** A model made wrong on purpose, or a cheat, passed. */
    static final String MISSED = "MISSED ";
    /** AutoTotemB's, CrystalAuraB's and AnchorAuraB's look-alikes against the real items. */
    static final String LOOKALIKE = "LOOKALIKE ";

    /** KillAuraP's invisible player: under the crosshair, and nothing to see. */
    static final String UNSEEN = "UNSEEN ";

    /** Only what has to be caught. */
    private static final String CHEATS = "cheats";
    /** Only the look-alikes. */
    private static final String LOOKALIKES = "lookalikes";

    private ClientOracle() {
    }

    /**
     * {@code <release> <directory of its files>}; {@code -Doracle.only} (a regex, {@link #CHEATS} or {@link #LOOKALIKES}), {@code .seed},
     * {@code .seeds}, {@code .ticks}.
     */
    public static void main(String[] args) throws Exception {
        PrintStream err = System.err; // the game puts its own in place, which says nothing without a log
        try {
            play(args);
        } catch (Throwable t) {
            t.printStackTrace(err);
            System.exit(1);
        }
    }

    private static void play(String[] args) throws Exception {
        ClientRelease release = ClientRelease.of(args[0]);
        Path dir = Paths.get(args[1]);
        PrintStream out = System.out;
        RealClient client = new RealClient(release, dir);
        ReleaseBlocks.write(client, Paths.get(ReleaseBlocks.FILE));
        String only = System.getProperty("oracle.only", "");
        int first = Integer.getInteger("oracle.seed", Integer.getInteger("oracle.first", 0));
        int seeds = Integer.getInteger("oracle.seeds", Integer.getInteger("oracle.seed") != null ? 1 : 6);
        int ticks = Integer.getInteger("oracle.ticks", 600);
        for (Scene scene : Scenes.all()) {
            if (!only.isEmpty() && !scene.name.matches(only) || !client.canWear(scene)) {
                continue;
            }
            if (!Boolean.getBoolean("oracle.physicsOnly")) {
                judge(client, scene, first, seeds, ticks, out);
            }
            if (Boolean.getBoolean("oracle.judgeOnly")) {
                continue;
            }
            PhysicsRun run = new PhysicsRun(client, scene, p -> { });
            for (int seed = first; seed < first + seeds; seed++) {
                run.run(seed, ticks);
            }
            out.println(String.format(Locale.ROOT, "%s%s ticks %d different %d uncertain %d farthest %s", RESULT,
                    scene.name, run.ticks, run.different, run.uncertain, run.farthest));
            for (String example : run.examples) {
                out.println(EXAMPLE + example.replace(System.lineSeparator(), " // "));
            }
        }
        if (only.isEmpty() || only.equals(CHEATS)) {
            wrongModels(client, out);
            for (Cheats cheat : Cheats.values()) {
                if (cheat.shows(client)) {
                    out.println((cheat.caught(client, Scenes.all()) ? "caught " : MISSED) + cheat.text);
                }
            }
        }
        if (only.isEmpty() || only.equals(LOOKALIKES)) {
            for (String line : Lookalikes.compare(client)) {
                out.println(LOOKALIKE + line);
            }
            for (String line : Unseen.compare(client)) {
                out.println(UNSEEN + line);
            }
        }
        out.println("unanswered " + client.unanswered);
    }

    /** The same client against PredictionA. */
    private static void judge(RealClient client, Scene scene, int first, int seeds, int ticks, PrintStream out)
            throws ReflectiveOperationException {
        if (scene.placed != null) {
            return; // the server's blocks and the client's change at different times: LiveModernMoveTest
        }
        JudgeRun run = new JudgeRun(client, scene, (c, t) -> { });
        for (int seed = first; seed < first + seeds; seed++) {
            run.run(seed, ticks);
        }
        if (run.falseProofs > 0) {
            run.flags.put("a tick left out, and proven not to be", run.falseProofs);
        }
        out.println(String.format(Locale.ROOT, "%s%s ticks %d judged %d clicks %d judged %d broken %d judged %d flags %s",
                JUDGED, scene.name, run.ticks, run.judged, run.clicks, run.clicksJudged, run.broken, run.brokenJudged,
                run.flags));
        out.println("PROOFS " + scene.name + " " + run.proofs + " of " + run.ticks);
        for (String example : run.examples) {
            out.println(EXAMPLE + example.replace(System.lineSeparator(), " // "));
        }
    }

    /** A comparison that lets a wrong model pass proves nothing. */
    private static void wrongModels(RealClient client, PrintStream out) throws ReflectiveOperationException {
        Map<String, Consumer<PlayerPhysics>> wrong = new LinkedHashMap<>();
        wrong.put("a millionth too fast", p -> p.moveSpeed *= 1.000001F);
        wrong.put("a millionth less gravity", p -> p.own.gravity = 0.08D * 0.999999D);
        wrong.put("a lower step", p -> p.own.stepHeight = 0.4F);
        wrong.put("another sprint", p -> p.sprinting = !p.sprinting);
        for (Scene scene : Scenes.all()) {
            if (!scene.name.equals("hills")) {
                continue;
            }
            for (Map.Entry<String, Consumer<PlayerPhysics>> model : wrong.entrySet()) {
                PhysicsRun run = new PhysicsRun(client, scene, model.getValue());
                run.run(0, 600);
                out.println((run.different == 0 ? MISSED : "caught ") + model.getKey());
            }
        }
    }
}
