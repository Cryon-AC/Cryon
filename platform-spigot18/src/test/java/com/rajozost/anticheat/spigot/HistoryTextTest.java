package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.util.adventure.AdventureSerializer;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.history.HistoryStore;
import java.io.File;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.bukkit.ChatColor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code /cryon lookup}: a list of flags with their time, in pages. */
class HistoryTextTest {

    private static final UUID ID = new UUID(1L, 2L);
    private static final long START = LocalDateTime.of(2026, 12, 25, 23, 54, 10).atZone(ZoneId.systemDefault())
            .toInstant().toEpochMilli();
    private static final long MINUTE = 60_000L;

    @TempDir
    File dir;
    private HistoryStore store;

    @BeforeEach
    void open() {
        PacketEventsForTests.install();
        store = new HistoryStore(dir);
        store.load(new ArrayList<>());
    }

    private void flag(CheckType type, String note, String detail, long minutes) {
        store.record(new Violation(type, ID, "alfa", 9, true, 3.0D, 0.1D, detail, 40_000_000L),
                START + minutes * MINUTE, note, 50, null);
    }

    private List<HistoryText.Line> page(int page) throws IOException {
        return HistoryText.page(store.find("alfa"), FlagTexts.load(), page, false, Collections.emptyList());
    }

    private static String chat(HistoryText.Line line) {
        return ChatColor.stripColor(line.plain).split("\n| \\| ")[0];
    }

    @Test
    void listsFlagsNewestFirstAndJoinsTheSameKindInARow() throws IOException {
        flag(CheckType.BLINK_B, "high, net stable", "x", 0);
        flag(CheckType.PREDICTION_A, "high, net stable", "NoStop: keys 1/0", 100);
        flag(CheckType.PREDICTION_A, "high, net stable", "NoStop: keys 1/0", 101);
        flag(CheckType.PREDICTION_A, "high, net stable", "Slow, off 0.1", 102);
        flag(CheckType.REACH_A, "high, net stable", "ray 3.2 > 3.0", 110);
        flag(CheckType.REACH_A, "high, net stable", "ray 3.2 > 3.0", 116);
        flag(CheckType.REACH_B, "high, net stable", "nearest point 3.134 > 3.0", 118);
        flag(CheckType.TIMER_A, "high 1.04x, net stable", "tick 61ms ahead", 119);
        store.recordBan(ID, "alfa", "ReachA", START + 120 * MINUTE);

        List<HistoryText.Line> lines = page(1);
        FlagTexts texts = FlagTexts.load();
        String[] want = {"[Cryon] Flags for alfa (offline)", "26/12 01:54  Ban ReachA",
            "26/12 01:53  " + texts.get("TimerA").title + " 1.04x speed (normal 1.00x)",
            "26/12 01:52  Reach 3.13 blocks (max 3.0) x2", "26/12 01:44  Reach 3.20 blocks (max 3.0)",
            "26/12 01:36  Movement", "26/12 01:35  NoStop x2", "25/12 23:54  " + texts.get("BlinkB").title};
        assertEquals(want.length, lines.size());
        for (int i = 0; i < want.length; i++) {
            assertEquals(want[i], chat(lines.get(i)));
        }
        assertTrue(lines.get(3).plain.contains("Reach (A), sign ReachB [high, net stable] nearest point 3.134 > 3.0, ping 40ms"));
        assertTrue(lines.get(0).plain.contains("Total 8 failed, 8 confirmed, banned 1x"), lines.get(0).plain);
        String json = json(lines.get(3));
        assertTrue(json.contains("show_text") && json.contains("2 flags, first"), json);
    }

    @Test
    void arrowsTurnThePage() throws IOException {
        for (int i = 0; i < 25; i++) {
            flag(CheckType.BLINK_B, "high", "x", i * 10);
        }
        assertEquals(12, page(1).size());
        assertEquals(7, page(3).size());
        assertEquals("Page 3/3", chat(page(99).get(6)));
        assertEquals("Page 1/3", chat(page(-1).get(11)).split(",")[0]);
        String middle = json(page(2).get(11));
        assertTrue(middle.contains("run_command") && middle.contains("/cryon lookup " + ID + " 1")
                && middle.contains("/cryon lookup " + ID + " 3"), middle);
        assertFalse(json(page(1).get(11)).contains("\u00ab"));
        assertFalse(json(page(3).get(6)).contains("\u00bb"));
    }

    @Test
    void aFlagWithoutANumberShowsOnlyItsName() throws IOException {
        flag(CheckType.REACH_A, null, "no number here", 0);
        assertEquals("25/12 23:54  Reach", chat(page(1).get(1)));
    }

    private static String json(HistoryText.Line line) {
        return AdventureSerializer.serializer(ClientVersion.V_1_8).asJson(line.component);
    }
}
