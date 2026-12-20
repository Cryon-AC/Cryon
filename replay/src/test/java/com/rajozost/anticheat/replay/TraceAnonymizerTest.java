package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code /cryon report}: an immediate snapshot of the ring, and its pseudonymized copy. */
class TraceAnonymizerTest {

    private static final long SECOND = 1_000_000_000L;
    private static final byte[] KEY = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII);

    private static byte[] corpus(String name) throws Exception {
        try (InputStream in = TraceAnonymizerTest.class.getResourceAsStream("/corpus/" + name)) {
            assertNotNull(in);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) {
                b.write(buf, 0, n);
            }
            return b.toByteArray();
        }
    }

    /** Every record of a trace, as a {@link TraceWriter} writes it (body only). */
    private static byte[] body(byte[] trace) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        new TraceReader(new ByteArrayInputStream(trace)).replay(TraceWriter.body(b));
        return b.toByteArray();
    }

    @Test
    void copyKeepsEveryRecordAndReplacesTheIdentity() throws Exception {
        byte[] original = corpus("reach-vape-4.0.actrace");
        TraceReader head = new TraceReader(new ByteArrayInputStream(original));
        UUID real = head.uuid();
        String name = TraceAnonymizer.pseudonym(KEY, real, "tester-");
        UUID fake = TraceAnonymizer.pseudonymUuid(KEY, real);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TraceAnonymizer.copy(original, out, name, fake, "report: test", head.playerName());

        TraceReader copy = new TraceReader(new ByteArrayInputStream(out.toByteArray()));
        assertEquals(name, copy.playerName());
        assertEquals(fake, copy.uuid());
        assertEquals("report: test", copy.comment());
        assertNotEquals(real, fake);
        assertEquals(4, fake.version());
        assertTrue(name.matches("tester-[0-9a-f]{8}"), name);
        assertEquals(name, TraceAnonymizer.pseudonym(KEY, real, "tester-"), "stable per player");
        assertArrayEquals(body(original), body(out.toByteArray()), "every record unchanged");
    }

    @Test
    void flagDetailsLoseTheRealName() throws Exception {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        TraceWriter w = new TraceWriter(raw, "RealName", UUID.randomUUID(), "");
        w.traceFlag(1L, "ReachA", true, 3, 0.5F, 40, "target realname at 3.4");
        w.close();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TraceAnonymizer.copy(raw.toByteArray(), out, "tester-00000000", UUID.randomUUID(), "", "RealName");
        List<String> details = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(out.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void traceFlag(long nanos, String check, boolean confirmed, int count, float magnitude,
                                  int pingMillis, String detail) {
                details.add(detail);
            }
        });
        assertEquals(1, details.size());
        assertEquals("target player at 3.4", details.get(0));
        assertFalse(new String(out.toByteArray(), StandardCharsets.UTF_8).toLowerCase().contains("realname"));
    }

    @Test
    void snapshotHandsOutTheRingAtOnceAndReplays() throws Exception {
        byte[] original = corpus("reach-vape-4.0.actrace");
        UUID uuid = UUID.randomUUID();
        PlayerContext live = new PlayerContext(uuid, "live");
        List<ReplayRecorder.Capture> out = new ArrayList<>();
        ReplayRecorder recorder = new ReplayRecorder(live, out::add, "report", 5 * SECOND, 0L, 0L, 1 << 20);
        long[] attacks = {0, 0};
        live.addAttackListener((p, a) -> {
            if (++attacks[0] == 40) {
                attacks[1] = a.arrivalNanos;
                assertTrue(recorder.snapshot(a.arrivalNanos, "report"));
                assertFalse(recorder.capturing());
            }
        });
        new TraceReader(new ByteArrayInputStream(original)).replay(new ConnectionEventsTee(recorder, live));
        assertTrue(attacks[1] != 0, "trace has 40 attacks");
        assertEquals(1, out.size(), "exactly one capture, handed out at once");
        ReplayRecorder.Capture c = out.get(0);
        assertEquals(0L, c.afterNanos);
        assertTrue(c.beforeNanos >= 10 * SECOND && c.beforeNanos <= 15 * SECOND, "before " + c.beforeNanos / 1e9);
        TraceReader reader = new TraceReader(new ByteArrayInputStream(c.trace));
        assertTrue(reader.comment().startsWith("report"), reader.comment());
        PlayerContext replayed = new PlayerContext(uuid, "replayed");
        int[] seen = {0};
        replayed.addAttackListener((p, a) -> seen[0]++);
        reader.replay(replayed);
        assertTrue(seen[0] >= 10, "attacks in snapshot: " + seen[0]);
    }
}
