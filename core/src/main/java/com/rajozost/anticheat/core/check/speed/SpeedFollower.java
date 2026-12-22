package com.rajozost.anticheat.core.check.speed;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.wtap.SprintEchoes;
import com.rajozost.anticheat.core.movement.ClientSpeed;

/**
 * The movement speed attribute the client moves with ({@link ClientSpeed}), followed from one connection: the
 * {@code S20}s, new entities, its own sprint changes and the server's reported echoes of its flag byte, which set the
 * sprint flag without the modifier. Echoes are not guessed where the stream does not report them (old traces). The
 * owner passes its {@link PlayerContext.MotionListener} calls on and calls {@link #tick} first in every client tick.
 * Network thread; no allocation per tick.
 */
public final class SpeedFollower {

    private static final int SPEED = 1;

    private final ClientSpeed speed = new ClientSpeed();
    private final SprintEchoes echoes = new SprintEchoes();
    private boolean lastSprint;
    private long lastAcked = -1;

    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        // Speed and Slowness move the 1.8.9 client only through the S20 that follows (ClientSpeed).
        if (effectId == SPEED) {
            speed.speedEffect(player.latency().sentSequence(), amplifier + 1);
        }
    }

    public void onServerMovementSpeed(PlayerContext player, double base, long[] uuidMost, long[] uuidLeast,
                                      double[] amounts, int[] operations) {
        respawned(player);
        speed.attributes(player.latency().sentSequence(), base, uuidMost, uuidLeast, amounts, operations);
    }

    public void onServerSelfFlags(PlayerContext player, int flags) {
        echoes.onSelfFlags(flags, player.latency().sentSequence());
    }

    private void respawned(PlayerContext player) {
        speed.respawns(player.respawns(), player.respawnsOnly(), player.lastRespawnSeq(),
                player.latency().sentSequence());
    }

    public void tick(PlayerContext player) {
        long acked = player.latency().ackedSequence();
        respawned(player);
        boolean sprint = player.self().sprinting();
        boolean reported = player.selfFlagsReported();
        // A stop may be the server's sprint-off echo, which leaves the sprint modifier on, and a start its sprint-on
        // echo, which leaves it off.
        speed.tick(acked, sprint,
                reported && lastSprint && !sprint && echoes.possible(true, acked, lastAcked),
                reported && !lastSprint && sprint && echoes.possibleStart(true, acked, lastAcked));
        echoes.tickEnd(sprint, acked);
        lastSprint = sprint;
        lastAcked = acked;
    }

    /** The highest value a sprinting client may hold in this tick. */
    public double maxSprint() {
        return speed.maxSprint();
    }

    /**
     * The highest value a client that is not sprinting may hold in this tick: it still has the sprint modifier while
     * an S20 or a new entity of the server's put it there and it has not called {@code setSprinting} since.
     */
    public double maxWalk() {
        return speed.sprintEither(false) ? speed.maxSprint() : speed.maxWalk();
    }

    /** The client has certainly processed an S20: the values are its own (see {@link ClientSpeed#known()}). */
    public boolean known() {
        return speed.known();
    }
}
