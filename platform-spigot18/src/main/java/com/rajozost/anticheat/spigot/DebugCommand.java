package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** {@code /ac debug <player>}: the geometry of every attack, live in the chat. */
final class DebugCommand {

    private final Plugin plugin;
    /** Watched player -> the staff member who watches. */
    private final Map<UUID, UUID> watchers = new ConcurrentHashMap<>();
    /** Watched player -> the context its debug listener sits on; a relog brings a new context that needs its own. */
    private final Map<UUID, PlayerContext> attached = new ConcurrentHashMap<>();

    DebugCommand(Plugin plugin) {
        this.plugin = plugin;
    }

    /** The session ended: its context goes. */
    void forget(Session session) {
        UUID id = session.context().uuid();
        if (id != null) {
            attached.remove(id, session.context());
        }
    }

    void toggle(CommandSender sender, Session session) {
        UUID watched = session.context().uuid();
        if (!(sender instanceof Player)) {
            sender.sendMessage(ChatColor.RED + "Only players can watch debug output.");
            return;
        }
        UUID watcher = ((Player) sender).getUniqueId();
        if (watcher.equals(watchers.get(watched))) {
            watchers.remove(watched);
            sender.sendMessage(ChatColor.WHITE + "Debug off for " + session.context().name());
            return;
        }
        watchers.put(watched, watcher);
        PlayerContext context = session.context();
        if (attached.put(watched, context) != context) {
            context.addAttackListener(new DebugListener(watched));
        }
        sender.sendMessage(ChatColor.WHITE + "Debug on for " + session.context().name());
    }

    private final class DebugListener implements AttackListener {
        private final UUID watched;

        DebugListener(UUID watched) {
            this.watched = watched;
        }

        @Override
        public void onAttack(PlayerContext player, AttackResult a) {
            UUID watcher = watchers.get(watched);
            if (watcher == null) {
                return;
            }
            String line = a.status != AttackResult.Status.OK
                    ? String.format(Locale.ROOT, "%s hit #%d: %s", player.name(), a.targetId, a.status)
                    : String.format(Locale.ROOT, "%s hit #%d ray %.3f (vanilla %.3f) point %.3f expand %.3f reach-expand %.3f cand %d%s%s",
                    player.name(), a.targetId, a.minRayDistance, a.vanillaRayDistance, a.minPointDistance,
                    a.requiredExpansion, a.reachExpansion, a.targetCandidates, a.lowResolution ? " lowres" : "",
                    a.attackerPositionApproximate ? " approx" : "");
            if (!plugin.isEnabled()) {
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player p = Bukkit.getPlayer(watcher);
                if (p != null) {
                    p.sendMessage(ChatTheme.PREFIX + line);
                }
            });
        }
    }
}
