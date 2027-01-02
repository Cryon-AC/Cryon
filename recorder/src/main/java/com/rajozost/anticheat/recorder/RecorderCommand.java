package com.rajozost.anticheat.recorder;

import com.rajozost.anticheat.replay.RecordingStore;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.UUID;

/** {@code /recorder}: on, off, what is stored, what staff know of a player, and one player's recordings deleted. */
final class RecorderCommand implements CommandExecutor {

    private final RecorderPlugin plugin;

    RecorderCommand(RecorderPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("on") || sub.equals("off")) {
            plugin.turn(sub.equals("on"));
            status(sender);
        } else if (sub.equals("mark") && args.length == 3) {
            mark(sender, args[1], args[2]);
        } else if (sub.equals("forget") && args.length == 2) {
            forget(sender, args[1]);
        } else if (sub.equals("allow") && args.length == 2) {
            allow(sender, args[1]);
        } else {
            status(sender);
        }
        return true;
    }

    private void status(CommandSender sender) {
        RecordingStore store = plugin.store();
        Players players = plugin.players();
        sender.sendMessage(ChatColor.WHITE + "Recording fights: " + (plugin.on() ? ChatColor.GREEN + "on" : ChatColor.RED
                + "off") + ChatColor.WHITE + ", " + plugin.followed() + " players followed now, " + store.count()
                + " fights stored, " + (store.bytes() + (1L << 20) - 1L >> 20) + " of at most " + plugin.maxMb() + " MB"
                + (store.full() ? ChatColor.RED + " (paused: no room on the disk)" : ""));
        sender.sendMessage(ChatColor.WHITE + "Players: " + players.count() + ", marked cheat "
                + players.marked(Players.Mark.CHEAT) + ", marked legit " + players.marked(Players.Mark.LEGIT));
        sender.sendMessage(ChatColor.GRAY + " /recorder on|off (on: from each player's next join)");
        sender.sendMessage(ChatColor.GRAY + " /recorder mark <player> cheat|legit|unknown");
        sender.sendMessage(ChatColor.GRAY + " /recorder forget <player> (deletes their recordings, records them no more)");
        sender.sendMessage(ChatColor.GRAY + " /recorder allow <player> (records them again)");
    }

    private void mark(CommandSender sender, String name, String as) {
        Players.Mark mark;
        try {
            mark = Players.Mark.valueOf(as.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            sender.sendMessage(ChatColor.RED + "cheat, legit or unknown");
            return;
        }
        UUID player = plugin.players().find(name);
        if (player == null) {
            sender.sendMessage(ChatColor.RED + name + " has no recordings here.");
            return;
        }
        plugin.players().mark(player, mark, System.currentTimeMillis());
        sender.sendMessage(ChatColor.GREEN + name + " is " + plugin.players().get(player).name() + ", marked "
                + mark.name().toLowerCase(Locale.ROOT));
    }

    private void forget(CommandSender sender, String name) {
        UUID player = uuid(name);
        if (player == null) {
            sender.sendMessage(ChatColor.RED + name + " is not known here: use the name they last joined with, or their UUID.");
            return;
        }
        sender.sendMessage(plugin.forget(player)
                ? ChatColor.GREEN + "All recordings of " + name + " are deleted, and they are not recorded again."
                : ChatColor.GREEN + name + " had no recordings, and is not recorded from now on.");
    }

    private void allow(CommandSender sender, String name) {
        UUID player = uuid(name);
        sender.sendMessage(player != null && plugin.players().allow(player)
                ? ChatColor.GREEN + name + " is recorded again from the next join."
                : ChatColor.RED + name + " is not on the list of players never recorded. If they are not online, use their UUID.");
    }

    /** From the players here, the list, or a UUID; never a look-up on the web, which would stop the server. */
    @SuppressWarnings("deprecation") // the player with that name now
    private UUID uuid(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return online.getUniqueId();
        }
        UUID listed = plugin.players().find(name);
        if (listed != null) {
            return listed;
        }
        try {
            return UUID.fromString(name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
