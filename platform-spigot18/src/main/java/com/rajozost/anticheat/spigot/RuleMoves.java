package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.RenamedRules;
import com.rajozost.anticheat.core.check.RuleGroups;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Rules that got another name, came to another check or became a sign of another rule ({@link RuleGroups}): their values
 * in an existing config.yml follow, and every one runs with what it ran with before.
 */
final class RuleMoves {

    /** Set once TriggerBot, which came out of KillAura, has what the owner had set for the whole of KillAura. */
    static final String TRIGGERBOT_MIGRATION = "migrations.triggerbot-split";

    /** Set once the same is done for the other rules below and for the signs of a rule. */
    static final String GROUPS_MIGRATION = "migrations.rule-groups";

    /** The check a rule belonged to before it came to the one it is in now. */
    private static final Map<CheckType, Check> FORMER_CHECK = new EnumMap<>(CheckType.class);

    static {
        for (CheckType type : CheckType.values()) {
            switch (type.family()) {
                case "AutoBlock":
                case "CrystalAura":
                case "AnchorAura":
                case "TriggerBot":
                    FORMER_CHECK.put(type, Check.KILLAURA);
                    break;
                case "BlockHit":
                    FORMER_CHECK.put(type, Check.HITTIMING);
                    break;
                case "AutoTotem":
                    FORMER_CHECK.put(type, Check.AUTOITEM);
                    break;
                default:
                    break;
            }
        }
        FORMER_CHECK.put(CheckType.BADPACKETS_G, Check.KILLAURA);
    }

    private RuleMoves() {
    }

    /**
     * Moves the values under an old check ID ({@code checks.ReachA.margin}) or former check to the rule it is now
     * ({@code checks.Reach.rules.A.margin}); true if there were any. A value already set for the rule stays.
     */
    static boolean moveOldIds(ConfigurationSection file, Consumer<String> log) {
        boolean moved = false;
        for (CheckType type : CheckType.values()) {
            moved |= move(file, "checks." + type.id(), type, log);
        }
        for (Map.Entry<CheckType, Check> e : FORMER_CHECK.entrySet()) {
            String check = "checks." + e.getValue().label();
            moved |= move(file, check + ".rules." + e.getKey().id(), e.getKey(), log);
            CheckFileValues.prune(file, e.getValue());
        }
        for (Map.Entry<String, CheckType> e : RenamedRules.FORMER.entrySet()) {
            String id = e.getKey();
            int letter = id.length() - 1;
            String check = "checks." + id.substring(0, letter);
            moved |= move(file, "checks." + id, e.getValue(), log);
            moved |= move(file, check + ".rules." + id.charAt(letter), e.getValue(), log);
            CheckFileValues.pruneSection(file, check + ".rules");
            CheckFileValues.pruneSection(file, check);
        }
        return moved;
    }

    private static boolean move(ConfigurationSection file, String old, CheckType type, Consumer<String> log) {
        ConfigurationSection s = file.getConfigurationSection(old);
        if (s == null) {
            return false;
        }
        for (String key : s.getKeys(false)) {
            if (!file.isSet(CheckFileValues.path(type, key))) {
                file.set(CheckFileValues.path(type, key), s.get(key));
            }
        }
        file.set(old, null);
        CheckFileValues.prune(file, Check.of(type));
        log.accept("config.yml: " + old + " is now " + CheckFileValues.rulePath(type));
        return true;
    }

    /**
     * Once: what was set for the whole of a rule's former check, and what a sign ran with before it followed its rule,
     * is written for the rule or sign itself where it would run with something else now. True the first time.
     */
    static boolean keepValues(ConfigurationSection file, Consumer<String> log) {
        if (file.getBoolean(GROUPS_MIGRATION, false)) {
            return false;
        }
        List<Object> before = new ArrayList<>();
        boolean triggerBotMoved = file.getBoolean(TRIGGERBOT_MIGRATION, false);
        for (CheckType type : RuleGroups.leadsFirst()) {
            Check former = type.family().equals("TriggerBot") && triggerBotMoved ? null : FORMER_CHECK.get(type);
            for (String key : CheckFileValues.COMMON_KEYS) {
                before.add(CheckFileValues.valueAlone(file, type, former == null ? Check.of(type) : former, key));
            }
        }
        int at = 0;
        int kept = 0;
        for (CheckType type : RuleGroups.leadsFirst()) {
            for (String key : CheckFileValues.COMMON_KEYS) {
                Object value = before.get(at++);
                if (!CheckFileValues.same(CheckFileValues.value(file, type, key), value)) {
                    CheckFileValues.set(file, type, key, value);
                    kept++;
                }
            }
        }
        if (kept > 0) {
            log.accept("config.yml: rules that catch the same are one rule now, and AutoBlock, Crystal and TriggerBot are"
                    + " checks of their own; " + kept + " of your values were written out so nothing runs differently");
            CheckFileValues.gatherSwitches(file, log);
        }
        file.set(TRIGGERBOT_MIGRATION, true);
        file.set(GROUPS_MIGRATION, true);
        return true;
    }
}
