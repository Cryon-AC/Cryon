package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The fishing baits staff asks for ({@code /ac probe <player> autofish}): now if the hook rests in water, else after the
 * player's next cast within {@value #ARM_SECONDS} s, also with AutoFishB off. The result goes to the staff member. Main
 * thread.
 */
final class FishBaitProbes {

    /** A bait waits this long for the player to cast. */
    static final int ARM_SECONDS = 120;
    /** The order {@code /ac probe <player> autofish levels} tries: invisible first, then ever more of a real bite. */
    private static final FishBait[] LEVELS = {FishBait.SILENT, FishBait.MOVE, FishBait.PULSE, FishBait.PULSE,
        FishBait.PULSE, FishBait.SPLASH, FishBait.PARTICLES, FishBait.DIP, FishBait.REAL};
    /** The pulse levels of {@link #LEVELS}: size and server ticks held (0 for the other baits). */
    private static final double[] LEVEL_PULSES = {0, 0, 0.08D, 0.06D, 0.10D, 0, 0, 0, 0};
    private static final int[] LEVEL_TICKS = {1, 1, 1, 2, 1, 1, 1, 1, 1};
    /** Pause between two levels, so the client has settled after the last one. */
    private static final long LEVEL_PAUSE_TICKS = 40L;
    /** A level that said nothing (real bite, slot change) is tried again at most this often. */
    private static final int LEVEL_RETRIES = 2;
    /** The pulse sizes {@code /ac probe <player> autofish pulse} tries, smallest first (block/tick). */
    private static final double[] PULSE_STEPS = {0.01D, 0.02D, 0.04D, 0.05D, 0.06D, 0.08D, -FishBait.DIP_Y};
    /** The longest a staff member may hold a pulse by hand (server ticks). */
    static final int MAX_PULSE_TICKS = 5;
    /** The largest pulse a staff member may send by hand. */
    static final double MAX_PULSE = 0.5D;

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final FishBaitService service;
    /** Per player: the bait waiting for the next cast. */
    private final Map<UUID, Probe> armed = new ConcurrentHashMap<>();
    private final Map<UUID, Levels> levels = new ConcurrentHashMap<>();

    /** One bait for one staff member. */
    private final class Probe extends FishBaitService.Order {
        final CommandSender staff;
        final UUID target;
        final String name;
        /** When it stops waiting for a cast (nanos). */
        final long until = System.nanoTime() + ARM_SECONDS * 1_000_000_000L;

        Probe(CommandSender staff, Player target, FishBait bait, double pulse, int ticks) {
            super(bait, pulse, ticks);
            this.staff = staff;
            this.target = target.getUniqueId();
            this.name = target.getName();
        }

        @Override
        boolean forced() {
            return true;
        }

        @Override
        void refused(String why) {
            tell(staff, name, why);
        }

        @Override
        void result(int reaction) {
            service.onMain(() -> {
                tell(staff, name, label() + " " + FishBaitProbes.result(reaction));
                levelResult(target, name, reaction);
            });
        }

        String label() {
            return "[" + bait.id + (bait == FishBait.PULSE ? " " + held(pulse, ticks) : "") + "]";
        }
    }

    /** A running level test: the staff member, its steps, the level being tried and its retries. */
    private static final class Levels {
        final CommandSender staff;
        final FishBait[] baits;
        final double[] pulses;
        final int[] ticks;
        int level;
        int retries;

        Levels(CommandSender staff, FishBait[] baits, double[] pulses, int[] ticks) {
            this.staff = staff;
            this.baits = baits;
            this.pulses = pulses;
            this.ticks = ticks;
        }

        String name(int l) {
            FishBait b = baits[l];
            return b == FishBait.PULSE ? "pulse " + held(pulses[l], ticks[l])
                    : b.id + ", " + (b.visible ? "visible" : "invisible");
        }
    }

    FishBaitProbes(JavaPlugin plugin, SessionRegistry sessions, FishBaitService service) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.service = service;
    }

    /**
     * {@code /ac probe <player> autofish}. Baits the player's hook now (as soon as it rests in water), or after the next
     * cast, with a pulse held for {@code ticks} server ticks (1 to {@value #MAX_PULSE_TICKS}). Returns what happens, for
     * the staff member.
     */
    String force(Player target, Session session, CommandSender staff, FishBait bait, double pulse, int ticks) {
        levels.remove(target.getUniqueId());
        return send(target, session, new Probe(staff, target, bait, pulse, ticks));
    }

    /**
     * {@code /ac probe <player> autofish levels}. Tries the baits of {@link #LEVELS} in order, the next one after each
     * bait left alone, and stops at the first one taken: that level names the weakest signal the client's AutoFish reels
     * in on.
     */
    String forceLevels(Player target, Session session, CommandSender staff) {
        String plan = start(target, session, new Levels(staff, LEVELS, LEVEL_PULSES, LEVEL_TICKS));
        return "level test started (" + LEVELS.length + " levels, invisible first): " + plan;
    }

    /**
     * {@code /ac probe <player> autofish pulse}. Tries the pulse sizes of {@link #PULSE_STEPS} in order and stops at the
     * first one taken: the smallest one-tick dip the client's AutoFish reels in on.
     */
    String forcePulses(Player target, Session session, CommandSender staff) {
        FishBait[] steps = new FishBait[PULSE_STEPS.length];
        int[] ticks = new int[PULSE_STEPS.length];
        java.util.Arrays.fill(steps, FishBait.PULSE);
        java.util.Arrays.fill(ticks, 1);
        String plan = start(target, session, new Levels(staff, steps, PULSE_STEPS, ticks));
        return "pulse ladder started (" + PULSE_STEPS.length + " sizes, smallest first): " + plan;
    }

    private String start(Player target, Session session, Levels l) {
        levels.put(target.getUniqueId(), l);
        return step(target, session, l);
    }

    private String step(Player target, Session session, Levels l) {
        return send(target, session, new Probe(l.staff, target, l.baits[l.level], l.pulses[l.level], l.ticks[l.level]));
    }

    private String send(Player target, Session session, Probe probe) {
        if (session.check(AutoFishChecks.class) == null) {
            return "AutoFish does not judge this client";
        }
        Entity hook = session.fishHook();
        if (hook != null && hook.isValid()) {
            service.bait(probe.target, hook, FishBaitService.TRIES, probe);
            return probe.label() + " " + probe.bait.text + " is sent when the hook lies still in water (answer within a few"
                    + " seconds)";
        }
        armed.put(probe.target, probe);
        return probe.label() + " " + probe.bait.text + " is sent 2-5 s after the player's next cast (waits up to "
                + ARM_SECONDS + " s)";
    }

    /** The bait that waited for this cast, or null. */
    FishBaitService.Order waiting(UUID id) {
        Probe probe = armed.remove(id);
        return probe != null && System.nanoTime() - probe.until < 0 ? probe : null;
    }

    void left(UUID id, String name) {
        Probe probe = armed.remove(id);
        if (probe != null) {
            tell(probe.staff, name, "logged out before the bait was sent");
        }
    }

    /** A bait's result went to the staff member; a level test goes on or ends. */
    private void levelResult(UUID id, String name, int r) {
        Levels l = levels.get(id);
        if (l == null) {
            return;
        }
        if (r >= 0) {
            levels.remove(id);
            tell(l.staff, name, ChatColor.RED + "level test: caught at level " + (l.level + 1) + " (" + l.name(l.level) + ")");
            return;
        }
        if (r == AutoFishChecks.BAIT_VOIDED && l.retries < LEVEL_RETRIES) {
            l.retries++;
        } else if (++l.level >= l.baits.length) {
            levels.remove(id);
            tell(l.staff, name, "level test: no level taken (no AutoFish, or one that only sees the hook drop"
                    + " over several ticks)");
            return;
        } else {
            l.retries = 0;
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            Player p = Bukkit.getPlayer(id);
            Session s = sessions.get(id);
            if (p != null && s != null && levels.get(id) == l) {
                tell(l.staff, name, "level " + (l.level + 1) + ": " + step(p, s, l));
            }
        }, LEVEL_PAUSE_TICKS);
    }

    private static String held(double pulse, int ticks) {
        return pulse(pulse) + (ticks > 1 ? " for " + ticks + " ticks" : "");
    }

    /** A pulse size as staff reads it: 0.04. */
    static String pulse(double size) {
        return String.format(Locale.ROOT, "%.3f", size).replaceAll("0+$", "");
    }

    private static String result(int r) {
        if (r == AutoFishChecks.BAIT_LEFT_ALONE) {
            return "NOT taken (the rod was not reeled in within " + AutoFishChecks.BAIT_WINDOW_TICKS + " ticks)";
        }
        if (r == AutoFishChecks.BAIT_VOIDED) {
            return "void (real bite, slot switch, other item or reeled in before the bait arrived); try again";
        }
        return ChatColor.RED + "TAKEN: rod reeled in " + r + " tick" + (r == 1 ? "" : "s") + " after the bait";
    }

    private static void tell(CommandSender staff, String name, String result) {
        staff.sendMessage(ChatTheme.PREFIX + "AutoFish bait on " + name + ": " + result);
    }
}
