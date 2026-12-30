package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3i;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.automine.AutoMineChecks;
import com.rajozost.anticheat.core.check.automine.BaitCell;
import com.rajozost.anticheat.core.check.automine.BlockBait;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntConsumer;

/**
 * AutoMineA's bait. While a player digs block after block, now and then (every {@value #MIN_SECONDS}-{@value #MAX_SECONDS}
 * s, at random) its client alone is shown one more of the block it is digging, for {@value #SHOWN_TICKS} ticks, in air
 * behind and above it ({@link BaitCell}). Only something that reads the client's world finds it. The server's world is
 * never changed: digs at the bait stop in {@link InboundBridge}, and a modern server, which must answer every dig, finds
 * air there. It goes early if the player rises or turns towards it.
 *
 * <p>Main thread; the packets are written on the player's network thread. A tick costs a look at the baits that are out,
 * and once a second one volatile read per player.
 */
final class MineBaitService {

    static final int MIN_SECONDS = 30;
    static final int MAX_SECONDS = 60;
    static final int SHOWN_TICKS = 80;
    /** Once the player has turned to it. A bot at vanilla speed waits five ticks after each block before it starts on it. */
    private static final int TURNED_TICKS = 10;
    /** A test by staff waits this long for the player to dig in the open. */
    static final int WAIT_SECONDS = 60;
    private static final int SEARCH_TICKS = 20;
    /** A bot digs the nearest block first, so a bait this near is dug soon; where it can be depends on the look. */
    private static final double NEAR = 2.5D;
    /** One in this many searches takes a farther one: some places have no better. */
    private static final int PATIENCE = 8;
    /** Higher than the player stood when the bait came: it may be on its way up to it. */
    private static final double RISEN = 0.3D;
    /** Farther in a tick than anyone walks: a teleport. */
    private static final double TELEPORTED = 4.0D;
    /** The eye above the feet of a player of the usual size who stands or sneaks: only for it is the bait out of sight. */
    private static final double LOW_EYE = 1.2D;
    private static final double HIGH_EYE = 1.7D;

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    private final ServerEngine engine;
    private final BaitCell cell = new BaitCell();
    private final Map<UUID, Shown> shown = new HashMap<>();
    /** Per player: the tick its next bait may come. */
    private final Map<UUID, Integer> next = new HashMap<>();
    private final Map<UUID, Test> tests = new HashMap<>();
    private BukkitTask task;
    private int ticks;

    private static final class Shown {
        final Session session;
        final World world;
        final int x;
        final int y;
        final int z;
        final double feetY;
        int until;
        double lastX;
        double lastZ;

        Shown(Session session, Location at, BaitCell cell, int until) {
            this.session = session;
            this.world = at.getWorld();
            this.x = cell.x();
            this.y = cell.y();
            this.z = cell.z();
            this.until = until;
            this.feetY = at.getY();
            this.lastX = at.getX();
            this.lastZ = at.getZ();
        }
    }

    private static final class Test {
        final CommandSender staff;
        final int until;

        Test(CommandSender staff, int until) {
            this.staff = staff;
            this.until = until;
        }
    }

    MineBaitService(JavaPlugin plugin, SessionRegistry sessions, CheckService checks) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
        this.engine = sessions.engine();
    }

    void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, this::tick), 1L, 1L);
    }

    /** Takes every bait back: the clients stay when the plugin goes. */
    void stop() {
        if (task != null) {
            task.cancel();
        }
        for (Shown bait : shown.values()) {
            remove(bait, ConnectionEvents.BAIT_VOID);
        }
        shown.clear();
    }

    private void tick() {
        ticks++;
        if (!shown.isEmpty()) {
            for (Iterator<Map.Entry<UUID, Shown>> it = shown.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<UUID, Shown> entry = it.next();
                if (over(Bukkit.getPlayer(entry.getKey()), entry.getValue())) {
                    it.remove();
                }
            }
        }
        if (ticks % SEARCH_TICKS != 0) {
            return;
        }
        if (checks.watch().on()) {
            tests.forEach((id, test) -> {
                Player player = Bukkit.getPlayer(id);
                tell(test.staff, player == null ? "a player" : player.getName(), WatchCommand.NO_PROBES);
            });
            tests.clear();
            return;
        }
        boolean on = checks.rules().config().get(CheckType.AUTOMINE_A).enabled;
        if (on || !tests.isEmpty()) {
            long now = System.nanoTime();
            for (Player player : Bukkit.getOnlinePlayers()) {
                search(player, now, on);
            }
        }
        if (!tests.isEmpty()) {
            tests.entrySet().removeIf(e -> expired(e.getKey(), e.getValue()));
        }
        next.values().removeIf(due -> due <= ticks);
    }

    /** True once the bait is taken back. */
    private boolean over(Player player, Shown bait) {
        if (player == null || sessions.get(player.getUniqueId()) != bait.session) {
            return true;
        }
        Location at = player.getLocation();
        double dx = at.getX() - bait.lastX;
        double dz = at.getZ() - bait.lastZ;
        bait.lastX = at.getX();
        bait.lastZ = at.getZ();
        if (at.getWorld() != bait.world) {
            // Its client has dropped that world, bait and all.
            run(bait, () -> record(bait, ConnectionEvents.BAIT_VOID, 0));
            return true;
        }
        if (cell.turnedTo(at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch(), bait.x, bait.y, bait.z)) {
            bait.until = Math.min(bait.until, ticks + TURNED_TICKS);
        }
        boolean teleported = dx * dx + dz * dz > TELEPORTED * TELEPORTED;
        if (!teleported && !checks.watch().on() && ticks < bait.until && at.getY() - bait.feetY <= RISEN
                && engine.air(bait.world, bait.x, bait.y, bait.z) >= 0) {
            return false;
        }
        remove(bait, teleported ? ConnectionEvents.BAIT_VOID : ConnectionEvents.BAIT_GONE);
        return true;
    }

    private void remove(Shown bait, int action) {
        // Something was built there: the server has sent that block itself.
        int air = engine.air(bait.world, bait.x, bait.y, bait.z);
        run(bait, () -> {
            if (air >= 0) {
                bait.session.packets.send(bait.x, bait.y, bait.z, air);
            }
            record(bait, air >= 0 ? action : ConnectionEvents.BAIT_VOID, 0);
        });
    }

    private static void run(Shown bait, Runnable packets) {
        User user = bait.session.user();
        if (user != null) {
            ChannelHelper.runInEventLoop(user.getChannel(), packets);
        }
    }

    /** Network thread, right after the block change: the transaction tells when the client has handled it. */
    private static void record(Shown bait, int action, int state) {
        bait.session.sink().serverBlockBait(System.nanoTime(), action, bait.x, bait.y, bait.z, state);
        bait.session.packets.sendTransaction();
    }

    private void search(Player player, long now, boolean on) {
        UUID id = player.getUniqueId();
        Test test = tests.get(id);
        if (shown.containsKey(id) || test == null && (!on || next.containsKey(id))) {
            return;
        }
        Session session = sessions.get(id);
        AutoMineChecks mine = session == null ? null : session.check(AutoMineChecks.class);
        if (mine == null || session.user() == null || !session.followsBlocks() || !mine.mining(now)
                || !canTake(player)) {
            return;
        }
        int state = engine.baitState(mine.lastBlock());
        if (state < 0) {
            return;
        }
        Location at = player.getLocation();
        World world = at.getWorld();
        if (!cell.find(at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch(), (x, y, z) -> engine.air(world, x, y, z) >= 0)
                || session.blockSync().ghost(cell.x(), cell.y(), cell.z())
                || cell.distance() > NEAR && ThreadLocalRandom.current().nextInt(PATIENCE) != 0) {
            return;
        }
        tests.remove(id);
        next.put(id, ticks + 20 * ThreadLocalRandom.current().nextInt(MIN_SECONDS, MAX_SECONDS + 1));
        show(player, session, mine, state, at, test);
    }

    private void show(Player player, Session session, AutoMineChecks mine, int state, Location at, Test test) {
        Shown bait = new Shown(session, at, cell, ticks + SHOWN_TICKS);
        shown.put(player.getUniqueId(), bait);
        String name = player.getName();
        IntConsumer report = test == null ? null : result -> onMain(() -> tell(test.staff, name, text(result)));
        run(bait, () -> {
            mine.reportBait(report);
            session.packets.send(bait.x, bait.y, bait.z, state);
            record(bait, test == null ? ConnectionEvents.BAIT_SHOWN : ConnectionEvents.BAIT_TEST, state);
        });
    }

    /** On the ground, digging as survival players do: someone who flies could meet the bait. */
    private static boolean canTake(Player player) {
        GameMode mode = player.getGameMode();
        return (mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE) && !player.isDead() && !player.isFlying()
                && !player.isInsideVehicle() && player.isOnGround() && !player.hasPermission(Permissions.BYPASS)
                && player.getEyeHeight() > LOW_EYE && player.getEyeHeight() < HIGH_EYE;
    }

    /** Network thread: a dig at the block this client alone is shown, where the server has air to break. */
    static boolean baited(Session session, Vector3i at) {
        AutoMineChecks mine = session.check(AutoMineChecks.class);
        return mine != null && mine.baited(at.getX(), at.getY(), at.getZ());
    }

    // ---- tests by staff ---------------------------------------------------------------------------------------------

    /**
     * Main thread: {@code /ac probe <player> automine}. One bait as soon as the player digs in the open, also with
     * AutoMineA off. Returns null when it waits for that (the result follows), else why not.
     */
    String force(Player target, Session session, CommandSender staff) {
        if (checks.watch().on()) {
            return WatchCommand.NO_PROBES;
        }
        if (session.check(AutoMineChecks.class) == null || !session.followsBlocks()) {
            return "AutoMine does not judge this client";
        }
        tests.put(target.getUniqueId(), new Test(staff, ticks + 20 * WAIT_SECONDS));
        return null;
    }

    private boolean expired(UUID id, Test test) {
        Player player = Bukkit.getPlayer(id);
        if (player != null && ticks < test.until) {
            return false;
        }
        tell(test.staff, player == null ? "a player" : player.getName(), player == null ? "logged out before the bait came"
                : "no bait sent: the player must dig block after block on the ground, with open air above and behind it");
        return true;
    }

    private static String text(int result) {
        return result == BlockBait.TAKEN ? ChatColor.RED + "TAKEN: dug a block that only a bot can find"
                : result == BlockBait.LEFT_ALONE ? "not taken (a bot may dig nearer blocks first; try again)"
                : "void: the player stopped digging, was teleported or something was built there; try again";
    }

    private void onMain(Runnable run) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, run);
        }
    }

    private static void tell(CommandSender staff, String name, String result) {
        staff.sendMessage(ChatTheme.PREFIX + "AutoMine bait on " + name + ": " + result);
    }
}
