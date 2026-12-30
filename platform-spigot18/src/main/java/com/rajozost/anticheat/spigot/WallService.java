package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.HitGate;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.perf.ParallelDrain;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.sight.RayShapes;
import com.rajozost.anticheat.core.version.Protocols;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The main-thread half of the checks that need the world: every tick it hands what each session's checks caught on the
 * network thread to them with a view of the player's world, on {@link ParallelDrain}'s lanes, then the
 * {@link Setbacks}. A mark queued on the player's network thread tells when the block packets written so far have been
 * recorded. What packets cannot tell yet comes from {@link BlockChangeListener} and {@link PlacementListener}.
 */
final class WallService implements Listener {

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final PlayerObstacles obstacles;
    private final RecentChanges recent = new RecentChanges();
    private final PistonCells pistonCells = new PistonCells();
    private final BlockChangeListener blockChanges;
    private final PlacementListener placements;
    private final ObstacleListener marks;
    private final Setbacks setbacks;
    private final BukkitBlockView view = new BukkitBlockView(recent);
    /** When each player was last outside the world border (shared by every lane's {@link BukkitPredictionWorld}). */
    private final Map<UUID, Long> outsideBorder = new ConcurrentHashMap<>();
    /** Per lane of {@link #pool}: the views one thread's drains use; lane 0 is the main thread's (and {@link #view}). */
    private final Lane[] lanes;
    private final ParallelDrain pool;
    // One tick's sessions and their online players (null if offline), for the parallel drains; cleared after.
    private final FailureLog failures;
    private Session[] tickSessions = new Session[64];
    private Player[] tickPlayers = new Player[64];
    private long tickNow;
    private ConcurrentHashMap<Class<?>, LongAdder[]> tickPerf;
    private final ParallelDrain.Job drainJob = this::drainItem;
    private final WorldStates worldStates = new WorldStates();
    /** The worlds {@link #recent} was told the unsent blocks of, in this tick. */
    private World[] unsentWorlds = new World[4];
    private int unsentCount;
    private final SentMarks sentMarks = new SentMarks();
    private final WorldCopies copies;
    /** Only with {@link BlocksShadow#ON}. */
    private final BlocksShadow shadow;
    private Runnable endOfTickEnd;
    private volatile int viaLinks = RayShapes.LINKS_NONE;
    /** Whether hits through walls are refused for a player ({@code mitigation.validate-hits}, {@link Punisher#stops}). */
    private final Predicate<Session> refusesHits;
    private final WatchOnly watch;
    /** The owner's mitigation per check: the Phase glitch guard follows PhaseC's. */
    private final Supplier<Punishments> punishments;
    /**
     * After leaving a bed the client stands where the server put it; positions from while it lay in bed (a box that
     * may reach into the ceiling) are not judged by Phase for this long.
     */
    private static final long BED_GRACE_NANOS = 2_000_000_000L;

    WallService(JavaPlugin plugin, SessionRegistry sessions, PlayerObstacles obstacles, Predicate<Session> refusesHits,
                Supplier<SetbackRules> setbackRules, Supplier<Punishments> punishments, ParallelDrain pool,
                FailureLog failures, PistonMoveLog pistonMoves, WorldCopies copies, WatchOnly watch) {
        this.shadow = BlocksShadow.ON ? new BlocksShadow(plugin.getLogger()) : null;
        this.copies = copies;
        this.plugin = plugin;
        this.setbacks = new Setbacks(plugin, setbackRules, watch);
        this.watch = watch;
        this.punishments = punishments;
        this.blockChanges = new BlockChangeListener(sessions, recent, pistonCells, pistonMoves);
        this.placements = new PlacementListener(sessions);
        this.marks = new ObstacleListener(obstacles);
        this.failures = failures;
        this.sessions = sessions;
        this.obstacles = obstacles;
        this.refusesHits = refusesHits;
        this.pool = pool;
        this.lanes = new Lane[pool.lanes()];
        lanes[0] = new Lane(view, new BukkitMotionView(recent),
                new BukkitPredictionWorld(recent, pistonCells, outsideBorder));
        for (int i = 1; i < lanes.length; i++) {
            lanes[i] = new Lane(new BukkitBlockView(recent), new BukkitMotionView(recent),
                    new BukkitPredictionWorld(recent, pistonCells, outsideBorder));
        }
    }

    /** What this server's ViaVersion joins for 1.13+ clients ({@link RayShapes#LINKS_ALL}), set before any drain. */
    void viaLinks(int links) {
        viaLinks = links;
    }

    /** {@link #viaLinks} for a client this server's ViaVersion translates; behind a proxy's, its settings are unknown. */
    private int links(Session session) {
        return session.viaHere() ? viaLinks : RayShapes.LINKS_NONE;
    }

    /** Lanes besides the main thread that drain in parallel (0: all on the main thread). */
    int drainThreads() {
        return lanes.length - 1;
    }

    /** One thread's views for the drains (each reads the world only while the main thread waits for the run). */
    private static final class Lane {
        final BukkitBlockView view;
        final BukkitMotionView motionView;
        final BukkitPredictionWorld predictionWorld;

        Lane(BukkitBlockView view, BukkitMotionView motionView, BukkitPredictionWorld predictionWorld) {
            this.view = view;
            this.motionView = motionView;
            this.predictionWorld = predictionWorld;
        }
    }

    /**
     * Server-side hit validation's wall rule ({@code mitigation.validate-hits}): a hit through full blocks is refused
     * as the server applies it, before any other plugin sees the damage (no damage, no knockback, no sprint reset).
     * A 1.9+ client is judged with its release's eye and look; an attack still waiting for its flying packet refuses
     * nothing.
     * Runs once per damaging hit: the cost of one WallA/WallC proof per attack in the window, on the main thread.
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        if (event.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK || !(event.getDamager() instanceof Player)
                || !(event.getEntity() instanceof Player)) {
            return;
        }
        Player attacker = (Player) event.getDamager();
        Session session = sessions.get(attacker.getUniqueId());
        WallChecks checks = session == null ? null : session.drained.walls;
        if (checks == null || !refusesHits.test(session)) {
            return;
        }
        long now = System.nanoTime();
        // The hit may be newer than what the last drain took over of the client's own blocks.
        view.use(attacker.getWorld(), session.blockSync(), null, session.protocol(), links(session), now);
        int verdict;
        try {
            verdict = checks.refuseHit(event.getEntity().getEntityId(), view, now, session.serverNewWorldNanos());
            if (verdict != HitGate.ALLOW) {
                // Not behind a wall that was set since the last drain and that the attacker's client has not been sent.
                sessions.engine().unsentBlocks(attacker.getWorld(), recent);
                verdict = checks.refuseHit(event.getEntity().getEntityId(), view, now, session.serverNewWorldNanos());
            }
        } finally {
            long spent = System.nanoTime() - now;
            Perf.recordMain(Perf.Part.HITS, spent);
            ConcurrentHashMap<Class<?>, LongAdder[]> perf = Perf.detail();
            if (perf != null) {
                Perf.detail(perf, WallChecks.class, spent);
            }
        }
        if (verdict != HitGate.ALLOW) {
            if (watch.allows(WatchOnly.Act.HIT, session)) {
                event.setCancelled(true);
            }
            session.hitHold().countWall(verdict == HitGate.AIM);
        }
    }

    void start(MainTick main) {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getPluginManager().registerEvents(blockChanges, plugin);
        plugin.getServer().getPluginManager().registerEvents(placements, plugin);
        plugin.getServer().getPluginManager().registerEvents(marks, plugin);
        main.add(Perf.Part.DRAINS, this::drainAll);
        Runnable timed = MainTick.timed(Perf.Part.DRAINS, sentMarks::tickEnd);
        endOfTickEnd = sessions.engine().atTickEnd(() -> {
            try {
                timed.run();
            } catch (Throwable t) {
                failures.failed("End of the tick", t);
            }
        });
    }

    void stop() {
        if (endOfTickEnd != null) {
            endOfTickEnd.run();
            endOfTickEnd = null;
        }
        HandlerList.unregisterAll(this);
        HandlerList.unregisterAll(blockChanges);
        HandlerList.unregisterAll(placements);
        HandlerList.unregisterAll(marks);
    }

    /** Main tick: every session's drains, in parallel on the lanes, then the setbacks on the main thread. */
    private void drainAll() {
        long now = System.nanoTime();
        ConcurrentHashMap<Class<?>, LongAdder[]> perf = Perf.detail();
        recent.prune(now);
        recent.clearUnsent();
        pistonCells.prune(now);
        obstacles.scan(plugin.getServer().getOnlinePlayers(), now);
        int n = 0;
        for (Session session : sessions.all()) {
            Player online;
            try {
                online = prepare(session, now);
            } catch (Throwable t) {
                // One session's broken state must not stop every other session's drains.
                failures.failed("Drain setup", t);
                continue;
            }
            if (n == tickSessions.length) {
                tickSessions = Arrays.copyOf(tickSessions, n * 2);
                tickPlayers = Arrays.copyOf(tickPlayers, n * 2);
            }
            tickSessions[n] = session;
            tickPlayers[n] = online;
            n++;
        }
        Arrays.fill(unsentWorlds, 0, unsentCount, null);
        unsentCount = 0;
        prepareBlocks(n);
        // The drains read the world and their own session only: in parallel while this thread waits (and helps).
        tickNow = now;
        tickPerf = perf;
        try {
            pool.run(drainJob, n);
        } finally {
            for (int i = 0; i < n; i++) {
                Session session = tickSessions[i];
                Player online = tickPlayers[i];
                tickSessions[i] = null;
                tickPlayers[i] = null;
                if (online != null && session.ownWorld() != null) {
                    session.ownWorld().answer(session.packets, now);
                }
                if (online != null && session.drained.prediction != null) {
                    try {
                        // After the drains: this tick's movement failures are known before the safe position may
                        // move on.
                        setbacks.guard(session, online, now);
                    } catch (Throwable t) {
                        failures.failed("Safe position", t);
                    }
                }
            }
        }
    }

    /** The copies of the worlds as the last tick sent them, for the first {@code n} of {@link #tickSessions}. */
    private void prepareBlocks(int n) {
        long start = System.nanoTime();
        boolean all = false;
        for (int i = 0; i < n; i++) {
            OwnBlocks own = tickPlayers[i] == null ? null : tickSessions[i].ownWorld();
            if (own != null) {
                SentMarks.Marks marks = tickSessions[i].sentMarks;
                // Asked first: what is written between the two is noted too late for this tick.
                boolean behind = marks == null || SentMarks.behind(marks);
                all |= !own.take() || behind;
            }
        }
        copies.harvest(all);
        for (int i = 0; i < n; i++) {
            OwnBlocks own = tickPlayers[i] == null ? null : tickSessions[i].ownWorld();
            if (own != null) {
                own.prepare(copies, tickPlayers[i]);
            }
        }
        if (shadow != null) {
            shadow.tick(System.nanoTime() - start);
        }
    }

    /** Once per tick and world ({@link #unsentWorlds}). */
    private void readUnsent(World world) {
        for (int i = 0; i < unsentCount; i++) {
            if (unsentWorlds[i] == world) {
                return;
            }
        }
        if (unsentCount == unsentWorlds.length) {
            unsentWorlds = Arrays.copyOf(unsentWorlds, unsentCount * 2);
        }
        unsentWorlds[unsentCount++] = world;
        sessions.engine().unsentBlocks(world, recent);
    }

    /** Main thread, before the drains: what one session needs from the world this tick; its online player or null. */
    private Player prepare(Session session, long now) {
        // Before the drains read this tick's ticks: a setback processed by now had its answer among them.
        // A tick whose drain has to wait leaves that answer among them, so the setback still counts as on its way.
        session.setback.onItsWayAtDrain = session.setback.flight.inFlight()
                || session.setback.onItsWayAtDrain && SentMarks.behind(session.sentMarks);
        UUID who = session.user().getUUID();
        Player online = who == null ? null : plugin.getServer().getPlayer(who);
        if (online != null) {
            // Before anything reads the blocks: blocks sent that the world does not hold become ghosts.
            worldStates.world = online.getWorld();
            readUnsent(worldStates.world);
            if (session.sentMarks == null) {
                session.sentMarks = sentMarks.of(session.packets.eventLoop());
            }
            session.blockSync().reconcile(worldStates);
            ScaffoldChecks scaffold = session.drained.scaffold;
            NukerChecks nuker = session.drained.nuker;
            if ((scaffold != null || nuker != null) && session.blockSync().hasClickTargets()) {
                clickDrain.use(session, online, scaffold, nuker, now);
                session.blockSync().drainClickTargets(worldStates, clickDrain, clickDrain);
                clickDrain.use(null, null, null, null, 0L); // or a player who left stays in memory until the next click
            }
        }
        if (online != null && (online.getAllowFlight() || online.isFlying())) {
            // The client keeps flying until it has processed the abilities change: see BukkitMotionView.
            session.markFlight(now);
        }
        if (session.drained.entityWalls != null && online != null) {
            obstacles.scanAround(session, online, now);
        }
        if (online != null && online.isSleeping() && session.drained.phase != null) {
            session.markBed(now);
        }
        return online;
    }

    private void drainItem(int lane, int i) {
        drainSession(lanes[lane], tickSessions[i], tickPlayers[i]);
    }

    /** One session's drains of this tick ({@link #pool}, any lane): no Bukkit writes, no state shared between sessions. */
    private void drainSession(Lane lane, Session session, Player online) {
        long now = tickNow;
        ConcurrentHashMap<Class<?>, LongAdder[]> perf = tickPerf;
        // Block packets of the last tick not recorded yet: the ticks wait for the next drain. Phase and Wall fail nothing
        // before a mark of their own has run.
        boolean known = online != null && !SentMarks.behind(session.sentMarks);
        OwnBlocks own = session.ownWorld();
        if (own != null && online != null) {
            own.drain(session.context().latency().ackedSequence(), now);
        }
        if (known) {
            drainMotion(lane, session, online, now, perf);
        }
        // Phase first: PredictionA leaves a move Phase failed to it.
        drainPhase(lane, session, online, now, perf);
        if (known) {
            drainPrediction(lane, session, online, now, perf);
        }
        drainWalls(lane, session, online, now, perf);
    }

    /** The checks that only ask what is around the player: water, a low ceiling. */
    private void drainMotion(Lane lane, Session session, Player online, long now,
                             ConcurrentHashMap<Class<?>, LongAdder[]> perf) {
        CombatChecks modernCombat = session.modernCombat();
        if (modernCombat != null && modernCombat.hasQueued()) {
            // 1.13+ hits only a swimming client's eye explains: was there water?
            long p0 = perf == null ? 0L : System.nanoTime();
            lane.motionView.use(online, session.blockSync(), now, session.flightNanos());
            modernCombat.drain(lane.motionView);
            if (perf != null) {
                Perf.detail(perf, CombatChecks.class, System.nanoTime() - p0);
            }
        }
        ScaffoldChecks scaffold = session.drained.scaffold;
        if (scaffold != null && scaffold.hasQueued()) {
            // The same for its block clicks.
            long p0 = perf == null ? 0L : System.nanoTime();
            lane.motionView.use(online, session.blockSync(), now, session.flightNanos());
            scaffold.drain(lane.motionView);
            if (perf != null) {
                Perf.detail(perf, ScaffoldChecks.class, System.nanoTime() - p0);
            }
        }
        EntityWallChecks entityWalls = session.drained.entityWalls;
        if (entityWalls != null && entityWalls.hasQueued()) {
            // And for its attacks that a lower eye sees past another player.
            long p0 = perf == null ? 0L : System.nanoTime();
            lane.motionView.use(online, session.blockSync(), now, session.flightNanos());
            entityWalls.drain(lane.motionView::lowestPose);
            if (perf != null) {
                Perf.detail(perf, EntityWallChecks.class, System.nanoTime() - p0);
            }
        }
    }

    private void drainPhase(Lane lane, Session session, Player online, long now,
                            ConcurrentHashMap<Class<?>, LongAdder[]> perf) {
        PhaseChecks phase = session.drained.phase;
        if (phase != null && phase.hasQueued()) {
            long bed = session.bedNanos();
            boolean frozen = online == null || (bed != Long.MIN_VALUE && now - bed < BED_GRACE_NANOS);
            if (!frozen) {
                lane.view.use(online.getWorld(), session.blockSync(), session.ownWorld(), session.protocol(),
                        links(session), now);
                // PhaseC/D read every collision shape through PredictionA's world (set up again for PredictionA below).
                session.blockSync().legacyClient(session.context().legacyClient());
                session.blockSync().predicts(Protocols.putsBack(session.protocol()), session.versionMisjudged());
                lane.predictionWorld.use(online, session.protocol(), session.blockSync(), session.ownWorld(),
                        session.context().border(), now);
            }
            long p0 = perf == null ? 0L : System.nanoTime();
            // The glitch guard sets back (no alert) as PhaseC would, so it follows PhaseC's mitigation.
            boolean guard = !frozen && punishments.get().mitigate(CheckType.PHASE_C)
                    && !session.exemptions.covers(CheckType.PHASE_C);
            phase.drain(lane.view, frozen ? null : lane.predictionWorld, frozen, guard, session.phaseMarks);
            if (phase.waiting()) {
                // A failure counts on a later tick: until then the safe position stays on the near side.
                session.setback.markMoveFail(now);
            }
            if (guard) {
                if (phase.takeGlitchSeen()) {
                    // Hold the safe position on the near side until the server's answer decides.
                    session.setback.markMoveFail(now);
                }
            }
            if (perf != null) {
                Perf.detail(perf, PhaseChecks.class, System.nanoTime() - p0);
            }
        }
        if (phase != null && online != null && phase.glitchPending()) {
            // Decided on the server's world only (also while the player stands still and sends nothing new).
            lane.predictionWorld.use(online, session.protocol(), session.blockSync(), session.ownWorld(),
                    session.context().border(), now);
            if (phase.glitchConfirmed(lane.predictionWorld, now)) {
                session.setback.markMoveFail(now);
                session.setback.request(CheckType.PHASE_C);
            }
        }
    }

    private void drainPrediction(Lane lane, Session session, Player online, long now,
                                 ConcurrentHashMap<Class<?>, LongAdder[]> perf) {
        PredictionChecks prediction = session.drained.prediction;
        if (prediction != null && prediction.hasQueued()) {
            session.blockSync().legacyClient(session.context().legacyClient());
            session.blockSync().predicts(Protocols.putsBack(session.protocol()), session.versionMisjudged());
            lane.predictionWorld.use(online, session.protocol(), session.blockSync(), session.ownWorld(),
                    session.context().border(), now);
            long p0 = perf == null ? 0L : System.nanoTime();
            prediction.drain(lane.predictionWorld, now);
            if (perf != null) {
                Perf.detail(perf, PredictionChecks.class, System.nanoTime() - p0);
            }
        }
    }

    private void drainWalls(Lane lane, Session session, Player online, long now,
                            ConcurrentHashMap<Class<?>, LongAdder[]> perf) {
        WallChecks checks = session.drained.walls;
        InteractChecks interact = session.drained.interact;
        boolean walls = checks != null && checks.hasQueued();
        boolean uses = interact != null && interact.hasQueued();
        if (!walls && !uses) {
            return;
        }
        if (online == null) {
            if (walls) {
                checks.clear();
            }
            if (uses) {
                interact.clear();
            }
            return;
        }
        // One mark for both: it tells when every block packet written so far has been recorded.
        long mark = session.queueMark();
        long markDone = session.markDone();
        lane.view.use(online.getWorld(), session.blockSync(), session.ownWorld(), session.protocol(), links(session),
                now);
        long p0 = perf == null ? 0L : System.nanoTime();
        if (walls) {
            checks.drain(lane.view, now, session.serverNewWorldNanos(), mark, markDone);
        }
        if (uses) {
            interact.drain(lane.view, now, session.serverTeleportNanos(), mark, markDone);
        }
        if (perf != null) {
            Perf.detail(perf, WallChecks.class, System.nanoTime() - p0);
        }
    }

    /** ScaffoldF's, ScaffoldH's and NukerB's view of one session's clicks and digs, main thread; reused for every session. */
    private final ClickDrain clickDrain = new ClickDrain();

    private final class ClickDrain implements BlockSync.MainThreadChanges, BlockSync.ClickJudge {
        private Session session;
        private Player player;
        private ScaffoldChecks scaffold;
        private NukerChecks nuker;
        private long now;

        void use(Session session, Player player, ScaffoldChecks scaffold, NukerChecks nuker, long now) {
            this.session = session;
            this.player = player;
            this.scaffold = scaffold;
            this.nuker = nuker;
            this.now = now;
        }

        @Override
        public boolean changed(int x, int y, int z) {
            return recent.changedByOther(player.getWorld(), x, y, z, now, player.getUniqueId());
        }

        @Override
        public boolean unsent(int x, int y, int z) {
            return recent.unsentLately(x, y, z);
        }

        @Override
        public void clicked(int x, int y, int z, int state) {
            clicked(x, y, z, state, -1);
        }

        @Override
        public void clicked(int x, int y, int z, int state, int info) {
            if (scaffold != null) {
                scaffold.clickedBlock(session.context(), x, y, z, state, info);
            }
        }

        @Override
        public void ownClicked(int x, int y, int z, int state, int info) {
            if (scaffold != null) {
                scaffold.ownBlockClicked(session.context(), x, y, z, state, info);
            }
        }

        @Override
        public void dug(int x, int y, int z, int state, boolean finish) {
            if (nuker != null) {
                nuker.dugBlock(session.context(), x, y, z, state, finish);
            }
        }
    }

    /** {@link BlockSync.WorldStates} for one world, main thread; reused for every session. */
    private static final class WorldStates implements BlockSync.WorldStates {
        World world;

        @Override
        @SuppressWarnings("deprecation") // 1.8 sends id << 4 | data; Bukkit 1.8 still names blocks by both
        public int state(int x, int y, int z) {
            if (y < 0 || y > 255 || !world.isChunkLoaded(x >> 4, z >> 4)) {
                return -1;
            }
            Block block = world.getBlockAt(x, y, z);
            return block.getTypeId() << 4 | (block.getData() & 0xF);
        }
    }

}
