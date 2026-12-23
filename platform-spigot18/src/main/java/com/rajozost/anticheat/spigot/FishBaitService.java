package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.particle.Particle;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleTypes;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.sound.SoundCategory;
import com.github.retrooper.packetevents.protocol.sound.Sound;
import com.github.retrooper.packetevents.protocol.sound.Sounds;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerParticle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSoundEffect;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.version.Protocols;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * AutoFishB's bait. After a cast, at most every {@value #MIN_COOLDOWN_SECONDS}-{@value #MAX_COOLDOWN_SECONDS} s
 * (random), once the hook rests in water, this writes only to the angler a bite nobody can perceive: the bite's
 * {@code random.splash} at the hook with volume 0 (the 1.8.9 client skips playing a zero-volume sound) and the hook's
 * velocity set to (0, -1/8000, 0), the smallest step an {@code S12} carries. Then a transaction, so the check knows when
 * the client handled it. The packets are written silently (no listener sees them) and only while no real bite is
 * pending ({@link AutoFishChecks#baitAllowed()}).
 *
 * <p>Staff can force a bait ({@code /ac probe <player> autofish}, {@link #force}): now if the hook rests in water,
 * else after the player's next cast within {@value #ARM_SECONDS} s, also with AutoFishB off; the result goes to the
 * staff member.
 *
 * <p>Cost: one map entry per online player who fished; three small packets per bait.
 */
final class FishBaitService implements Listener {

    static final int MIN_COOLDOWN_SECONDS = 20;
    static final int MAX_COOLDOWN_SECONDS = 40;
    /** Ticks after the cast before the first try: the hook flies and settles first. */
    private static final int MIN_DELAY_TICKS = 40;
    private static final int MAX_DELAY_TICKS = 100;
    /** A hook not resting in water yet is tried again this many ticks later, at most {@value #TRIES} times. */
    private static final int RETRY_TICKS = 20;
    private static final int TRIES = 6;
    /** Horizontal speed (blocks/tick) below which the hook rests: 0.92 friction per tick in water. */
    private static final double RESTING_SQ = 0.03D * 0.03D;
    /** -1 in the S12's 1/8000 block/tick units (PacketEvents multiplies by 8000 and truncates). */
    private static final double NUDGE_Y = -1.5D / 8000.0D;
    /** The 1.8 name, written as is in the 1.8 {@code S29}; looked up once PacketEvents runs. */
    private static volatile Sound splash;

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    /** Per player: next bait allowed at (nanos). */
    private final Map<UUID, Long> nextBait = new ConcurrentHashMap<>();
    /** Per player: the staff member waiting for a forced bait at the next cast, until {@link Armed#until}. */
    private final Map<UUID, Armed> armed = new ConcurrentHashMap<>();
    private boolean warned;

    /**
     * What a bait writes. Only the invisible ones ({@link #visible} false) run on their own and count towards
     * AutoFishB; the others are staff tests ({@code /ac probe <player> autofish <variant>}) that find out which signal
     * a client's AutoFish reels in on: their result is only reported.
     */
    enum Variant {
        /**
         * Splash at volume 0 and a dip of {@link #SILENT_PULSE} held for one server tick, then the 1/8000 nudge: the
         * one-tick dip is too small to see, but a client tick sees it, and the nudge keeps x = z = 0, y != 0. Without
         * the splash for a 1.9+ client.
         */
        SILENT("silent", false, "silent splash + dip of 0.06 for one tick + 1/8000 nudge (invisible)"),
        /** The hook moved 1/32 block down and back up in the same flush. */
        MOVE("move", false, "hook moved 1/32 block down and back up in the same packet (invisible)"),
        /** A dip that stays: the hook's velocity -0.12, like a real bite. */
        DIP("dip", true, "visible dip of the hook (velocity -0.12) like a real bite"),
        /** The bite's splash at its real volume. */
        SPLASH("splash", true, "audible splash (volume 0.25) like a real bite"),
        /** The bite's bubble and wake particles. */
        PARTICLES("particles", true, "bubbles and wake at the hook like a real bite"),
        /** Everything a real bite writes: splash, particles and the dip. */
        REAL("real", true, "everything a real bite sends: splash, bubbles, wake and dip"),
        /**
         * A dip held for one client tick: the velocity set to the pulse's size, then the nudge one server tick later.
         * Not judged: finds the smallest dip a client reels in on.
         */
        PULSE("pulse", false, "dip held for one tick and corrected again");

        final String id;
        final boolean visible;
        final String text;

        Variant(String id, boolean visible, String text) {
            this.id = id;
            this.visible = visible;
            this.text = text;
        }

        static Variant of(String id) {
            for (Variant v : values()) {
                if (v.id.equalsIgnoreCase(id)) {
                    return v;
                }
            }
            return null;
        }

        static java.util.List<String> ids() {
            java.util.List<String> out = new java.util.ArrayList<>();
            for (Variant v : values()) {
                out.add(v.id);
            }
            return out;
        }
    }

    /** The real bite's dip, -0.2 * r * r on average -0.05; a clear one. */
    private static final double DIP_Y = -0.12D;
    /**
     * The silent bait's one-tick dip (block/tick). Vape V4 reeled in on 0.05 and not on 0.045 (live, 2026-11-24); 0.05
     * held for one tick was "almost impossible to spot".
     */
    static final double SILENT_PULSE = 0.06D;
    /** {@link #DIP_Y} as a pulse size. */
    private static final double DIP_Y_SIZE = -DIP_Y;
    /** One step of an entity move (1/32 block). */
    private static final double MOVE_STEP = 1.0D / 32.0D;

    /** A forced bait waits this long for the player to cast. */
    static final int ARM_SECONDS = 120;

    private static final class Armed {
        final CommandSender staff;
        final long until;
        final Variant variant;
        final double pulse;

        Armed(CommandSender staff, long until, Variant variant, double pulse) {
            this.staff = staff;
            this.until = until;
            this.variant = variant;
            this.pulse = pulse;
        }
    }

    FishBaitService(JavaPlugin plugin, SessionRegistry sessions, CheckService checks) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        if (event.getState() != PlayerFishEvent.State.FISHING || event.getHook() == null) {
            return;
        }
        UUID id = event.getPlayer().getUniqueId();
        long now = System.nanoTime();
        Armed forced = armed.remove(id);
        if (forced != null && now - forced.until < 0) {
            int delay = ThreadLocalRandom.current().nextInt(MIN_DELAY_TICKS, MAX_DELAY_TICKS + 1);
            schedule(id, event.getHook(), delay, TRIES, forced.staff, forced.variant, forced.pulse);
            return;
        }
        if (!checks.rules().config().get(CheckType.AUTOFISH_B).enabled) {
            return;
        }
        Long next = nextBait.get(id);
        if (next != null && now - next < 0) {
            return;
        }
        ThreadLocalRandom random = ThreadLocalRandom.current();
        nextBait.put(id, now + random.nextLong(MIN_COOLDOWN_SECONDS * 1_000_000_000L,
                MAX_COOLDOWN_SECONDS * 1_000_000_000L));
        Entity hook = event.getHook();
        schedule(id, hook, random.nextInt(MIN_DELAY_TICKS, MAX_DELAY_TICKS + 1), TRIES, null, Variant.SILENT, 0.0D);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        nextBait.remove(event.getPlayer().getUniqueId());
        Armed forced = armed.remove(event.getPlayer().getUniqueId());
        if (forced != null) {
            tell(forced.staff, event.getPlayer().getName(), "logged out before the bait was sent");
        }
    }

    /**
     * Main thread: {@code /ac probe <player> autofish}. Baits the player's hook now (as soon as it rests in water), or
     * after the next cast within {@value #ARM_SECONDS} s. Returns what happens, for the staff member.
     */
    String force(Player target, Session session, CommandSender staff, Variant variant, double pulse) {
        return force(target, session, staff, variant, pulse, 1);
    }

    /** As {@link #force}, a pulse held for {@code ticks} server ticks (1 to {@value #MAX_PULSE_TICKS}). */
    String force(Player target, Session session, CommandSender staff, Variant variant, double pulse, int ticks) {
        levels.remove(target.getUniqueId());
        if (ticks > 1) {
            pulseTicks.put(target.getUniqueId(), ticks);
        } else {
            pulseTicks.remove(target.getUniqueId());
        }
        return send(target, session, staff, variant, pulse);
    }

    /** The order {@code /ac probe <player> autofish levels} tries: invisible first, then ever more of a real bite. */
    static final Variant[] LEVELS = {Variant.SILENT, Variant.MOVE, Variant.PULSE, Variant.PULSE, Variant.PULSE,
            Variant.SPLASH, Variant.PARTICLES, Variant.DIP, Variant.REAL};
    /** The pulse levels of {@link #LEVELS}: size and server ticks held (0 for the other variants). */
    private static final double[] LEVEL_PULSES = {0, 0, 0.08D, 0.06D, 0.10D, 0, 0, 0, 0};
    private static final int[] LEVEL_TICKS = {1, 1, 1, 2, 1, 1, 1, 1, 1};
    /** Pause between two levels, so the client has settled after the last one. */
    private static final long LEVEL_PAUSE_TICKS = 40L;
    /** A level that said nothing (real bite, slot change) is tried again at most this often. */
    private static final int LEVEL_RETRIES = 2;

    /** The pulse sizes {@code /ac probe <player> autofish pulse} tries, smallest first (block/tick). */
    static final double[] PULSE_STEPS = {0.01D, 0.02D, 0.04D, 0.05D, 0.06D, 0.08D, DIP_Y_SIZE};
    /** The longest a staff member may hold a pulse by hand (server ticks). */
    static final int MAX_PULSE_TICKS = 5;
    /** Per player: how many server ticks a forced pulse is held; absent is 1. */
    private final Map<UUID, Integer> pulseTicks = new ConcurrentHashMap<>();
    /** The largest pulse a staff member may send by hand. */
    static final double MAX_PULSE = 0.5D;

    /** A running level test: the staff member, its steps, the level being tried and its retries. Main thread. */
    private static final class Levels {
        final CommandSender staff;
        final Variant[] variants;
        final double[] pulses;
        final int[] ticks;
        int level;
        int retries;

        Levels(CommandSender staff, Variant[] variants, double[] pulses, int[] ticks) {
            this.staff = staff;
            this.variants = variants;
            this.pulses = pulses;
            this.ticks = ticks;
        }

        String name(int l) {
            Variant v = variants[l];
            return v == Variant.PULSE ? "pulse " + pulse(pulses[l]) + (ticks[l] > 1 ? " for " + ticks[l] + " ticks" : "")
                    : v.id + ", " + (v.visible ? "visible" : "invisible");
        }
    }

    private final Map<UUID, Levels> levels = new ConcurrentHashMap<>();

    /**
     * Main thread: {@code /ac probe <player> autofish levels}. Tries the variants of {@link #LEVELS} in order, the next
     * one after each bait left alone, and stops at the first one taken: that level names the weakest signal the
     * client's AutoFish reels in on.
     */
    String forceLevels(Player target, Session session, CommandSender staff) {
        pulseTicks.remove(target.getUniqueId());
        Levels l = new Levels(staff, LEVELS, LEVEL_PULSES, LEVEL_TICKS);
        levels.put(target.getUniqueId(), l);
        String plan = send(target, session, staff, LEVELS[0], 0.0D);
        return "level test started (" + LEVELS.length + " levels, invisible first): " + plan;
    }

    /**
     * Main thread: {@code /ac probe <player> autofish pulse}. Tries the pulse sizes of {@link #PULSE_STEPS} in order
     * and stops at the first one taken: the smallest one-tick dip the client's AutoFish reels in on.
     */
    String forcePulses(Player target, Session session, CommandSender staff) {
        pulseTicks.remove(target.getUniqueId());
        Variant[] steps = new Variant[PULSE_STEPS.length];
        java.util.Arrays.fill(steps, Variant.PULSE);
        Levels l = new Levels(staff, steps, PULSE_STEPS, new int[PULSE_STEPS.length]);
        levels.put(target.getUniqueId(), l);
        String plan = send(target, session, staff, Variant.PULSE, PULSE_STEPS[0]);
        return "pulse ladder started (" + PULSE_STEPS.length + " sizes, smallest first): " + plan;
    }

    /** A pulse size as staff reads it: 0.04. */
    static String pulse(double size) {
        return String.format(java.util.Locale.ROOT, "%.3f", size).replaceAll("0+$", "");
    }

    /** Main thread: a forced bait's result went to the staff member; a level test goes on or ends. */
    private void levelResult(UUID id, String name, int r) {
        Levels l = levels.get(id);
        if (l == null) {
            return;
        }
        if (r >= 0) {
            levels.remove(id);
            tell(l.staff, name, org.bukkit.ChatColor.RED + "level test: caught at level " + (l.level + 1) + " ("
                    + l.name(l.level) + ")");
            return;
        }
        if (r == AutoFishChecks.BAIT_VOIDED && l.retries < LEVEL_RETRIES) {
            l.retries++;
        } else if (++l.level >= l.variants.length) {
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
            if (p == null || s == null || levels.get(id) != l) {
                return;
            }
            if (l.ticks[l.level] > 1) {
                pulseTicks.put(id, l.ticks[l.level]);
            } else {
                pulseTicks.remove(id);
            }
            String plan = send(p, s, l.staff, l.variants[l.level], l.pulses[l.level]);
            tell(l.staff, name, "level " + (l.level + 1) + ": " + plan);
        }, LEVEL_PAUSE_TICKS);
    }

    private String send(Player target, Session session, CommandSender staff, Variant variant, double pulse) {
        if (session.check(AutoFishChecks.class) == null) {
            return "AutoFish does not judge this client";
        }
        Entity hook = session.fishHook();
        if (hook != null && hook.isValid()) {
            tryBait(target.getUniqueId(), hook, TRIES, staff, variant, pulse);
            return label(variant, pulse) + " " + variant.text + " is sent when the hook lies still in water (answer within a few"
                    + " seconds)";
        }
        armed.put(target.getUniqueId(), new Armed(staff, System.nanoTime() + ARM_SECONDS * 1_000_000_000L, variant,
                pulse));
        return label(variant, pulse) + " " + variant.text + " is sent 2-5 s after the player's next cast (waits up to "
                + ARM_SECONDS + " s)";
    }

    private static String label(Variant variant, double pulse) {
        return label(variant, pulse, 1);
    }

    private static String label(Variant variant, double pulse, int ticks) {
        return "[" + variant.id + (variant == Variant.PULSE ? " " + pulse(pulse) + (ticks > 1 ? " for " + ticks
                + " ticks" : "") : "") + "]";
    }

    private void schedule(UUID id, Entity hook, long delay, int tries, CommandSender staff, Variant variant,
                          double pulse) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> tryBait(id, hook, tries, staff, variant, pulse), delay);
    }

    private void onMain(Runnable task) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    /** Main thread: the result line for a forced bait. */
    private static void tell(CommandSender staff, String name, String result) {
        staff.sendMessage(ChatTheme.PREFIX + "AutoFish bait on " + name + ": " + result);
    }

    /**
     * Event loop: writes the variant's packets and flushes them at once, so the client handles them in one frame (a
     * dip overwritten in the same flush never reaches a client tick, only a listener on the packets).
     */
    private static void write(User user, Variant variant, Sound sound, boolean modern, int hookId, double x, double y,
                              double z, float pitch, double pulse) {
        Vector3d at = new Vector3d(x, y, z);
        switch (variant) {
            case PULSE:
                user.writePacketSilently(new WrapperPlayServerEntityVelocity(hookId, new Vector3d(0.0D, -pulse, 0.0D)));
                break;
            case SILENT:
                if (!modern) {
                    // A 1.9+ client shows the subtitle of a sound it does not play for its volume.
                    user.writePacketSilently(new WrapperPlayServerSoundEffect(sound, SoundCategory.NEUTRAL, at, 0.0F,
                            pitch));
                }
                user.writePacketSilently(new WrapperPlayServerEntityVelocity(hookId,
                        new Vector3d(0.0D, -SILENT_PULSE, 0.0D)));
                break;
            case MOVE:
                user.writePacketSilently(new WrapperPlayServerEntityRelativeMove(hookId, 0.0D, -MOVE_STEP, 0.0D, false));
                user.writePacketSilently(new WrapperPlayServerEntityRelativeMove(hookId, 0.0D, MOVE_STEP, 0.0D, false));
                break;
            case DIP:
                user.writePacketSilently(new WrapperPlayServerEntityVelocity(hookId, new Vector3d(0.0D, DIP_Y, 0.0D)));
                break;
            case SPLASH:
                user.writePacketSilently(new WrapperPlayServerSoundEffect(sound, SoundCategory.NEUTRAL, at, 0.25F, pitch));
                break;
            case PARTICLES:
                particles(user, at);
                break;
            default: // REAL
                user.writePacketSilently(new WrapperPlayServerSoundEffect(sound, SoundCategory.NEUTRAL, at, 0.25F, pitch));
                particles(user, at);
                user.writePacketSilently(new WrapperPlayServerEntityVelocity(hookId, new Vector3d(0.0D, DIP_Y, 0.0D)));
                break;
        }
        user.flushPackets();
    }

    /** The bite's particles (EntityFishHook: count 1 + width * 20 = 6, spread width 0.25, speed 0.2). */
    private static void particles(User user, Vector3d at) {
        Vector3f spread = new Vector3f(0.25F, 0.0F, 0.25F);
        user.writePacketSilently(new WrapperPlayServerParticle(new Particle<>(ParticleTypes.BUBBLE), false, at, spread,
                0.2F, 6));
        user.writePacketSilently(new WrapperPlayServerParticle(new Particle<>(ParticleTypes.FISHING), false, at, spread,
                0.2F, 6));
    }

    /** Event loop: a forced bait's result, as text. */
    private static String result(int r) {
        if (r == AutoFishChecks.BAIT_LEFT_ALONE) {
            return "NOT taken (the rod was not reeled in within " + AutoFishChecks.BAIT_WINDOW_TICKS + " ticks)";
        }
        if (r == AutoFishChecks.BAIT_VOIDED) {
            return "void (real bite, slot switch, other item or reeled in before the bait arrived); try again";
        }
        return org.bukkit.ChatColor.RED + "TAKEN: rod reeled in " + r + " tick" + (r == 1 ? "" : "s")
                + " after the bait";
    }

    /** {@code random.splash} as PacketEvents writes it to a 1.8 client (the key, without namespace), or null. */
    private static Sound splash() {
        Sound s = splash;
        if (s == null) {
            try {
                s = Sounds.getByNameOrCreate("random.splash");
                // As Object: ResourceLocation implements an Adventure interface that is not on the compile classpath.
                Object id = s.getSoundId();
                if (!String.valueOf(id).endsWith("random.splash")) {
                    return null;
                }
            } catch (RuntimeException e) {
                return null;
            }
            splash = s;
        }
        return s;
    }

    private static boolean sameHook(Entity current, Entity hook) {
        return current != null && current.getUniqueId().equals(hook.getUniqueId());
    }

    /** Main thread: bait the hook if it is still the player's, rests in water and the rod is held. */
    private void tryBait(UUID id, Entity hook, int tries, CommandSender staff, Variant variant, double pulse) {
        Player player = Bukkit.getPlayer(id);
        Session session = sessions.get(id);
        if (player == null || session == null) {
            return;
        }
        String name = player.getName();
        if (!sameHook(session.fishHook(), hook) || !hook.isValid()) {
            if (staff != null) {
                tell(staff, name, "the hook was reeled in before the bait could be sent; try again");
            }
            return;
        }
        if (staff == null && !checks.rules().config().get(CheckType.AUTOFISH_B).enabled) {
            return;
        }
        ItemStack held = player.getItemInHand();
        AutoFishChecks fish = session.check(AutoFishChecks.class);
        User user = session.user();
        if (held == null || held.getType() != Material.FISHING_ROD || fish == null || user == null) {
            if (staff != null) {
                tell(staff, name, "not holding the fishing rod; try again");
            }
            return;
        }
        Location at = hook.getLocation();
        Material in = at.getBlock().getType();
        Vector v = hook.getVelocity();
        if (in != Material.WATER && in != Material.STATIONARY_WATER || v.getX() * v.getX() + v.getZ() * v.getZ()
                > RESTING_SQ) {
            if (tries > 1) {
                schedule(id, hook, RETRY_TICKS, tries - 1, staff, variant, pulse);
            } else if (staff != null) {
                tell(staff, name, "the hook is not lying still in water; try again when the player fishes in water");
            }
            return;
        }
        Sound sound = splash();
        if (sound == null) {
            if (!warned) {
                warned = true;
                plugin.getLogger().warning("AutoFishB: this PacketEvents does not write random.splash, no baits");
            }
            return;
        }
        boolean modern = session.versionPending() || Protocols.newerThan18(session.protocol());
        int hookId = hook.getEntityId();
        Integer heldTicks = variant == Variant.PULSE && staff != null ? pulseTicks.remove(id) : null;
        int ticks = heldTicks == null ? 1 : heldTicks;
        double x = at.getX();
        double y = at.getY();
        double z = at.getZ();
        ThreadLocalRandom random = ThreadLocalRandom.current();
        // The bite's own pitch: 1 + (r - r) * 0.4 (EntityFishHook.onUpdate).
        float pitch = 1.0F + (random.nextFloat() - random.nextFloat()) * 0.4F;
        ChannelHelper.runInEventLoop(user.getChannel(), () -> {
            if (!fish.baitAllowed()) {
                if (staff != null) {
                    onMain(() -> tell(staff, name,
                            "a real bite (or another bait) is pending right now; try again in a moment"));
                }
                return;
            }
            write(user, variant, sound, modern, hookId, x, y, z, pitch, pulse);
            session.sink().serverFishSignal(System.nanoTime(), ConnectionEvents.FISH_BAIT, hookId, variant.ordinal(),
                    staff == null ? 0 : 1, (int) Math.round((variant == Variant.SILENT ? SILENT_PULSE : pulse) * 8000.0D));
            fish.baitSent(session.context(), staff == null ? null
                    : r -> onMain(() -> {
                        tell(staff, name, label(variant, pulse, ticks) + " " + result(r));
                        levelResult(id, name, r);
                    }), !variant.visible && variant != Variant.PULSE);
            session.packets.sendTransaction();
            if (variant == Variant.PULSE || variant == Variant.SILENT) {
                // The dip again each server tick it is held, then the nudge: about that many client ticks saw it.
                double dip = variant == Variant.SILENT ? SILENT_PULSE : pulse;
                for (int t = 1; t <= ticks; t++) {
                    double vy = t < ticks ? -dip : NUDGE_Y;
                    Runnable resend = () -> ChannelHelper.runInEventLoop(user.getChannel(), () -> {
                        user.writePacketSilently(new WrapperPlayServerEntityVelocity(hookId, new Vector3d(0.0D, vy, 0.0D)));
                        user.flushPackets();
                    });
                    if (plugin.isEnabled()) {
                        Bukkit.getScheduler().runTaskLater(plugin, resend, t);
                    }
                }
            }
        });
    }
}
