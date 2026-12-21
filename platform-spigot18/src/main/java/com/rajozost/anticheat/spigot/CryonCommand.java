package com.rajozost.anticheat.spigot;

import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@code /cryon} (alias {@code /ac}): {@code report} goes to the testers' {@link ReportService} ({@code cryon.report}),
 * everything else to the staff commands ({@link Diagnostics}, {@code cryon.admin}).
 */
final class CryonCommand implements CommandExecutor, TabCompleter {

    private final Diagnostics staff;
    private final ReportService reports;

    CryonCommand(Diagnostics staff, ReportService reports) {
        this.staff = staff;
        this.reports = reports;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("report")) {
            return reports.onCommand(sender, command, label, args);
        }
        if (!sender.hasPermission(Permissions.ADMIN)) {
            sender.sendMessage(sender.hasPermission(Permissions.REPORT)
                    ? ChatColor.WHITE + "Usage: /" + label + " report [reason]"
                    : ChatColor.RED + "You do not have permission to use this command.");
            return true;
        }
        return staff.onCommand(sender, command, label, args);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        boolean admin = sender.hasPermission(Permissions.ADMIN);
        boolean report = sender.hasPermission(Permissions.REPORT);
        if (args.length > 1 && args[0].equalsIgnoreCase("report")) {
            return Collections.emptyList();
        }
        List<String> out = new ArrayList<>(admin ? staff.onTabComplete(sender, command, alias, args)
                : Collections.<String>emptyList());
        if (report && args.length == 1) {
            out.addAll(reports.onTabComplete(sender, command, alias, args));
        }
        return out;
    }
}
