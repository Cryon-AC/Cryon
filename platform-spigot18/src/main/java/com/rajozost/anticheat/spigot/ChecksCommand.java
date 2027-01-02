package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.RuleGroups;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;

import java.util.Arrays;

/** {@code /ac checks} and {@code /ac toggle}: the checks and their rules, on or off. */
final class ChecksCommand {

    private final CheckService checks;

    ChecksCommand(CheckService checks) {
        this.checks = checks;
    }

    /** {@code /ac checks}: the checks; {@code /ac checks <check>}: that check's rules. */
    void list(CommandSender sender, String[] args) {
        CheckConfig cfg = checks.rules().config();
        if (args.length > 1) {
            Check check = Check.byName(args[1]);
            if (check == null) {
                sender.sendMessage(ChatColor.RED + "Unknown check. Checks: " + checkNames());
                return;
            }
            sender.sendMessage(ChatColor.AQUA + check.label() + ChatColor.WHITE + " - " + check.text());
            for (CheckType rule : check.rules()) {
                CheckSettings s = cfg.get(rule);
                sender.sendMessage((s.enabled ? ChatColor.GREEN + "ON  " : ChatColor.RED + "OFF ") + ChatColor.AQUA
                        + Check.rule(rule) + ChatColor.WHITE + " - " + signs(rule) + ChatColor.GRAY + " (" + s
                        + ")");
            }
            return;
        }
        for (Check check : Check.values()) {
            int on = 0;
            for (CheckType rule : check.rules()) {
                on += cfg.get(rule).enabled ? 1 : 0;
            }
            sender.sendMessage((on > 0 ? ChatColor.GREEN + "ON  " : ChatColor.RED + "OFF ") + ChatColor.AQUA
                    + check.label() + ChatColor.WHITE + " - " + check.text() + ChatColor.GRAY + " (" + on + "/"
                    + check.rules().size() + " rules on)");
        }
        sender.sendMessage(ChatColor.GRAY + "The rules of one check: /cryon checks <check>");
    }

    /** {@code /ac toggle Reach} for a check, {@code /ac toggle ReachA} (or {@code Reach (A)}) for one rule. */
    void toggle(CommandSender sender, String[] args) {
        String name = args.length < 2 ? "" : String.join(" ", Arrays.copyOfRange(args, 1, args.length));
        Check check = Check.byName(name);
        CheckType rule = check != null ? null : Check.parseRule(name);
        if (check == null && rule == null) {
            sender.sendMessage(ChatColor.RED + (name.isEmpty() ? "Name a check or a rule, for example /cryon toggle"
                    + " Reach or /cryon toggle ReachA." : "'" + name + "' is not a check or a rule.") + " Checks: "
                    + checkNames() + ". /cryon checks <check> lists a check's rules.");
            return;
        }
        boolean on;
        if (check != null) {
            on = !checks.rules().enabled(check);
            checks.rules().setCheck(check, "enabled", on, "command");
        } else {
            on = checks.rules().toggle(rule);
        }
        sender.sendMessage(ChatColor.WHITE + (check != null ? check.label() : RuleGroups.isLead(rule) ? Check.label(rule)
                : rule.id() + ", one sign of " + Check.label(rule) + ",") + " is now "
                + (on ? ChatColor.GREEN + "ON" : ChatColor.RED + "OFF"));
    }

    /** What the rule looks for, each sign by its ID. */
    private static String signs(CheckType rule) {
        StringBuilder b = new StringBuilder(rule.description());
        for (CheckType sign : RuleGroups.others(rule)) {
            b.append("; ").append(sign.id()).append(": ").append(sign.description());
        }
        return b.toString();
    }

    private static String checkNames() {
        StringBuilder b = new StringBuilder();
        for (Check check : Check.values()) {
            b.append(b.length() == 0 ? "" : ", ").append(check.label());
        }
        return b.toString();
    }
}
