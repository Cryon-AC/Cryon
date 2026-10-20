package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.sim.VanillaCombatSimulation;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TraceRoundTripTest {

    private static List<String> attacks(PlayerContext ctx) {
        List<String> out = new ArrayList<>();
        ctx.addAttackListener((p, a) -> out.add(a.toString()));
        return out;
    }

    @Test
    void replayedTraceProducesIdenticalResults() throws Exception {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        cfg.seed = 11;
        cfg.baseLatencyMs = 120;
        cfg.jitterMs = 60;
        cfg.ticks = 1200;
        cfg.reach = 3.5;

        UUID uuid = UUID.randomUUID();
        PlayerContext live = new PlayerContext(uuid, "sim");
        List<String> liveAttacks = attacks(live);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "sim", uuid, "round trip")) {
            new VanillaCombatSimulation(cfg).run(new ConnectionEventsTee(writer, live));
        }

        TraceReader reader = new TraceReader(new ByteArrayInputStream(bytes.toByteArray()));
        assertEquals("sim", reader.playerName());
        assertEquals(uuid, reader.uuid());
        PlayerContext replayed = new PlayerContext(uuid, "sim");
        List<String> replayedAttacks = attacks(replayed);
        long records = reader.replay(replayed);

        assertTrue(records > 1000);
        assertTrue(liveAttacks.size() > 10);
        assertEquals(liveAttacks, replayedAttacks);
    }

    @Test
    void gameModeRecordRoundTrips() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "gm", uuid, "")) {
            writer.serverGameMode(1L, 1);
        }
        PlayerContext replayed = new PlayerContext(uuid, "gm");
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(replayed);
        assertEquals(1, replayed.gameMode().latest());
    }

    @Test
    void diggingAndBlockPlaceRecordsRoundTrip() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "dig", uuid, "")) {
            writer.clientDigging(1L, ConnectionEvents.DIG_START);
            writer.clientBlockPlace(2L, ConnectionEvents.PLACE_FACE_USE_ITEM);
            writer.clientDigging(3L, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        }
        List<String> seen = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void clientDigging(long nanos, int action) {
                seen.add("dig " + nanos + " " + action);
            }

            @Override
            public void clientBlockPlace(long nanos, int face) {
                seen.add("place " + nanos + " " + face);
            }
        });
        assertEquals(java.util.Arrays.asList("dig 1 0", "place 2 255", "dig 3 5"), seen);
    }

    @Test
    void cameraAndSelfStateRecordsRoundTrip() throws Exception {
        UUID uuid = UUID.randomUUID();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "cam", uuid, "")) {
            writer.traceSelfState(1L, 1.5, 64.0, -2.25, 45F, -10F, true);
            writer.serverJoinGame(2L, 5);
            writer.serverCamera(3L, 9);
        }
        PlayerContext replayed = new PlayerContext(uuid, "cam");
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(replayed);
        assertEquals(1.5, replayed.self().x());
        assertEquals(-2.25, replayed.self().z());
        assertEquals(45F, replayed.self().yaw());
        assertEquals(-10F, replayed.self().pitch());
        assertEquals(9, replayed.cameraEntityId());
    }
}
