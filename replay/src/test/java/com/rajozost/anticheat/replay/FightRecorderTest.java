package com.rajozost.anticheat.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Only fights reach the disk, each with the time before it, and each replays as the live connection ran. */
class FightRecorderTest {

    private static final long SECOND = 1_000_000_000L;
    private static final UUID NUMBER = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");

    private final List<ByteArrayOutputStream> traces = new ArrayList<>();
    private int ended;
    private int chunksLeft = Integer.MAX_VALUE;

    private Traces.Trace open() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        traces.add(bytes);
        return new Traces.Trace() {
            @Override
            public byte[] chunk() {
                return chunksLeft-- > 0 ? new byte[1000] : null;
            }

            @Override
            public void write(byte[] chunk, int length) {
                bytes.write(chunk, 0, length);
            }

            @Override
            public void end() {
                ended++;
            }
        };
    }

    private static long origin() throws Exception {
        try (InputStream in = FightRecorderTest.class.getResourceAsStream("/corpus/reach-cheat-03.actrace")) {
            return new TraceReader(in).peekNanos();
        }
    }

    /** Plays a recorded fight; every attack from {@code from} on (seconds into it) is told as a hit. */
    private Map<Long, String> play(long lead, long quiet, long trace, long from) throws Exception {
        Map<Long, String> attacks = new HashMap<>();
        PlayerContext live = new PlayerContext(NUMBER, "RealName");
        live.addAttackListener((p, a) -> attacks.put(a.arrivalNanos, a.toString()));
        SeenState seen = new SeenState();
        FightRecorder recorder = new FightRecorder(seen, this::open, "player-1", NUMBER, () -> "fight",
                new FightRecorder.Limits(lead, quiet, trace, 1 << 20));
        long first = origin();
        ConnectionEventsTee tee = new ConnectionEventsTee(new NoOpConnectionEvents() {
            @Override
            public void clientAttack(long nanos, int entityId) {
                if (nanos - first >= from * SECOND) {
                    recorder.hit(nanos);
                }
            }
        }, new ConnectionEventsTee(recorder, new ConnectionEventsTee(seen, live)));
        try (InputStream in = FightRecorderTest.class.getResourceAsStream("/corpus/reach-cheat-03.actrace")) {
            new TraceReader(in).replay(tee);
        }
        recorder.close();
        recorder.hit(Long.MAX_VALUE);
        recorder.clientSwing(Long.MAX_VALUE);
        return attacks;
    }

    private Map<Long, String> replayed() throws Exception {
        Map<Long, String> attacks = new HashMap<>();
        for (ByteArrayOutputStream b : traces) {
            byte[] trace = b.toByteArray();
            assertEquals(TraceFormat.TYPE_END, trace[trace.length - 1]);
            assertFalse(new String(trace, StandardCharsets.ISO_8859_1).contains("RealName"));
            TraceReader reader = new TraceReader(new ByteArrayInputStream(trace));
            assertEquals("player-1", reader.playerName());
            PlayerContext context = new PlayerContext(NUMBER, "replayed");
            context.addAttackListener((p, a) -> attacks.put(a.arrivalNanos, a.toString()));
            reader.replay(context);
        }
        return attacks;
    }

    @Test
    void aFightReplaysLikeTheLiveConnection() throws Exception {
        Map<Long, String> live = play(5, 1000, 1000, 0);
        assertEquals(1, traces.size());
        assertEquals(1, ended);
        assertFalse(live.isEmpty());
        assertEquals(live, replayed());
    }

    @Test
    void theTimeBeforeTheFirstHitIsInIt() throws Exception {
        long lead = 4;
        Map<Long, String> live = play(lead, 1000, 1000, 20);
        assertEquals(1, traces.size());
        Map<Long, String> replayed = replayed();
        long start = new TraceReader(new ByteArrayInputStream(traces.get(0).toByteArray())).peekNanos();
        long origin = origin();
        long hit = live.keySet().stream().filter(n -> n - origin >= 20 * SECOND).min(Long::compare).get();
        assertTrue(hit - start >= lead * SECOND && hit - start <= 2 * lead * SECOND, "before: " + (hit - start) / 1E9);
        // The lead goes back over earlier hits here; once the client's view has settled they are judged the same.
        for (Map.Entry<Long, String> a : live.entrySet()) {
            if (a.getKey() >= hit) {
                assertEquals(a.getValue(), replayed.get(a.getKey()));
            }
        }
    }

    @Test
    void withoutAHitNothingIsWritten() throws Exception {
        play(5, 5, 1000, 100_000);
        assertEquals(0, traces.size());
    }

    @Test
    void aLongFightGoesOnInTheNextTrace() throws Exception {
        play(5, 1000, 15, 0);
        assertTrue(traces.size() >= 2, "traces: " + traces.size());
        assertEquals(traces.size(), ended);
        long before = Long.MIN_VALUE;
        for (ByteArrayOutputStream b : traces) {
            long start = new TraceReader(new ByteArrayInputStream(b.toByteArray())).peekNanos();
            assertTrue(start > before);
            before = start;
        }
        assertFalse(replayed().isEmpty());
    }

    @Test
    void aFightEndsWhenNobodyHits() throws Exception {
        play(1, 1, 1000, 0);
        assertTrue(traces.size() >= 2, "a pause of a second ends a fight: " + traces.size());
        assertEquals(traces.size(), ended);
    }

    @Test
    void aFullDiskEndsTheTraceAndNothingElse() throws Exception {
        chunksLeft = 5;
        Map<Long, String> live = play(5, 1000, 1000, 0);
        assertFalse(live.isEmpty());
        assertEquals(traces.size(), ended);
    }
}
