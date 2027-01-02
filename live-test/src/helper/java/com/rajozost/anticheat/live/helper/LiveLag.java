package com.rajozost.anticheat.live.helper;

import java.util.Random;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * What a server with too much to do is like: {@code livelag <ms>} holds its main thread once, {@code livelag <least>
 * <most>} in every tick from then on. Its network threads go on.
 */
final class LiveLag implements CommandExecutor, Runnable {

    private final Random random = new Random(0L);
    private int least;
    private int most;

    LiveLag(JavaPlugin plugin) {
        plugin.getCommand("livelag").setExecutor(this);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this, 1L, 1L);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1) {
            hold(Integer.parseInt(args[0]));
        } else {
            least = Integer.parseInt(args[0]);
            most = Integer.parseInt(args[1]);
        }
        return true;
    }

    @Override
    public void run() {
        if (most > 0) {
            hold(least + random.nextInt(most - least + 1));
        }
    }

    private static void hold(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
