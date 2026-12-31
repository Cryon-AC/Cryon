package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.autototem.TotemBaitChecks;
import com.rajozost.anticheat.core.check.autototem.TotemPopTrial;
import com.rajozost.anticheat.core.check.autototem.TotemQuestion;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.function.Consumer;
import java.util.function.Function;

/**
 * {@code /ac probe <player> totem}: AutoTotemB's look-alikes for one player now, in a fight or not; {@code totem pop} and
 * clients that cannot show those: totem pops only the player sees ({@link TotemPopTrial}). The server's own totem stays in
 * the off hand all along, so it costs the player nothing. Main thread.
 */
final class TotemProbe {

    /** Enough to be certain of a module with a fixed delay. */
    static final int DEALS = 16;

    private final Plugin plugin;

    TotemProbe(Plugin plugin) {
        this.plugin = plugin;
    }

    /** Why there is no question, or null when it is on its way and {@code sender} knows. */
    String force(Player target, Session session, CommandSender sender, boolean pop) {
        TotemBait bait = session.check(TotemBait.class);
        TotemBaitChecks check = session.check(TotemBaitChecks.class);
        if (pop || bait == null || check == null) {
            return pops(target, session, sender);
        }
        String problem = check.asked() ? "one is on its way" : bait.problem(target);
        if (problem == null) {
            bait.asks(target);
            check.ask(new TotemQuestion(DEALS, answers(target, sender, TotemProbe::result)));
            sender.sendMessage(ChatTheme.PREFIX + "Totem probe on " + target.getName() + " started: " + DEALS
                    + " look-alikes in the off hand (result in 15-60 s).");
        }
        return problem;
    }

    private String pops(Player target, Session session, CommandSender sender) {
        FakePops pops = session.check(FakePops.class);
        TotemPopTrial trial = session.check(TotemPopTrial.class);
        if (pops == null || trial == null) {
            return "only on servers from 1.17";
        }
        String problem = trial.asked() ? "one is on its way" : pops.problem(target);
        if (problem == null) {
            pops.asks(target);
            trial.ask(new TotemQuestion(TotemPopTrial.POPS, answers(target, sender, TotemProbe::popResult)));
            sender.sendMessage(ChatTheme.PREFIX + "Totem probe on " + target.getName() + " started: " + TotemPopTrial.POPS
                    + " totem pops only the player sees (result in 15-60 s).");
        }
        return problem;
    }

    private Consumer<TotemQuestion> answers(Player target, CommandSender sender, Function<TotemQuestion, String> says) {
        String name = target.getName();
        return asked -> Bukkit.getScheduler().runTask(plugin,
                () -> sender.sendMessage(ChatTheme.PREFIX + "Totem probe on " + name + ": " + says.apply(asked)));
    }

    static String popResult(TotemQuestion asked) {
        String counts = asked.answered() + " of " + asked.dealt() + " pops only it saw"
                + (asked.answered() == 0 ? "" : ", after " + asked.delays() + " ticks");
        if (asked.certain()) {
            return ChatColor.RED + "AutoTotem. " + ChatColor.WHITE + "It had a new totem after " + counts
                    + "; a hand needs 3 ticks and more.";
        }
        if (!asked.finished()) {
            return ChatColor.YELLOW + "not finished. " + ChatColor.WHITE + "It had a new totem after " + counts
                    + "; there must be a totem in the off hand, another in the inventory and none in the main hand.";
        }
        return ChatColor.GREEN + "no answer faster than a hand. " + ChatColor.WHITE + "It had a new totem after " + counts
                + ". A module that waits as long as a hand is found over more pops (AutoTotemA and B).";
    }

    static String result(TotemQuestion asked) {
        int dealt = asked.dealt();
        int answered = asked.answered();
        String counts = "put a new totem over " + answered + " of " + dealt + " look-alikes no player can tell from a real one"
                + (answered == 0 ? "" : ", after " + asked.delays() + " ticks");
        if (asked.certain()) {
            return ChatColor.RED + "AutoTotem. " + ChatColor.WHITE + "It " + counts + ".";
        }
        if (!asked.finished()) {
            return ChatColor.YELLOW + "not finished. " + ChatColor.WHITE + "It " + counts
                    + "; there must be a totem in the off hand and another in the hotbar.";
        }
        if (answered == 0) {
            return ChatColor.GREEN + "nothing replaces its totem. " + ChatColor.WHITE + "It left all " + dealt
                    + " look-alikes alone. For a module that waits for a pop: /cryon probe <player> totem pop.";
        }
        return ChatColor.YELLOW + (2 * answered >= dealt ? "probably AutoTotem. " : "unclear, try again. ") + ChatColor.WHITE
                + "It " + counts + (asked.early() == 0 ? "" : ", and " + asked.early() + " times without one") + ".";
    }
}
