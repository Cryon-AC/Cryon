package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * A client older than 1.21.2 on a 1.21.2+ server sends neither the end of its ticks nor its keys: ViaBackwards makes up
 * both, every 50 ms on a timer of its own ({@code PlayerPacketsTickTask}, {@code PlayerStorage}). None of it is the
 * client's.
 */
class ViaBackwardsTicksTest {

    private static final long MS = 1_000_000L;

    @Test
    void theTranslatorsTimerMakesNoTicksOrKeysForAnOlderClient() {
        for (int client : new int[]{Protocols.V1_8, Protocols.V1_9, Protocols.V1_20_5, Protocols.V1_21}) {
            for (int server : new int[]{Protocols.V1_21_2, Protocols.V1_21_11, Protocols.V26_1}) {
                Map<String, Integer> flags = new TreeMap<>();
                ModernWire wire = new ModernWire(client, server, 1,
                        v -> flags.merge(v.check.toString(), 1, Integer::sum));
                int[] judged = {0};
                wire.session.context().addTickListener((p, nanos) -> judged[0]++);
                int sent = play(wire, new Random(client * 31L + server));
                String what = Protocols.name(client) + " on " + Protocols.name(server);
                assertEquals(sent, judged[0], what + ": ticks");
                assertEquals("{}", flags.toString(), what);
                assertFalse(wire.session.context().keys().inputReported(), what + ": keys");
            }
        }
    }

    /** 60 s of a walking client on a line with 0-160 ms of jitter; answers how many ticks it sent. */
    private static int play(ModernWire wire, Random r) {
        long start = System.nanoTime();
        boolean[] storage = {false, false}; // PlayerStorage.tickStarted, tickEndedEarly
        long arrival = 0L;
        long timer = 7 * MS;
        int[] at = {0};
        for (int i = 0; i < 1200; i++) {
            wire.session.packets.pings.make((short) (-1 - i));
            wire.send(new WrapperPlayServerPing(-1 - i), start + i * 50L * MS);
            long jitter = (r.nextInt(8) == 0 ? r.nextInt(160) : r.nextInt(10)) * MS;
            arrival = Math.max(arrival, i * 50L * MS + 40L * MS + jitter);
            for (; timer <= arrival; timer += 50L * MS) {
                wire.receive(PacketType.Play.Client.PLAYER_INPUT, start + timer, b -> b.writeByte(1 + r.nextInt(2)));
                if (storage[1]) {
                    storage[1] = false;
                } else {
                    storage[0] = false;
                    wire.receive(PacketType.Play.Client.CLIENT_TICK_END, start + timer, b -> {
                    });
                }
            }
            long now = start + arrival;
            in(wire, now, -1 - i);
            if (storage[0]) {
                storage[1] = true;
                wire.receive(PacketType.Play.Client.CLIENT_TICK_END, now, b -> {
                });
            }
            storage[0] = true;
            wire.receive(PacketType.Play.Client.PLAYER_POSITION, now, b -> {
                b.writeDouble(at[0]++ * 0.2D);
                b.writeDouble(64.0D);
                b.writeDouble(0.0D);
                b.writeByte(1);
            });
        }
        return at[0];
    }

    private static void in(ModernWire wire, long now, int ping) {
        wire.receive(PacketType.Play.Client.PONG, now, b -> b.writeInt(ping));
    }
}
