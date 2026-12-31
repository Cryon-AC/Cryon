package com.rajozost.anticheat.spigot;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** {@code /ac probe <player> <probe>}: a decoy probe on one player, asked for by staff. Main thread. */
final class ProbeCommand {

    private FishBaitProbes fishBaits;
    private VelocityProbe velocityProbe;
    private LastHitService lastHits;
    private MineBaitService mineBaits;
    private final TotemProbe totems;
    /** Per target and probe: when it may be forced again (nanos). Main thread. */
    private final Map<String, Long> probeCooldown = new HashMap<>();
    static final long PROBE_COOLDOWN_SECONDS = 15L;
    static final List<String> PROBES = Arrays.asList("autofish", "automine", "lasthit", "totem", "velocity");

    ProbeCommand(Plugin plugin) {
        this.totems = new TotemProbe(plugin);
    }

    /** The decoy probes {@code /ac probe} can force. */
    void setDecoys(FishBaitProbes fish, VelocityProbe velocity, LastHitService lastHit, MineBaitService mine) {
        this.mineBaits = mine;
        this.lastHits = lastHit;
        this.fishBaits = fish;
        this.velocityProbe = velocity;
    }

    /**
     * {@code /ac probe <player> <probe>}: forces one decoy probe on a suspect, also with its check off, and sends the
     * result to the staff member. At most one per player and probe every {@value #PROBE_COOLDOWN_SECONDS} s.
     */
    void probe(CommandSender sender, Player target, Session session, String[] args) {
        String kind = args.length >= 3 ? args[2].toLowerCase(Locale.ROOT) : "";
        if (!PROBES.contains(kind)) {
            sender.sendMessage(ChatColor.WHITE + "/cryon probe <player> autofish|automine|lasthit|totem|velocity: autofish [levels|silent|move|"
                    + "dip|splash|particles|real|pulse [size [ticks]]] = fake bite (silent and move are invisible, the others are tests; pulse without a size tries 0.01-0.12; silent = pulse 0.06 + silent splash), automine = a fake block behind the player while it digs, lasthit = a fake guard in front of the player for 14 s, totem = totems in the off hand that only a program can tell from real ones (invisible, 15-60 s), velocity = small hop"
                    + " (visible, ~0.2 block)");
            return;
        }
        String key = target.getUniqueId() + "/" + kind;
        long now = System.nanoTime();
        Long next = probeCooldown.get(key);
        if (next != null && now - next < 0) {
            sender.sendMessage(ChatColor.RED + "Wait " + ((next - now) / 1_000_000_000L + 1) + " s before the next " + kind
                    + " probe on " + target.getName() + ".");
            return;
        }
        String problem;
        if (kind.equals("autofish")) {
            problem = autofish(sender, target, session, args);
        } else if (kind.equals("automine")) {
            problem = mineBaits == null ? "not ready" : mineBaits.force(target, session, sender);
            if (problem == null) {
                sender.sendMessage(ChatTheme.PREFIX + "AutoMine bait on " + target.getName() + ": sent as soon as the player"
                        + " digs block after block in the open (waits up to " + MineBaitService.WAIT_SECONDS + " s)");
            }
        } else if (kind.equals("lasthit")) {
            problem = lastHits == null ? "only on a 1.8.8 server" : lastHits.probe(target, session, sender);
            if (problem == null) {
                sender.sendMessage(ChatTheme.PREFIX + "Last-hit test started on " + target.getName()
                        + ": it sees a guard in front of it that is about to die (result in 15 s).");
            }
        } else if (kind.equals("totem")) {
            problem = totems.force(target, session, sender);
            if (problem == null) {
                sender.sendMessage(ChatTheme.PREFIX + "Totem probe on " + target.getName() + " started: " + TotemProbe.DEALS
                        + " look-alikes in the off hand (result in 15-60 s).");
            }
        } else {
            problem = velocityProbe == null ? "only on a 1.8.8 server" : velocityProbe.force(target, sender);
            if (problem == null) {
                sender.sendMessage(ChatTheme.PREFIX + "Velocity probe sent to " + target.getName()
                        + " (result in 2 s).");
            }
        }
        if (problem != null) {
            sender.sendMessage(ChatTheme.PREFIX + ChatColor.RED + kind + " probe on " + target.getName() + ": " + problem);
            return;
        }
        probeCooldown.put(key, now + PROBE_COOLDOWN_SECONDS * 1_000_000_000L);
        if (probeCooldown.size() > 256) {
            probeCooldown.values().removeIf(t -> now - t >= 0);
        }
    }

    /** Returns why there is no bait, or null when it is on its way. */
    private String autofish(CommandSender sender, Player target, Session session, String[] args) {
        // No variant: the level test (stops at the first level taken, the invisible ones come first).
        boolean levels = args.length < 4 || args[3].equalsIgnoreCase("levels");
        FishBait variant = levels ? FishBait.SILENT : args.length >= 4
                ? FishBait.of(args[3]) : FishBait.SILENT;
        double pulse = -1.0D;
        if (variant == FishBait.PULSE && args.length >= 5) {
            try {
                pulse = Double.parseDouble(args[4].replace(',', '.'));
            } catch (NumberFormatException e) {
                pulse = 0.0D;
            }
        }
        int ticks = 1;
        if (variant == FishBait.PULSE && args.length >= 6) {
            try {
                ticks = Integer.parseInt(args[5]);
            } catch (NumberFormatException e) {
                ticks = 0;
            }
        }
        String problem = fishBaits == null ? "not ready" : variant == null
                ? "unknown variant; pick levels|" + String.join("|", FishBait.ids())
                : variant == FishBait.PULSE && args.length >= 5 && !(pulse > 0.0D && pulse <= FishBaitProbes.MAX_PULSE)
                ? "pulse size must be between 0 and " + FishBaitProbes.pulse(FishBaitProbes.MAX_PULSE)
                + " (e.g. 0.03)" : ticks < 1 || ticks > FishBaitProbes.MAX_PULSE_TICKS
                ? "pulse ticks must be 1-" + FishBaitProbes.MAX_PULSE_TICKS + " (e.g. pulse 0.06 2)" : null;
        if (problem == null) {
            String plan = levels ? fishBaits.forceLevels(target, session, sender)
                    : variant == FishBait.PULSE && pulse < 0.0D
                    ? fishBaits.forcePulses(target, session, sender)
                    : fishBaits.force(target, session, sender, variant, Math.max(pulse, 0.0D), ticks);
            sender.sendMessage(ChatTheme.PREFIX + "AutoFish bait on " + target.getName() + ": " + plan);
        }
        return problem;
    }
}
