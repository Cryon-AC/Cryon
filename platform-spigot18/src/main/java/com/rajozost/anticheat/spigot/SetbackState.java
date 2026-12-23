package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.punish.SetbackFlight;
import com.rajozost.anticheat.core.punish.SetbackGovernor;
import com.rajozost.anticheat.core.punish.SetbackRotation;
import org.bukkit.Location;
import org.bukkit.World;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One session's side of its {@link Setbacks}: what the checks asked for, where it can be put back to, what is on its
 * way to the client, and the counts for {@code /ac info}.
 */
final class SetbackState {

    static final int ASKED = 1;
    static final int PLACE = 2;
    static final long STALL_NANOS = 150_000_000L;

    private final Session session;
    private volatile long lastMoveFailNanos = Long.MIN_VALUE;
    /** 0 none, else {@link #ASKED}, with {@link #PLACE} if a check that judges the position asked. */
    private final AtomicInteger pending = new AtomicInteger();
    /** The rule that asked last. */
    private volatile CheckType askedBy;
    // Blink. Network thread: the position after the last tick before the newest stall of 150 ms+ (a blink's start), and
    // the target copied from it when a Blink check fails; the main thread reads the target after taking the flag (the
    // AtomicBoolean orders the plain fields).
    private long lastTickNanos = Long.MIN_VALUE;
    private boolean lastTickHasPos;
    private double lastTickX;
    private double lastTickY;
    private double lastTickZ;
    private long preStallNanos = Long.MIN_VALUE;
    private double preStallX;
    private double preStallY;
    private double preStallZ;
    private long blinkBackNanos;
    private double blinkBackX;
    private double blinkBackY;
    private double blinkBackZ;
    private final AtomicBoolean blinkBackPending = new AtomicBoolean();
    private final AtomicInteger sent = new AtomicInteger();
    /** Setback loop limit ({@code Setbacks.guard}); fed with every teleport answer on the network thread. */
    final SetbackGovernor governor = new SetbackGovernor();
    /** Main thread: when a paused setback loop was last logged ({@link Setbacks}), at most once a minute. */
    long stallLogged = Long.MIN_VALUE;
    /** Our setbacks to the safe position and Blink's, until the client processed them ({@link #onItsWay}). */
    final SetbackFlight flight = new SetbackFlight();
    /** Our setback teleports whose {@code S08} keeps the client's look ({@code OutboundBridge}). */
    final SetbackRotation rotation = new SetbackRotation();
    /**
     * Main thread: {@link #flight} in flight, read before this tick's drains ({@code WallService.prepare}), so a
     * setback counted as processed had its answer in the ticks those drains saw.
     */
    boolean onItsWayAtDrain;
    /**
     * Main thread ({@code Setbacks.guard}, {@code /ac info}): setbacks requested, and of those the ones not sent:
     * held by the loop limit, no safe position yet, PredictionA's target already in flight, PredictionA's target
     * stale (from before one of our other setbacks the client has not processed yet), cancelled by another plugin, or
     * the player was dead, riding or had the bypass permission.
     */
    int requests;
    int held;
    int noSafe;
    int inFlight;
    int stale;
    int cancelled;
    int exempt;
    int lift;
    /** Main thread: asks in this fall for a setback out of it ({@link SetbackRules#FALL_ASKS}). */
    int fallAsks;
    /** Network thread: teleports the context saw processed (answered or passed) at the last {@link #noteTeleportAnswers}. */
    private long seenTeleportAnswers;
    /** Main thread: where a setback puts the player. */
    final SafePlace safePlace = new SafePlace();

    SetbackState(Session session) {
        this.session = session;
    }

    void markMoveFail(long nanos) {
        lastMoveFailNanos = nanos;
    }

    long lastMoveFailNanos() {
        return lastMoveFailNanos;
    }

    void request(CheckType by) {
        askedBy = by;
        int asked = SetbackRules.judgesPlace(by) ? ASKED | PLACE : ASKED;
        int was;
        do {
            was = pending.get();
        } while ((was | asked) != was && !pending.compareAndSet(was, was | asked));
    }

    /**
     * Network thread, every client tick (after the context took its position): remembers where the player stood
     * before each stall of {@value #STALL_NANOS} ns or more. O(1), no allocation.
     */
    void trackTick(PlayerContext player, long nanos) {
        if (lastTickHasPos && lastTickNanos != Long.MIN_VALUE && nanos - lastTickNanos >= STALL_NANOS) {
            preStallNanos = lastTickNanos;
            preStallX = lastTickX;
            preStallY = lastTickY;
            preStallZ = lastTickZ;
        }
        lastTickNanos = nanos;
        if (player.self().hasPosition()) {
            lastTickHasPos = true;
            lastTickX = player.self().x();
            lastTickY = player.self().y();
            lastTickZ = player.self().z();
        }
    }

    /**
     * Network thread, when a Blink check fails at the end of a burst: set the player back to where it stood when the
     * held stall began. Nothing if no stall was seen.
     */
    void requestBlink(CheckType by) {
        if (preStallNanos == Long.MIN_VALUE) {
            return;
        }
        askedBy = by;
        blinkBackNanos = preStallNanos;
        blinkBackX = preStallX;
        blinkBackY = preStallY;
        blinkBackZ = preStallZ;
        blinkBackPending.set(true);
    }

    /**
     * Main thread: if a Blink setback is pending (cleared), writes its target into {@code into} and returns true,
     * unless the server teleported the player (or it respawned or changed world) after the blink began.
     */
    boolean takeBlink(World world, Location into) {
        long teleported = session.serverTeleportNanos();
        if (!blinkBackPending.getAndSet(false)
                || teleported != WallChecks.NEVER && teleported - blinkBackNanos > 0) {
            return false;
        }
        into.setWorld(world);
        into.setX(blinkBackX);
        into.setY(blinkBackY);
        into.setZ(blinkBackZ);
        return true;
    }

    /** Main thread: the setback requested since the last call ({@link #ASKED} bits, cleared), 0 if none. */
    int take() {
        return pending.getAndSet(0);
    }

    /** The rule that asked for a setback last; null before the first. */
    CheckType askedBy() {
        return askedBy;
    }

    void countSent() {
        sent.incrementAndGet();
    }

    /**
     * Network thread, after every flying packet: tells the setback governor when the client processed a teleport,
     * answered or not (an answer skipped must not stop the setbacks, see {@link SetbackGovernor}). O(1).
     */
    void noteTeleportAnswers() {
        long processed = session.context().teleportAnswers() + session.context().unansweredTeleports();
        if (processed != seenTeleportAnswers) {
            seenTeleportAnswers = processed;
            // Before the flight ends: the main thread that sees it ended sees which ticks came before.
            PredictionChecks prediction = session.check(PredictionChecks.class);
            if (prediction != null) {
                prediction.teleportProcessed();
            }
            governor.processed();
            flight.processed(processed);
        }
    }

    /**
     * Main thread, right after one of our teleports to the safe position (or a Blink setback) went out: in flight
     * until the client has processed its {@code S08} ({@link SetbackFlight}). The server queued that {@code S08} on the
     * connection's event loop during the teleport, so this task runs after it was written (and seen by the
     * context's teleport queue): it is the newest one there. One task per setback.
     */
    void onItsWay() {
        long serial = flight.sent();
        ChannelHelper.runInEventLoop(session.user().getChannel(), () -> {
            long processed = session.context().teleportAnswers() + session.context().unansweredTeleports();
            flight.written(serial, processed + session.context().pendingTeleports(), processed);
        });
    }

    /** Setbacks done after confirmed movement cheating. */
    int sent() {
        return sent.get();
    }

    /** Main thread ({@code /ac info}): where the requested setbacks went. */
    String outcomes() {
        return "requested " + requests + "; not sent: loop limit " + held + ", no safe position "
                + noSafe + ", target in flight " + inFlight + ", target stale " + stale
                + ", cancelled by a plugin " + cancelled + ", exempt " + exempt
                + ", would lift out of a fall " + lift
                + "; loop limit reached " + governor.stalls() + " times";
    }

    /** Main thread. */
    void setSafe(World world, double x, double y, double z) {
        safePlace.put(world, x, y, z);
    }

    /** Main thread: the last safe position in {@code world}, written into {@code into}; false if there is none. */
    boolean safe(World world, Location into) {
        if (!safePlace.in(world)) {
            return false;
        }
        into.setWorld(world);
        into.setX(safePlace.x());
        into.setY(safePlace.y());
        into.setZ(safePlace.z());
        return true;
    }
}
