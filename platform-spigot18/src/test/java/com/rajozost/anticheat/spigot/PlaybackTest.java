package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.replay.TraceWriter;
import com.rajozost.anticheat.replay.clip.ClipReader;
import com.rajozost.anticheat.replay.clip.FightClip;
import com.rajozost.anticheat.replay.clip.Playhead;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code /cryon play} without a server: its words, its angles and where the staff member stands. */
class PlaybackTest {

    private static final long TICK = 50_000_000L;

    /** Two players four blocks apart, one looking at the other; a flag after a second. */
    private static FightClip clip() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter w = new TraceWriter(bytes, "alfa", UUID.randomUUID(), "auto-replay ReachA @world")) {
            w.serverJoinGame(0L, 1);
            w.serverSpawnPlayer(0L, 7, 0, 128, 128);
            w.serverTransaction(0L, 0, (short) -1, false);
            w.clientTransaction(1L, 0, (short) -1, true);
            for (int i = 0; i < 40; i++) {
                if (i % 4 == 0) {
                    w.clientSwing(i * TICK);
                }
                w.serverEntityLook(i * TICK, 7, NearLooks.angle(180.0F), 0);
                w.serverEntityCue(i * TICK, 7, ConnectionEvents.CUE_SWING);
                w.clientFlying(i * TICK, true, 0.0D, 4.0D, 0.0D, true, 0.0F, 0.0F, true);
                if (i == 20) {
                    w.traceFlag(i * TICK, "ReachA", true, 1, 0.3F, 40, "ray 3.300 > 3.0");
                }
            }
        }
        return ClipReader.read(new ByteArrayInputStream(bytes.toByteArray()), 10, 10);
    }

    @Test
    void theLineAboveTheHotbar() throws Exception {
        FightClip clip = clip();
        Playhead at = new Playhead(clip.frames);
        assertTrue(ChatColor.stripColor(PlaybackText.bar(clip, at, -1)).startsWith("-1.0 s | 1 clicks/s"));
        for (int i = 0; i < 30; i++) {
            at.advance();
        }
        at.togglePause();
        String bar = ChatColor.stripColor(PlaybackText.bar(clip, at, -1));
        assertTrue(bar.startsWith("+0.5 s | 5 clicks/s"), bar);
        assertTrue(bar.endsWith("| Paused"), bar);
        assertEquals(ChatColor.GREEN + "Hit from 2.87 blocks", PlaybackText.hit(2.87F));
        assertEquals(ChatColor.RED + "Hit from 3.21 blocks", PlaybackText.hit(3.21F));
        assertTrue(PlaybackText.hit(-2.5F).contains("Hit 2.50 blocks away without aiming"));
        assertEquals("[Cryon] alfa flagged Reach (A): ray 3.300 > 3.0",
                ChatColor.stripColor(PlaybackText.flag(clip, clip.flags.get(0))));
    }

    @Test
    void theStaffStandsBesideTheFightAndLooksAtIt() throws Exception {
        Location at = PlaybackService.view(clip(), null);
        assertEquals(6.0D, Math.abs(at.getX()), 1.0e-6D, "beside the line between them");
        assertEquals(2.0D, at.getZ(), 1.0e-6D, "halfway");
        // A step along the look comes closer to the middle of the fight.
        double toX = at.getX() - Math.sin(Math.toRadians(at.getYaw())) * 6.0D;
        double toZ = at.getZ() + Math.cos(Math.toRadians(at.getYaw())) * 6.0D;
        assertEquals(0.0D, toX, 1.0e-3D);
        assertEquals(2.0D, toZ, 1.0e-3D);
        assertTrue(at.getPitch() > 0.0F, "a little down");
    }

    @Test
    void angles() {
        assertEquals(20.0F, PlaybackFigure.turn(170.0F, -170.0F));
        assertEquals(-20.0F, PlaybackFigure.turn(-170.0F, 170.0F));
        assertEquals(10.0F, PlaybackFigure.turn(725.0F, 15.0F));
        // What a wrapper read from the packet's byte goes back to the same byte.
        for (int b = -128; b < 128; b++) {
            assertEquals(b, NearLooks.angle(b * 360.0F / 256.0F));
            assertEquals(b, NearLooks.angle(b / (256.0F / 360.0F)));
        }
    }
}
