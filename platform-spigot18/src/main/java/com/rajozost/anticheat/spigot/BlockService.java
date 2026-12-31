package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.PoseClicks;
import com.rajozost.anticheat.core.check.interact.BlockClickChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.vehicle.VehicleChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.perf.ParallelDrain;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.sight.Stance;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.tracking.ClientSight;
import com.rajozost.anticheat.core.tracking.ClientWorld;
import com.rajozost.anticheat.core.version.SwimPose;
import com.rajozost.anticheat.spigot.engine.PacketBlocks;
import com.rajozost.anticheat.spigot.engine.WorldBlocks;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * Modern servers: the checks that need the world. Once per tick, before the server changes any block, each session's
 * {@code ClientBlocks} is told what the world holds by now and its checks judge the ticks that arrived since. Sessions
 * are shared out over the drain lanes while the main thread waits.
 *
 * <p>The world is ahead of what the network threads have told {@code ClientBlocks}: a block that the main thread sent is
 * a task of the connection's event loop until that has run. So at the end of each server tick every event loop gets a
 * {@link Line} to cross behind all that was sent, and a session is read only once its loop is past it; from then until
 * the drain the server only collects changes and sends none. Otherwise its ticks wait for the next drain.
 */
final class BlockService implements Listener {

    private static final String TICK_END = "com.destroystokyo.paper.event.server.ServerTickEndEvent";

    /** A task of one event loop, drawn behind what the main thread has sent by the end of a tick. */
    static final class Line implements Runnable {

        private final Executor loop;
        /** Drawn on the main thread, crossed on the event loop. */
        private int drawn;
        private volatile int crossed;

        Line(Executor loop) {
            this.loop = loop;
        }

        void draw() {
            drawn++;
            loop.execute(this);
        }

        @Override
        public void run() {
            crossed++;
        }

        boolean isCrossed() {
            return crossed == drawn;
        }
    }

    private final class Lane {
        final WorldBlocks world = blocks.reader();
        final ClientWorld client = new ClientWorld(blocks.table(), world);
        final ClientSight sight = new ClientSight(client, shapes);
        /** Of a whole {@link Stance} only: no block click asks here. */
        final PoseClicks.World poses = new PoseClicks.World() {
            @Override
            public int lowestPose(double x, double y, double z, boolean maySwim, double slack, long ackedSequence) {
                return SwimPose.LYING;
            }

            @Override
            public int lowestPose(Stance s) {
                return sight.lowestPose(s);
            }
        };
    }

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final PlayerObstacles obstacles;
    private final Setbacks setbacks;
    private final PacketBlocks blocks;
    /** {@link ClientSight#shapes}. */
    private final short[] shapes;
    private final List<Line> lines = new ArrayList<>();
    private final ParallelDrain.Job job = this::drain;
    private ParallelDrain pool;
    private Lane[] lanes;
    // This tick's sessions, for the lanes.
    private Session[] tickSessions = new Session[64];
    private Player[] tickPlayers = new Player[64];
    /** When this tick's drain began. */
    private long now;
    private final int[] again = new int[3 * ClientBlocks.AGAIN];
    /** For the digs, between two drains. */
    private final WorldBlocks dug;

    BlockService(JavaPlugin plugin, SessionRegistry sessions, PlayerObstacles obstacles, Setbacks setbacks) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.obstacles = obstacles;
        this.setbacks = setbacks;
        this.blocks = sessions.engine().blocks();
        this.shapes = ClientSight.shapes(blocks.table());
        this.dug = blocks.reader();
    }

    void start(MainTick main) {
        // Paper's: nothing is sent behind its end.
        on(TICK_END, e -> drawLines());
        on(PlayerInteractEvent.class, e -> hit((PlayerInteractEvent) e));
        plugin.getServer().getPluginManager().registerEvents(new ObstacleListener(obstacles), plugin);
        plugin.getServer().getPluginManager().registerEvents(new PlacementListener(sessions), plugin);
        pool = main.pool();
        lanes = new Lane[pool.lanes()];
        for (int i = 0; i < lanes.length; i++) {
            lanes[i] = new Lane();
        }
        main.add(Perf.Part.DRAINS, this::drainAll);
    }

    private void on(String event, Consumer<Event> handler) {
        try {
            on(Class.forName(event).asSubclass(Event.class), handler);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("this server has no " + event, e);
        }
    }

    private void on(Class<? extends Event> event, Consumer<Event> handler) {
        plugin.getServer().getPluginManager().registerEvent(event, this, EventPriority.LOWEST,
                (l, e) -> handler.accept(e), plugin);
    }

    /** The server handles a dig: the player stands and holds what its client did when it began. */
    private void hit(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        Session session = block == null || event.getAction() != Action.LEFT_CLICK_BLOCK ? null
                : sessions.get(event.getPlayer().getUniqueId());
        if (session == null || session.blocks() == null) {
            return;
        }
        dug.begin();
        dug.enter(event.getPlayer(), session.blocks().shown());
        if (dug.breaks(block.getX(), block.getY(), block.getZ())) {
            session.blocks().client().broken(block.getX(), block.getY(), block.getZ());
        }
    }

    private void drawLines() {
        for (Session session : sessions.all()) {
            BlockFeed feed = session.blocks();
            Player player = feed == null ? null : player(session);
            if (player == null) {
                continue;
            }
            Executor loop = session.packets.eventLoop();
            if (feed.line == null && loop != null) {
                feed.line = line(loop);
            }
            feed.lineWorld = blocks.holdsBack(player) ? null : player.getWorld();
        }
        for (Line line : lines) {
            line.draw();
        }
    }

    private Line line(Executor loop) {
        for (Line line : lines) {
            if (line.loop == loop) {
                return line;
            }
        }
        Line line = new Line(loop);
        lines.add(line);
        return line;
    }

    private Player player(Session session) {
        UUID who = session.user().getUUID();
        return who == null ? null : plugin.getServer().getPlayer(who);
    }

    private void drainAll() {
        long scan = System.nanoTime();
        obstacles.scan(plugin.getServer().getOnlinePlayers(), scan);
        int n = 0;
        for (Session session : sessions.all()) {
            Player player = session.blocks() == null ? null : player(session);
            if (player == null) {
                continue;
            }
            if (n == tickSessions.length) {
                tickSessions = Arrays.copyOf(tickSessions, n * 2);
                tickPlayers = Arrays.copyOf(tickPlayers, n * 2);
            }
            obstacles.scanAround(session, player, scan);
            // As in WallService: while the ticks before its answer are not judged, a setback is still on its way.
            session.setback.onItsWayAtDrain = session.setback.flight.inFlight()
                    || session.setback.onItsWayAtDrain && !session.blocks().whole;
            tickSessions[n] = session;
            tickPlayers[n++] = player;
        }
        for (Lane lane : lanes) {
            lane.world.begin();
        }
        now = System.nanoTime();
        try {
            pool.run(job, n);
            for (int i = 0; i < n; i++) {
                for (int k = tickSessions[i].blocks().client().takeAgain(again) - 1; k >= 0; k--) {
                    blocks.sendAgain(tickPlayers[i], again[3 * k], again[3 * k + 1], again[3 * k + 2]);
                }
                if (tickSessions[i].drained.prediction != null) {
                    setbacks.guard(tickSessions[i], tickPlayers[i], now);
                }
            }
        } finally {
            Arrays.fill(tickSessions, 0, n, null);
            Arrays.fill(tickPlayers, 0, n, null);
        }
    }

    /** One session's part of the tick, on any lane: it reads the world and writes nothing but its session's checks. */
    private void drain(int laneIndex, int i) {
        Lane lane = lanes[laneIndex];
        Session session = tickSessions[i];
        Player player = tickPlayers[i];
        BlockFeed feed = session.blocks();
        boolean whole = feed.line != null && feed.line.isCrossed() && feed.lineWorld == player.getWorld();
        feed.whole = whole;
        lane.world.enter(player, feed.shown());
        PredictionChecks prediction = session.drained.prediction;
        VehicleChecks vehicle = session.drained.vehicle;
        BlockClickChecks clicks = session.drained.clicks;
        PhaseChecks phase = session.drained.phase;
        feed.client().settle(lane.world, session.context().latency().ackedSequence(), whole,
                Math.min(phase == null ? Long.MAX_VALUE : phase.answeredBefore(now),
                        Math.min(prediction == null ? Long.MAX_VALUE : prediction.answeredBefore(),
                                clicks == null ? Long.MAX_VALUE : clicks.answeredBefore())));
        if (!whole) {
            return;
        }
        lane.client.of(feed.client(), session.protocol(), session.context().border(), lane.world);
        if (phase != null && phase.hasQueued()) {
            phase.drain(lane.client, lane.client, false);
        }
        if (prediction != null && prediction.hasQueued()) {
            prediction.drain(lane.client, now);
        }
        if (vehicle != null && vehicle.hasQueued()) {
            vehicle.drain(lane.client);
        }
        if (clicks != null && clicks.hasQueued()) {
            clicks.drain(lane.client);
        }
        WallChecks walls = session.drained.walls;
        if (walls != null && walls.hasQueued()) {
            walls.drainExact(lane.sight);
        }
        EntityWallChecks players = session.drained.entityWalls;
        if (players != null && players.hasQueued()) {
            players.drain(lane.poses);
        }
        CombatChecks combat = session.modernCombat();
        if (combat != null && combat.hasQueued()) {
            combat.drain(lane.sight);
        }
    }
}
