package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.sound.SoundCategory;
import com.github.retrooper.packetevents.protocol.sound.Sound;
import com.github.retrooper.packetevents.protocol.sound.Sounds;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSoundEffect;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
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

    /** A forced bait waits this long for the player to cast. */
    static final int ARM_SECONDS = 120;

    private static final class Armed {
        final CommandSender staff;
        final long until;

        Armed(CommandSender staff, long until) {
            this.staff = staff;
            this.until = until;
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
            schedule(id, event.getHook(), delay, TRIES, forced.staff);
            return;
        }
        if (!checks.config().get(CheckType.AUTOFISH_B).enabled) {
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
        schedule(id, hook, random.nextInt(MIN_DELAY_TICKS, MAX_DELAY_TICKS + 1), TRIES, null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        nextBait.remove(event.getPlayer().getUniqueId());
        Armed forced = armed.remove(event.getPlayer().getUniqueId());
        if (forced != null) {
            tell(forced.staff, event.getPlayer().getName(), "logget ud, før lokkemaddet blev sendt");
        }
    }

    /**
     * Main thread: {@code /ac probe <player> autofish}. Baits the player's hook now (as soon as it rests in water), or
     * after the next cast within {@value #ARM_SECONDS} s. Returns what happens, for the staff member.
     */
    String force(Player target, Session session, CommandSender staff) {
        if (session.autoFishChecks() == null) {
            return "kun native 1.8-klienter kan testes";
        }
        Entity hook = session.fishHook();
        if (hook != null && hook.isValid()) {
            tryBait(target.getUniqueId(), hook, TRIES, staff);
            return "lokkemad sendes, når krogen ligger stille i vand (svar inden for få sekunder)";
        }
        armed.put(target.getUniqueId(), new Armed(staff, System.nanoTime() + ARM_SECONDS * 1_000_000_000L));
        return "lokkemad sendes 2-5 s efter spillerens næste kast (venter op til " + ARM_SECONDS + " s)";
    }

    private void schedule(UUID id, Entity hook, long delay, int tries, CommandSender staff) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> tryBait(id, hook, tries, staff), delay);
    }

    private void onMain(Runnable task) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    /** Main thread: the result line for a forced bait. */
    private static void tell(CommandSender staff, String name, String result) {
        staff.sendMessage(org.bukkit.ChatColor.GRAY + "[AC] AutoFish-lokkemad på " + name + ": " + result);
    }

    /** Event loop: a forced bait's result, as text. */
    private static String result(int r) {
        if (r == AutoFishChecks.BAIT_LEFT_ALONE) {
            return "IKKE taget (stangen blev ikke hevet ind inden for " + AutoFishChecks.BAIT_WINDOW_TICKS + " ticks)";
        }
        if (r == AutoFishChecks.BAIT_VOIDED) {
            return "ugyldigt (ægte bid, slot-skift, andet item eller hevet ind før lokkemaddet nåede frem); prøv igen";
        }
        return org.bukkit.ChatColor.RED + "TAGET: stangen hevet ind " + r + " tick" + (r == 1 ? "" : "s")
                + " efter et lydløst bid, som intet menneske kan høre eller se";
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
    private void tryBait(UUID id, Entity hook, int tries, CommandSender staff) {
        Player player = Bukkit.getPlayer(id);
        Session session = sessions.get(id);
        if (player == null || session == null) {
            return;
        }
        String name = player.getName();
        if (!sameHook(session.fishHook(), hook) || !hook.isValid()) {
            if (staff != null) {
                tell(staff, name, "krogen blev hevet ind, før lokkemaddet kunne sendes; prøv igen");
            }
            return;
        }
        if (staff == null && !checks.config().get(CheckType.AUTOFISH_B).enabled) {
            return;
        }
        ItemStack held = player.getItemInHand();
        AutoFishChecks fish = session.autoFishChecks();
        User user = session.user();
        if (held == null || held.getType() != Material.FISHING_ROD || fish == null || user == null) {
            if (staff != null) {
                tell(staff, name, "holder ikke fiskestangen; prøv igen");
            }
            return;
        }
        Location at = hook.getLocation();
        Material in = at.getBlock().getType();
        Vector v = hook.getVelocity();
        if (in != Material.WATER && in != Material.STATIONARY_WATER || v.getX() * v.getX() + v.getZ() * v.getZ()
                > RESTING_SQ) {
            if (tries > 1) {
                schedule(id, hook, RETRY_TICKS, tries - 1, staff);
            } else if (staff != null) {
                tell(staff, name, "krogen ligger ikke stille i vand; prøv igen, når spilleren fisker i vand");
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
        int hookId = hook.getEntityId();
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
                            "et ægte bid (eller et andet lokkemad) venter lige nu; prøv igen om lidt"));
                }
                return;
            }
            user.sendPacketSilently(new WrapperPlayServerSoundEffect(sound, SoundCategory.NEUTRAL,
                    new Vector3d(x, y, z), 0.0F, pitch));
            user.sendPacketSilently(new WrapperPlayServerEntityVelocity(hookId, new Vector3d(0.0D, NUDGE_Y, 0.0D)));
            fish.baitSent(session.context(), staff == null ? null
                    : r -> onMain(() -> tell(staff, name, result(r))));
            session.sendTransaction();
        });
    }
}
