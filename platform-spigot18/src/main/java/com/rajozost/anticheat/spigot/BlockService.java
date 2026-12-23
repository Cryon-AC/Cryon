package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.perf.ParallelDrain;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.tracking.ClientSight;
import com.rajozost.anticheat.core.tracking.ClientWorld;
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

    private static final String TICK_START = "com.destroystokyo.paper.event.server.ServerTickStartEvent";
    private static final String TICK_END = "com.destroystokyo.paper.event.server.ServerTickEndEvent";
    /** From a packet's time ({@code nanos}, as Cryon reads it) until it lies in the server's own queue. */
    private static final long QUEUE_NANOS = 1_000_000L;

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
    }

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final PacketBlocks blocks;
    /** {@link ClientSight#shapes}. */
    private final short[] shapes;
    private final List<Line> lines = new ArrayList<>();
    private final ParallelDrain.Job job = this::drain;
    private ParallelDrain pool;
    private Lane[] lanes;
    /** When this tick's drain began. */
    private long now;
    /** The server has handled what arrived before this. */
    private long handled;
    // This tick's sessions, for the lanes.
    private Session[] tickSessions = new Session[64];
    private Player[] tickPlayers = new Player[64];
    private final int[] again = new int[3 * ClientBlocks.AGAIN];
    /** For the digs, between two drains. */
    private final WorldBlocks dug;

    BlockService(JavaPlugin plugin, SessionRegistry sessions) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.blocks = sessions.engine().blocks();
        this.shapes = ClientSight.shapes(blocks.table());
        this.dug = blocks.reader();
        this.handled = System.nanoTime();
    }

    void start(MainTick main) {
        // Paper's: the packets that came before a tick are handled right before it, and nothing is sent behind its end.
        on(TICK_START, e -> handled = System.nanoTime() - QUEUE_NANOS);
        on(TICK_END, e -> drawLines());
        on(PlayerInteractEvent.class, e -> hit((PlayerInteractEvent) e));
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
        dug.enter(event.getPlayer());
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
            Executor loop = session.eventLoop();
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
            tickSessions[n] = session;
            tickPlayers[n++] = player;
        }
        now = System.nanoTime();
        for (Lane lane : lanes) {
            lane.world.begin();
        }
        try {
            pool.run(job, n);
            for (int i = 0; i < n; i++) {
                for (int k = tickSessions[i].blocks().client().takeAgain(again) - 1; k >= 0; k--) {
                    blocks.sendAgain(tickPlayers[i], again[3 * k], again[3 * k + 1], again[3 * k + 2]);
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
        lane.world.enter(player);
        PredictionChecks prediction = session.check(PredictionChecks.class);
        feed.client().settle(lane.world, session.context().latency().ackedSequence(), handled, whole,
                prediction == null ? Long.MAX_VALUE : prediction.answeredBefore());
        if (!whole) {
            return;
        }
        lane.client.of(feed.client(), session.protocol(), session.context().border(), lane.world);
        PhaseChecks phase = session.check(PhaseChecks.class);
        if (phase != null && phase.hasQueued()) {
            phase.drain(lane.client, lane.client, false);
        }
        if (prediction != null && prediction.hasQueued()) {
            prediction.drain(lane.client, now);
        }
        WallChecks wall = session.check(WallChecks.class);
        if (wall != null && wall.hasQueued()) {
            wall.drainExact(lane.sight);
        }
        CombatChecks combat = session.check(CombatChecks.class);
        if (combat != null && combat.hasQueuedForBlocks()) {
            combat.drainBlocks(lane.sight);
        }
    }
}
