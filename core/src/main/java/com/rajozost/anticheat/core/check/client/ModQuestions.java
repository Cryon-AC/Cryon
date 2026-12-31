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
 * ClientJ: whether a client (1.19.4+, on a modern server) has the texts or the key bindings of forbidden mods. First all
 * texts in one question, which a client without any answers with nothing, and each binding in one of its own, which a
 * client without it answers with the binding's name. Only one that answers something else is asked again for each, and
 * for a text and a binding that nobody has.
 *
 * <p>The question opens and closes a window within one frame. That would close another screen, let go of the mouse
 * buttons and lose a click, so it waits for a player who turns the mouse (no screen is open then) and does nothing else.
 */
final class ModQuestions {

    /** Ticks without a step, a click, a dig, a used item or a window before a question. */
    static final int CALM_TICKS = 10;
    /** What an anvil's text field holds: the client cuts the rest off. */
    static final int FIELD = 50;
    /** Before the name of a key binding, for a mod without texts; anything else is the key of a text. */
    static final String BINDING = "bind:";
    private static final int MARK = 8;
    /** The last questions of {@link Stage#EACH_SENT}, which are for what nobody has. */
    private static final int MADE_UP = 2;

    private enum Stage { ALL, ALL_SENT, EACH, EACH_SENT, DONE }

    private Stage stage = Stage.ALL;
    /** What was asked for, {@code {mod, key}}; the last {@link #MADE_UP} of {@link Stage#EACH_SENT} are nobody's. */
    private String[][] texts;
    private String mark;
    /** The mark of the last question sent. */
    private String last;
    /** An answer to the first questions says that the client may have one of the mods. */
    private boolean suspect;
    private boolean lies;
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
            stage = Stage.ALL_SENT;
            return sent(all());
        }
        texts = Arrays.copyOf(texts, texts.length + MADE_UP);
        texts[texts.length - 2] = new String[] {"", "key." + mark() + ".toggle"};
        texts[texts.length - 1] = new String[] {"", BINDING + "key." + mark() + ".toggle"};
        List<ModQuestion> questions = new ArrayList<>(texts.length);
        for (int i = 0; i < texts.length; i++) {
            questions.add(isBinding(i) ? binding(i)
                    : new ModQuestion(mark(i), Collections.singletonList(texts[i][1]), null));
        }
        stage = Stage.EACH_SENT;
        return sent(questions);
    }

    private List<ModQuestion> all() {
        List<String> keys = new ArrayList<>(texts.length);
        List<ModQuestion> questions = new ArrayList<>();
        questions.add(new ModQuestion(mark, keys, null));
        for (int i = 0; i < texts.length; i++) {
            if (isBinding(i)) {
                questions.add(binding(i));
            } else {
                keys.add(texts[i][1]);
            }
        }
        return questions;
    }

    private List<ModQuestion> sent(List<ModQuestion> questions) {
        last = questions.get(questions.size() - 1).mark;
        return questions;
    }

    private boolean isBinding(int i) {
        return texts[i][1].startsWith(BINDING);
    }

    private ModQuestion binding(int i) {
        return new ModQuestion(mark(i), Collections.emptyList(), name(i));
    }

    /** The name a client says itself where it does not have the text or the binding. */
    private String name(int i) {
        return isBinding(i) ? texts[i][1].substring(BINDING.length()) : texts[i][1];
    }

    /** An item's name from the client: whether it answers a question of ours. */
    boolean answer(String name) {
        if (mark == null || name == null || !name.startsWith(mark)) {
            return false;
        }
        if (stage != Stage.ALL_SENT && stage != Stage.EACH_SENT) {
            return true;
        }
        int i = question(name);
        boolean has = i < 0 ? name.length() > mark.length() : has(i, name.substring(mark(i).length()));
        if (stage == Stage.ALL_SENT) {
            suspect |= has;
        } else if (has && i >= texts.length - MADE_UP) {
            lies = true;
        } else if (has && i >= 0) {
            found.add(texts[i]);
        }
        if (name.startsWith(last)) {
            stage = stage == Stage.ALL_SENT && suspect ? Stage.EACH : Stage.DONE;
            if (lies) {
                found.clear(); // it has what nobody has: its answers say nothing
            }
        }
        return true;
    }

    /** Which of {@link #texts} it answers; -1: all of them in one. */
    private int question(String name) {
        for (int i = 0; i < texts.length; i++) {
            if (name.startsWith(mark(i))) {
                return i;
            }
        }
        return -1;
    }

    /** A client that protects its player may say the name itself, and the field cuts it off. */
    private boolean has(int i, String text) {
        return !text.trim().isEmpty() && !name(i).startsWith(text);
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

    /** What {@code text} of {@link #found} is, for staff. */
    static String describe(String[] text) {
        return text[1].startsWith(BINDING) ? "a key is bound to '" + text[1].substring(BINDING.length()) + "'"
                : "it knows the text '" + text[1] + "'";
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
