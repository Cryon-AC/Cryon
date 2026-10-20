package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Replays every real trace in {@code corpus/corpus.tsv} through the core and the default checks. Legit traces must
 * not fail a single attack in any check (any failure is a model bug, never a threshold to raise); cheat traces must
 * raise violations in their expected checks. No trace in the corpus used a timer, so no trace may fail a timer check.
 */
class CorpusTest {

    @TestFactory
    List<DynamicTest> corpus() throws IOException {
        List<DynamicTest> tests = new ArrayList<>();
        try (BufferedReader manifest = new BufferedReader(new InputStreamReader(
                resource("corpus.tsv"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = manifest.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] f = line.split("\t");
                tests.add(DynamicTest.dynamicTest(f[0], () -> check(f[0], f[1], f[2])));
            }
        }
        assertTrue(tests.size() >= 8);
        return tests;
    }

    private static void check(String file, String label, String expected) throws IOException {
        long[] firstFlagAt = {-1};
        long[] firstAlertAt = {-1};
        CombatChecks[] holder = new CombatChecks[1];
        CombatChecks checks = new CombatChecks(CheckConfig::defaults, v -> {
            if (firstAlertAt[0] < 0) {
                firstAlertAt[0] = holder[0].evaluatedAttacks();
            }
            if (firstFlagAt[0] < 0 && v.confirmed) {
                firstFlagAt[0] = holder[0].evaluatedAttacks();
            }
        });
        holder[0] = checks;
        TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> { });
        int[] notOk = new int[1];
        int[] cancelled = new int[1];
        // Answers to transactions written before the trace started (a trace begun mid-session) cannot be matched.
        int[] answersToUnwritten = new int[1];
        java.util.Set<Short> written = new java.util.HashSet<>();
        try (InputStream in = new BufferedInputStream(resource(file))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addAttackListener((p, a) -> {
                if (a.status != AttackResult.Status.OK) {
                    notOk[0]++;
                }
            });
            ctx.addAttackListener(checks);
            ctx.addTickListener(timer);
            reader.replay(new ConnectionEventsTee(ctx, new NoOpConnectionEvents() {
                @Override
                public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
                    written.add(actionId);
                }

                @Override
                public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
                    if (!written.contains(actionId)) {
                        answersToUnwritten[0]++;
                    }
                }

                @Override
                public void clientAttack(long nanos, int entityId) {
                    // Runs right after the context saw the attack: would the plugin have cancelled it?
                    if (ctx.lastAttackPointExcess() > 0) {
                        cancelled[0]++;
                    }
                }
            }));
            assertTrue(ctx.latency().anomalyCount() <= answersToUnwritten[0], "transaction anomalies");
        }
        StringBuilder summary = new StringBuilder(String.format("%-28s %-5s %4d attacks (%d not evaluated):",
                file, label, checks.evaluatedAttacks(), notOk[0]));
        for (CheckType t : CheckType.values()) {
            if (t.family().equals("Timer")) {
                summary.append(String.format(" %s %d/%d", t.id(), timer.failedTicks(t), timer.violations(t)));
            } else {
                summary.append(String.format(" %s %d/%d", t.id(), checks.failedAttacks(t), checks.violations(t)));
            }
        }
        summary.append("; cancelled at arrival ").append(cancelled[0]);
        summary.append(firstAlertAt[0] < 0 ? "; no alert" : "; first alert at attack " + firstAlertAt[0]
                + ", first confirmed at attack " + firstFlagAt[0]);
        System.out.println(summary);

        assertEquals(0, notOk[0], "every attack in the corpus should be evaluable");
        if (!expected.contains("Timer")) {
            assertEquals(0, timer.failedTicks(CheckType.TIMER_A), "TimerA failed a tick without timer");
            assertEquals(0, timer.failedTicks(CheckType.TIMER_B), "TimerB failed a tick without timer");
        }
        assertTrue(cancelled[0] <= checks.failedAttacks(CheckType.REACH_B),
                "an attack cancelled at arrival must also fail ReachB");
        if (label.equals("legit")) {
            assertEquals(0, cancelled[0], "a legit attack would have been cancelled");
            for (CheckType t : CheckType.values()) {
                if (t.family().equals("Timer")) {
                    continue;
                }
                assertEquals(0, checks.failedAttacks(t), t.id() + " failed a legit attack");
            }
        } else {
            for (String id : expected.split(",")) {
                CheckType t = CheckType.byId(id);
                assertNotNull(t, id);
                int raised = t.family().equals("Timer") ? timer.violations(t) : checks.violations(t);
                assertTrue(raised > 0, t.id() + " raised no violation");
            }
        }
    }

    private static InputStream resource(String name) {
        InputStream in = CorpusTest.class.getResourceAsStream("/corpus/" + name);
        assertNotNull(in, name);
        return in;
    }
}
