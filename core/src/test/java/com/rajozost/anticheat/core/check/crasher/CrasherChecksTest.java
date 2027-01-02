package com.rajozost.anticheat.core.check.crasher;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrasherChecksTest {

    private static final long MS = 1_000_000L;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final CrasherChecks checks = new CrasherChecks(CheckConfig::defaults, violations::add);

    @Test
    void steadyClientNeverDrains() {
        // 150 packets a second for 10 minutes, the most a 1.8.9 client sends.
        for (long i = 0; i < 150L * 600L; i++) {
            assertFalse(checks.onPacket(player, i * 1000 * MS / 150));
        }
        assertTrue(violations.isEmpty());
    }

    @Test
    void stalledUplinkBurstPasses() {
        // 25 s of 65 packets a second held by the network, delivered at once.
        for (int i = 0; i < 25 * 65; i++) {
            assertFalse(checks.onPacket(player, 25_000 * MS));
        }
        assertTrue(violations.isEmpty());
    }

    @Test
    void floodFailsAndReportsOncePerSecond() {
        int failed = 0;
        for (int i = 0; i < 20_000; i++) {
            if (checks.onPacket(player, i * 50_000L)) { // 20,000 a second for 1 s
                failed++;
            }
        }
        assertTrue(failed > 15_000);
        assertEquals(1, violations.size());
        assertEquals(CheckType.CRASHER_A, violations.get(0).check);
    }

    @Test
    void vanillaClicksPass() {
        int[][] ok = {{5, 0, 0}, {-999, 1, 0}, {40, 1, 1}, {36, 8, 2}, {12, 2, 3}, {20, 1, 4}, {-999, 0, 4},
            {-999, 0, 5}, {10, 1, 5}, {-999, 2, 5}, {-999, 4, 5}, {10, 9, 5}, {44, 0, 6}, {89, 0, 0},
            {-1, 0, 0}, {-1, 1, 0}, {-1, 0, 1}, {-1, 1, 1}, {-999, 2, 3}};
        for (int[] c : ok) {
            assertTrue(CrasherChecks.validClick(c[0], c[1], c[2]), c[0] + "/" + c[1] + "/" + c[2]);
        }
    }

    @Test
    void impossibleClicksFail() {
        int[][] bad = {{5, 9, 2}, {5, -1, 2}, {5, 2, 0}, {90, 0, 0}, {-1, 2, 0}, {-1, 0, 2}, {-1, 2, 3}, {-1, 0, 4}, {-1, 0, 5}, {-1, 0, 6},
            {-2, 0, 0}, {-998, 0, 0}, {-999, 0, 1},
            {-999, 3, 2}, {10, 3, 5}, {10, 11, 5}, {10, 1, 6}, {10, 0, 7}, {10, 16, 3},
            // drag: start and end are sent at -999, an added slot on its slot (-999 there throws on the server)
            {-999, 1, 5}, {-999, 5, 5}, {-999, 9, 5}, {10, 0, 5}, {10, 2, 5}, {10, 4, 5}, {10, 10, 5}};
        for (int[] c : bad) {
            assertFalse(CrasherChecks.validClick(c[0], c[1], c[2]), c[0] + "/" + c[1] + "/" + c[2]);
        }
        assertTrue(checks.onWindowClick(player, 5, 40, 2, false));
        assertFalse(checks.onWindowClick(player, 5, 40, 2, true)); // creative: not judged
        assertEquals(1, checks.failures(CheckType.CRASHER_B));
    }

    @Test
    void packetsBeforeTheJoinAreReportedOnce() {
        checks.onBeforeJoin(player, 0, 0);
        assertEquals(0, checks.failures(CheckType.CRASHER_A) + checks.failures(CheckType.CRASHER_B));
        checks.onBeforeJoin(player, 500, 3);
        assertEquals(1, checks.failures(CheckType.CRASHER_A));
        assertEquals(1, checks.failures(CheckType.CRASHER_B));
        assertEquals(500, checks.failedFlood());
        assertEquals(3, checks.failedOther());
    }

    @Test
    void slotBeyondTheOpenWindowFails() {
        // The 1.8.8 server looks every clicked slot up in Container.getSlot (ArrayList.get): a slot at or beyond the
        // container's size throws on the main thread. The player inventory has 45 slots, so 45-89 were let through.
        assertTrue(CrasherChecks.validClick(44, 0, 0, CrasherChecks.PLAYER_WINDOW_SLOTS)); // hotbar slot 8
        assertTrue(CrasherChecks.validClick(-999, 0, 0, CrasherChecks.PLAYER_WINDOW_SLOTS));
        for (int mode = 0; mode <= 6; mode++) {
            assertFalse(CrasherChecks.validClick(45, 0, mode, CrasherChecks.PLAYER_WINDOW_SLOTS), "mode " + mode);
            assertFalse(CrasherChecks.validClick(60, 0, mode, CrasherChecks.PLAYER_WINDOW_SLOTS), "mode " + mode);
        }
        assertTrue(checks.onWindowClick(player, 60, 0, 0, false, CrasherChecks.PLAYER_WINDOW_SLOTS));
        assertFalse(checks.onWindowClick(player, 60, 0, 0, false, CrasherChecks.ANY_WINDOW)); // size unknown: as before
        assertFalse(checks.onWindowClick(player, 60, 0, 0, true, CrasherChecks.PLAYER_WINDOW_SLOTS)); // creative
        assertEquals(1, checks.failures(CheckType.CRASHER_B));
        // A single chest (27) has 63 slots with the inventory: the last one passes, the next fails.
        int chest = CrasherChecks.windowSlots("minecraft:chest", 27);
        assertEquals(63, chest);
        assertTrue(CrasherChecks.validClick(62, 1, 1, chest));
        assertFalse(CrasherChecks.validClick(63, 1, 1, chest));
    }

    @Test
    void onlyChestsHaveChestSlots() {
        assertEquals(27, CrasherChecks.chestSlots("minecraft:chest", 27));
        assertEquals(54, CrasherChecks.chestSlots("minecraft:container", 54));
        assertEquals(0, CrasherChecks.chestSlots("minecraft:dispenser", 9));
        assertEquals(0, CrasherChecks.chestSlots("minecraft:container", 63));
        assertEquals(0, CrasherChecks.chestSlots(null, 27));
    }

    @Test
    void windowSlotsMatchThe188Containers() {
        assertEquals(90, CrasherChecks.windowSlots("minecraft:chest", 54));
        assertEquals(90, CrasherChecks.windowSlots("minecraft:container", 200)); // never above the old 0-89 range
        assertEquals(46, CrasherChecks.windowSlots("minecraft:crafting_table", 0));
        assertEquals(38, CrasherChecks.windowSlots("minecraft:enchanting_table", 0));
        assertEquals(39, CrasherChecks.windowSlots("minecraft:anvil", 0));
        assertEquals(39, CrasherChecks.windowSlots("minecraft:furnace", 3));
        assertEquals(40, CrasherChecks.windowSlots("minecraft:brewing_stand", 4));
        assertEquals(41, CrasherChecks.windowSlots("minecraft:hopper", 5));
        assertEquals(45, CrasherChecks.windowSlots("minecraft:dispenser", 9));
        assertEquals(37, CrasherChecks.windowSlots("minecraft:beacon", 1));
        assertEquals(39, CrasherChecks.windowSlots("minecraft:villager", 3));
        assertEquals(38, CrasherChecks.windowSlots("EntityHorse", 2));
        assertEquals(53, CrasherChecks.windowSlots("EntityHorse", 17));
    }

    @Test
    void unreadableBookFails() {
        assertTrue(checks.onUnreadableBook(player));
        assertEquals(1, checks.failures(CheckType.CRASHER_C));
    }

    /** 1.16+ swap the slot under the cursor with the off hand, and ViaVersion passes that click on as it is. */
    @Test
    void offHandKeyInAWindowIsDroppedWithoutAFlag() {
        player.clientVersion(0, Protocols.V1_16);
        assertTrue(checks.onWindowClick(player, 5, 40, 2, false));
        assertEquals(0, checks.failures(CheckType.CRASHER_B));
        assertTrue(checks.onWindowClick(player, -999, 40, 2, false));
        assertTrue(checks.onWindowClick(player, 5, 41, 2, false));
        assertEquals(2, checks.failures(CheckType.CRASHER_B));
        player.clientVersion(0, Protocols.V1_15);
        assertTrue(checks.onWindowClick(player, 5, 40, 2, false));
        assertEquals(3, checks.failures(CheckType.CRASHER_B));
    }

    /** A signed page is JSON: only what the player wrote counts. */
    @Test
    void signedPagesCountTheirText() {
        String text = repeat("it's \"ok\"\n", 25);
        String json = text.replace("\"", "\\\"").replace("\n", "\\n").replace("'", "\\u0027");
        assertEquals(250, CrasherChecks.pageLength(text));
        assertEquals(250, CrasherChecks.pageLength("\"" + json + "\""));
        assertEquals(250, CrasherChecks.pageLength("{\"text\":\"" + json + "\"}"));
        assertEquals(0, CrasherChecks.pageLength("\"\""));
        assertEquals(1, CrasherChecks.pageLength("\""));
        assertEquals(300, CrasherChecks.pageLength("{\"text\":\"" + repeat("a", 300) + "\"}"));
    }

    @Test
    void newerClientsWriteLargerBooks() {
        player.clientVersion(0, Protocols.V1_14);
        assertFalse(checks.onBook(player, 100, 1023, 16));
        assertTrue(checks.onBook(player, 101, 10, 0));
        assertTrue(checks.onBook(player, 1, 1024, 0));
    }

    private static String repeat(String s, int times) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < times; i++) {
            out.append(s);
        }
        return out.toString();
    }

    @Test
    void bookSpamAndOversizedBooksFail() {
        assertFalse(checks.onBook(player, 50, 256, 16));
        assertTrue(checks.onBook(player, 51, 10, 0));
        assertTrue(checks.onBook(player, 1, 257, 0));
        assertTrue(checks.onBook(player, 1, 10, 17));
        // One book every 4 ticks (the fastest right click) passes, 50 in a second do not.
        for (int i = 0; i < 100; i++) {
            assertFalse(checks.onPayload(player, i * 200 * MS, CrasherChecks.PAYLOAD_BOOK));
        }
        int failed = 0;
        for (int i = 0; i < 50; i++) {
            if (checks.onPayload(player, 100_000 * MS + i * 20 * MS, CrasherChecks.PAYLOAD_SIGN)) {
                failed++;
            }
        }
        assertTrue(failed >= 38, "failed " + failed);
    }

    @Test
    void anvilTypingPassesPayloadFloodFails() {
        for (int i = 0; i < 600; i++) { // 15 keys a second for 40 s
            assertFalse(checks.onPayload(player, i * 66 * MS, CrasherChecks.PAYLOAD_OTHER));
        }
        int failed = 0;
        for (int i = 0; i < 1000; i++) {
            if (checks.onPayload(player, 100_000 * MS + i * MS, CrasherChecks.PAYLOAD_OTHER)) {
                failed++;
            }
        }
        assertTrue(failed > 900);
    }

    @Test
    void badNumbersFail() {
        assertFalse(checks.onFlying(player, true, 1.5, 64, -29_999_999, true, 1e9F, 90F));
        assertTrue(checks.onFlying(player, true, Double.NaN, 64, 0, false, 0F, 0F));
        assertTrue(checks.onFlying(player, true, 0, Double.POSITIVE_INFINITY, 0, false, 0F, 0F));
        assertTrue(checks.onFlying(player, true, 3.1e7, 64, 0, false, 0F, 0F));
        assertTrue(checks.onFlying(player, false, 0, 0, 0, true, Float.NaN, 0F));
        assertEquals(4, checks.failures(CheckType.CRASHER_D));
    }

    @Test
    void disabledChecksLetEverythingThrough() {
        CheckConfig off = CheckConfig.defaults();
        for (CheckType t : CheckType.values()) {
            if (t.family().equals("Crasher")) {
                off = off.with(t, new com.rajozost.anticheat.core.check.CheckSettings(false, false, 2.5D, 0.05D, 0.0D));
            }
        }
        CheckConfig cfg = off;
        CrasherChecks c = new CrasherChecks(() -> cfg, violations::add);
        for (int i = 0; i < 5000; i++) {
            assertFalse(c.onPacket(player, 0L));
            assertFalse(c.onPayload(player, 0L, CrasherChecks.PAYLOAD_BOOK));
        }
        assertFalse(c.onWindowClick(player, 5, 40, 2, false));
        assertFalse(c.onBook(player, 999, 999, 999));
        // Not reported and not the server's to cancel, but still kept out of the checks' models.
        assertTrue(c.onFlying(player, true, Double.NaN, 0, 0, true, Float.NaN, 0F));
        assertFalse(c.numbersOn());
        assertTrue(violations.isEmpty());
        assertEquals(5000, c.packets(), "packets are counted even with CrasherA off");
        assertEquals(0, c.clicksJudged());
        assertEquals(0, c.payloadsJudged());
    }

    @Test
    void floodReportsAgainAfterASecondAndCounts() {
        for (int i = 0; i < 3000; i++) {
            checks.onPacket(player, 0L);
        }
        long failed = checks.failedFlood();
        assertTrue(failed > 0);
        for (int i = 0; i < 3000; i++) {
            checks.onPacket(player, 1_100 * MS);
        }
        assertEquals(2, checks.failures(CheckType.CRASHER_A), "one report per second");
        assertTrue(checks.failedFlood() > failed);
        assertEquals(6000, checks.packets());
    }

    @Test
    void spamDetailNamesTheKind() {
        for (int i = 0; i < 20; i++) {
            checks.onPayload(player, 0L, CrasherChecks.PAYLOAD_BOOK);
        }
        for (int i = 0; i < 100; i++) {
            checks.onPayload(player, 0L, CrasherChecks.PAYLOAD_OTHER);
        }
        assertTrue(violations.get(0).detail.startsWith("book edit spam"), violations.get(0).detail);
        assertTrue(violations.get(1).detail.startsWith("plugin message spam"), violations.get(1).detail);
        assertEquals(120, checks.payloadsJudged());
        assertTrue(checks.failedOther() > 0);
    }

    @Test
    void validClickCountsAndResults() {
        assertFalse(checks.onWindowClick(player, 5, 0, 0, false));
        assertEquals(1, checks.clicksJudged());
        assertEquals(0, checks.failures(CheckType.CRASHER_B));
        assertEquals(0.0D, checks.buffer(CheckType.CRASHER_D));
        assertEquals(0, checks.violations(CheckType.CRASHER_C));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> checks.failures(CheckType.REACH_A));
    }

    @Test
    void chatAndTabFloodFailCrasherE() {
        long now = 0L;
        // A held Tab key at 30 a second and a command every 250 ms never fail.
        for (int i = 0; i < 600; i++) {
            now += 33_333_333L;
            assertFalse(checks.onChat(player, now, CrasherChecks.CHAT_TAB));
            if (i % 8 == 0) {
                assertFalse(checks.onChat(player, now, CrasherChecks.CHAT_COMMAND));
            }
        }
        assertEquals(0, checks.failures(CheckType.CRASHER_E));
        // A command flood: 100 in one moment.
        int failed = 0;
        for (int i = 0; i < 100; i++) {
            if (checks.onChat(player, now, CrasherChecks.CHAT_COMMAND)) {
                failed++;
            }
        }
        assertTrue(failed >= 100 - (int) CrasherChecks.CHAT_BURST, "failed " + failed);
        assertEquals(1, checks.failures(CheckType.CRASHER_E));
        // A tab-complete flood a second later.
        now += 1_000_000_000L;
        for (int i = 0; i < 500; i++) {
            checks.onChat(player, now, CrasherChecks.CHAT_TAB);
        }
        assertEquals(2, checks.failures(CheckType.CRASHER_E));
        // Still flooding the next second: confirmed.
        now += 1_000_000_000L;
        for (int i = 0; i < 500; i++) {
            checks.onChat(player, now, CrasherChecks.CHAT_TAB);
        }
        assertEquals(3, checks.failures(CheckType.CRASHER_E));
        assertTrue(checks.violations(CheckType.CRASHER_E) > 0);
    }

    /** Spam without a burst: 4 messages a second go on for ever, 12 a second use the burst up within 3 s. */
    @Test
    void steadyChatSpamFailsCrasherE() {
        long now = 0L;
        for (int i = 0; i < 2_400; i++) {
            now += 250 * MS;
            assertFalse(checks.onChat(player, now, CrasherChecks.CHAT_MESSAGE));
        }
        long start = now;
        while (checks.failures(CheckType.CRASHER_E) == 0) {
            now += 83 * MS;
            checks.onChat(player, now, CrasherChecks.CHAT_MESSAGE);
            assertTrue(now - start <= 3_000 * MS, "12 a second for 3 s without a failure");
        }
        assertTrue(violations.get(0).detail.contains("chat"), violations.get(0).detail);
    }

    /** Tab completions and chat have a budget each; both are full again after a pause. */
    @Test
    void aTabFloodLeavesTheChatItsOwnBudgetCrasherE() {
        long now = 1_000 * MS;
        for (int i = 0; i < 300; i++) {
            assertEquals(i >= (int) CrasherChecks.TAB_BURST, checks.onChat(player, now, CrasherChecks.CHAT_TAB), "tab " + i);
        }
        assertEquals(1, checks.failures(CheckType.CRASHER_E), "one report a second");
        assertTrue(violations.get(0).detail.contains("tab-complete"), violations.get(0).detail);
        for (int i = 0; i < (int) CrasherChecks.CHAT_BURST; i++) {
            assertFalse(checks.onChat(player, now, CrasherChecks.CHAT_COMMAND), "command " + i);
        }
        now += 10_000 * MS;
        for (int i = 0; i < (int) CrasherChecks.TAB_BURST; i++) {
            assertFalse(checks.onChat(player, now, CrasherChecks.CHAT_TAB), "tab " + i + " after a pause");
        }
        assertEquals(1, checks.failures(CheckType.CRASHER_E));
    }

    @Test
    void creativeActionOutsideCreativeFailsF() {
        assertFalse(checks.onCreativeAction(player, true));
        assertEquals(0, checks.screenJudged());
        assertTrue(checks.onCreativeAction(player, false));
        assertEquals(1, checks.failures(CheckType.CRASHER_F));
        assertTrue(checks.onCreativeAction(player, false));
        assertTrue(checks.violations(CheckType.CRASHER_F) > 0);
    }

    @Test
    void tabTextLongerThanTheChatFieldFailsF() {
        assertFalse(checks.onTabText(player, 1, false));
        assertFalse(checks.onTabText(player, CrasherChecks.TAB_TEXT_LIMIT, false));
        assertEquals(0, checks.failures(CheckType.CRASHER_F));
        // A command block in creative, or a client whose version is not known yet.
        assertFalse(checks.onTabText(player, 4000, true));
        assertTrue(checks.onTabText(player, CrasherChecks.TAB_TEXT_LIMIT + 1, false));
        assertTrue(checks.onTabText(player, 30_000, false));
        assertEquals(2, checks.failures(CheckType.CRASHER_F));
        assertEquals(4, checks.screenJudged());
    }

    @Test
    void tabTextOfNewerClientsIsNotJudged() {
        // 1.11 raised the chat field to 256 characters; 1.13 sends whole commands.
        player.clientVersion(0, 315);
        assertFalse(checks.onTabText(player, 256, false));
        player.clientVersion(0, 5);
        assertTrue(checks.onTabText(player, 101, false));
        assertEquals(1, checks.screenJudged());
    }

    @Test
    void honestLargeItemsPassTheByteBudget() {
        // A hand holding/placing a full written book (~39 KB unpacked at its largest, measured) now and then: a 39 KB
        // item every 2 s for 10 minutes, well under 128 KB a second.
        int book = 39_000;
        for (long i = 0; i < 300L; i++) {
            assertFalse(checks.onItemBytes(player, i * 2_000L * MS, book));
        }
        assertTrue(violations.isEmpty());
        assertEquals(300, checks.itemBytesJudged());
    }

    @Test
    void burstOfSeveralBooksAtOncePasses() {
        // The burst holds several full books delivered together after a stall (512 KB).
        for (int i = 0; i < 12; i++) {
            assertFalse(checks.onItemBytes(player, 5_000 * MS, 39_000));
        }
        assertTrue(violations.isEmpty());
    }

    @Test
    void streamOfLargeItemsFailsAndReportsOncePerSecond() {
        // Large accepted items (250 KB each) ten times a second: 2.5 MB a second, far over the 128 KB budget.
        int failed = 0;
        for (int i = 0; i < 100; i++) { // within one second (8 ms apart)
            if (checks.onItemBytes(player, i * 8L * MS, 250_000)) {
                failed++;
            }
        }
        assertTrue(failed > 90);
        assertEquals(1, violations.size());
        assertEquals(CheckType.CRASHER_G, violations.get(0).check);
    }

    @Test
    void itemBytesAlertOnly() {
        // CrasherG never drops a packet: the platform only cancels on a rule that mitigates.
        assertFalse(CheckType.CRASHER_G.rule().mitigates);
    }
}
