package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Another anti-cheat on the server pings the client with ids of the same range. */
class PingLogTest {

    private final PingLog log = new PingLog();

    private void own(int id) {
        assertTrue(log.make((short) id));
        assertTrue(log.written(id, true));
    }

    @Test
    void anAnswerBelongsToTheOldestPingWithItsId() {
        own(-5);
        assertFalse(log.written(-5, true));
        assertFalse(log.written(-6, true));
        assertEquals(PingLog.OWN, log.answered(-5));
        assertEquals(PingLog.OTHER, log.answered(-5));
        assertEquals(PingLog.OTHER, log.answered(-6));
        assertEquals(PingLog.NONE, log.answered(-6));
    }

    @Test
    void noIdThatAnotherPingWaitsFor() {
        log.written(-7, true);
        assertFalse(log.make((short) -7));
        own(-8);
        assertEquals(PingLog.OWN, log.answered(-8)); // the other plugin took the answer to -7
        assertTrue(log.make((short) -7));
    }

    @Test
    void aLongSilenceStaysBounded() {
        for (int i = 1; i <= 10_000; i++) {
            own(-i);
            log.written(-20_000 - i, true);
        }
        assertEquals(PingLog.OTHER, log.answered(-1), "dropped: whose it was is not known");
        for (int i = 9_000; i <= 10_000; i++) {
            assertEquals(PingLog.OWN, log.answered(-i));
            assertEquals(PingLog.OTHER, log.answered(-20_000 - i));
        }
        assertEquals(PingLog.NONE, log.answered(-1));
    }

    /**
     * 20,000 ticks on a line of 1-8 ticks: two pings a tick of the other plugin, whose ids pass ours again and again.
     * {@code first}: it reads the client's answers before us and keeps its own.
     */
    private static void beside(boolean first) {
        SlotWire wire = new SlotWire();
        List<Violation> raised = new ArrayList<>();
        BadPacketsChecks checks = new BadPacketsChecks(CheckConfig::defaults, raised::add);
        wire.session.register(checks);
        ArrayDeque<Short> answers = new ArrayDeque<>();
        ArrayDeque<Boolean> others = new ArrayDeque<>();
        Random r = new Random(3);
        int id = 0;
        int passed = 0;
        int other = 0;
        for (int tick = 0; tick < 20_000; tick++) {
            for (int i = 0; i < 2; i++) {
                short theirs = (short) -(1 + id++ % 32767);
                wire.write(PacketType.Play.Server.WINDOW_CONFIRMATION,
                        b -> b.writeByte(0).writeShort(theirs).writeBoolean(false));
                answers.add(theirs);
                others.add(true);
            }
            wire.session.packets.sendTransaction();
            answers.add(wire.transactions.poll());
            others.add(false);
            for (int keep = 3 * (1 + r.nextInt(8)); answers.size() > keep; ) {
                short answer = answers.poll();
                boolean theirs = others.poll();
                other += theirs ? 1 : 0;
                if (!(first && theirs)) {
                    passed += wire.receive(PacketType.Play.Client.WINDOW_CONFIRMATION,
                            b -> b.writeByte(0).writeShort(answer).writeBoolean(true)) ? 1 : 0;
                }
            }
        }
        assertEquals(0, checks.failures(CheckType.BADPACKETS_A), raised.toString());
        assertEquals(first ? 0 : other, passed);
    }

    @Test
    void theOtherPluginGetsItsAnswersAndWeGetOurs() {
        beside(false);
        beside(true);
    }

    @Test
    void anAnswerToNoPingStillFails() {
        SlotWire wire = new SlotWire();
        BadPacketsChecks checks = new BadPacketsChecks(CheckConfig::defaults, v -> { });
        wire.session.register(checks);
        for (int i = 0; i < 3; i++) {
            wire.session.packets.sendTransaction();
        }
        short own = wire.transactions.poll();
        assertFalse(answer(wire, own), "the server has no use for it");
        assertEquals(0, checks.failures(CheckType.BADPACKETS_A));
        answer(wire, own);
        answer(wire, (short) -3);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_A));
    }

    private static boolean answer(SlotWire wire, short id) {
        return wire.receive(PacketType.Play.Client.WINDOW_CONFIRMATION,
                b -> b.writeByte(0).writeShort(id).writeBoolean(true));
    }
}
