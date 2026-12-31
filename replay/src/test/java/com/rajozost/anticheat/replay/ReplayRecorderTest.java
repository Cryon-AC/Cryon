package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.sim.VanillaCombatSimulation;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.ViaSettings;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Auto-replay: a capture cut out of a real trace mid-session must replay into the core as the live connection ran
 * (the keyframe of its first segment stands in for everything before it), cover the configured window, and stay
 * within the memory bound.
 */
class ReplayRecorderTest {

    private static final long SECOND = 1_000_000_000L;

    @Test
    void captureReplaysLikeTheLiveConnection() throws Exception {
        UUID uuid = UUID.randomUUID();
        PlayerContext live = new PlayerContext(uuid, "live");
        List<ReplayRecorder.Capture> out = new ArrayList<>();
        ReplayRecorder recorder = new ReplayRecorder(live, out::add, 5 * SECOND, 5 * SECOND, 30 * SECOND, 1 << 20);
        // Attack results by arrival time: the replay must resolve the same attacks the same way.
        Map<Long, String> liveAttacks = new HashMap<>();
        long[] triggerAt = {0};
        int[] seen = {0};
        live.addAttackListener((p, a) -> {
            liveAttacks.put(a.arrivalNanos, a.toString());
            if (++seen[0] == 40) {
                triggerAt[0] = a.arrivalNanos;
                assertTrue(recorder.trigger(a.arrivalNanos, "ReachA"));
                assertTrue(recorder.trigger(a.arrivalNanos, "HitboxA"));
                assertTrue(recorder.trigger(a.arrivalNanos, "ReachA"));
            }
        });
        try (InputStream in = getClass().getResourceAsStream("/corpus/reach-cheat-03.actrace")) {
            assertNotNull(in);
            new TraceReader(in).replay(new ConnectionEventsTee(recorder, live));
        }
        assertTrue(triggerAt[0] != 0, "trace has 40 attacks");
        assertEquals(1, out.size(), "one capture");
        ReplayRecorder.Capture c = out.get(0);
        assertEquals("ReachA,HitboxA", c.label);
        assertTrue(c.beforeNanos >= 10 * SECOND && c.beforeNanos <= 15 * SECOND, "before " + c.beforeNanos / 1e9);
        assertTrue(c.afterNanos >= 5 * SECOND && c.afterNanos < 6 * SECOND, "after " + c.afterNanos / 1e9);
        assertTrue(recorder.busy(triggerAt[0] + 10 * SECOND), "cooldown");

        TraceReader reader = new TraceReader(new ByteArrayInputStream(c.trace));
        assertEquals("live", reader.playerName());
        assertEquals(uuid, reader.uuid());
        assertTrue(reader.comment().contains("ReachA"));
        PlayerContext replayed = new PlayerContext(uuid, "replayed");
        List<long[]> times = new ArrayList<>();
        List<String> results = new ArrayList<>();
        replayed.addAttackListener((p, a) -> {
            times.add(new long[]{a.arrivalNanos});
            results.add(a.toString());
        });
        reader.replay(replayed);
        assertTrue(results.size() >= 10, "attacks in capture: " + results.size());
        int same = 0;
        for (int i = 0; i < results.size(); i++) {
            if (results.get(i).equals(liveAttacks.get(times.get(i)[0]))) {
                same++;
            }
        }
        // Every attack in the window resolves as it did live (the keyframe restores the targets).
        assertEquals(results.size(), same, same + " of " + results.size() + " attacks identical");
    }

    /** A modern server's capture starts with every player's exact position, pose and scale and the client's own reach. */
    @Test
    void modernCaptureReplaysLikeTheLiveConnection() throws Exception {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        cfg.seed = 5;
        cfg.protocol = 774;
        cfg.serverProtocol = 774;
        cfg.tickEnd = true;
        cfg.ticks = 1200;
        cfg.teleportChance = 0.12;
        cfg.poseChance = 0.1;
        cfg.attributeChance = 0.1;
        UUID uuid = UUID.randomUUID();
        PlayerContext live = new PlayerContext(uuid, "live");
        List<ReplayRecorder.Capture> out = new ArrayList<>();
        ReplayRecorder recorder = new ReplayRecorder(live, out::add, 5 * SECOND, 5 * SECOND, 30 * SECOND, 1 << 20);
        Map<Long, String> liveAttacks = new HashMap<>();
        int[] judged = {0};
        live.addAttackListener((p, a) -> {
            liveAttacks.put(a.arrivalNanos, a.toString());
            if (++judged[0] == 250) {
                assertTrue(recorder.trigger(a.arrivalNanos, "ReachA"));
            }
        });
        new VanillaCombatSimulation(cfg).run(new ConnectionEventsTee(recorder, live));
        assertEquals(1, out.size(), judged[0] + " attacks");

        PlayerContext replayed = new PlayerContext(uuid, "replayed");
        List<String> differ = new ArrayList<>();
        int[] seen = {0};
        long[] start = {0};
        replayed.addTickListener((p, nanos) -> start[0] = start[0] == 0 ? nanos : start[0]);
        replayed.addAttackListener((p, a) -> {
            // Where the client showed the target at the start is a box (traceEntityView) until its next updates arrive.
            if (start[0] == 0 || a.arrivalNanos < start[0] + 2 * SECOND) {
                return;
            }
            seen[0]++;
            if (!a.toString().equals(liveAttacks.get(a.arrivalNanos))) {
                differ.add(a + " live " + liveAttacks.get(a.arrivalNanos));
            }
        });
        new TraceReader(new ByteArrayInputStream(out.get(0).trace)).replay(replayed);
        assertTrue(seen[0] >= 50, "attacks in capture: " + seen[0]);
        assertEquals(new ArrayList<String>(), differ, differ.size() + " of " + seen[0] + " differ");
    }

    /** The keys of a 1.21.2+ client are sent only when they change: a capture starts with the ones held then. */
    @Test
    void captureStartsWithTheKeysAndViaSettingsHeld() throws Exception {
        UUID uuid = UUID.randomUUID();
        PlayerContext live = new PlayerContext(uuid, "live");
        List<ReplayRecorder.Capture> out = new ArrayList<>();
        ReplayRecorder recorder = new ReplayRecorder(live, out::add, SECOND, SECOND, 3600 * SECOND, 1 << 16);
        ConnectionEventsTee sink = new ConnectionEventsTee(recorder, live);
        int settings = ViaSettings.DEFAULTS & ~ViaSettings.HITBOX_MARGIN;
        sink.clientVersion(0L, 774);
        sink.clientViaSettings(0L, settings);
        sink.clientInput(0L, InputKeys.STATE);
        sink.clientInput(SECOND / 10, InputKeys.FORWARD | InputKeys.SPRINT);
        for (long t = SECOND / 2; t <= 10 * SECOND; t += SECOND / 20) {
            sink.clientFlying(t, true, 0.5D, 64.0D, 0.5D, true, 0F, 0F, true);
            if (t == 8 * SECOND) {
                assertTrue(recorder.trigger(t, "TimerA"));
            }
        }
        assertEquals(1, out.size());
        PlayerContext replayed = new PlayerContext(uuid, "replayed");
        new TraceReader(new ByteArrayInputStream(out.get(0).trace)).replay(replayed);
        assertEquals(774, replayed.protocol());
        assertTrue(replayed.keys().inputReported());
        assertEquals(InputKeys.FORWARD | InputKeys.SPRINT, replayed.keys().inputKeys());
        assertEquals(0, replayed.keys().inputPackets(), "the keyframe is no packet");
        assertTrue(replayed.viaSettingsReported());
        assertEquals(settings, replayed.viaSettings());
    }

    /** Sneak and sprint are sent only when they change: a capture starts with the ones the client has. */
    @Test
    void captureStartsWithTheSneakAndSprintHeld() throws Exception {
        for (int started : new int[]{ConnectionEvents.ACTION_START_SNEAKING, ConnectionEvents.ACTION_START_SPRINTING}) {
            UUID uuid = UUID.randomUUID();
            PlayerContext live = new PlayerContext(uuid, "live");
            List<ReplayRecorder.Capture> out = new ArrayList<>();
            ReplayRecorder recorder = new ReplayRecorder(live, out::add, SECOND, SECOND, 3600 * SECOND, 1 << 16);
            ConnectionEventsTee sink = new ConnectionEventsTee(recorder, live);
            sink.clientEntityAction(0L, started);
            for (long t = SECOND / 2; t <= 10 * SECOND; t += SECOND / 20) {
                sink.clientFlying(t, true, 0.5D, 64.0D, 0.5D, true, 0F, 0F, true);
                if (t == 8 * SECOND) {
                    assertTrue(recorder.trigger(t, "TimerA"));
                }
            }
            assertEquals(1, out.size());
            PlayerContext replayed = new PlayerContext(uuid, "replayed");
            new TraceReader(new ByteArrayInputStream(out.get(0).trace)).replay(replayed);
            boolean sprints = started == ConnectionEvents.ACTION_START_SPRINTING;
            assertEquals(sprints, replayed.self().sprinting());
            assertEquals(!sprints, replayed.self().sneaking());
        }
    }

    @Test
    void cooldownAndBoundedSegments() throws Exception {
        UUID uuid = UUID.randomUUID();
        PlayerContext live = new PlayerContext(uuid, "live");
        List<ReplayRecorder.Capture> out = new ArrayList<>();
        // Tiny segments: rotation by size keeps memory bounded however long the trace.
        ReplayRecorder recorder = new ReplayRecorder(live, out::add, 3600 * SECOND, SECOND, 3600 * SECOND, 4096);
        long[] first = {0};
        live.addTickListener((p, nanos) -> {
            if (first[0] == 0) {
                first[0] = nanos;
            }
            if (nanos - first[0] > 20 * SECOND) {
                recorder.trigger(nanos, "TimerA");
            }
        });
        try (InputStream in = getClass().getResourceAsStream("/corpus/reach-cheat-03.actrace")) {
            new TraceReader(in).replay(new ConnectionEventsTee(recorder, live));
        }
        // The cooldown allows only one capture, and it is at most SEGMENTS segments plus what the capture adds.
        assertEquals(1, out.size());
        assertTrue(out.get(0).trace.length < ReplayRecorder.SEGMENTS * 4096 + 4096 + 512,
                "bytes " + out.get(0).trace.length);
        // Still parses.
        new TraceReader(new ByteArrayInputStream(out.get(0).trace)).replay(new PlayerContext(uuid, "r"));
    }

    @Test
    void shorterCooldownEndsTheRunningOne() throws Exception {
        UUID uuid = UUID.randomUUID();
        PlayerContext live = new PlayerContext(uuid, "live");
        List<ReplayRecorder.Capture> out = new ArrayList<>();
        ReplayRecorder recorder = new ReplayRecorder(live, out::add, 2 * SECOND, SECOND, 3600 * SECOND, 1 << 16);
        long[] first = {0};
        boolean[] switched = {false};
        live.addTickListener((p, nanos) -> {
            if (first[0] == 0) {
                first[0] = nanos;
            }
            if (out.size() == 1 && !switched[0]) {
                // Test mode turned on: the hour-long cooldown gives way to 2 s.
                assertTrue(recorder.busy(nanos));
                recorder.setCooldown(2 * SECOND, nanos);
                switched[0] = true;
            }
            if (nanos - first[0] > 6 * SECOND) {
                recorder.trigger(nanos, "TimerA");
            }
        });
        try (InputStream in = getClass().getResourceAsStream("/corpus/reach-cheat-03.actrace")) {
            new TraceReader(in).replay(new ConnectionEventsTee(recorder, live));
        }
        assertTrue(switched[0]);
        assertTrue(out.size() >= 3, "captures " + out.size());
        for (ReplayRecorder.Capture c : out) {
            new TraceReader(new ByteArrayInputStream(c.trace)).replay(new PlayerContext(uuid, "r"));
        }
    }
}
