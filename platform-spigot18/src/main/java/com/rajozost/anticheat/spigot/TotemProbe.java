package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.autototem.TotemBaitChecks;
import com.rajozost.anticheat.core.check.autototem.TotemQuestion;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * {@code /ac probe <player> totem}: AutoTotemB's look-alikes for one player now, in a fight or not. The server's own totem
 * stays in the off hand all along, so it costs the player nothing. Main thread.
 */
final class TotemProbe {

    /** Enough to be certain of a module with a fixed delay. */
    static final int DEALS = 16;

    private final Plugin plugin;

    TotemProbe(Plugin plugin) {
        this.plugin = plugin;
    }

    /** Why there is no question, or null when it is on its way. */
    String force(Player target, Session session, CommandSender sender) {
        TotemBait bait = session.check(TotemBait.class);
        TotemBaitChecks check = session.check(TotemBaitChecks.class);
        if (bait == null || check == null) {
            return "only 1.21.2+ clients on servers from 1.21.2 to 26.4";
        }
        String problem = check.asked() ? "one is on its way" : bait.problem(target);
        if (problem == null) {
            String name = target.getName();
            bait.asks(target);
            check.ask(new TotemQuestion(DEALS, asked -> Bukkit.getScheduler().runTask(plugin,
                    () -> sender.sendMessage(ChatTheme.PREFIX + "Totem probe on " + name + ": " + result(asked)))));
        }
        return problem;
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
                    + " look-alikes alone. A module that waits for a pop shows in a fight (AutoTotemC).";
        }
        return ChatColor.YELLOW + (2 * answered >= dealt ? "probably AutoTotem. " : "unclear, try again. ") + ChatColor.WHITE
                + "It " + counts + (asked.early() == 0 ? "" : ", and " + asked.early() + " times without one") + ".";
    }
}
