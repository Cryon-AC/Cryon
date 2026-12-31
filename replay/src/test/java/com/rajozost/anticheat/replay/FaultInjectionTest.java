package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.rating.CheckProfile;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The legit corpus with packets Cryon never got to see, as if reading them had failed: what one fault of our own accuses
 * a legit player of. It keeps {@link CheckProfile#judgesTargetPosition} true: a measured check that turns out to fail
 * from a lost target position, and is not counted as one proof with the others, fails here by name.
 */
class FaultInjectionTest {

    private static final Path CORPUS = Paths.get("src/test/resources/corpus");
    private static final long SECOND = 1_000_000_000L;
    private static final long EVERY = 20L * SECOND;
    /** A legit player's highest rating after a single lost packet now and then; {@code CorpusTest} allows 20 without. */
    private static final int MAX_RATING = 25;

    @Test
    void aLostTargetPositionIsOneProof() {
        String moves = "serverEntityRelativeMove|serverEntityRotation|serverEntityTeleport";
        Set<String> others = new ConcurrentSkipListSet<>();
        AtomicInteger failed = new AtomicInteger();
        for (long length : new long[]{0L, SECOND / 2L, 5L * SECOND}) {
            legit().parallelStream().forEach(trace -> replay(trace, moves, length, v -> {
                if (CheckProfile.judgesTargetPosition(v.check)) {
                    failed.incrementAndGet();
                } else if (CheckProfile.tier(v.check) != CheckProfile.Tier.TEST) {
                    others.add(v.check.id());
                }
            }));
        }
        assertTrue(failed.get() > 100, "the fault reached the checks: " + failed);
        assertEquals(new TreeSet<String>(), others, "fail from the same fault as Reach, but count as another proof");
    }

    @Test
    void anotherLostPacketAccusesNobody() {
        for (String packet : new String[]{"serverSpawnPlayer", "serverPlayerPosLook", "serverEntityVelocity",
                "clientFlying", "clientEntityAction", "clientSwing",
                "serverHeldItemChange|serverSetSlot|serverWindowItems|clientHeldItemChange"}) {
            legit().parallelStream().forEach(trace -> {
                int rating = replay(trace, packet, 0L, v -> { });
                assertTrue(rating <= MAX_RATING, trace[0] + " rated " + rating + "% after a lost " + packet);
            });
        }
    }

    /** The rows of the corpus' legit traces: file, label, what may fail. */
    private static List<String[]> legit() {
        try {
            return Files.readAllLines(CORPUS.resolve("corpus.tsv"), StandardCharsets.UTF_8).stream()
                    .filter(l -> !l.startsWith("#")).map(l -> l.split("\t"))
                    .filter(f -> f.length > 2 && f[1].equals("legit")).collect(Collectors.toList());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private interface Sink {
        void onViolation(Violation v);
    }

    /**
     * Replays a trace without the packets lost; returns the highest cheat rating. A family of which nobody knows whether its
     * cheat was on does not judge: what it says is no fault of ours.
     */
    private static int replay(String[] row, String packets, long length, Sink sink) {
        String file = row[0];
        int[] rating = {-1};
        CheckConfig config = known(row[2]);
        try {
            byte[] trace = lose(Files.readAllBytes(CORPUS.resolve(file)), packets, length);
            CorpusTest.run("", file, () -> new ByteArrayInputStream(trace), "legit", "", () -> config,
                    new CorpusTest.Probe() {
                        @Override
                        public void onViolation(Violation v) {
                            sink.onViolation(v);
                        }

                        @Override
                        public ConnectionEvents tap() {
                            return new NoOpConnectionEvents();
                        }

                        @Override
                        public void attach(PlayerContext player) {
                        }

                        @Override
                        public void summary(String line) {
                            String peak = line.substring(line.indexOf("rating peak ") + "rating peak ".length());
                            rating[0] = Integer.parseInt(peak.substring(0, peak.indexOf('%')));
                        }
                    });
        } catch (IOException e) {
            throw new IllegalStateException(file, e);
        }
        assertTrue(rating[0] >= 0, "no summary of " + file);
        return rating[0];
    }

    private static CheckConfig known(String expected) {
        CheckConfig config = CheckConfig.defaults();
        for (CheckType t : CheckType.values()) {
            if (CorpusTest.unknownFamily(expected, t)) {
                config = config.with(t, config.get(t).withEnabled(false));
            }
        }
        return config;
    }

    /** The trace without those {@code packets} (a regex of event names) for {@code length} every 20 s; 0: one packet. */
    private static byte[] lose(byte[] trace, String packets, long length) throws IOException {
        TraceReader reader = new TraceReader(new ByteArrayInputStream(trace));
        ByteArrayOutputStream out = new ByteArrayOutputStream(trace.length);
        try (TraceWriter writer = new TraceWriter(out, reader.playerName(), reader.uuid(), reader.comment())) {
            long[] next = {Long.MIN_VALUE};
            reader.replay((ConnectionEvents) Proxy.newProxyInstance(FaultInjectionTest.class.getClassLoader(),
                    new Class<?>[]{ConnectionEvents.class}, (proxy, method, args) -> {
                        if (method.getName().matches(packets) && lost((Long) args[0], next, length)) {
                            return null;
                        }
                        try {
                            return method.invoke(writer, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    }));
        }
        return out.toByteArray();
    }

    private static boolean lost(long nanos, long[] next, long length) {
        if (next[0] == Long.MIN_VALUE) {
            next[0] = nanos + EVERY / 2L;
        }
        if (nanos < next[0]) {
            return false;
        }
        if (nanos >= next[0] + length) {
            next[0] = nanos + EVERY;
            return length == 0L;
        }
        return true;
    }
}
