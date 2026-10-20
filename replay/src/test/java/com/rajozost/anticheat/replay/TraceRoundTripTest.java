package com.rajozost.anticheat.replay;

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
}
