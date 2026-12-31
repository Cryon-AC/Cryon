package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.version.Protocols;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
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
 * (random), once the hook rests in water, this writes only to the angler a bite nobody can perceive ({@link
 * FishBait#SILENT}; on a modern server {@link FishBait#FLAG} in turn with it until one of them is taken). Then a
 * transaction, so the check knows when the client handled it. The packets are written silently (no listener sees them)
 * and only while no real bite is pending ({@link AutoFishChecks#baitAllowed()}).
 *
 * <p>Cost: two map entries per online player who fished; a few small packets per bait. Main thread, but for {@link #write}.
 */
final class FishBaitService implements Listener {

    static final int MIN_COOLDOWN_SECONDS = 20;
    static final int MAX_COOLDOWN_SECONDS = 40;
    /** Ticks after the cast before the first try: the hook flies and settles first. */
    private static final int MIN_DELAY_TICKS = 40;
    private static final int MAX_DELAY_TICKS = 100;
    /** A hook not resting in water yet is tried again this many ticks later, at most {@value #TRIES} times. */
    private static final int RETRY_TICKS = 20;
    static final int TRIES = 6;
    /** Horizontal speed (blocks/tick) below which the hook rests: 0.92 friction per tick in water. */
    private static final double RESTING_SQ = 0.03D * 0.03D;

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    /** Per player: next bait allowed at (nanos). */
    private final Map<UUID, Long> nextBait = new ConcurrentHashMap<>();
    /** Per player on a modern server: which of the two its next bait is. */
    private final Map<UUID, FishBait> kind = new ConcurrentHashMap<>();
    private final FishBaitProbes probes;
    private boolean warned;

    /** One bait on its way to a hook: this one is the check's own. */
    static class Order {
        final FishBait bait;
        /** Of a {@link FishBait#PULSE}: how far down it goes (block/tick). */
        final double pulse;
        /** And for how many server ticks. */
        final int ticks;

        Order(FishBait bait, double pulse, int ticks) {
            this.bait = bait;
            this.pulse = pulse;
            this.ticks = ticks;
        }

        /** Staff asked for it: sent with AutoFishB off too, and never counted there. */
        boolean forced() {
            return false;
        }

        /** Main thread: it was not sent. */
        void refused(String why) {
        }

        /** Event loop: as {@link AutoFishChecks#baitSent} reports it. */
        void result(int reaction) {
        }
    }

    FishBaitService(JavaPlugin plugin, SessionRegistry sessions, CheckService checks) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
        this.probes = new FishBaitProbes(plugin, sessions, this);
    }

    /** The baits that staff asks for. */
    FishBaitProbes probes() {
        return probes;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        Entity hook = event.getState() == PlayerFishEvent.State.FISHING ? sessions.engine().hookOut(event) : null;
        if (hook == null) {
            return;
        }
        UUID id = event.getPlayer().getUniqueId();
        ThreadLocalRandom random = ThreadLocalRandom.current();
        Order asked = probes.waiting(id);
        if (asked != null) {
            later(id, hook, random.nextInt(MIN_DELAY_TICKS, MAX_DELAY_TICKS + 1), TRIES, asked);
            return;
        }
        long now = System.nanoTime();
        Long next = nextBait.get(id);
        if (!checks.rules().config().get(CheckType.AUTOFISH_B).enabled || next != null && now - next < 0) {
            return;
        }
        nextBait.put(id, now + random.nextLong(MIN_COOLDOWN_SECONDS * 1_000_000_000L,
                MAX_COOLDOWN_SECONDS * 1_000_000_000L));
        later(id, hook, random.nextInt(MIN_DELAY_TICKS, MAX_DELAY_TICKS + 1), TRIES, own(id));
    }

    /** A bot looks at one of the two signals: once it has taken a bait, it gets that kind again. */
    private Order own(UUID id) {
        FishBait bait = kind.getOrDefault(id, FishBait.SILENT);
        Session session = sessions.get(id);
        if (session == null || session.engine().fullPlatform()) {
            return new Order(bait, 0.0D, 1);
        }
        return new Order(bait, 0.0D, 1) {
            @Override
            void result(int reaction) {
                if (reaction == AutoFishChecks.BAIT_LEFT_ALONE) {
                    kind.put(id, bait == FishBait.SILENT ? FishBait.FLAG : FishBait.SILENT);
                }
            }
        };
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        nextBait.remove(id);
        kind.remove(id);
        probes.left(id, event.getPlayer().getName());
    }

    private void later(UUID id, Entity hook, long delay, int tries, Order order) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> bait(id, hook, tries, order), delay);
    }

    /** Main thread: baits the hook if it is still the player's, rests in water and the rod is held. */
    void bait(UUID id, Entity hook, int tries, Order order) {
        Player player = Bukkit.getPlayer(id);
        Session session = sessions.get(id);
        if (player == null || session == null) {
            return;
        }
        String no = no(player, session, hook, order);
        if (no != null) {
            order.refused(no);
            return;
        }
        if (!rests(hook)) {
            if (tries > 1) {
                later(id, hook, RETRY_TICKS, tries - 1, order);
            } else {
                order.refused("the hook is not lying still in water; try again when the player fishes in water");
            }
            return;
        }
        if (!order.bait.writable()) {
            if (!warned) {
                warned = true;
                plugin.getLogger().warning("AutoFishB: this PacketEvents does not write random.splash, no baits");
            }
            return;
        }
        Location at = hook.getLocation();
        Vector3d place = new Vector3d(at.getX(), at.getY(), at.getZ());
        AutoFishChecks fish = session.check(AutoFishChecks.class);
        int hookId = hook.getEntityId();
        ChannelHelper.runInEventLoop(session.user().getChannel(), () -> {
            if (fish.baitAllowed()) {
                write(session, fish, order, hookId, place);
            } else {
                onMain(() -> order.refused("a real bite (or another bait) is pending right now; try again in a moment"));
            }
        });
    }

    /** Why there is no bait now, or null. */
    private String no(Player player, Session session, Entity hook, Order order) {
        if (checks.watch().on()) {
            return WatchCommand.NO_PROBES;
        }
        Entity current = session.fishHook();
        if (current == null || !current.getUniqueId().equals(hook.getUniqueId()) || !hook.isValid()) {
            return "the hook was reeled in before the bait could be sent; try again";
        }
        if (!order.forced() && !checks.rules().config().get(CheckType.AUTOFISH_B).enabled) {
            return "AutoFishB is off";
        }
        ItemStack held = player.getItemInHand();
        return held == null || held.getType() != Material.FISHING_ROD || session.check(AutoFishChecks.class) == null
                || session.user() == null ? "not holding the fishing rod; try again" : null;
    }

    private static boolean rests(Entity hook) {
        Material in = hook.getLocation().getBlock().getType();
        Vector v = hook.getVelocity();
        // 1.8 has another one for water that does not flow.
        return (in == Material.WATER || in.name().equals("STATIONARY_WATER"))
                && v.getX() * v.getX() + v.getZ() * v.getZ() <= RESTING_SQ;
    }

    /** Event loop. */
    private void write(Session session, AutoFishChecks fish, Order order, int hook, Vector3d at) {
        User user = session.user();
        if (!session.engine().plays(user)) {
            return;
        }
        FishBait bait = order.bait;
        order.bait.write(user, session.versionPending() || Protocols.newerThan18(session.protocol()), hook, at, order.pulse);
        session.sink().serverFishSignal(System.nanoTime(), ConnectionEvents.FISH_BAIT, hook, bait.ordinal(),
                order.forced() ? 1 : 0, (int) Math.round((bait == FishBait.SILENT ? FishBait.SILENT_PULSE : order.pulse)
                        * 8000.0D));
        fish.baitSent(session.context(), order::result, bait.counts());
        session.packets.sendTransaction();
        if (!bait.lasts()) {
            return;
        }
        // The dip again each server tick it is held, then the nudge: about that many client ticks saw it.
        for (int t = 1; t <= order.ticks; t++) {
            boolean last = t == order.ticks;
            if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTaskLater(plugin, () -> ChannelHelper.runInEventLoop(user.getChannel(), () -> {
                    if (fish.baitPending() && session.engine().plays(user)) {
                        bait.goOn(user, hook, order.pulse, last); // else the hook is in, or a fish bites
                    }
                }), t);
            }
        }
    }

    void onMain(Runnable task) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }
}
