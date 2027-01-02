package com.rajozost.anticheat.recorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayersTest {

    private static final UUID ANNA = new UUID(1L, 1L);
    private static final UUID BO = new UUID(2L, 2L);

    @TempDir
    File data;

    private Players open() throws IOException {
        return new Players(data, Runnable::run);
    }

    private String text(String file) throws IOException {
        return new String(Files.readAllBytes(new File(data, file).toPath()), StandardCharsets.UTF_8);
    }

    @Test
    void aPlayerKeepsTheNumber() throws IOException {
        Players p = open();
        Players.Entry anna = p.join(ANNA, "Anna", 1L);
        assertEquals("player-1", anna.name());
        assertEquals("player-2", p.join(BO, "Bo", 1L).name());
        assertNotEquals(ANNA, anna.recordedAs());
        Players again = open();
        assertEquals("player-1", again.join(ANNA, "Anna", 2L).name());
        assertEquals(anna.recordedAs(), again.get(ANNA).recordedAs());
        assertEquals("player-3", again.join(new UUID(3L, 3L), "Carl", 2L).name());
    }

    @Test
    void marksGoAlongWithoutNames() throws IOException {
        Players p = open();
        p.join(ANNA, "Anna", 1L);
        p.join(BO, "Bo", 1L);
        p.mark(p.find("anna"), Players.Mark.CHEAT, 0L);
        p.mark(p.find("player-2"), Players.Mark.LEGIT, 0L);
        assertTrue(text("recordings/labels.csv").matches("player,mark,marked\nplayer-1,cheat,[-0-9]+\nplayer-2,legit,[-0-9]+\n"));
        assertEquals(Players.Mark.CHEAT, open().get(ANNA).mark());
        p.mark(ANNA, Players.Mark.UNKNOWN, 0L);
        assertFalse(text("recordings/labels.csv").contains("player-1"));
    }

    @Test
    void aForgottenPlayerIsGoneAndNotRecordedAgain() throws IOException {
        Players p = open();
        p.join(ANNA, "Anna", 1L);
        assertEquals("player-1", p.forget(ANNA).name());
        assertFalse(text("private/players.yml").contains("Anna"));
        Players again = open();
        assertNull(again.join(ANNA, "Anna", 2L));
        assertTrue(again.allow(ANNA));
        assertEquals("player-2", again.join(ANNA, "Anna", 3L).name(), "never the old number");
    }

    @Test
    void whoIsGoneLongerThanTheRecordingsLeavesTheList() throws IOException {
        Players p = open();
        p.join(ANNA, "Anna", 10L);
        p.join(BO, "Bo", 20L);
        p.tidy(15L);
        assertNull(p.find("Anna"));
        assertEquals(BO, p.find("Bo"));
        assertFalse(text("private/players.yml").contains("Anna"));
    }

    @Test
    void aJoinLeavesTheListToTheDiskThread() throws IOException {
        List<Runnable> queue = new ArrayList<>();
        Players p = new Players(data, queue::add);
        for (int i = 0; i < 5000; i++) {
            p.join(new UUID(9L, i), i == 0 ? "O'Neil: #1" : "P" + i, 1L);
        }
        assertEquals(1, queue.size(), "one write takes them all");
        queue.remove(0).run();
        p.join(new UUID(9L, 7L), "P7", 50L);
        assertEquals(0, queue.size(), "a known player's join waits");
        p.tidy(0L);
        queue.remove(0).run();
        p.finish();
        assertEquals(0, queue.size());
        Players again = open();
        assertEquals(5000, again.count());
        assertEquals("player-1", again.get(again.find("o'neil: #1")).name());
        again.tidy(50L);
        assertEquals(1, again.count(), "the later time was saved");
        assertEquals("player-5001", again.join(ANNA, "Anna", 60L).name());
    }

    @Test
    void anUnreadableListStopsTheRecorder() throws IOException {
        Files.createDirectories(new File(data, "private").toPath());
        Files.write(new File(data, "private/players.yml").toPath(), "players: [".getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class, this::open);
    }
}
