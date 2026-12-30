package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * The look the client sends: BadPacketsC, a pitch the mouse cannot reach; D, the same look twice; V, a yaw that jumps a
 * whole turn.
 */
final class LookRules {

    /** V: a turn this big in one tick that lands within {@link #WRAP_RESIDUE} of a whole turn. */
    private static final double WRAP_MIN_TURN = 320.0D;
    /** V: the turn minus the nearest whole multiple of 360 degrees, and the quiet tick before it. */
    private static final double WRAP_RESIDUE = 30.0D;
    /** V: a wrapped yaw lies within one turn of 0. */
    private static final double WRAP_MAX_YAW = 360.0D;

    private final PacketRule values;
    private final PacketRule repeats;
    private final PacketRule wraps;
    private final TickGaps gaps;
    private boolean known;
    private float lastYaw;
    private float lastPitch;
    /** The last rotation came in a packet that may have been a use rotation (1.17+, {@link PlayerContext#tickMaybeUse}). */
    private boolean lastMaybeUse;
    /** The pitch of the last teleport answer (what the client holds until a frame with focus clamps it). */
    private float teleportPitch = Float.NaN;
    /** The yaw turn of the previous tick-ending flying packet (0 for a tick without a look), if known. */
    private boolean turnKnown;
    private double lastTurn;

    LookRules(PacketRule values, PacketRule repeats, PacketRule wraps, TickGaps gaps) {
        this.values = values;
        this.repeats = repeats;
        this.wraps = wraps;
        this.gaps = gaps;
    }

    void onTeleport(float pitch) {
        teleportPitch = pitch;
    }

    /** {@code all}: also C and D, not V alone. */
    void onTick(PlayerContext player, boolean maybeUse, boolean forced, boolean riding, boolean all) {
        boolean still = forced || riding;
        if (!player.tickHadLook()) {
            if (forced) {
                // A respawned player reports from 0/0; the teleport rotation was not reported by a tick.
                known = false;
            }
            turnKnown = !still;
            lastTurn = 0.0D;
            return;
        }
        float yaw = player.self().yaw();
        float pitch = player.self().pitch();
        if (all && known && !still) {
            judgeLook(player, yaw, pitch);
        }
        // The mouse adds to rotationYaw without bound and nothing in 1.8.9 wraps it outside a teleport, so a whole-turn
        // jump from a quiet tick is a rotation computed in [-180, 180] (atan2) and sent as is. A frame that hangs is the
        // exception: MouseHelper adds up the mouse meanwhile and one tick gets all of it.
        double turn = (double) yaw - lastYaw;
        boolean judged = known && !still && !player.camera().cameraAwayThisTick();
        if (judged && turnKnown && !gaps.afterGap()) {
            double turns = Math.rint(turn / 360.0D);
            double residue = turn - turns * 360.0D;
            boolean wrapped = Math.abs(turn) > WRAP_MIN_TURN && Math.abs(residue) < WRAP_RESIDUE
                    && Math.abs(lastTurn) < WRAP_RESIDUE && Math.abs(yaw) < WRAP_MAX_YAW;
            wraps.judge(player, wrapped ? String.format("yaw jumped %.3f to %.3f (%.0f whole turns, %.3f left), the "
                    + "client never wraps its yaw", turn, yaw, turns, residue) : null);
        }
        turnKnown = judged;
        if (judged) {
            lastTurn = turn;
        }
        known = true;
        lastYaw = yaw;
        lastPitch = pitch;
        lastMaybeUse = maybeUse;
    }

    private void judgeLook(PlayerContext player, float yaw, float pitch) {
        // Entity.setAngles clamps the pitch in every frame with focus; only a teleport sets one beyond +-90, which the
        // client then reports unchanged until the next frame with focus clamps it.
        if (Math.abs(pitch) > 90.0F && pitch != teleportPitch) {
            values.fail(player, String.format("pitch %.3f (the mouse clamps it to +-90)", pitch));
        }
        if (yaw != lastYaw || pitch != lastPitch) {
            repeats.pass();
        } else if (!lastMaybeUse) {
            repeats.fail(player, String.format("rotation %.3f/%.3f sent again unchanged", yaw, pitch));
        }
    }
}
