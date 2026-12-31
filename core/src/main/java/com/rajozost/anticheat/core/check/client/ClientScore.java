package com.rajozost.anticheat.core.check.client;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** ClientI: every tell of a client adds points; at the threshold one alert with every reason so far. */
final class ClientScore {

    /** Points per tell: a forbidden name or version switcher 3, a borrowed brand 2, a tampered field 1. */
    static final int FORBIDDEN = 3;
    static final int BORROWED = 2;
    static final int TAMPERED = 1;
    private static final int MAX_REASONS = 8;

    private final SubCheck check;
    private final Supplier<ClientRules> rules;
    private final List<String> reasons = new ArrayList<>(MAX_REASONS);
    private int score;
    private boolean scored;

    ClientScore(SubCheck check, Supplier<ClientRules> rules) {
        this.check = check;
        this.rules = rules;
    }

    int score() {
        return score;
    }

    void add(PlayerContext player, CheckType type, String detail, String client) {
        int points = points(type);
        if (points == 0 || scored) {
            return;
        }
        score += points;
        if (reasons.size() < MAX_REASONS) {
            reasons.add(type.id() + " (+" + points + "): " + detail);
        }
        int threshold = rules.get().scoreThreshold;
        if (threshold <= 0 || score < threshold || !check.settings().enabled) {
            return;
        }
        scored = true;
        check.fail(player, 0.0D, "client score " + score + "/" + threshold + ": " + String.join(" | ", reasons)
                + "; client: " + client);
    }

    static int points(CheckType type) {
        switch (type) {
            case CLIENT_A:
            case CLIENT_B:
            case CLIENT_C:
            case CLIENT_F:
            case CLIENT_J:
                return FORBIDDEN;
            case CLIENT_H:
                return BORROWED;
            case CLIENT_D:
            case CLIENT_G:
                return TAMPERED;
            default:
                return 0;
        }
    }
}
