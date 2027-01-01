package com.rajozost.anticheat.core.check.client;

import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.self.ScreenKeys;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Which keys the player moves with are on its debug modifier key ({@link ScreenKeys}). Asked once, and only of a client
 * that held one key behind a screen. The client writes out the key of each binding; which key it is, is not kept.
 */
final class DebugKeyQuestion {

    /** In the order of the {@link InputKeys} bits. */
    private static final String[] MOVES = {"key.forward", "key.back", "key.left", "key.right", "key.jump", "key.sneak",
            "key.sprint"};
    private static final String MODIFIER = "key.debug.modifier";
    /** What the client writes for a binding on no key. */
    private static final String NO_KEY = "key.keyboard.unknown";

    private String mark;
    private String noKey = "";
    private final String[] keys = new String[MOVES.length];

    List<ModQuestion> ask() {
        mark = ModQuestions.mark();
        List<ModQuestion> questions = new ArrayList<>(MOVES.length + 2);
        for (int i = 0; i < MOVES.length; i++) {
            questions.add(new ModQuestion(mark(i), Collections.emptyList(), MOVES[i]));
        }
        questions.add(new ModQuestion(mark(MOVES.length), Collections.singletonList(NO_KEY), null));
        questions.add(new ModQuestion(mark(MOVES.length + 1), Collections.emptyList(), MODIFIER));
        return questions;
    }

    /** An item's name from the client: whether it answers a question of ours. */
    boolean answer(String name, ScreenKeys told) {
        if (mark == null || name == null || !name.startsWith(mark)) {
            return false;
        }
        for (int i = 0; i <= MOVES.length + 1; i++) {
            if (name.startsWith(mark(i))) {
                String key = name.substring(mark(i).length());
                if (i < MOVES.length) {
                    keys[i] = key;
                } else if (i == MOVES.length) {
                    noKey = key;
                } else {
                    modifier(key, told);
                }
                break;
            }
        }
        return true;
    }

    private void modifier(String key, ScreenKeys told) {
        if (key.trim().isEmpty() || MODIFIER.startsWith(key)) {
            return; // it does not say
        }
        int shared = 0;
        for (int i = 0; i < MOVES.length; i++) {
            if (key.equals(keys[i]) && !key.equals(noKey)) {
                shared |= 1 << i;
            }
        }
        told.shared(shared);
    }

    private String mark(int i) {
        return mark + i + "|";
    }
}
