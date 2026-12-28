package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The constant recording: every file replays on its own as the live connection ran, and names nobody. */
class ContinuousRecorderTest {

    private static final long SECOND = 1_000_000_000L;
    private static final UUID REAL = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID PSEUDONYM = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");

    /** Keeps the traces in memory; {@code chunksLeft} is the room there is. */
    private static final class Memory implements ContinuousRecorder.Traces {
        final List<ByteArrayOutputStream> traces = new ArrayList<>();
        int chunksLeft = Integer.MAX_VALUE;
        int ended;

        @Override
        public ContinuousRecorder.Trace open() {
            if (chunksLeft <= 0) {
                return null;
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            traces.add(bytes);
            return new ContinuousRecorder.Trace() {
                @Override
                public byte[] chunk() {
                    return chunksLeft-- > 0 ? new byte[1024] : null;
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
    }

    private static PlayerContext run(Memory memory, long traceNanos, Map<Long, String> attacks) throws Exception {
        PlayerContext live = new PlayerContext(REAL, "RealName");
        live.addAttackListener((p, a) -> attacks.put(a.arrivalNanos, a.toString()));
        ContinuousRecorder recorder = new ContinuousRecorder(live, memory, "player-00000000", PSEUDONYM, traceNanos);
        try (InputStream in = ContinuousRecorderTest.class.getResourceAsStream("/corpus/reach-vape-4.0.actrace")) {
            new TraceReader(in).replay(new ConnectionEventsTee(recorder, live));
        }
        recorder.traceFlag(1L, "ReachA", true, 1, 1F, 20, "hit OtherPlayer");
        recorder.close();
        recorder.clientSwing(2L);
        return live;
    }

    @Test
    void everyFileReplaysLikeTheLiveConnection() throws Exception {
        Memory memory = new Memory();
        Map<Long, String> live = new HashMap<>();
        run(memory, 20 * SECOND, live);
        assertTrue(memory.traces.size() >= 2, "files: " + memory.traces.size());
        assertEquals(memory.traces.size(), memory.ended);
        Map<Long, String> replayed = new HashMap<>();
        List<Long> starts = new ArrayList<>();
        for (ByteArrayOutputStream b : memory.traces) {
            byte[] trace = b.toByteArray();
            assertEquals(TraceFormat.TYPE_END, trace[trace.length - 1]);
            starts.add(new TraceReader(new ByteArrayInputStream(trace)).peekNanos());
            TraceReader reader = new TraceReader(new ByteArrayInputStream(trace));
            assertEquals("player-00000000", reader.playerName());
            assertEquals(PSEUDONYM, reader.uuid());
            PlayerContext context = new PlayerContext(PSEUDONYM, "replayed");
            context.addAttackListener((p, a) -> replayed.put(a.arrivalNanos, a.toString()));
            reader.replay(context);
        }
        List<String> differ = new ArrayList<>();
        int judged = 0;
        for (Map.Entry<Long, String> e : live.entrySet()) {
            // Right after a keyframe the target is a box (traceEntityView) until its next updates arrive.
            if (starts.stream().noneMatch(s -> e.getKey() >= s && e.getKey() < s + 2 * SECOND)) {
                judged++;
                if (!e.getValue().equals(replayed.get(e.getKey()))) {
                    differ.add(e.getValue() + " replayed " + replayed.get(e.getKey()));
                }
            }
        }
        assertTrue(judged >= 100, "attacks: " + judged);
        assertEquals(new ArrayList<String>(), differ);
    }

    @Test
    void nothingNamesAPlayer() throws Exception {
        Memory memory = new Memory();
        run(memory, 3600 * SECOND, new HashMap<>());
        assertEquals(1, memory.traces.size());
        String text = new String(memory.traces.get(0).toByteArray(), StandardCharsets.ISO_8859_1);
        assertFalse(text.contains("RealName"));
        assertFalse(text.contains("OtherPlayer"));
        assertTrue(text.contains("ReachA"), "the flag itself is kept");
        ByteArrayOutputStream uuid = new ByteArrayOutputStream();
        new java.io.DataOutputStream(uuid).writeLong(REAL.getMostSignificantBits());
        assertFalse(text.contains(new String(uuid.toByteArray(), StandardCharsets.ISO_8859_1)));
    }

    @Test
    void withoutRoomTheFileEndsAndANewOneStartsLater() throws Exception {
        Memory memory = new Memory();
        memory.chunksLeft = 20;
        PlayerContext live = new PlayerContext(REAL, "RealName");
        ContinuousRecorder recorder = new ContinuousRecorder(live, memory, "p", PSEUDONYM, 3600 * SECOND);
        ConnectionEventsTee sink = new ConnectionEventsTee(recorder, live);
        long t = 0L;
        while (memory.ended == 0) {
            t += SECOND / 20;
            sink.clientFlying(t, true, 0.5D, 64D, 0.5D, true, 0F, 0F, true);
            assertTrue(t < 600 * SECOND);
        }
        memory.chunksLeft = Integer.MAX_VALUE;
        long lost = t;
        while (memory.traces.size() == 1) {
            t += SECOND / 20;
            sink.clientFlying(t, true, 0.5D, 64D, 0.5D, true, 0F, 0F, true);
        }
        assertEquals(ContinuousRecorder.RETRY_NANOS, t - lost);
        recorder.close();
        assertEquals(20 * 1024, memory.traces.get(0).size());
        for (ByteArrayOutputStream b : memory.traces) {
            int[] flying = {0};
            PlayerContext context = new PlayerContext(PSEUDONYM, "r");
            context.addTickListener((p, nanos) -> flying[0]++);
            new TraceReader(new ByteArrayInputStream(b.toByteArray())).replay(context);
            assertTrue(flying[0] > 0);
        }
    }
}
