package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.rajozost.anticheat.core.perf.ParallelDrain;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.shield.BehindWalls;
import com.rajozost.anticheat.core.sight.SightLine;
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
    private int count;

    SightService(Plugin plugin, SessionRegistry sessions, ServerEngine engine, PlayerTracker tracker,
                 Supplier<BehindWalls> setting, ParallelDrain pool, FailureLog failures) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.engine = engine;
        this.tracker = tracker;
        this.setting = setting;
        this.pool = pool;
        this.failures = failures;
        this.blocks = new OpaqueBlocks[pool.lanes()];
        this.scratch = new SightLine.Scratch[pool.lanes()];
        for (int i = 0; i < blocks.length; i++) {
            blocks[i] = new OpaqueBlocks(engine.numbers());
            scratch[i] = new SightLine.Scratch();
        }
    }

    void start() {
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
            count = 0;
        }
    }

    private void read(BehindWalls whom) {
        for (Session session : sessions.all()) {
            Player player = session.engine() != engine || session.user().getUUID() == null ? null
                    : plugin.getServer().getPlayer(session.user().getUUID());
            if (player == null || session.packets.eventLoop() == null) {
                continue;
            }
            if (count == tickSessions.length) {
                tickSessions = Arrays.copyOf(tickSessions, count * 2);
                tickPlayers = Arrays.copyOf(tickPlayers, count * 2);
            }
            session.sight.read(session, player, whom == BehindWalls.SNEAKING);
            session.sight.range = whom == BehindWalls.OFF ? 0 : tracker.range(player);
            tickSessions[count] = session;
            tickPlayers[count++] = player;
        }
    }

    // ---- on the lanes ---------------------------------------------------------------------------------------------

    private void judge(int lane, int viewer) {
        ViewerSight sight = tickSessions[viewer].sight;
        LastHitCopy copy = tickSessions[viewer].lastHitCopy();
        // The copy stands behind its guard, whom the client has to have.
        int guard = copy == null || copy.gone() ? -1 : copy.guardId();
        double[] eye = null;
        blocks[lane].use(sight.world());
        for (int i = 0; i < count; i++) {
            ViewerSight other = tickSessions[i].sight;
            if (i == viewer || !near(sight, other)) {
                continue;
            }
            int id = tickPlayers[i].getEntityId();
            ViewerSight.Pair pair = sight.pairs.get(id);
            boolean mayHide = sight.judged && other.hideable && id != guard;
            if (pair == null) {
                if (!mayHide) {
                    continue;
                }
                pair = new ViewerSight.Pair();
                pair.unseen = HIDE_AFTER; // not sent yet, or just now
                sight.pairs.put(id, pair);
            }
            pair.tick = tick;
            if (mayHide && eye == null) {
                eye = sight.eye(blocks[lane]);
            }
            if (!mayHide || !pair.line.hidden(eye, other.body, blocks[lane], scratch[lane])) {
                pair.unseen = 0;
            } else if (pair.unseen < HIDE_AFTER) {
                pair.unseen++;
            }
            if (pair.hidden ? pair.unseen == 0 : pair.unseen >= HIDE_AFTER) {
                sight.change(id);
            }
        }
    }

    private static boolean near(ViewerSight a, ViewerSight b) {
        double range = b.range + AHEAD;
        return b.range > 0 && a.world() == b.world() && Math.abs(a.x() - b.x()) <= range
                && Math.abs(a.z() - b.z()) <= range;
    }

    // ---- what follows, on the main thread -------------------------------------------------------------------------

    private void apply(Session session, Player viewer) {
        ViewerSight sight = session.sight;
        for (int i = 0; i < sight.changes; i++) {
            int id = sight.changed[i];
            ViewerSight.Pair pair = sight.pairs.get(id);
            pair.hidden = !pair.hidden;
            if (pair.hidden) {
                hide(session, id);
            } else {
                show(session, viewer, id);
            }
        }
        sight.changes = 0;
        // Those no longer near: the server has taken them away, and sends them again when they come back.
        for (int slot = sight.pairs.next(0); slot >= 0; slot = sight.pairs.next(slot + 1)) {
            ViewerSight.Pair pair = sight.pairs.valueAt(slot);
            if (pair.tick != tick) {
                int id = sight.pairs.keyAt(slot);
                sight.pairs.remove(id);
                if (pair.hidden) {
                    show(session, viewer, id);
                }
                slot = -1; // a removal may move the entries behind it
            }
        }
    }

    private void hide(Session session, int id) {
        ViewerSight sight = session.sight;
        User user = session.user();
        onLoop(session, () -> {
            if (session.context().entities().get(id) != null) {
                // As if the server had taken it away: the core and the rest of the shield follow the packet.
                user.sendPacket(new WrapperPlayServerDestroyEntities(id));
            }
            sight.hidden.hide(id);
        });
    }

    /** Between two tasks of the network thread, which has the server's packets about it in between. */
    private void show(Session session, Player viewer, int id) {
        ViewerSight sight = session.sight;
        Player target = target(id);
        try {
            if (target != null) {
                tracker.respawn(target, viewer, (x, y, z) -> onLoop(session, () -> sight.hidden.comesBack(id, x, y, z)));
            }
        } catch (RuntimeException e) {
            failures.failed("Sending a player again", e);
        } finally {
            onLoop(session, () -> sight.hidden.forget(id));
        }
    }

    private Player target(int id) {
        for (int i = 0; i < count; i++) {
            if (tickPlayers[i].getEntityId() == id) {
                return tickPlayers[i];
            }
        }
        return null;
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
