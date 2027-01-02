package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.rajozost.anticheat.core.perf.ParallelDrain;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.shield.BehindWalls;
import com.rajozost.anticheat.core.sight.SightLine;
import com.rajozost.anticheat.core.util.LongIntMap;
import com.rajozost.anticheat.spigot.engine.PlayerTracker;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Arrays;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * The anti-ESP's {@code behind-walls} ({@code docs/checks/anti-esp.md}): at the end of each tick, when the server has sent
 * what the tick changed, who may be hidden from whom ({@link SightLine}, on the drain lanes), and what follows from it on
 * each viewer's network thread. The server goes on sending as before; {@link HiddenPackets} keeps it back.
 */
final class SightService {

    /** Ticks a player stays after the last line to it is gone: at a corner it would come and go. */
    static final int HIDE_AFTER = 10;
    /** Those a client is not told of are judged every tick, to be back in time; the others every this many. */
    private static final int FULL_EVERY = 4;
    /** Blocks beyond the server's range from which a pair is judged: known before the server sends the first packet. */
    private static final double AHEAD = 8.0D;

    private final Plugin plugin;
    private final SessionRegistry sessions;
    private final ServerEngine engine;
    private final PlayerTracker tracker;
    private final Supplier<BehindWalls> setting;
    private final ParallelDrain pool;
    private final FailureLog failures;
    private final OpaqueBlocks[] blocks;
    private final SightLine.Scratch[] scratch;
    private final ParallelDrain.Job job = this::judge;
    private Runnable endOfTick;
    private int tick;
    /** Somebody may be hidden still, though the setting is off by now. */
    private boolean active;
    // This tick's players.
    private Session[] tickSessions = new Session[64];
    private Player[] tickPlayers = new Player[64];
    private ViewerSight[] sights = new ViewerSight[64];
    /** Entity ids, and back from them to the index. */
    private int[] ids = new int[64];
    private final LongIntMap indexes = new LongIntMap();
    /** Somebody has {@link ViewerSight#moved}: judged at once with everyone near, before the server sends it. */
    private boolean moved;
    /** Side by side: every pair of the tick reads them. */
    private double[] xs = new double[64];
    private double[] zs = new double[64];
    private int count;

    SightService(Plugin plugin, SessionRegistry sessions, PlayerTracker tracker,
                 Supplier<BehindWalls> setting, ParallelDrain pool, FailureLog failures) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.engine = sessions.engine();
        this.tracker = tracker;
        this.setting = setting;
        this.pool = pool;
        this.failures = failures;
        this.blocks = new OpaqueBlocks[pool.lanes()];
        this.scratch = new SightLine.Scratch[pool.lanes()];
        for (int i = 0; i < blocks.length; i++) {
            blocks[i] = new OpaqueBlocks(tracker);
            scratch[i] = new SightLine.Scratch();
        }
    }

    /** After the first drains, whose pool it shares; null if the server's tracker is not one it knows. */
    static SightService start(Plugin plugin, SessionRegistry sessions, CheckService checks, MainTick main) {
        PlayerTracker tracker = sessions.engine().tracker();
        if (tracker == null) {
            return null;
        }
        SightService service = new SightService(plugin, sessions, tracker,
                () -> checks.settings().shieldInUse().behindWalls(), main.pool(), main.failures());
        service.start();
        return service;
    }

    private void start() {
        Runnable timed = MainTick.timed(Perf.Part.SIGHT, () -> tick(setting.get()));
        endOfTick = engine.atTickEnd(() -> {
            try {
                timed.run();
            } catch (Throwable t) {
                failures.failed("Players behind walls", t);
            }
        });
    }

    /** Everybody is sent again. */
    void stop() {
        if (endOfTick != null) {
            endOfTick.run();
            endOfTick = null;
            tick(BehindWalls.OFF);
        }
    }

    private void tick(BehindWalls whom) {
        if (whom == BehindWalls.OFF && !active) {
            return;
        }
        active = whom != BehindWalls.OFF;
        tick++;
        try {
            read(whom);
            for (OpaqueBlocks b : blocks) {
                b.nextTick();
            }
            if (active) {
                pool.run(job, count);
            }
            for (int i = 0; i < count; i++) {
                apply(tickSessions[i], tickPlayers[i]);
            }
        } finally {
            Arrays.fill(tickSessions, 0, count, null);
            Arrays.fill(tickPlayers, 0, count, null);
            Arrays.fill(sights, 0, count, null);
            indexes.clear();
            moved = false;
            count = 0;
        }
    }

    private void read(BehindWalls whom) {
        for (Session session : sessions.all()) {
            Player player = session.user().getUUID() == null ? null
                    : plugin.getServer().getPlayer(session.user().getUUID());
            if (player == null || session.packets.eventLoop() == null) {
                continue;
            }
            if (count == tickSessions.length) {
                tickSessions = Arrays.copyOf(tickSessions, count * 2);
                tickPlayers = Arrays.copyOf(tickPlayers, count * 2);
                sights = Arrays.copyOf(sights, count * 2);
                ids = Arrays.copyOf(ids, count * 2);
                xs = Arrays.copyOf(xs, count * 2);
                zs = Arrays.copyOf(zs, count * 2);
            }
            session.drained.sight.read(session, player, tracker, whom == BehindWalls.SNEAKING);
            moved |= session.drained.sight.moved;
            if (whom == BehindWalls.OFF) {
                session.drained.sight.range = 0;
            } else if (session.drained.sight.range == 0) {
                session.drained.sight.range = tracker.range(player); // the same for as long as it stays in the world
            }
            xs[count] = session.drained.sight.x();
            zs[count] = session.drained.sight.z();
            sights[count] = session.drained.sight;
            ids[count] = player.getEntityId();
            indexes.put(ids[count], count, -1);
            tickSessions[count] = session;
            tickPlayers[count++] = player;
        }
    }

    // ---- on the lanes ---------------------------------------------------------------------------------------------

    private void judge(int lane, int viewer) {
        ViewerSight sight = sights[viewer];
        if (sight.range == 0) {
            return;
        }
        LastHitCopy copy = tickSessions[viewer].lastHitCopy();
        // The copy stands behind its guard, whom the client has to have.
        sight.guard = copy == null || copy.gone() ? -1 : copy.guardId();
        sight.eyeKnown = false;
        blocks[lane].use(sight.world(), tickSessions[viewer].engine() != engine, sight.dug());
        sight.full = sight.moved || (tick + ids[viewer]) % FULL_EVERY == 0;
        if (!sight.full) {
            for (int n = 0; n < sight.hiddenCount; n++) {
                int other = indexes.get(sight.hiddenIds[n], -1);
                if (other >= 0 && near(viewer, other)) {
                    judge(lane, viewer, other);
                }
            }
            if (!moved) {
                return;
            }
        }
        for (int other = 0; other < count; other++) {
            if (other != viewer && (sight.full || sights[other].moved && !isHidden(sight, other)) && near(viewer, other)) {
                judge(lane, viewer, other);
            }
        }
    }

    /** Judged in this tick already. */
    private boolean isHidden(ViewerSight sight, int other) {
        ViewerSight.Pair pair = sight.pairs.get(ids[other]);
        return pair != null && pair.hidden;
    }

    /** The server's range is one number for all players of a world. */
    private boolean near(int viewer, int other) {
        double range = sights[viewer].range + AHEAD;
        return Math.abs(xs[other] - xs[viewer]) <= range && Math.abs(zs[other] - zs[viewer]) <= range
                && sights[other].world() == sights[viewer].world();
    }

    private void judge(int lane, int viewer, int target) {
        ViewerSight sight = sights[viewer];
        ViewerSight other = sights[target];
        int id = ids[target];
        ViewerSight.Pair pair = sight.pairs.get(id);
        boolean mayHide = sight.judged && other.hideable && id != sight.guard;
        if (pair == null) {
            if (!mayHide) {
                return;
            }
            pair = new ViewerSight.Pair();
            pair.lastSeen = tick - HIDE_AFTER; // not sent yet, or just now
            sight.pairs.put(id, pair);
        }
        pair.tick = tick;
        OpaqueBlocks world = blocks[lane];
        if (!mayHide || pair.line.seen(sight.x(), sight.eyeY(), sight.z(), other.body, world)
                || !pair.line.hidden(sight.eye(tracker, tickSessions[viewer], tickPlayers[viewer], world), other.body, world,
                        scratch[lane])) {
            pair.lastSeen = tick;
        }
        if (pair.hidden ? pair.lastSeen == tick : tick - pair.lastSeen >= HIDE_AFTER) {
            sight.change(id);
        }
    }

    // ---- what follows, on the main thread -------------------------------------------------------------------------

    private void apply(Session session, Player viewer) {
        ViewerSight sight = session.drained.sight;
        for (int i = 0; i < sight.changes; i++) {
            int id = sight.changed[i];
            ViewerSight.Pair pair = sight.pairs.get(id);
            pair.hidden = !pair.hidden;
            sight.listHidden(id, pair.hidden);
            if (pair.hidden) {
                hide(session, id);
            } else {
                show(session, viewer, id);
            }
        }
        sight.changes = 0;
        if (!sight.full && active) {
            return;
        }
        // Those no longer near: the server has taken them away, and sends them again when they come back.
        for (int slot = sight.pairs.next(0); slot >= 0; slot = sight.pairs.next(slot + 1)) {
            ViewerSight.Pair pair = sight.pairs.valueAt(slot);
            if (pair.tick != tick) {
                int id = sight.pairs.keyAt(slot);
                sight.pairs.remove(id);
                if (pair.hidden) {
                    sight.listHidden(id, false);
                    show(session, viewer, id);
                }
                slot = -1; // a removal may move the entries behind it
            }
        }
    }

    private void hide(Session session, int id) {
        ViewerSight sight = session.drained.sight;
        User user = session.user();
        onLoop(session, () -> {
            // After a /reload the client has players the core was never told of.
            if (session.context().entities().get(id) != null || session.startedLate()) {
                // As if the server had taken it away: the core and the rest of the shield follow the packet.
                session.engine().send(user, new WrapperPlayServerDestroyEntities(id));
            }
            sight.hidden.hide(id);
        });
    }

    /** Between two tasks of the network thread, which has the server's packets about it in between. */
    private void show(Session session, Player viewer, int id) {
        ViewerSight sight = session.drained.sight;
        Player target = target(id);
        try {
            if (target != null) {
                tracker.respawn(target, viewer, new PlayerTracker.Last() {
                    @Override
                    public void at(int x, int y, int z) {
                        onLoop(session, () -> sight.hidden.comesBack(id, x, y, z));
                    }

                    @Override
                    public void asSent() {
                        onLoop(session, () -> sight.hidden.comesBack(id));
                    }
                });
            }
        } catch (RuntimeException e) {
            failures.failed("Sending a player again", e);
        } finally {
            onLoop(session, () -> sight.hidden.forget(id));
        }
    }

    private Player target(int id) {
        int index = indexes.get(id, -1);
        return index < 0 ? null : tickPlayers[index];
    }

    private static void onLoop(Session session, Runnable task) {
        Executor loop = session.packets.eventLoop();
        try {
            loop.execute(task);
        } catch (RuntimeException closed) {
            // The network thread is shut down: no connection is left.
        }
    }
}
