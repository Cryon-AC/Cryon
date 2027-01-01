package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.punish.SetbackGovernor;
import com.rajozost.anticheat.core.punish.SetbackRotation;
import com.rajozost.anticheat.core.util.Stamps;
import com.rajozost.anticheat.spigot.engine.NumericBlocks;
import java.util.Arrays;
import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Setbacks and the safe position they go to, once per session after the tick's drains. Main thread. */
final class Setbacks {

    private final JavaPlugin plugin;
    private final Supplier<SetbackRules> setbackRules;
    /** Main thread scratch for {@link #guard}. */
    private final Location here = new Location(null, 0, 0, 0);
    /** Main thread: the target of a Blink setback (Bukkit copies it on teleport). */
    private final Location back = new Location(null, 0, 0, 0);
    /** A failed movement check holds the safe position this long (the client's ticks are judged a tick late). */
    private static final long SAFE_AFTER_FAIL_NANOS = 1_000_000_000L;
    private static final long STALL_LOG_NANOS = 60_000_000_000L;
    /** Block 36, a piston's moving block: only valid with the piston tile entity the server sent with it. */
    private static final int MOVING_PISTON = 36;
    /** Main thread scratch for {@link #resyncBlocks}: one chunk column's cells, as triples and as records. */
    private final int[] resyncCells = new int[3 * SetbackRules.MAX_RESYNC_CELLS];
    private final WrapperPlayServerMultiBlockChange.EncodedBlock[] resync =
            new WrapperPlayServerMultiBlockChange.EncodedBlock[SetbackRules.MAX_RESYNC_CELLS];
    /** x, y, z, motion x, y, z of a PredictionA setback (main thread). */
    private final double[] setbackTarget = new double[7];

    private final WatchOnly watch;

    Setbacks(JavaPlugin plugin, Supplier<SetbackRules> setbackRules, WatchOnly watch) {
        this.plugin = plugin;
        this.watch = watch;
        this.setbackRules = setbackRules;
    }

    /**
     * Sets the player back to its last safe position when a movement check confirmed cheating (and mitigation asked
     * for it, see {@link Punisher#punish}); otherwise moves the safe position on to where the player stands, if
     * it is on the ground, no movement check failed in the last {@link #SAFE_AFTER_FAIL_NANOS} and none does until the
     * prediction, a few ticks behind, has judged that tick ({@link SafePlace}). Where the server
     * itself places the player (join, respawn, a teleport with a cause) is safe too ({@link PlacementListener}). One reused
     * Location per tick; a setback allocates one.
     */
    void guard(Session session, Player player, long now) {
        if (watch.on()) {
            watched(session, player, now);
            return;
        }
        if (session.setback.takeBlink(player.getWorld(), back) && !exempt(player)) {
            blinkSetback(session, player, now);
            return;
        }
        int asked = session.setback.take();
        if (asked != 0) {
            askedSetback(session, player, asked, now);
            return;
        }
        moveSafePlace(session, player, now);
    }

    /** Watch-only mode: a setback that was asked for only counts, and the safe position moves on as always. */
    private void watched(Session session, Player player, long now) {
        boolean blink = session.setback.takeBlink(player.getWorld(), back);
        if (session.setback.take() == 0 && !blink) {
            moveSafePlace(session, player, now);
        } else if (!exempt(player)) {
            watch.allows(WatchOnly.Act.SETBACK, session);
        }
    }

    private static boolean exempt(Player player) {
        return player.isDead() || player.isInsideVehicle() || player.hasPermission(CheckService.BYPASS_PERMISSION);
    }

    /** To where a Blink left the ground it had on the server ({@link #back}). */
    private void blinkSetback(Session session, Player player, long now) {
        session.setback.take(); // the usual setback would only reach where the blink ended
        session.setback.requests++;
        if (!mayTeleport(session, player, now)) {
            session.setback.held++;
            return;
        }
        player.getLocation(here);
        back.setYaw(here.getYaw());
        back.setPitch(here.getPitch());
        double fromY = here.getY();
        float fallen = player.getFallDistance();
        resyncBlocks(session, player, back.getX(), back.getY(), back.getZ(), now);
        if (teleport(session, player, back)) {
            if (here.getY() == back.getY()) {
                player.setFallDistance(SetbackRules.fallAtStall(fallen, fromY, back.getY()));
            }
            setbackSent(session, now);
            session.setback.onItsWay();
            // Where the server put the player (another plugin may have redirected the teleport).
            session.setback.setSafe(here.getWorld(), here.getX(), here.getY(), here.getZ());
        } else {
            session.setback.cancelled++;
        }
    }

    /** A movement check asked for it: to PredictionA's target if it holds one, else to the last safe position. */
    @SuppressWarnings("deprecation") // isOnGround is the client's claim; a spoofed one fails GroundSpoofA
    private void askedSetback(Session session, Player player, int asked, long now) {
        session.setback.requests++;
        if (exempt(player)) {
            session.setback.exempt++;
            return;
        }
        PredictionChecks prediction = session.drained.prediction;
        boolean target = prediction != null && prediction.holdsSetback();
        if (target && (session.setback.onItsWayAtDrain || prediction.setbackStale())) {
            // While one of our other setbacks is on its way, the target is from the ticks before the client gets
            // there: sent after it, it would put the client back where it cheated (and, 1.8.9 keeping onGround
            // across an S08, let it jump from there). It lets go with that setback's answer, which is judged a few
            // ticks late: until then the target is stale too (#340).
            session.setback.stale++;
            return;
        }
        if (target && !prediction.setbackBeyond()) {
            // PredictionA's target: where the closest 1.8.9 input ends the first failed tick, with its motion.
            // Taken once; until the client answers it, more failures (its held-back ticks) send nothing. Held
            // back by the loop limit, the target stays held (until an answer or SETBACK_HOLD_TICKS).
            if (!mayTeleport(session, player, now)) {
                session.setback.held++;
            } else if (!prediction.takeSetbackTarget(setbackTarget)) {
                session.setback.inFlight++;
            } else {
                predictionSetback(session, player, now);
            }
            return;
        }
        Location to = new Location(null, 0, 0, 0);
        boolean safe = session.setback.safe(player.getWorld(), to);
        boolean lifts = safe && SetbackRules.liftsOutOfFall(player.isOnGround(), player.getFallDistance(),
                player.getLocation(here).getY(), to.getY());
        if (!safe) {
            session.setback.noSafe++;
        } else if (lifts && ((asked & SetbackState.PLACE) == 0
                || ++session.setback.fallAsks < SetbackRules.FALL_ASKS)) {
            // The fall itself is real: back on the ledge would be the cheat's gain (a hover right above the ground
            // or the void). It goes on falling, or PredictionA, which judges a few ticks later, sets it back into
            // the fall.
            session.setback.lift++;
        } else if (!mayTeleport(session, player, now)) {
            session.setback.held++;
        } else {
            player.getLocation(here);
            to.setYaw(here.getYaw());
            to.setPitch(here.getPitch());
            double fromY = here.getY();
            float fallen = player.getFallDistance();
            resyncBlocks(session, player, to.getX(), to.getY(), to.getZ(), now);
            if (teleport(session, player, to)) {
                if (here.getY() == to.getY()) {
                    // Out of a fall only when nothing else stopped it: the fall is still owed at the platform.
                    player.setFallDistance(lifts ? fallen : SetbackRules.fallAtSafe(fallen, fromY, to.getY()));
                }
                setbackSent(session, now);
                session.setback.onItsWay();
            } else {
                session.setback.cancelled++;
            }
        }
    }

    /** Nothing asked for a setback: the safe position moves on to where the player stands. */
    @SuppressWarnings("deprecation") // isOnGround is the client's claim; a spoofed one fails GroundSpoofA
    private void moveSafePlace(Session session, Player player, long now) {
        SafePlace place = session.setback.safePlace;
        if (Stamps.within(session.setback.lastMoveFailNanos(), now, SAFE_AFTER_FAIL_NANOS)) {
            place.drop();
            return;
        }
        PredictionChecks prediction = session.drained.prediction;
        place.judged(prediction.ticksJudged());
        if (!player.isOnGround() || player.isFlying() || player.isInsideVehicle() || player.isDead()) {
            return;
        }
        session.setback.fallAsks = 0;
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
        SetbackGovernor.Decision d = session.setback.governor.decide(now, rules.maxUnanswered, rules.windowNanos);
        if (d == SetbackGovernor.Decision.STALL && (session.setback.stallLogged == Long.MIN_VALUE
                || now - session.setback.stallLogged >= STALL_LOG_NANOS)) {
            session.setback.stallLogged = now;
            plugin.getLogger().info("Setbacks for " + player.getName() + " paused: " + rules.maxUnanswered
                    + " sent and not yet processed by the client (lag or an ignored teleport); they resume once it"
                    + " processes a teleport.");
        }
        return d == SetbackGovernor.Decision.SEND;
    }

    /**
     * The session's {@link SetbackState#rotation} if this setback keeps the client's look
     * ({@code mitigation.setback-keep-rotation}), else null. 1.7 clients keep the absolute rotation: ViaRewind's
     * handling of relative {@code S08} flags is not verified.
     */
    private SetbackRotation keepRotation(Session session) {
        return setbackRules.get().keepRotation && !session.context().legacyClient() ? session.setback.rotation : null;
    }

    /** The setback's teleport, unless another plugin stops it; where the player stands then is in {@link #here}. */
    private boolean teleport(Session session, Player player, Location to) {
        return ApiEvents.allowsSetback(player, session.setback.askedBy(), to)
                && SetbackTeleport.send(player, to, here, keepRotation(session));
    }

    /** After a setback teleport went out: counts it for the loop limit and the stats. */
    private void setbackSent(Session session, long now) {
        session.setback.fallAsks = 0;
        session.setback.governor.sent(now);
        session.setback.countSent();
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
    private void resyncBlocks(Session session, Player player, double x, double y, double z, long now) {
        if (!setbackRules.get().resyncBlocks || !session.engine().fullPlatform()) {
            return; // on a modern server BlockService asks for every block the client may have wrong
        }
        NumericBlocks numbers = session.engine().numbers();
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
                    int id = numbers.id(block);
                    if (id == MOVING_PISTON) {
                        continue;
                    }
                    int state = id << 4 | numbers.data(block);
                    sync.resent(cx, cy, cz, state, now);
                    resync[n++] = new WrapperPlayServerMultiBlockChange.EncodedBlock(state, cx, cy, cz);
                }
                if (n > 0) {
                    session.packets.sendBlocks(chunkX, chunkZ, Arrays.copyOf(resync, n));
                    Arrays.fill(resync, 0, n, null);
                }
            }
        }
    }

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
        if (!teleport(session, player, to)) {
            // PredictionA lets the target go after SETBACK_HOLD_TICKS without an answer.
            session.setback.cancelled++;
            PredictionChecks prediction = session.drained.prediction;
            if (prediction != null) {
                prediction.setbackNotSent();
            }
            return;
        }
        double mx = setbackTarget[3];
        double my = setbackTarget[4];
        double mz = setbackTarget[5];
        if (here.getY() == to.getY()) {
            player.setFallDistance(SetbackRules.fallAtTarget(fallen, fromY, to.getY(), setbackTarget[6]));
        }
        if (mx != 0.0D || my != 0.0D || mz != 0.0D) {
            session.packets.sendSelfVelocity(mx, my, mz);
        }
        setbackSent(session, now);
    }
}
