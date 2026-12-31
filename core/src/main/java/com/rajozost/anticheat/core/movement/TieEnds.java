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
    /** Sneaking held one of them at an edge; after the search only with {@link ClientTick#sneakEither}. */
    boolean edged;
    /** The {@link PlayerPhysics#body} bits that any, and that all of the ticks have that end within the slack ({@link #near}). */
    int any;
    int all;
    private boolean slackHolds;
    /** Any of them may have sneaked or not ({@link ClientTick#sneakEither}): its pose is one of two in the next tick. */
    private boolean eitherPose;

    void begin(ClientTick t) {
        most = t.depthStrider < 0 ? ClientState.MAX_LEVEL_STARTS : ClientState.MAX_TIE_STARTS;
        eitherPose = t.sneakEither;
        any = 0;
        all = -1;
        slackHolds = false;
        clear();
    }

    /** A tick that ends as {@code p}, {@code within} the slack or not: if none does, each of them may be the client's. */
    void near(PlayerPhysics p, boolean within) {
        if (within && !slackHolds) {
            slackHolds = true;
            any = 0;
            all = -1;
        }
        if (within == slackHolds) {
            any |= p.body;
            all &= p.body;
        }
    }

    void clear() {
        edged = false;
        count = 0;
        overflow = false;
        spread = 0.0D;
    }

    /** Keeps {@code p} among {@link #ends} unless an equal state is kept already (or there is no room). */
    void keep(PlayerPhysics p) {
        edged |= p.edged;
        for (int i = 0; i < count; i++) {
            if (apart(ends[i], p) == 0.0D) {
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

    /** {@link #divergence}, but for a pose that the next tick is tried with either way. */
    double apart(PlayerPhysics a, PlayerPhysics b) {
        boolean upright = eitherPose && ((a.body | b.body) & Body.POSE) == Body.CROUCHING;
        return divergence(a, b, upright ? b.body & ~Body.POSE | a.body & Body.POSE : b.body);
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
