package com.rajozost.anticheat.spigot;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** {@code /cryon play}: opens a replay in the game, and what the buttons under it do. */
final class PlaybackCommand {

    static final List<String> CONTROLS = Collections.unmodifiableList(Arrays.asList("pause", "slow", "again", "eyes",
            "stop"));
    private static final int BEFORE_SECONDS = 10;
    private static final int MOST_SECONDS = 30;

    private final PlaybackService watching;

    PlaybackCommand(PlaybackService watching) {
        this.watching = watching;
    }

    /** {@code /cryon play <nr> [seconds before the flag]} or {@code /cryon play pause|slow|again|eyes|stop}. */
    void play(CommandSender sender, String[] args) {
        if (watching == null) {
            sender.sendMessage(ChatColor.RED + "/cryon play works only on a 1.8.8 server. /cryon view <nr> makes a web"
                    + " page of a replay.");
            return;
        }
        if (!(sender instanceof Player)) {
            sender.sendMessage(ChatColor.RED + "Only players can watch a replay in the game. /cryon view <nr> makes a web"
                    + " page of it.");
            return;
        }
        Player player = (Player) sender;
        String what = args.length < 2 ? "" : args[1].toLowerCase(Locale.ROOT);
        if (CONTROLS.contains(what)) {
            control(player, what);
            return;
        }
        int number;
        int before = BEFORE_SECONDS;
        try {
            number = Integer.parseInt(what.startsWith("#") ? what.substring(1) : what);
            if (args.length > 2) {
                before = Math.max(1, Math.min(MOST_SECONDS, Integer.parseInt(args[2])));
            }
        } catch (NumberFormatException e) {
            sender.sendMessage(ChatColor.WHITE + "/cryon play <replay nr> [seconds before the flag]: see the fight again,"
                    + " only you see it. /cryon replays lists the numbers.");
            return;
        }
        watching.open(player, number, before);
    }

    private void control(Player player, String what) {
        PlaybackStage stage = watching.stage(player);
        if (stage == null) {
            refuse(player, "You are not watching a replay. /cryon play <nr> opens one.");
            return;
        }
        switch (what) {
            case "pause":
                stage.pause();
                return;
            case "slow":
                stage.slow();
                return;
            case "again":
                stage.again();
                return;
            case "eyes":
                stage.nextEyes();
                return;
            default:
                watching.leave(player, false);
                return;
        }
    }

    static void refuse(Player player, String why) {
        player.sendMessage(ChatColor.RED + why);
    }
}
