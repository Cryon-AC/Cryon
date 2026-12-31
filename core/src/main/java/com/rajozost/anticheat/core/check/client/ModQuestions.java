package com.rajozost.anticheat.core.check.client;

import com.rajozost.anticheat.core.PlayerContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * ClientJ: whether a client (1.19.4+, on a modern server) has the texts of forbidden mods. First all of them in one
 * question, which a client without any answers with nothing; only one that answers something is asked for each, and for
 * a text that nobody has.
 *
 * <p>The question opens and closes a window within one frame. That would close another screen, let go of the mouse
 * buttons and lose a click, so it waits for a player who turns the mouse (no screen is open then) and does nothing else.
 */
final class ModQuestions {

    /** Ticks without a step, a click, a dig, a used item or a window before a question. */
    static final int CALM_TICKS = 10;
    /** What an anvil's text field holds: the client cuts the rest off. */
    static final int FIELD = 50;
    private static final int MARK = 8;

    private enum Stage { ALL, ALL_SENT, EACH, EACH_SENT, DONE }

    private Stage stage = Stage.ALL;
    /** What was asked for, {@code {mod, key}}; the last one of {@link Stage#EACH_SENT} is nobody's. */
    private String[][] texts;
    private String mark;
    private final List<String[]> found = new ArrayList<>();
    private long swings;
    private int calm;
    private float yaw;
    private float pitch;
    private boolean turned;

    /** After each tick: whether now is the moment for {@link #ask}. */
    boolean moment(PlayerContext player) {
        if (stage != Stage.ALL && stage != Stage.EACH) {
            return false;
        }
        float yawNow = player.self().yaw();
        float pitchNow = player.self().pitch();
        boolean turns = yawNow != yaw || pitchNow != pitch;
        // Two ticks in a row: a teleport turns the player in one.
        boolean byHand = turns && turned;
        turned = turns;
        yaw = yawNow;
        pitch = pitchNow;
        calm = idle(player) ? calm + 1 : 0;
        return byHand && calm >= CALM_TICKS;
    }

    private boolean idle(PlayerContext player) {
        long before = swings;
        swings = player.clicks().swings();
        return swings == before && player.self().movedSq() == 0.0D && player.self().onGround()
                && !player.self().sneaking() && !player.digs().digging() && !player.hand().serverUsesItem()
                && player.window().openWindow() < 0 && player.keys().inputKeys() == 0 && !player.selfPossiblyRiding();
    }

    /** The questions to send now, in this order. */
    List<ModQuestion> ask(String[][] wanted) {
        calm = 0;
        mark = mark();
        if (stage == Stage.ALL) {
            texts = wanted;
            List<String> keys = new ArrayList<>(wanted.length);
            for (String[] text : wanted) {
                keys.add(text[1]);
            }
            stage = Stage.ALL_SENT;
            return Collections.singletonList(new ModQuestion(mark, keys));
        }
        String[][] each = Arrays.copyOf(texts, texts.length + 1);
        each[texts.length] = new String[] {"", "key." + mark() + ".toggle"};
        texts = each;
        List<ModQuestion> questions = new ArrayList<>(texts.length);
        for (int i = 0; i < texts.length; i++) {
            questions.add(new ModQuestion(mark(i), Collections.singletonList(texts[i][1])));
        }
        stage = Stage.EACH_SENT;
        return questions;
    }

    /** An item's name from the client: whether it answers a question of ours. */
    boolean answer(String name) {
        if (mark == null || name == null || !name.startsWith(mark)) {
            return false;
        }
        if (stage == Stage.ALL_SENT) {
            stage = name.length() == mark.length() ? Stage.DONE : Stage.EACH;
        } else if (stage == Stage.EACH_SENT) {
            for (int i = 0; i < texts.length; i++) {
                if (name.startsWith(mark(i))) {
                    answered(i, name.substring(mark(i).length()));
                    break;
                }
            }
        }
        return true;
    }

    private void answered(int i, String text) {
        // A client that protects its player may say the key itself, cut off at the field's end.
        boolean has = !text.trim().isEmpty() && !texts[i][1].startsWith(text);
        if (i < texts.length - 1) {
            if (has) {
                found.add(texts[i]);
            }
            return;
        }
        stage = Stage.DONE;
        if (has) {
            found.clear(); // it has a text that nobody has: its answers say nothing
        }
    }

    boolean asked() {
        return stage != Stage.ALL;
    }

    boolean done() {
        return stage == Stage.DONE;
    }

    /** {@code {mod, key}} of what the client has, once {@link #done}. */
    List<String[]> found() {
        return found;
    }

    /** The names of them, or "none". */
    String names() {
        Set<String> names = new LinkedHashSet<>();
        for (String[] text : found) {
            names.add(text[0]);
        }
        return names.isEmpty() ? "none" : String.join(", ", names);
    }

    private String mark(int i) {
        return mark + i + "|";
    }

    private static String mark() {
        StringBuilder b = new StringBuilder(MARK);
        for (int i = 0; i < MARK; i++) {
            b.append((char) ('a' + ThreadLocalRandom.current().nextInt(26)));
        }
        return b.toString();
    }
}
