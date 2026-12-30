package com.rajozost.anticheat.spigot;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** {@code /cryon lasthit}: who is tested with the last-hit trap (KillAuraL) at a guard kill. Main thread. */
final class LastHitCommand {

    private static final String USAGE = "/cryon lasthit [add <player> | remove <player> | clear]";

    private final CheckService checks;
    /** Null on a modern server. */
    private LastHitService service;

    LastHitCommand(CheckService checks) {
        this.checks = checks;
    }

    void setService(LastHitService service) {
        this.service = service;
    }

    void run(CommandSender sender, String[] args) {
        String sub = args.length < 2 ? "list" : args[1].toLowerCase(Locale.ROOT);
        if (service == null) {
            sender.sendMessage(ChatColor.RED + "/cryon lasthit works only on a 1.8.8 server.");
        } else if (sub.equals("list")) {
            list(sender);
        } else if (sub.equals("clear")) {
            service.players().clear();
            say(sender, "Nobody is tested at guard kills any more.");
        } else if (sub.equals("add") && args.length >= 3) {
            add(sender, args[2]);
        } else if (sub.equals("remove") && args.length >= 3) {
            String name = service.players().remove(args[2]);
            say(sender, name == null ? ChatColor.RED + args[2] + " is not on the list."
                    : ChatColor.AQUA + name + ChatColor.WHITE + " is no longer tested at guard kills.");
        } else if (args.length == 2 && !sub.equals("add") && !sub.equals("remove")) {
            add(sender, args[1]);
        } else {
            sender.sendMessage(ChatColor.WHITE + USAGE);
        }
    }

    private void add(CommandSender sender, String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            if (service.isGuard(online)) {
                say(sender, ChatColor.RED + online.getName() + " is a guard, and guards are never tested.");
            } else {
                add(sender, online.getUniqueId(), online.getName());
            }
            return;
        }
        // Offline: only the history knows its UUID without asking Mojang.
        UUID self = sender instanceof Player ? ((Player) sender).getUniqueId() : null;
        checks.history().find(name, h -> {
            CommandSender to = self == null ? sender : Bukkit.getPlayer(self);
            if (h != null) {
                add(to, h.player, h.name());
            } else if (to != null) {
                say(to, ChatColor.RED + name + " is not online and has no saved detections. Add it when it is online.");
            }
        });
    }

    private void add(CommandSender sender, UUID id, String name) {
        boolean added = service.players().add(id, name);
        if (sender == null) {
            return;
        }
        say(sender, ChatColor.AQUA + name + ChatColor.WHITE + (added
                ? " is tested at the next guard kill. Staff gets the result when the guard dies."
                : " is already on the list."));
        warn(sender);
    }

    private void list(CommandSender sender) {
        List<String> names = new ArrayList<>(service.players().all().values());
        if (service.settings().everyone) {
            say(sender, "Everyone who fights a guard is tested (last-hit.players: everyone).");
        } else if (names.isEmpty()) {
            say(sender, "Nobody is tested at guard kills. Choose one with " + ChatColor.AQUA
                    + "/cryon lasthit add <player>");
        } else {
            say(sender, "Tested at guard kills (" + names.size() + "): " + ChatColor.AQUA + String.join(", ", names));
        }
        warn(sender);
    }

    private void warn(CommandSender sender) {
        if (!service.checkOn()) {
            say(sender, ChatColor.RED + "KillAuraL is off, so nobody is tested: /cryon toggle KillAuraL");
        }
    }

    private static void say(CommandSender sender, String text) {
        sender.sendMessage(ChatTheme.PREFIX + text);
    }

    /** Null: the names of the online players. */
    List<String> complete(String[] args) {
        if (args.length == 2) {
            return StaffCommands.matching(args[1], Arrays.asList("add", "remove", "list", "clear"));
        }
        if (args.length == 3 && args[1].equalsIgnoreCase("remove") && service != null) {
            return StaffCommands.matching(args[2], new ArrayList<>(service.players().all().values()));
        }
        return args.length == 3 && args[1].equalsIgnoreCase("add") ? null : new ArrayList<>();
    }
}
