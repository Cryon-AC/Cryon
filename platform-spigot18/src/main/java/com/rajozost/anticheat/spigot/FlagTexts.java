package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/** What each rule's flag is called in plain words, and the sentence that explains it ({@code flags.properties}). */
final class FlagTexts {

    /** One kind of flag. Immutable; one instance per line of the file. */
    static final class Text {
        final String title;
        final String sentence;

        Text(String title, String sentence) {
            this.title = title;
            this.sentence = sentence;
        }
    }

    private final Map<String, Text> texts = new HashMap<>();

    private FlagTexts() {
    }

    static FlagTexts load() {
        Properties lines = new Properties();
        try (InputStream in = FlagTexts.class.getResourceAsStream("/flags.properties")) {
            lines.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        FlagTexts t = new FlagTexts();
        for (String key : lines.stringPropertyNames()) {
            String line = lines.getProperty(key);
            int bar = line.indexOf('|');
            t.texts.put(key, new Text(line.substring(0, bar).trim(), line.substring(bar + 1).trim()));
        }
        return t;
    }

    /** The text of a line of the file, or null. */
    Text get(String key) {
        return texts.get(key);
    }

    Text of(Violation v) {
        return of(v.check, v.detail);
    }

    Text of(CheckType check, String detail) {
        if (check == CheckType.PREDICTION_A) {
            Text kind = texts.get("PredictionA." + kind(detail));
            if (kind != null) {
                return kind;
            }
        }
        return texts.get(check.id());
    }

    /** PredictionA's evidence starts with the kind of miss ("Slow, off ..."), or with the input rule ("NoStop: ..."). */
    private static String kind(String detail) {
        if (FlagNumber.knockback(detail) != null) {
            return "Velocity";
        }
        int end = 0;
        while (end < detail.length() && Character.isLetter(detail.charAt(end))) {
            end++;
        }
        return detail.substring(0, end);
    }
}
