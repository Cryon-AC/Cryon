package com.rajozost.anticheat.core.check.client;

import com.rajozost.anticheat.core.PlayerContext;
import java.util.Collections;
import java.util.List;

/** What a client is asked through the name of an item, when its player does not notice, and its answers. */
final class ClientQuestions {

    final ModQuestions mods = new ModQuestions();
    private final DebugKeyQuestion debugKey = new DebugKeyQuestion();
    private final QuietMoment quiet = new QuietMoment();
    private boolean aboutKeys;
    private boolean due;
    private boolean modsTold;

    /** After each tick; {@code allowed}: this client may be asked. */
    void after(PlayerContext player, boolean allowed) {
        aboutKeys = player.keys().behindScreen().unexplained(player.protocol());
        due = quiet.after(player) && allowed && (aboutKeys || mods.due());
    }

    /** The questions to send now, in this order; most often none. */
    List<ModQuestion> take(PlayerContext player, ClientRules rules) {
        if (!due) {
            return Collections.emptyList();
        }
        due = false;
        quiet.used();
        if (aboutKeys) {
            player.keys().behindScreen().asked();
            return debugKey.ask();
        }
        return mods.ask(rules.modTexts);
    }

    /** An item's name from the client: whether it answers a question of ours. */
    boolean answer(PlayerContext player, String name) {
        return debugKey.answer(name, player.keys().behindScreen()) || mods.answer(name);
    }

    /** Once: the client has said which mods it has. */
    boolean modsTold() {
        if (modsTold || !mods.done()) {
            return false;
        }
        modsTold = true;
        return true;
    }
}
