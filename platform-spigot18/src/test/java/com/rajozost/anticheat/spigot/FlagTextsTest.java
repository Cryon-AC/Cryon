package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.util.adventure.AdventureSerializer;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.rating.Severity;
import java.util.UUID;
import org.bukkit.ChatColor;
import org.junit.jupiter.api.Test;

/** Alerts in plain words: every rule has a text, and the numbers are read from the evidence the rules write. */
class FlagTextsTest {

    private final FlagTexts texts = FlagTexts.load();

    @Test
    void everyRuleHasAShortText() {
        for (CheckType type : CheckType.values()) {
            check(type.id());
        }
        for (InputRule rule : InputRule.values()) {
            check("PredictionA." + rule.cheat);
        }
    }

    private void check(String key) {
        FlagTexts.Text text = texts.get(key);
        assertNotNull(text, key + " needs a line in flags.properties");
        assertFalse(text.title.isEmpty(), key);
        assertTrue(text.title.length() <= 24, key + ": title too long");
        assertTrue(text.sentence.endsWith(".") && text.sentence.length() <= 130, key + ": " + text.sentence);
        assertFalse(text.sentence.matches("(?i).*\\b(packets?|ticks?|transactions?|vanilla|C0\\w|S\\d\\d)\\b.*"),
                key + " uses a technical word: " + text.sentence);
    }

    @Test
    void predictionANamesTheCheat() {
        assertEquals("NoStop", title("NoStop: keys 1/0 at -1.0000 138.0000 -3.0000; the closest move without the "
                + "forward key ends 0.13720 away (tolerance 0.00001)"));
        assertEquals("Movement", title("Slow, off 0.00881 (tolerance 0.00001): sent 1.0 2.0 3.0, predicted 1.0 2.0 3.1"));
        assertEquals("Less knockback", title("Speed, off 0.1 (tolerance 0.00001): sent 1.0; took 60% horizontal / 100%"
                + " vertical knockback"));
        assertEquals("Movement", title("SomethingNew, off 0.1"));
    }

    private String title(String detail) {
        return texts.of(violation(CheckType.PREDICTION_A, detail)).title;
    }

    @Test
    void numbersComeFromTheEvidence() {
        assertEquals("3.13 blocks (max 3.0)", number(CheckType.REACH_A, "ray 3.134 > 3.0 (vanilla rotation 3.140)"));
        assertEquals("3.13 blocks (max 3.0)", number(CheckType.REACH_B, "nearest point 3,134 > 3,0"));
        assertEquals("3.002 blocks (max 3.0)", number(CheckType.REACH_A, "ray 3.002 > 3.0 (vanilla rotation 3.1)"));
        assertEquals("missed by 0.21 blocks", number(CheckType.HITBOX_A, "hitbox must grow 0.210 to be hit (ray misses)"));
        assertEquals("1.04x speed (normal 1.00x)", number(CheckType.TIMER_A, "tick 61ms ahead of real time"));
        assertEquals("23 clicks per second", number(CheckType.AUTOCLICKER_A, "23.4 clicks/s over 3 s, 24 in the last second"));
        assertEquals("took 60% sideways, 100% up", number(CheckType.PREDICTION_A,
                "Speed, off 0.1; took 60% horizontal / 100% vertical knockback"));
        assertEquals("took 0%", number(CheckType.PREDICTION_A, "Slow, off 0.1; ignored the knockback"));
        assertNull(number(CheckType.WALL_A, "3.0 > 2.0"));
    }

    private static String number(CheckType type, String detail) {
        return FlagNumber.of(violation(type, detail), 1.04D);
    }

    @Test
    void chatLineIsPlainAndHoverHasTheRest() {
        PacketEventsForTests.install();
        Violation v = violation(CheckType.REACH_A, "ray 3.134 > 3.0 (vanilla rotation 3.140)");
        Alerts.Flag f = new Alerts.Flag();
        f.severity = Severity.MEDIUM;
        f.trust = 64;
        FlagTexts.Text text = texts.of(v);
        String chat = AlertText.simple(v, f, text, true);
        assertEquals("[Cryon] alfa: Reach 3.13 blocks (max 3.0) x4\n  \u00bb Hit something further away than the"
                + " game allows.", ChatColor.stripColor(chat));
        assertFalse(AlertText.simple(v, f, text, false).contains("\n"));

        f.trust = 22;
        assertTrue(AlertText.simple(v, f, text, true).contains("This can be a mistake"));

        String hover = AlertText.hover(v, f, text, AlertText.technical(null, v, f, 0L));
        String plain = ChatColor.stripColor(hover).replace('\n', ' ');
        assertTrue(plain.contains("Reach (A)") && plain.contains(v.detail), plain);
        assertTrue(plain.contains("about this flag: 22%"), plain);
        for (String line : ChatColor.stripColor(hover).split("\n")) {
            assertTrue(line.length() <= 55, line);
        }
        String json = AdventureSerializer.serializer(ClientVersion.V_1_8).asJson(AlertText.component(chat, hover));
        assertTrue(json.contains("\"hoverEvent\"") && json.contains("show_text") && json.contains("\"value\""), json);
    }

    private static Violation violation(CheckType type, String detail) {
        return new Violation(type, new UUID(1L, 2L), "alfa", 4, true, 3.0D, 0.134D, detail, 40_000_000L);
    }
}
