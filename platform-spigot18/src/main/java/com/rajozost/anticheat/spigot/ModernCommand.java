package com.rajozost.anticheat.spigot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/** {@code /cryon} on a modern server ({@code AntiCheatPlugin.enableModern}): traces and the version, for staff. */
final class ModernCommand implements CommandExecutor, TabCompleter {

    private final Plugin plugin;
    private final SessionRegistry sessions;
    private final TraceCommand traces;

    ModernCommand(Plugin plugin, SessionRegistry sessions, TraceCommand traces) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.traces = traces;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(Permissions.ADMIN)) {
            sender.sendMessage(ChatColor.RED + "You do not have permission to use this command.");
        } else if (args.length == 1 && args[0].equalsIgnoreCase("version")) {
            sender.sendMessage(ChatColor.WHITE + plugin.getName() + " " + plugin.getDescription().getVersion() + ", "
                    + sessions.engine().describe());
        } else if (args.length == 2 && args[0].equalsIgnoreCase("trace")) {
            trace(sender, args[1]);
        } else {
            sender.sendMessage(ChatColor.WHITE + "On this server: /" + label + " trace <player>, /" + label + " version");
        }
        return true;
    }

    private void trace(CommandSender sender, String name) {
        Player target = Bukkit.getPlayerExact(name);
        if (target == null) {
            traces.toggleArmed(sender, name);
            return;
        }
        Session session = sessions.get(target.getUniqueId());
        if (session == null) {
            sender.sendMessage(ChatColor.RED + "No anti-cheat session for " + name);
        } else {
            traces.toggleTrace(sender, session);
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission(Permissions.ADMIN)) {
            return Collections.emptyList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("trace")) {
            return null; // the online players
        }
        List<String> out = new ArrayList<>();
        for (String sub : new String[]{"trace", "version"}) {
            if (args.length == 1 && sub.startsWith(args[0].toLowerCase(Locale.ROOT))) {
                out.add(sub);
            }
        }
        return out;
    }
}
