package com.rajozost.anticheat.replay.clip;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.sim.VanillaCombatSimulation;
import com.rajozost.anticheat.replay.TraceWriter;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link ClipReader}: what staff are shown is what the flagged player's client had. */
class ClipReaderTest {

    private static final long MS = 1_000_000L;
    private static final int SELF = 1;
    private static final int OTHER = 7;

    private interface Script {
        void write(TraceWriter w) throws IOException;
    }

    private static byte[] trace(String comment, Script script) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter w = new TraceWriter(bytes, "flagged", UUID.randomUUID(), comment)) {
            script.write(w);
        }
        return bytes.toByteArray();
    }

    private static FightClip read(byte[] trace, int before, int after) throws IOException {
        return ClipReader.read(new ByteArrayInputStream(trace), before, after);
    }

    /** A second of ticks from {@code from}, one block further along x each second. */
    private static void walk(TraceWriter w, long from, int ticks) {
        for (int i = 0; i < ticks; i++) {
            w.clientFlying(from + i * 50 * MS, true, i / 20.0D, 4.0D, 0.0D, true, i, 5.0F, true);
        }
    }

    /** Against a simulated 1.8.9 client: the opponent stands where that client showed it, and a hit has its reach. */
    @Test
    void theOpponentStandsWhereTheClientShowedIt() throws Exception {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        cfg.ticks = 1200;
        cfg.reach = 3.4D;
        cfg.baseLatencyMs = 120;
        VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
        List<double[]> shown = sim.recordShownTarget();
        FightClip clip = read(trace("auto-replay ReachA", sim::run), 1000, 1000);
        assertEquals(2, clip.figures.size());
        Figure other = clip.figures.get(1);
        assertEquals(shown.size() - 1, clip.frames, "a frame per tick, from the first with a position and a look");
        double worst = 0.0D;
        for (int f = 100; f < clip.frames; f++) {
            double[] truth = shown.get(f + 1);
            assertTrue(other.has(f, Figure.SHOWN));
            worst = Math.max(worst, Math.hypot(other.x(f) - truth[0], other.z(f) - truth[2]));
        }
        assertEquals(0.0D, worst, 0.001D);
        float longest = 0.0F;
        int hits = 0;
        for (int f = 0; f < clip.frames; f++) {
            if (!Float.isNaN(clip.hit(f))) {
                hits++;
                longest = Math.max(longest, clip.hit(f));
            }
        }
        double truth = sim.attacks().stream().mapToDouble(a -> a.distance).max().orElse(0.0D);
        assertTrue(hits > 50, "hits " + hits);
        assertEquals(truth, longest, 0.1D);
        assertTrue(longest > 3.0F, "the reach is seen: " + longest);
    }

    @Test
    void aBurstAfterAPauseIsSeenTickByTick() throws Exception {
        byte[] trace = trace("auto-replay BlinkA", w -> {
            w.serverJoinGame(0L, SELF);
            walk(w, 0L, 20);
            // One second of silence, then its 20 ticks at once.
            for (int i = 20; i < 40; i++) {
                w.clientFlying(2000 * MS + i, true, i / 20.0D, 4.0D, 0.0D, true, i, 5.0F, true);
            }
            w.traceFlag(2001 * MS, "BlinkA", true, 1, 1.0F, 40, "held");
        });
        FightClip clip = read(trace, 30, 5);
        Figure self = clip.figures.get(0);
        // The silence takes its time (less what jitter could be), and no tick of the burst is lost.
        assertTrue(clip.frames >= 55 && clip.frames <= 62, "frames " + clip.frames);
        for (int f = 1; f < clip.frames; f++) {
            assertTrue(self.x(f) - self.x(f - 1) < 0.051D, "jump at " + f);
        }
        assertEquals(39 / 20.0D, self.x(clip.frames - 1), 1.0e-9D);
        assertEquals(clip.frames - 1, clip.focus);
    }

    @Test
    void theWindowEndsAtARespawnAndTheWorldIsRead() throws Exception {
        byte[] trace = trace("auto-replay ReachA,AimA @my world @2", w -> {
            w.serverJoinGame(0L, SELF);
            walk(w, 0L, 60);
            w.serverRespawn(3000 * MS);
            walk(w, 3000 * MS, 60);
            w.traceFlag(5000 * MS, "SpeedA", true, 1, 1.0F, 40, "another");
            walk(w, 6000 * MS, 20);
            w.traceFlag(7000 * MS, "AimA", true, 1, 1.0F, 40, "the one");
            walk(w, 7000 * MS, 100);
            w.serverRespawn(12_000 * MS);
            walk(w, 12_000 * MS, 20);
        });
        FightClip clip = read(trace, 30, 60);
        assertEquals("flagged", clip.player);
        assertEquals("my world @2", clip.world);
        assertEquals(79, clip.focus);
        assertEquals(180, clip.frames);
        assertEquals(2, clip.flags.size());
        assertEquals(20, clip.frames - read(trace, 30, 4).frames);
        assertEquals(clip.focus - 20, clip.focus - read(trace, 1, 60).focus);
        assertNull(read(trace("auto-replay ReachA", w -> walk(w, 0L, 5)), 5, 5).world);
    }

    @Test
    void whatTheOthersDidIsShown() throws Exception {
        byte[] trace = trace("auto-replay ReachA", w -> {
            w.serverJoinGame(0L, SELF);
            w.serverSpawnPlayer(0L, OTHER, 0, 128, 96);
            w.serverTransaction(0L, 0, (short) -1, false);
            w.clientTransaction(MS, 0, (short) -1, false);
            walk(w, 0L, 10);
            w.serverEntityLook(500 * MS, OTHER, 64, -32);
            w.serverEntityCue(500 * MS, OTHER, ConnectionEvents.CUE_SWING);
            w.serverEntityCue(500 * MS, SELF, ConnectionEvents.CUE_HURT);
            w.serverEntityCue(500 * MS, SELF, ConnectionEvents.CUE_SWING);
            w.serverEntityFlags(500 * MS, OTHER, 2);
            walk(w, 500 * MS, 10);
        });
        FightClip clip = read(trace, 30, 30);
        assertEquals(2, clip.figures.size(), "nobody was hit: the nearest");
        Figure other = clip.figures.get(1);
        Figure self = clip.figures.get(0);
        assertTrue(other.has(10, Figure.SHOWN));
        assertEquals(3.0D, other.z(10), 1.0e-6D);
        assertEquals(90.0F, other.yaw(10));
        assertEquals(-45.0F, other.pitch(10));
        assertEquals(90.0F, other.yaw(2), "it looked there all along");
        assertTrue(other.has(10, Figure.SWING));
        assertFalse(other.has(11, Figure.SWING));
        assertEquals(0, other.pose(9));
        assertEquals(2, other.pose(12));
        assertTrue(self.has(10, Figure.HURT));
        assertFalse(self.has(10, Figure.SWING), "its own swings are those it sent");
    }

    @Test
    void anEmptyOrBrokenFileSaysSo() throws Exception {
        assertThrows(IOException.class, () -> read(new byte[20], 5, 5));
        byte[] empty = trace("auto-replay ReachA", w -> w.serverJoinGame(0L, SELF));
        assertThrows(IOException.class, () -> read(empty, 5, 5));
    }

    @Test
    void thePlayheadPausesAndSlows() {
        Playhead at = new Playhead(4);
        assertEquals(1, at.advance());
        at.togglePause();
        assertEquals(-1, at.advance());
        at.togglePause();
        at.toggleSlow();
        for (int i = 1; i < Playhead.SLOW; i++) {
            assertEquals(-1, at.advance());
            assertEquals((double) i / Playhead.SLOW, at.between());
        }
        assertEquals(2, at.advance());
        assertEquals(0.0D, at.between());
        at.toggleSlow();
        assertEquals(3, at.advance());
        assertTrue(at.atEnd());
        assertEquals(-1, at.advance());
        at.restart();
        assertEquals(0, at.frame());
    }
}
