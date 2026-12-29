package com.rajozost.anticheat.core.movement;

/** The tried ticks that ended where the chosen one did, but in another state: the client may be in any of them. */
final class TieEnds {

    /** The states kept, the first {@link #count} of them. */
    final PlayerPhysics[] ends = new PlayerPhysics[ClientState.MAX_LEVEL_STARTS];
    int count;
    /** More such states than {@link #ends} holds: not every one is kept. */
    boolean overflow;
    /** The most kept in this tick. */
    int most;
    /** How far apart two of them, or one and the chosen, leave the motion at most ({@link #divergence}). */
    double spread;

    void clear() {
        count = 0;
        overflow = false;
        spread = 0.0D;
    }

    /** Keeps {@code p} among {@link #ends} unless an equal state is kept already (or there is no room). */
    void keep(PlayerPhysics p) {
        for (int i = 0; i < count; i++) {
            if (divergence(ends[i], p) == 0.0D) {
                return;
            }
        }
        if (count == most) {
            overflow = true;
            return;
        }
        if (ends[count] == null) {
            ends[count] = new PlayerPhysics();
        }
        ends[count++].copyFrom(p);
    }

    /** How different two ticks that ended in the same place leave the player: motion, or everything if on-ground. */
    static double divergence(PlayerPhysics a, PlayerPhysics b) {
        return divergence(a, b, b.body);
    }

    /** {@link #divergence} from {@code b} with {@code body}. */
    static double divergence(PlayerPhysics a, PlayerPhysics b, int body) {
        if (a.onGround != b.onGround || a.inWeb != b.inWeb || !Body.same(a.body, body)) {
            return Margins.MAX_SLACK;
        }
        double dx = a.motionX - b.motionX;
        double dy = a.motionY - b.motionY;
        double dz = a.motionZ - b.motionZ;
        double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return d <= Margins.LANDED ? 0.0D : d;
    }
}
