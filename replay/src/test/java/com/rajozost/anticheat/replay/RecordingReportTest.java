package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The report on a folder of recordings: the right answers, none it has no facts for, and nobody's name. */
class RecordingReportTest {

    private static final String CHEAT = "reach-cheat-03.actrace";
    private static final String LEGIT = "legit-pvp-b-01.actrace";
    private static final String SPRINTS = "legit-bow-taps-echo-foxtrot-01.actrace";
    private static final String BLOCKS = "nojumpdelay-ceiling-01.actrace";

    @TempDir
    Path folder;

    @Test
    void aConstantRecordingFlagsWhatItsTraceDoes() throws IOException {
        recording(CHEAT, "player-00000001", "a.actrace.gz");
        recording(LEGIT, "player-00000002", "b.actrace.gz");
        RecordingReport report = report();
        RecordingReplay cheat = report.groups.get(RecordingReport.Group.CHEAT).get(0);
        RecordingReplay legit = report.groups.get(RecordingReport.Group.LEGIT).get(0);
        RecordingReplay trace = replay(corpus(CHEAT, "original.actrace"));
        assertTrue(flags(cheat, "ReachA") > 20, "ReachA " + flags(cheat, "ReachA"));
        assertEquals(flags(trace, "ReachA"), flags(cheat, "ReachA"));
        assertEquals(0, flags(legit, "ReachA"));
        assertTrue(legit.attacks > 50 && legit.fightNanos > 10_000_000_000L, legit.attacks + " attacks");
        assertTrue(legit.fightNanos < legit.onlineNanos);
        String text = new RecordingText(report).toString();
        assertTrue(text.contains("| Reach (A) | "), text);
        assertTrue(text.contains("- Reach (A): player-00000001 at 0:"), text);
    }

    /** The recorder's folder comes with what staff know of its players. */
    @Test
    void theMarksBesideTheRecordingsCount() throws IOException {
        recording(LEGIT, "player-1", "a.actrace.gz");
        recording(CHEAT, "player-2", "b.actrace.gz");
        Files.write(folder.resolve("labels.csv"),
                "player,mark,marked\nplayer-1,cheat,2027-01-01\nplayer-2,legit,2027-01-01\n".getBytes(StandardCharsets.UTF_8));
        RecordingReport report = new RecordingReport(folder.toFile(), Collections.emptyList(), Collections.emptyList());
        report.replay();
        assertEquals("player-1", report.groups.get(RecordingReport.Group.CHEAT).get(0).trace.player);
        assertEquals("player-2", report.groups.get(RecordingReport.Group.LEGIT).get(0).trace.player);
        assertEquals(new java.util.ArrayList<String>(), report.unread);
    }

    /** An older trace that starts in the middle of a sprint does not say so; the client's stop does. */
    @Test
    void aSprintTheTraceStartsInIsNoSpeed() throws IOException {
        Path file = folder.resolve("a.actrace");
        try (InputStream in = RecordingReportTest.class.getResourceAsStream("/archive/" + SPRINTS)) {
            Files.copy(in, file);
        }
        RecordingReplay replay = replay(file);
        assertTrue(replay.trace.sprintsUntold);
        assertTrue(replay.judged.contains(CheckType.PREDICTION_A));
        assertEquals(0, flags(replay, "PredictionA"));
    }

    @Test
    void withoutBlocksNoRuleThatNeedsThemAnswers() throws IOException {
        recording(BLOCKS, "player-00000001", "a.actrace.gz");
        RecordingReplay blind = replay(folder.resolve("a.actrace.gz"));
        RecordingReplay seeing = replay(corpus(BLOCKS, "b.actrace"));
        assertTrue(flags(seeing, "PredictionA") > 0);
        for (CheckType rule : CheckType.values()) {
            if (RecordingRules.needsBlocks(rule)) {
                assertFalse(blind.judged.contains(rule), rule.id());
                assertTrue(seeing.judged.contains(rule), rule.id());
                assertEquals(0, flags(blind, rule.id()), rule.id());
            }
            if (RecordingRules.needsServer(rule)) {
                assertFalse(seeing.judged.contains(rule), rule.id());
            }
        }
        assertTrue(blind.judged.contains(CheckType.REACH_A) && blind.judged.contains(CheckType.INTERACT_C));
        // What the server saw itself while it recorded is still told.
        assertEquals(1, blind.serverFlags.size());
        String text = new RecordingText(report()).toString();
        assertTrue(text.contains("| Movement (PredictionA)* | not judged | 1 (1) |"), text);
    }

    @Test
    void namesNobody() throws IOException {
        Path file = corpus(LEGIT, "x.actrace");
        String name = TraceFile.read(file.toFile()).player;
        Files.move(file, folder.resolve("(legit)012_" + name + "-20261228.actrace"));
        RecordingReport report = report();
        String text = new RecordingText(report).toString();
        assertFalse(text.toLowerCase().contains(name.toLowerCase()), text);
        assertEquals("(legit)012_tester1-20261228.actrace",
                report.file(report.groups.get(RecordingReport.Group.LEGIT).get(0)));
    }

    @Test
    void aBrokenFileCostsOnlyItself() throws IOException {
        recording(LEGIT, "player-00000002", "whole.actrace.gz");
        byte[] whole = Files.readAllBytes(folder.resolve("whole.actrace.gz"));
        Files.createDirectories(folder.resolve("sub"));
        Files.write(folder.resolve("sub/copy.actrace.gz"), whole);
        Files.write(folder.resolve("cut.actrace.gz.part"), Arrays.copyOf(whole, whole.length / 2));
        byte[] damaged = whole.clone();
        Arrays.fill(damaged, whole.length / 2, whole.length / 2 + 64, (byte) 0xFF);
        Files.write(folder.resolve("damaged.actrace.gz"), damaged);
        Files.write(folder.resolve("text.actrace"), "not a trace".getBytes(StandardCharsets.UTF_8));
        RecordingReport report = report();
        assertEquals(1, report.copies);
        assertEquals(1, report.unread.size());
        assertTrue(report.unread.get(0).startsWith("text.actrace"), report.unread.get(0));
        assertEquals(3, report.groups.get(RecordingReport.Group.LEGIT).size());
        for (RecordingReplay r : report.groups.get(RecordingReport.Group.LEGIT)) {
            assertTrue(r.attacks > 10, r.trace.file + " " + r.attacks);
            assertEquals(r.trace.file.getName().startsWith("damaged"), r.trace.damage != null);
        }
        assertTrue(new RecordingText(report).toString().contains("damaged after "));
    }

    @Test
    void aModernServersRecordingIsJudgedByItsRules() throws IOException {
        // A client that runs at twice the speed.
        RecordingReplay modern = replay(recordingOf(Protocols.V1_20_5, 25_000_000L));
        assertNull(modern.skipped);
        assertTrue(modern.judged.contains(CheckType.TIMER_A));
        assertFalse(modern.judged.contains(CheckType.PREDICTION_A), "the blocks are not rebuilt");
        assertTrue(modern.flags.stream().anyMatch(f -> f.rule.equals("TimerA") && f.confirmed));
        assertEquals(Collections.emptyList(), replay(recordingOf(Protocols.V1_20_5, 50_000_000L)).flags.stream()
                .map(f -> f.rule).collect(Collectors.toList()));
    }

    @Test
    void noOtherServersRecordingIsJudged() throws IOException {
        RecordingReplay other = replay(recordingOf(Protocols.V1_13, 25_000_000L));
        assertNotNull(other.skipped);
        assertTrue(other.judged.isEmpty());
        assertEquals(1, other.serverFlags.size());
        assertTrue(new RecordingText(report()).toString().contains("not replayed, recorded on a "));
    }

    /** Of a client that sends a move every {@code apart} nanoseconds. */
    private Path recordingOf(int server, long apart) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        TraceWriter writer = new TraceWriter(bytes, "player-00000003", new UUID(1L, 2L), "");
        writer.serverVersion(1L, server);
        writer.clientVersion(1L, server);
        long now = 50_000_000L;
        for (int i = 0; i < 600; i++) { // TimerA starts ten seconds after the join
            now += apart;
            writer.serverTransaction(now - 2_000_000L, 0, (short) (-1 - i), false);
            writer.clientTransaction(now - 1_000_000L, 0, (short) (-1 - i), true);
            writer.clientFlying(now, true, 0.5D + 0.01D * i, 64D, 0.5D, false, 0F, 0F, true);
        }
        writer.traceFlag(now, "TimerA", true, 1, 1F, 20, "");
        writer.close();
        Path file = folder.resolve("modern.actrace");
        Files.write(file, bytes.toByteArray());
        return file;
    }

    private RecordingReport report() throws IOException {
        RecordingReport report = new RecordingReport(folder.toFile(), Collections.singleton("player-00000002"),
                Collections.singleton("player-00000001"));
        report.replay();
        return report;
    }

    private static RecordingReplay replay(Path file) throws IOException {
        RecordingReplay r = RecordingReplay.run(TraceFile.read(file.toFile()));
        assertNull(r.trace.damage);
        return r;
    }

    private static long flags(RecordingReplay r, String rule) {
        return r.flags.stream().filter(f -> f.rule.equals(rule)).count();
    }

    private Path corpus(String trace, String name) throws IOException {
        Path file = folder.resolve(name);
        try (InputStream in = RecordingReportTest.class.getResourceAsStream("/corpus/" + trace)) {
            Files.copy(in, file);
        }
        return file;
    }

    /** What {@code /cryon record} writes of the trace's connection: no blocks, a pseudonym, one flag of the server's. */
    private void recording(String trace, String player, String name) throws IOException {
        File file = folder.resolve(name).toFile();
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file.toPath()));
             InputStream in = RecordingReportTest.class.getResourceAsStream("/corpus/" + trace)) {
            TraceReader reader = new TraceReader(in);
            PlayerContext live = new PlayerContext(reader.uuid(), reader.playerName());
            ContinuousRecorder recorder = new ContinuousRecorder(live, () -> new ContinuousRecorder.Trace() {
                @Override
                public byte[] chunk() {
                    return new byte[32 * 1024];
                }

                @Override
                public void write(byte[] chunk, int length) {
                    try {
                        out.write(chunk, 0, length);
                    } catch (IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                }

                @Override
                public void end() {
                }
            }, player, new UUID(3L, player.hashCode()), Long.MAX_VALUE);
            long[] last = new long[1];
            live.addTickListener((p, nanos) -> last[0] = nanos);
            reader.replay(new ConnectionEventsTee(withoutBlocks(recorder), live));
            recorder.traceFlag(last[0], "PredictionA", true, 1, 1F, 20, "");
            recorder.close();
        }
    }

    /** The packets alone: the plugin gives its constant recording no blocks. */
    private static ConnectionEvents withoutBlocks(ConnectionEvents to) {
        return (ConnectionEvents) Proxy.newProxyInstance(ConnectionEvents.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "traceBlock":
                        case "traceScan":
                        case "traceFlag":
                            return null;
                        default:
                            return method.invoke(to, args);
                    }
                });
    }
}
