package com.rajozost.anticheat.spigot.menu;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.RuleGroups;
import com.rajozost.anticheat.core.check.RuleScope;
import com.rajozost.anticheat.spigot.CheckService;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The rules the menu shows: with {@code menu.hide-unused} (on by default) only those that can judge somebody who can join
 * this server ({@link RuleScope}). It changes the view alone: a hidden rule keeps its settings and is registered as
 * before. Main thread.
 */
final class ShownRules {

    private final CheckService checks;
    private final Set<CheckType> used;

    ShownRules(CheckService checks, int server, boolean otherClients) {
        this.checks = checks;
        this.used = RuleScope.of(server, otherClients);
    }

    boolean hiding() {
        return checks.hidesUnused();
    }

    /** The rules of {@code check} to show; empty for a check nobody here can fail. */
    List<CheckType> of(Check check) {
        List<CheckType> out = new ArrayList<>();
        for (CheckType rule : check.rules()) {
            if (!hiding() || used(rule)) {
                out.add(rule);
            }
        }
        return out;
    }

    /** Whether the rule can judge anybody here, by itself or by one of its signs. */
    private boolean used(CheckType rule) {
        boolean any = used.contains(rule);
        for (CheckType sign : RuleGroups.others(rule)) {
            any |= used.contains(sign);
        }
        return any;
    }

    /** The further signs of {@code rule} to name. */
    List<CheckType> signs(CheckType rule) {
        List<CheckType> out = new ArrayList<>();
        for (CheckType sign : RuleGroups.others(rule)) {
            if (!hiding() || used.contains(sign)) {
                out.add(sign);
            }
        }
        return out;
    }

    boolean shows(Check check) {
        return !of(check).isEmpty();
    }

    /** How many rules can judge nobody here. */
    int unused() {
        int n = 0;
        for (CheckType rule : RuleGroups.leads()) {
            n += used(rule) ? 0 : 1;
        }
        return n;
    }

    /** Names the rules of {@code check} that are hidden now; empty if none. */
    String hidden(Check check) {
        StringBuilder out = new StringBuilder();
        for (CheckType rule : check.rules()) {
            if (hiding() && !used(rule)) {
                out.append(out.length() == 0 ? "" : ", ").append(Check.rule(rule));
            }
        }
        return out.toString();
    }

    /** Shown rules of {@code check} that are on. */
    int on(Check check) {
        CheckConfig config = checks.rules().config();
        int on = 0;
        for (CheckType rule : of(check)) {
            on += config.get(rule).enabled ? 1 : 0;
        }
        return on;
    }
}
