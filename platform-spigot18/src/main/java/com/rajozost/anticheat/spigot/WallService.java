package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.movement.PistonMove;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.perf.Perf;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import com.rajozost.anticheat.core.check.keepsprint.KeepSprintChecks;
import com.rajozost.anticheat.core.check.noslow.NoSlowChecks;
import com.rajozost.anticheat.core.check.sprint.SprintChecks;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.perf.ParallelDrain;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.check.wall.ClickEffects;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.wall.RayShapes;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.version.Protocols;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerBedLeaveEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import com.rajozost.anticheat.core.punish.SetbackGovernor;
import com.rajozost.anticheat.core.punish.SetbackRotation;
import com.rajozost.anticheat.core.util.Stamps;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;

/**
 * The main-thread half of WallA and InteractA (and the server facts WallB needs, see {@link PlayerObstacles}; and of VelocityA/B, see {@link #drainVelocity}): every tick it judges the attacks each session's {@link WallChecks} captured, with
 * a {@link BukkitBlockView} of the player's world, after queueing a mark on the player's network thread that tells
 * when the block packets written so far have been recorded. It also feeds that view what packets cannot tell yet:
 * block changes the server made in the last {@link BlockSync#WINDOW_NANOS} (their packets may not be written yet), and
 * the time of each player's last teleport, respawn, join or world change (chunks around the new position may still be
 * on their way to the client).
 */
final class WallService implements Listener {

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final PlayerObstacles obstacles;
    private final RecentChanges recent = new RecentChanges();
    private final PistonCells pistonCells = new PistonCells();
    private final PistonMoveLog pistonMoves;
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
    private volatile int viaLinks = RayShapes.LINKS_NONE;
    private final BooleanSupplier validateHits;
    private final Supplier<SetbackRules> setbackRules;
    /** The owner's mitigation per check: the Phase glitch guard follows PhaseC's. */
    private final Supplier<Punishments> punishments;
    /** Main thread scratch for {@link #guard}. */
    private final Location here = new Location(null, 0, 0, 0);
    /** Main thread: the target of a Blink setback (Bukkit copies it on teleport). */
    private final Location back = new Location(null, 0, 0, 0);
    /** A failed movement check holds the safe position this long (the client's ticks are judged a tick late). */
    private static final long SAFE_AFTER_FAIL_NANOS = 1_000_000_000L;
    /**
     * After leaving a bed the client stands where the server put it; positions from while it lay in bed (a box that
     * may reach into the ceiling) are not judged by Phase for this long.
     */
    private static final long BED_GRACE_NANOS = 2_000_000_000L;

    WallService(JavaPlugin plugin, SessionRegistry sessions, PlayerObstacles obstacles, BooleanSupplier validateHits,
                Supplier<SetbackRules> setbackRules, Supplier<Punishments> punishments, ParallelDrain pool,
                FailureLog failures, PistonMoveLog pistonMoves) {
        this.plugin = plugin;
        this.setbackRules = setbackRules;
        this.punishments = punishments;
        this.pistonMoves = pistonMoves;
        this.failures = failures;
        this.sessions = sessions;
        this.obstacles = obstacles;
        this.validateHits = validateHits;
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
     * Only for native 1.8.9 clients, whose attacks the network thread held until {@link WallChecks} had captured them.
     * Runs once per damaging hit: the cost of one WallA/WallC proof per attack in the window, on the main thread.
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        if (event.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK || !(event.getDamager() instanceof Player)
                || !(event.getEntity() instanceof Player) || !validateHits.getAsBoolean()) {
            return;
        }
        Player attacker = (Player) event.getDamager();
        Session session = sessions.get(attacker.getUniqueId());
        WallChecks checks = session == null ? null : session.check(WallChecks.class);
        if (checks == null || !session.fullChecks()) {
            return;
        }
        long now = System.nanoTime();
        view.use(attacker.getWorld(), session.blockSync(), session.protocol(), links(session), now);
        int verdict;
        try {
            verdict = checks.refuseHit(event.getEntity().getEntityId(), view, now, session.serverNewWorldNanos());
        } finally {
            long spent = System.nanoTime() - now;
            Perf.recordMain(Perf.Part.HITS, spent);
            ConcurrentHashMap<Class<?>, LongAdder[]> perf = Perf.detail();
            if (perf != null) {
                Perf.detail(perf, WallChecks.class, spent);
            }
        }
        if (verdict != WallChecks.GATE_ALLOW) {
            event.setCancelled(true);
            session.hitHold().countWall(verdict == WallChecks.GATE_AIM);
        }
    }

    void start(MainTick main) {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        main.add(Perf.Part.DRAINS, this::drainAll);
    }

    void stop() {
        HandlerList.unregisterAll(this);
    }

    /** Main tick: every session's drains, in parallel on the lanes, then the setbacks on the main thread. */
    private void drainAll() {
        long now = System.nanoTime();
        ConcurrentHashMap<Class<?>, LongAdder[]> perf = Perf.detail();
        recent.prune(now);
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
                tickSessions = java.util.Arrays.copyOf(tickSessions, n * 2);
                tickPlayers = java.util.Arrays.copyOf(tickPlayers, n * 2);
            }
            tickSessions[n] = session;
            tickPlayers[n] = online;
            n++;
        }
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
                if (online != null && session.check(PredictionChecks.class) != null) {
                    try {
                        // After the drains: this tick's movement failures are known before the safe position may
                        // move on.
                        guard(session, online, now);
                    } catch (Throwable t) {
                        failures.failed("Safe position", t);
                    }
                }
            }
        }
    }

    /** Main thread, before the drains: what one session needs from the world this tick; its online player or null. */
    private Player prepare(Session session, long now) {
        // Before the drains read this tick's ticks: a setback processed by now had its answer among them.
        session.setbackOnItsWayAtDrain = session.setbackFlight.inFlight();
        UUID who = session.user().getUUID();
        Player online = who == null ? null : plugin.getServer().getPlayer(who);
        if (online != null) {
            // Before anything reads the blocks: blocks sent that the world does not hold become ghosts.
            worldStates.world = online.getWorld();
            session.blockSync().reconcile(worldStates);
            ScaffoldChecks scaffold = session.check(ScaffoldChecks.class);
            NukerChecks nuker = session.check(NukerChecks.class);
            if ((scaffold != null || nuker != null) && session.blockSync().hasClickTargets()) {
                clickDrain.use(session, online, scaffold, nuker, now);
                session.blockSync().drainClickTargets(worldStates, clickDrain, clickDrain);
            }
        }
        if (online != null && (online.getAllowFlight() || online.isFlying())) {
            // The client keeps flying until it has processed the abilities change: see BukkitMotionView.
            session.markFlight(now);
        }
        if (session.check(EntityWallChecks.class) != null && online != null) {
            obstacles.scanAround(session, online, now);
        }
        if (online != null && online.isSleeping() && session.check(PhaseChecks.class) != null) {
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
        VelocityChecks velocity = session.check(VelocityChecks.class);
        KeepSprintChecks keepSprint = session.check(KeepSprintChecks.class);
        NoSlowChecks noSlow = session.check(NoSlowChecks.class);
        SprintChecks sprint = session.check(SprintChecks.class);
        if ((velocity != null && velocity.hasQueued()) || (keepSprint != null && keepSprint.hasQueued())
                || (noSlow != null && noSlow.hasQueued())
                || (sprint != null && sprint.hasQueued())) {
            drainMotion(lane.motionView, session, online, velocity, keepSprint, noSlow, sprint, now, perf);
        }
        CombatChecks modernCombat = session.modernCombat();
        if (modernCombat != null && online != null && modernCombat.hasQueued()) {
            // 1.13+ hits only a swimming client's eye explains: was there water?
            long p0 = perf == null ? 0L : System.nanoTime();
            lane.motionView.use(online, session.blockSync(), now, session.flightNanos());
            modernCombat.drain(lane.motionView);
            if (perf != null) {
                Perf.detail(perf, CombatChecks.class, System.nanoTime() - p0);
            }
        }
        ScaffoldChecks scaffold = session.check(ScaffoldChecks.class);
        if (scaffold != null && online != null && scaffold.hasQueued()) {
            // The same for its block clicks.
            long p0 = perf == null ? 0L : System.nanoTime();
            lane.motionView.use(online, session.blockSync(), now, session.flightNanos());
            scaffold.drain(lane.motionView);
            if (perf != null) {
                Perf.detail(perf, ScaffoldChecks.class, System.nanoTime() - p0);
            }
        }
        EntityWallChecks entityWalls = session.check(EntityWallChecks.class);
        if (entityWalls != null && online != null && entityWalls.hasQueued()) {
            // And for its attacks that a lower eye sees past another player.
            long p0 = perf == null ? 0L : System.nanoTime();
            lane.motionView.use(online, session.blockSync(), now, session.flightNanos());
            entityWalls.drain(lane.motionView::lowestPose);
            if (perf != null) {
                Perf.detail(perf, EntityWallChecks.class, System.nanoTime() - p0);
            }
        }
        PhaseChecks phase = session.check(PhaseChecks.class);
        if (phase != null && phase.hasQueued()) {
            long bed = session.bedNanos();
            boolean frozen = online == null || (bed != Long.MIN_VALUE && now - bed < BED_GRACE_NANOS);
            if (!frozen) {
                lane.view.use(online.getWorld(), session.blockSync(), session.protocol(), links(session), now);
                // PhaseC/D read every collision shape through PredictionA's world (set up again for PredictionA below).
                session.blockSync().legacyClient(session.context().legacyClient());
                session.blockSync().predicts(Protocols.putsBack(session.protocol()), session.versionMisjudged());
                lane.predictionWorld.use(online, session.blockSync(), session.context().border(), now);
            }
            long p0 = perf == null ? 0L : System.nanoTime();
            // The glitch guard sets back (no alert) as PhaseC would, so it follows PhaseC's mitigation.
            boolean guard = !frozen && punishments.get().mitigate(CheckType.PHASE_C);
            phase.drain(lane.view, frozen ? null : lane.predictionWorld, frozen, guard, session.phaseMarks);
            if (phase.waiting()) {
                // A failure counts on a later tick: until then the safe position stays on the near side.
                session.markMoveFail(now);
            }
            if (guard) {
                if (phase.takeGlitchSeen()) {
                    // Hold the safe position on the near side until the server's answer decides.
                    session.markMoveFail(now);
                }
            }
            if (perf != null) {
                Perf.detail(perf, PhaseChecks.class, System.nanoTime() - p0);
            }
        }
        if (phase != null && online != null && phase.glitchPending()) {
            // Decided on the server's world only (also while the player stands still and sends nothing new).
            lane.predictionWorld.use(online, session.blockSync(), session.context().border(), now);
            if (phase.glitchConfirmed(lane.predictionWorld, now)) {
                session.markMoveFail(now);
                session.requestSetback(true);
            }
        }
        PredictionChecks prediction = session.check(PredictionChecks.class);
        if (prediction != null && online != null && prediction.hasQueued()) {
            session.blockSync().legacyClient(session.context().legacyClient());
            session.blockSync().predicts(Protocols.putsBack(session.protocol()), session.versionMisjudged());
            lane.predictionWorld.use(online, session.blockSync(), session.context().border(), now);
            long p0 = perf == null ? 0L : System.nanoTime();
            prediction.drain(lane.predictionWorld, now);
            if (perf != null) {
                Perf.detail(perf, PredictionChecks.class, System.nanoTime() - p0);
            }
        }
        WallChecks checks = session.check(WallChecks.class);
        InteractChecks interact = session.check(InteractChecks.class);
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
        lane.view.use(online.getWorld(), session.blockSync(), session.protocol(), links(session), now);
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

    /** {@code player}: the session's online player this tick, or null. */
    private void drainMotion(BukkitMotionView motionView, Session session, Player player, VelocityChecks velocity,
                             KeepSprintChecks keepSprint,
                             NoSlowChecks noSlow, SprintChecks sprint, long now,
                             ConcurrentHashMap<Class<?>, LongAdder[]> perf) {
        if (player == null) {
            return;
        }
        long t = perf == null ? 0L : System.nanoTime();
        motionView.use(player, session.blockSync(), now, session.flightNanos());
        t = spent(perf, BukkitMotionView.class, t);
        if (velocity != null) {
            velocity.drain(motionView);
            t = spent(perf, VelocityChecks.class, t);
        }
        if (keepSprint != null) {
            keepSprint.drain(motionView);
            t = spent(perf, KeepSprintChecks.class, t);
        }
        if (noSlow != null) {
            noSlow.drain(motionView);
            t = spent(perf, NoSlowChecks.class, t);
        }
        if (sprint != null) {
            // SprintA's 1.21.2+ branch (keys): water in the moved box may explain a sprint without forward.
            sprint.drain(motionView);
            spent(perf, SprintChecks.class, t);
        }
    }

    /** {@code /ac perf detail}: the time since {@code from} was {@code type}'s; the time now. Nothing while it is off. */
    private static long spent(ConcurrentHashMap<Class<?>, LongAdder[]> perf, Class<?> type, long from) {
        if (perf == null) {
            return 0L;
        }
        long now = System.nanoTime();
        Perf.detail(perf, type, now - from);
        return now;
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

    // ---- setbacks ---------------------------------------------------------------------------------------------------

    /**
     * Sets the player back to its last safe position when a movement check confirmed cheating (and mitigation asked
     * for it, see {@link CheckService#punish}); otherwise moves the safe position on to where the player stands, if
     * it is on the ground, no movement check failed in the last {@link #SAFE_AFTER_FAIL_NANOS} and none does until the
     * prediction, a few ticks behind, has judged that tick ({@link SafePlace}). Where the server
     * itself places the player (join, respawn, a teleport with a cause) is safe too ({@link #teleported}). One reused
     * Location per tick; a setback allocates one.
     */
    @SuppressWarnings("deprecation") // isOnGround is the client's claim; a spoofed one fails GroundSpoofA, which holds the position
    private void guard(Session session, Player player, long now) {
        if (session.takeBlinkSetback(player.getWorld(), back)) {
            if (!player.isDead() && !player.isInsideVehicle()
                    && !player.hasPermission(CheckService.BYPASS_PERMISSION)) {
                session.takeSetback(); // the usual setback would only reach where the blink ended
                session.setbackRequests++;
                if (!mayTeleport(session, player, now)) {
                    session.setbackHeld++;
                    return;
                }
                player.getLocation(here);
                back.setYaw(here.getYaw());
                back.setPitch(here.getPitch());
                double fromY = here.getY();
                float fallen = player.getFallDistance();
                resyncBlocks(session, player, back.getX(), back.getY(), back.getZ(), now);
                if (SetbackTeleport.send(player, back, here, keepRotation(session))) {
                    if (here.getY() == back.getY()) {
                        player.setFallDistance(SetbackRules.fallAtStall(fallen, fromY, back.getY()));
                    }
                    setbackSent(session, now);
                    session.setbackOnItsWay();
                    // Where the server put the player (another plugin may have redirected the teleport).
                    session.setSafe(here.getWorld(), here.getX(), here.getY(), here.getZ());
                } else {
                    session.setbackCancelled++;
                }
                return;
            }
        }
        int asked = session.takeSetback();
        if (asked != 0) {
            session.setbackRequests++;
            if (player.isDead() || player.isInsideVehicle() || player.hasPermission(CheckService.BYPASS_PERMISSION)) {
                session.setbackExempt++;
                return;
            }
            PredictionChecks prediction = session.check(PredictionChecks.class);
            boolean target = prediction != null && prediction.holdsSetback();
            if (target && (session.setbackOnItsWayAtDrain || prediction.setbackStale())) {
                // While one of our other setbacks is on its way, the target is from the ticks before the client gets
                // there: sent after it, it would put the client back where it cheated (and, 1.8.9 keeping onGround
                // across an S08, let it jump from there). It lets go with that setback's answer, which is judged a few
                // ticks late: until then the target is stale too (#340).
                session.setbackStale++;
                return;
            }
            if (target && !prediction.setbackBeyond()) {
                // PredictionA's target: where the closest 1.8.9 input ends the first failed tick, with its motion.
                // Taken once; until the client answers it, more failures (its held-back ticks) send nothing. Held
                // back by the loop limit, the target stays held (until an answer or SETBACK_HOLD_TICKS).
                if (!mayTeleport(session, player, now)) {
                    session.setbackHeld++;
                } else if (!prediction.takeSetbackTarget(setbackTarget)) {
                    session.setbackInFlight++;
                } else {
                    predictionSetback(session, player, now);
                }
                return;
            }
            Location to = new Location(null, 0, 0, 0);
            boolean safe = session.safe(player.getWorld(), to);
            boolean lifts = safe && SetbackRules.liftsOutOfFall(player.isOnGround(), player.getFallDistance(),
                    player.getLocation(here).getY(), to.getY());
            if (!safe) {
                session.setbackNoSafe++;
            } else if (lifts && ((asked & Session.SETBACK_PLACE) == 0
                    || ++session.fallAsks < SetbackRules.FALL_ASKS)) {
                // The fall itself is real: back on the ledge would be the cheat's gain (a hover right above the ground
                // or the void). It goes on falling, or PredictionA, which judges a few ticks later, sets it back into
                // the fall.
                session.setbackLift++;
            } else if (!mayTeleport(session, player, now)) {
                session.setbackHeld++;
            } else {
                player.getLocation(here);
                to.setYaw(here.getYaw());
                to.setPitch(here.getPitch());
                double fromY = here.getY();
                float fallen = player.getFallDistance();
                resyncBlocks(session, player, to.getX(), to.getY(), to.getZ(), now);
                if (SetbackTeleport.send(player, to, here, keepRotation(session))) {
                    if (here.getY() == to.getY()) {
                        // Out of a fall only when nothing else stopped it: the fall is still owed at the platform.
                        player.setFallDistance(lifts ? fallen : SetbackRules.fallAtSafe(fallen, fromY, to.getY()));
                    }
                    setbackSent(session, now);
                    session.setbackOnItsWay();
                } else {
                    session.setbackCancelled++;
                }
            }
            return;
        }
        SafePlace place = session.safePlace;
        if (Stamps.within(session.lastMoveFailNanos(), now, SAFE_AFTER_FAIL_NANOS)) {
            place.drop();
            return;
        }
        PredictionChecks prediction = session.check(PredictionChecks.class);
        place.judged(prediction.ticksJudged());
        if (!player.isOnGround() || player.isFlying() || player.isInsideVehicle() || player.isDead()) {
            return;
        }
        session.fallAsks = 0;
        if (!place.waiting()) {
            player.getLocation(here);
            place.stand(here.getWorld(), here.getX(), here.getY(), here.getZ(), prediction.ticksReceived());
        }
    }

    /**
     * The setback loop limit ({@link com.rajozost.anticheat.core.punish.SetbackGovernor}): false once
     * {@code mitigation.setback-loop.max-unanswered} setbacks in the window are still unprocessed, until the client
     * processes a teleport (answers it, or moves on with the transaction after it answered). Holding back is safe: the
     * 1.8.8 server ignores every move that does not match its last teleport until the client answers it. Logged at most
     * once a minute per player.
     */
    private boolean mayTeleport(Session session, Player player, long now) {
        SetbackRules rules = setbackRules.get();
        SetbackGovernor.Decision d = session.setbackGovernor.decide(now, rules.maxUnanswered, rules.windowNanos);
        if (d == SetbackGovernor.Decision.STALL && (session.setbackStallLogged == Long.MIN_VALUE
                || now - session.setbackStallLogged >= STALL_LOG_NANOS)) {
            session.setbackStallLogged = now;
            plugin.getLogger().info("Setbacks for " + player.getName() + " paused: " + rules.maxUnanswered
                    + " sent and not yet processed by the client (lag or an ignored teleport); they resume once it"
                    + " processes a teleport.");
        }
        return d == SetbackGovernor.Decision.SEND;
    }

    private static final long STALL_LOG_NANOS = 60_000_000_000L;

    /**
     * The session's {@link Session#setbackRotation} if this setback keeps the client's look
     * ({@code mitigation.setback-keep-rotation}), else null. 1.7 clients keep the absolute rotation: ViaRewind's
     * handling of relative {@code S08} flags is not verified.
     */
    private SetbackRotation keepRotation(Session session) {
        return setbackRules.get().keepRotation && !session.context().legacyClient() ? session.setbackRotation : null;
    }

    /** After a setback teleport went out: counts it for the loop limit and the stats. */
    private void setbackSent(Session session, long now) {
        session.fallAsks = 0;
        session.setbackGovernor.sent(now);
        session.countSetback();
    }

    /**
     * Sends the world's own blocks in the 3x3x3 around the target's feet again (the floor layer, the feet and the
     * layer above), right before the setback's {@code S08}, so the client holds them when it handles the teleport: a
     * block it had out of sync without the server knowing (a ghost block it stood on) cannot cause the next failure
     * and setback. Each cell is announced to {@link BlockSync#resent} first: where the client already holds the
     * world's state (settled), the write changes nothing and leaves the block settled, so PredictionA still knows it
     * (a plain block change would leave it unknown for {@link BlockSync#WINDOW_NANOS} and the ticks after every
     * setback unjudged). Skipped: chunks not loaded (never loaded for this), ghosts (a block another plugin showed
     * this client, such as a combat-tag wall: never overwritten) and moving pistons (state 36: the client has no
     * piston tile entity for it). Batched: one {@code S22} per chunk column the 3x3 touches (1 to 4, 27 blocks at
     * most), written through PacketEvents like the setback's {@code S12}; the 1.8.9 client applies each record as
     * it would an {@code S23}. Only on a setback (and {@code mitigation.setback-resync-blocks}). Main thread; no
     * allocation beyond the packets.
     */
    @SuppressWarnings("deprecation") // 1.8 sends id << 4 | data; Bukkit 1.8 still names blocks by both
    private void resyncBlocks(Session session, Player player, double x, double y, double z, long now) {
        if (!setbackRules.get().resyncBlocks) {
            return;
        }
        BlockSync sync = session.blockSync();
        World world = player.getWorld();
        int bx = Location.locToBlock(x);
        int by = Location.locToBlock(y);
        int bz = Location.locToBlock(z);
        for (int chunkX = (bx - 1) >> 4; chunkX <= (bx + 1) >> 4; chunkX++) {
            for (int chunkZ = (bz - 1) >> 4; chunkZ <= (bz + 1) >> 4; chunkZ++) {
                if (!world.isChunkLoaded(chunkX, chunkZ)) {
                    continue;
                }
                int cells = SetbackRules.resyncCells(bx, by, bz, chunkX, chunkZ, resyncCells);
                int n = 0;
                for (int i = 0; i < cells; i++) {
                    int cx = resyncCells[3 * i];
                    int cy = resyncCells[3 * i + 1];
                    int cz = resyncCells[3 * i + 2];
                    if (sync.ghost(cx, cy, cz)) {
                        continue;
                    }
                    Block block = world.getBlockAt(cx, cy, cz);
                    int id = block.getTypeId();
                    if (id == MOVING_PISTON) {
                        continue;
                    }
                    int state = id << 4 | block.getData() & 0xF;
                    sync.resent(cx, cy, cz, state, now);
                    resync[n++] = new WrapperPlayServerMultiBlockChange.EncodedBlock(state, cx, cy, cz);
                }
                if (n > 0) {
                    session.sendBlocks(chunkX, chunkZ, Arrays.copyOf(resync, n));
                    Arrays.fill(resync, 0, n, null);
                }
            }
        }
    }

    /** Block 36, a piston's moving block: only valid with the piston tile entity the server sent with it. */
    private static final int MOVING_PISTON = 36;

    /** Main thread scratch for {@link #resyncBlocks}: one chunk column's cells, as triples and as records. */
    private final int[] resyncCells = new int[3 * SetbackRules.MAX_RESYNC_CELLS];
    private final WrapperPlayServerMultiBlockChange.EncodedBlock[] resync =
            new WrapperPlayServerMultiBlockChange.EncodedBlock[SetbackRules.MAX_RESYNC_CELLS];

    /** x, y, z, motion x, y, z of a PredictionA setback (main thread). */
    private final double[] setbackTarget = new double[6];

    /**
     * Teleports to {@link #setbackTarget} and sends the motion after it ({@code S08} clears the client's motion,
     * {@code S12} sets it, both handled before the client's next tick), so a fall keeps falling and knockback the
     * client refused is taken. The {@code S12} goes through PacketEvents, so every check sees it as server velocity.
     */
    private void predictionSetback(Session session, Player player, long now) {
        player.getLocation(here);
        double fromY = here.getY();
        float fallen = player.getFallDistance();
        Location to = new Location(player.getWorld(), setbackTarget[0], setbackTarget[1], setbackTarget[2],
                here.getYaw(), here.getPitch());
        resyncBlocks(session, player, setbackTarget[0], setbackTarget[1], setbackTarget[2], now);
        if (!SetbackTeleport.send(player, to, here, keepRotation(session))) {
            // PredictionA lets the target go after SETBACK_HOLD_TICKS without an answer.
            session.setbackCancelled++;
            PredictionChecks prediction = session.check(PredictionChecks.class);
            if (prediction != null) {
                prediction.setbackNotSent();
            }
            return;
        }
        double mx = setbackTarget[3];
        double my = setbackTarget[4];
        double mz = setbackTarget[5];
        if (here.getY() == to.getY()) {
            player.setFallDistance(SetbackRules.fallAtTarget(fallen, fromY, to.getY(), my));
        }
        if (mx != 0.0D || my != 0.0D || mz != 0.0D) {
            session.sendSelfVelocity(mx, my, mz);
        }
        setbackSent(session, now);
    }

    // ---- teleports -------------------------------------------------------------------------------------------------

    /**
     * The server moved the player. {@code placedAt}, if not null, is a place the server itself chose (join, respawn, a
     * teleport with a cause, see {@link SetbackRules#placesSafely}): it becomes the safe position, so a cheat that
     * fails from its first tick there is still set back (the usual update needs a second on the ground without a
     * movement failure).
     */
    private void teleported(Player player, boolean newWorld, Location placedAt) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        long now = System.nanoTime();
        if (newWorld) {
            session.markServerNewWorld(now);
        } else {
            session.markServerTeleport(now);
        }
        if (placedAt != null && placedAt.getWorld() != null) {
            session.setSafe(placedAt.getWorld(), placedAt.getX(), placedAt.getY(), placedAt.getZ());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Location to = event.getTo();
        teleported(event.getPlayer(), to != null && to.getWorld() != event.getFrom().getWorld(),
                to != null && SetbackRules.placesSafely(event.getCause()) ? to : null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        teleported(event.getPlayer(), true, event.getRespawnLocation());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        teleported(event.getPlayer(), true, null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        // The session exists by now: PacketEvents creates it from its own PlayerJoinEvent listener (NORMAL).
        Player player = event.getPlayer();
        teleported(player, true, player.getLocation());
    }

    // ---- players WallB may not count as cover (marked before the client hears of the change) -----------------------

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDeath(PlayerDeathEvent event) {
        obstacles.mark(event.getEntity(), System.nanoTime());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onRespawnObstacle(PlayerRespawnEvent event) {
        obstacles.mark(event.getPlayer(), System.nanoTime());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        obstacles.mark(event.getPlayer(), System.nanoTime());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBedEnter(PlayerBedEnterEvent event) {
        obstacles.mark(event.getPlayer(), System.nanoTime());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBedLeave(PlayerBedLeaveEvent event) {
        obstacles.mark(event.getPlayer(), System.nanoTime());
    }

    // ---- block changes (also cancelled ones: the client may have shown them before the server undid them) ---------

    @EventHandler(priority = EventPriority.MONITOR)
    @SuppressWarnings("deprecation") // 1.8 ids
    public void onPlace(BlockPlaceEvent event) {
        Block placed = event.getBlock();
        Session placer = event instanceof BlockMultiPlaceEvent ? null : sessions.get(event.getPlayer().getUniqueId());
        if (placer != null && event.isCancelled()) {
            if (placer.blockSync().placing(placed.getX(), placed.getY(), placed.getZ())) {
                // Refused: the placer's client held its block at most until the echo (BlockSync.clientState).
                recent.markBy(placed, event.getPlayer().getUniqueId(), System.nanoTime(), -1);
                return;
            }
            placer = null;
        }
        if (placer != null) {
            // The placer's own client predicted this block itself (BlockSync.blockPlaced): PredictionA still knows it.
            int replaced = event.getBlockReplacedState().getTypeId();
            recent.markBy(placed, event.getPlayer().getUniqueId(), System.nanoTime(),
                    ClickEffects.airLike(replaced) ? 0 : -1);
            BlockState was = event.getBlockReplacedState();
            placer.blockSync().placeConfirmed(placed.getX(), placed.getY(), placed.getZ(),
                    ClickEffects.airLike(replaced), replaced << 4 | (was.getRawData() & 0xF));
            return;
        }
        mark(placed);
        if (event instanceof BlockMultiPlaceEvent) {
            for (BlockState state : ((BlockMultiPlaceEvent) event).getReplacedBlockStates()) {
                mark(state.getBlock());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    @SuppressWarnings("deprecation") // 1.8 ids
    public void onBreak(BlockBreakEvent event) {
        // The breaker's own dig is tracked per client (BlockSync.blockDug): PredictionA still knows its two states.
        // Other players know the block before the break (the event comes first).
        Block block = event.getBlock();
        int id = block.getTypeId();
        int before = event.isCancelled() || id == 0 ? -1
                : BlockShapes.dataMatters(id) ? id << 4 | (block.getData() & 0xF) : id << 4;
        recent.markBy(block, event.getPlayer().getUniqueId(), System.nanoTime(), before);
    }

    /**
     * A right click on a block may toggle a door, trapdoor or fence gate, or eat cake, without a block event: the world
     * changes at once, the block change packet only goes out at the end of the server tick. Players near it must not
     * be judged against the new state before they can have it. A click with an item that places nothing changes no
     * other block. The clicker's own client is followed by its {@link BlockSync} from the click on, so it is left out.
     *
     * <p>The server runs {@code onBlockActivated} right after this event (PlayerInteractManager.interact), unless it is
     * denied or the player sneaks with an item: the block it flips (a door's lower half also for a click on its upper
     * half) still holds the state before. That state goes to the clicker's {@link BlockSync#activationSeen} and, for
     * the other players, stays as the state they may still hold until they handled the change.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    @SuppressWarnings("deprecation") // 1.8 ids
    public void onInteract(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (block == null || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Player player = event.getPlayer();
        UUID clicker = player.getUniqueId();
        long now = System.nanoTime();
        int id = block.getTypeId();
        if (ClickEffects.activatable(id) && event.useInteractedBlock() != org.bukkit.event.Event.Result.DENY
                && (!player.isSneaking() || event.getItem() == null)) {
            Block target = block;
            int state = id << 4 | (block.getData() & 0xF);
            int act = ClickEffects.activation(state, true, false);
            if (act == ClickEffects.KEEPS && (state & 8) != 0 && (id == 64 || id >= 193 && id <= 197)) {
                // A wooden door's upper half: the lower half flips.
                target = block.getRelative(BlockFace.DOWN);
                state = target.getTypeId() << 4 | (target.getData() & 0xF);
                act = ClickEffects.activation(state, false, true);
            }
            if (act == ClickEffects.TOGGLES || act == ClickEffects.EATS) {
                Session session = sessions.get(clicker);
                if (session != null) {
                    session.blockSync().activationSeen(target.getX(), target.getY(), target.getZ(), state);
                }
                recent.markBy(target, clicker, now, state);
                return;
            }
        }
        if (ClickEffects.inert(event.getItem() == null ? 0 : event.getItem().getTypeId())
                && !ClickEffects.activatable(id)) {
            return;
        }
        recent.markBy(block, clicker, now, -1);
        recent.markBy(block.getRelative(BlockFace.UP), clicker, now, -1);
        recent.markBy(block.getRelative(BlockFace.DOWN), clicker, now, -1);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        Block block = event.getBlockClicked();
        if (block != null) {
            mark(block);
            mark(block.getRelative(event.getBlockFace()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBucketFill(PlayerBucketFillEvent event) {
        Block block = event.getBlockClicked();
        if (block != null) {
            mark(block);
            mark(block.getRelative(event.getBlockFace()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        piston(event.getBlock(), event.getBlocks(), event.getDirection(), true, event.isSticky(), event.isCancelled());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        piston(event.getBlock(), event.getBlocks(), event.getDirection(), false, event.isSticky(),
                event.isCancelled());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        mark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onForm(BlockFormEvent event) {
        mark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onFade(BlockFadeEvent event) {
        mark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onGrow(BlockGrowEvent event) {
        mark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onSpread(BlockSpreadEvent event) {
        mark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onStructureGrow(StructureGrowEvent event) {
        for (BlockState state : event.getBlocks()) {
            mark(state.getBlock());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onLeavesDecay(LeavesDecayEvent event) {
        mark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBurn(BlockBurnEvent event) {
        mark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityExplode(EntityExplodeEvent event) {
        for (Block block : event.blockList()) {
            mark(block);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBlockExplode(BlockExplodeEvent event) {
        for (Block block : event.blockList()) {
            mark(block);
        }
    }

    /**
     * The event comes before the blocks move (BlockPistonBase.doMove; a sticky retract has already set the base to a
     * moving block and cleared the head). Every cell the move changes is kept with the state it had
     * ({@link PistonCells}); PredictionA follows each client through the move by its {@code S24}. The wall checks
     * keep the cells unsettled for the whole window ({@link RecentChanges#markPiston}).
     */
    @SuppressWarnings("deprecation") // 1.8 ids
    private void piston(Block piston, List<Block> blocks, BlockFace direction, boolean extending, boolean sticky,
            boolean cancelled) {
        long now = System.nanoTime();
        int facing = facingMeta(direction);
        Block head = piston.getRelative(direction);
        // CraftBukkit lists the helper's moved blocks, then the blocks the move breaks.
        int movedCount = PistonBlocks.moved(blocks);
        if (!cancelled && facing >= 0) {
            int base = (sticky ? 29 : 33) << 4 | facing;
            long key = PistonCells.key(piston.getX(), piston.getY(), piston.getZ());
            pistonCells.begin(piston.getWorld(), key, now);
            pistonCells.cell(piston, extending ? state(piston) : base | 8);
            pistonCells.cell(head, extending ? state(head) : 34 << 4 | facing | (sticky ? 8 : 0));
            BlockFace to = extending ? direction : direction.getOppositeFace();
            int known = movedCount < 0 ? blocks.size() : movedCount;
            for (int i = 0; i < blocks.size(); i++) {
                Block block = blocks.get(i);
                pistonCells.cell(block, state(block));
                if (i < known) {
                    Block dest = block.getRelative(to);
                    pistonCells.cell(dest, state(dest));
                }
            }
            if (movedCount >= 0 && movedCount <= PistonMove.MAX_BLOCKS
                    && blocks.size() - movedCount <= PistonMove.MAX_BLOCKS) {
                int[] moved = new int[movedCount * 4];
                for (int i = 0; i < movedCount; i++) {
                    Block b = blocks.get(i);
                    moved[i * 4] = b.getX();
                    moved[i * 4 + 1] = b.getY();
                    moved[i * 4 + 2] = b.getZ();
                    moved[i * 4 + 3] = state(b);
                }
                int[] broken = new int[(blocks.size() - movedCount) * 3];
                for (int i = movedCount; i < blocks.size(); i++) {
                    Block b = blocks.get(i);
                    int j = (i - movedCount) * 3;
                    broken[j] = b.getX();
                    broken[j + 1] = b.getY();
                    broken[j + 2] = b.getZ();
                }
                pistonMoves.add(new PistonMove(piston.getX(), piston.getY(), piston.getZ(), facing, extending, sticky,
                        moved, broken), now);
            }
        }
        // The wall checks: the base, the head, every moved block, both its neighbours along the move and the cell a
        // player in front of it ends up in.
        recent.markPiston(piston, now);
        recent.markPiston(head, now);
        recent.markPiston(piston.getRelative(direction, 2), now);
        for (Block block : blocks) {
            recent.markPiston(block, now);
            recent.markPiston(block.getRelative(direction), now);
            recent.markPiston(block.getRelative(direction, 2), now);
            recent.markPiston(block.getRelative(direction.getOppositeFace()), now);
        }
    }

    @SuppressWarnings("deprecation") // 1.8 ids
    private static int state(Block block) {
        int id = block.getTypeId();
        return BlockShapes.dataMatters(id) ? id << 4 | (block.getData() & 0xF) : id << 4;
    }

    /** {@code EnumFacing} index as the piston's metadata holds it, -1 for a face a piston cannot have. */
    private static int facingMeta(BlockFace face) {
        switch (face) {
            case DOWN:
                return 0;
            case UP:
                return 1;
            case NORTH:
                return 2;
            case SOUTH:
                return 3;
            case WEST:
                return 4;
            case EAST:
                return 5;
            default:
                return -1;
        }
    }

    private void mark(Block block) {
        recent.mark(block, System.nanoTime());
    }

    /**
     * Blocks changed by server events in the last {@link BlockSync#WINDOW_NANOS}, per world. Main thread only; entries
     * expire in the order they were added.
     */
    static final class RecentChanges {

        private static final class Change {
            final UUID world;
            final long key;
            final long nanos;

            Change(UUID world, long key, long nanos) {
                this.world = world;
                this.key = key;
                this.nanos = nanos;
            }
        }

        private final Map<UUID, Map<Long, Long>> byWorld = new HashMap<>();
        private final ArrayDeque<Change> order = new ArrayDeque<>();
        /** Blocks whose last change was a player breaking or placing them: world -> block key -> that player. */
        private final Map<UUID, Map<Long, UUID>> breakers = new HashMap<>();
        /**
         * For a block one player changed once in the window, the other state a client may still hold: air under a
         * placed block, the block before a break ({@code id << 4 | data}).
         */
        private final Map<UUID, Map<Long, Integer>> before = new HashMap<>();

        /**
         * Blocks whose every change in the window was a piston's ({@link #markPiston}): world -> block keys. PredictionA
         * follows those through the piston's {@code S24} ({@link PistonCells}).
         */
        private final Map<UUID, Map<Long, Boolean>> pistonOnly = new HashMap<>();

        void mark(Block block, long now) {
            mark(block, null, now, -1);
        }

        void markPiston(Block block, long now) {
            UUID world = block.getWorld().getUID();
            long key = key(block.getX(), block.getY(), block.getZ());
            Map<Long, Long> blocks = byWorld.get(world);
            Long last = blocks == null ? null : blocks.get(key);
            boolean onlyPistons = last == null || now - last >= BlockSync.WINDOW_NANOS || pistonOnly(world, key);
            mark(block, null, now, -1);
            if (onlyPistons) {
                Map<Long, Boolean> keys = pistonOnly.get(world);
                if (keys == null) {
                    keys = new HashMap<>();
                    pistonOnly.put(world, keys);
                }
                keys.put(key, Boolean.TRUE);
            }
        }

        private boolean pistonOnly(UUID world, long key) {
            Map<Long, Boolean> keys = pistonOnly.get(world);
            return keys != null && keys.containsKey(key);
        }

        /** True if every change of the block in the window was a piston's. */
        boolean pistonOnly(World world, int x, int y, int z) {
            return !pistonOnly.isEmpty() && pistonOnly(world.getUID(), key(x, y, z));
        }

        /** {@code prior}: the block's state before this change, -1 if not known. */
        void markBy(Block block, UUID breaker, long now, int prior) {
            mark(block, breaker, now, prior);
        }

        private void mark(Block block, UUID breaker, long now, int prior) {
            UUID world = block.getWorld().getUID();
            long key = key(block.getX(), block.getY(), block.getZ());
            Map<Long, Long> blocks = byWorld.get(world);
            if (blocks == null) {
                blocks = new HashMap<>();
                byWorld.put(world, blocks);
            }
            Long last = blocks.put(key, now);
            Map<Long, Boolean> pistonKeys = pistonOnly.get(world);
            if (pistonKeys != null && pistonKeys.remove(key) != null && pistonKeys.isEmpty()) {
                pistonOnly.remove(world);
            }
            if (last != null && now - last < BlockSync.WINDOW_NANOS) {
                // A second change in the window: the state between is not kept.
                prior = -1;
            }
            Map<Long, Integer> was = before.get(world);
            if (prior >= 0) {
                if (was == null) {
                    was = new HashMap<>();
                    before.put(world, was);
                }
                was.put(key, prior);
            } else if (was != null) {
                was.remove(key);
            }
            order.addLast(new Change(world, key, now));
            Map<Long, UUID> by = breakers.get(world);
            if (breaker != null) {
                if (by == null) {
                    by = new HashMap<>();
                    breakers.put(world, by);
                }
                by.put(key, breaker);
            } else if (by != null) {
                by.remove(key);
            }
        }

        /** As {@link #changed}, except that a block the player {@code self} broke or placed last does not count. */
        boolean changedByOther(World world, int x, int y, int z, long now, UUID self) {
            if (!changed(world, x, y, z, now)) {
                return false;
            }
            Map<Long, UUID> by = breakers.get(world.getUID());
            return by == null || !self.equals(by.get(key(x, y, z)));
        }

        /** The state a client may still hold instead of the world's ({@link #markBy}'s prior), -1 if not known. */
        int prior(World world, int x, int y, int z) {
            Map<Long, Integer> was = before.get(world.getUID());
            Integer s = was == null ? null : was.get(key(x, y, z));
            return s == null ? -1 : s;
        }

        /** When the block last changed (only for a block {@link #changed} now). */
        long changedAt(World world, int x, int y, int z) {
            return byWorld.get(world.getUID()).get(key(x, y, z));
        }

        boolean changed(World world, int x, int y, int z, long now) {
            if (byWorld.isEmpty()) {
                // The common case: no block event in the last window, so no boxed key per block lookup.
                return false;
            }
            Map<Long, Long> blocks = byWorld.get(world.getUID());
            Long at = blocks == null ? null : blocks.get(key(x, y, z));
            return at != null && now - at < BlockSync.WINDOW_NANOS;
        }

        void prune(long now) {
            Change c;
            while ((c = order.peekFirst()) != null && now - c.nanos >= BlockSync.WINDOW_NANOS) {
                order.pollFirst();
                Map<Long, Long> blocks = byWorld.get(c.world);
                Long at = blocks == null ? null : blocks.get(c.key);
                // Only if no later change of the same block renewed the entry.
                if (at != null && at == c.nanos) {
                    blocks.remove(c.key);
                    Map<Long, UUID> by = breakers.get(c.world);
                    if (by != null && by.remove(c.key) != null && by.isEmpty()) {
                        breakers.remove(c.world);
                    }
                    Map<Long, Integer> was = before.get(c.world);
                    if (was != null && was.remove(c.key) != null && was.isEmpty()) {
                        before.remove(c.world);
                    }
                    Map<Long, Boolean> keys = pistonOnly.get(c.world);
                    if (keys != null && keys.remove(c.key) != null && keys.isEmpty()) {
                        pistonOnly.remove(c.world);
                    }
                    if (blocks.isEmpty()) {
                        byWorld.remove(c.world);
                    }
                }
            }
        }

        private static long key(int x, int y, int z) {
            return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
        }
    }
}
