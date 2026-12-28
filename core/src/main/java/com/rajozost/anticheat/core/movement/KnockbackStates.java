package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * The states a knockback may have left a client in whose start was only known to within a slack. An {@code S12} replaces
 * the motion, so whatever was not known of it is gone: in the open the tick leaves the server's velocity plus one of a few
 * inputs, and where it started from only moves its end. Each input that ends as far from the sent position as the start
 * may be off is kept, and the next tick starts from all of them and is judged as exactly as after a known start. Only
 * where no block, liquid or ladder is in reach. If no input gets there, the client did not take the knockback whole.
 */
final class KnockbackStates {

    private final Choice chosen;
    private final ClientState client;
    private final InputSearch search;
    private final Verdict verdict;
    private final TickStart from;

    private final PlayerPhysics end = new PlayerPhysics();
    /** Most states kept: every key with each sine table. */
    static final int MAX = 27;
    private final PlayerPhysics[] ends = new PlayerPhysics[MAX];
    private int count;
    /** Every input was played, and those that fit are all kept. */
    private boolean all;
    /** How far the closest input ends from every place the client may have been. */
    private double least;
    private boolean ground;
    private double near;

    KnockbackStates(Choice chosen, ClientState client, InputSearch search, Verdict verdict, TickStart from) {
        this.chosen = chosen;
        this.client = client;
        this.search = search;
        this.verdict = verdict;
        this.from = from;
    }

    /** After the search of a tick, before the client is followed. */
    void find(BlockStates w, ClientTick t, int touched) {
        all = false;
        count = 0;
        if (!from.fuzzy || !t.exact || t.velocity == 0 || t.velocityAdds || t.velAlts > 0 || touched != 0
                || from.motionSlack >= Margins.MAX_SLACK && t.velocity != 2 || from.pistons != 0 || t.ghosts != 0 || t.reset
                || t.maybeAnswer || t.noJudge || t.besideVehicle || t.mayFly() || client.resetUnsure
                || search.runs.capped
                || t.depthStrider < 0 || Protocols.newerThan18(t.protocol)) {
            return;
        }
        if (t.velocity != 2 && (!chosen.usedVelocity || search.velScores[0] <= verdict.tolerance)) {
            // It may not have had it yet.
            return;
        }
        PlayerPhysics start = search.start;
        near = from.posSlack + Margins.LANDED;
        ground = client.lastReportedGround;
        if (start.inWeb || start.inWater || start.inLava || start.onLadder || start.bounced || !open(w, t)) {
            return;
        }
        boolean was = start.onGround;
        start.onGround = ground;
        all = !search.reach.edgeMayHold(w, t);
        least = Double.MAX_VALUE;
        for (int k = 0; k <= Math.min(t.attacks, InputRun.MAX_SLOWDOWNS) && all; k++) {
            for (int trig = 0; trig <= 2 && all; trig++) {
                keys(w, t, k, trig);
            }
        }
        start.onGround = was;
    }

    private void keys(BlockStates w, ClientTick t, int slowdowns, int trig) {
        int effects = search.runs.effCombo;
        for (int s = 0; s <= (t.speedEither ? 1 : 0); s++) {
            boolean sprint = t.sprinting == (s == 0);
            for (int e = 0; e < t.effects(); e++) {
                search.runs.effCombo = e;
                for (int item = t.itemUse == 1 ? 1 : 0; item <= (t.itemUse == 0 ? 0 : 1); item++) {
                    for (int n = 0; n < 9; n++) {
                        search.runs.run(w, t, end, true, slowdowns, trig, sprint, item == 1, InputRun.NO_JUMP, n);
                        note(t);
                        if (ground) {
                            search.runs.run(w, t, end, true, slowdowns, trig, sprint, item == 1, InputRun.JUMP, n);
                            note(t);
                        }
                    }
                }
            }
        }
        search.runs.effCombo = effects;
        all &= !search.runs.capped;
    }

    /** {@link #end}: one input's. */
    private void note(ClientTick t) {
        if (end.uncertain || end.edged) {
            all = false;
            return;
        }
        double dx = end.x - t.x;
        double dy = end.y - t.y;
        double dz = end.z - t.z;
        // On flat ground the height it started from is known.
        double h = Math.sqrt(dx * dx + dz * dz + (ground ? 0.0D : dy * dy));
        double beyond = Math.max(0.0D, h - near);
        double off = ground ? Math.sqrt(beyond * beyond + dy * dy) : beyond;
        least = Math.min(least, off);
        if (off > Margins.LANDED || end.onGround != t.onGround) {
            return;
        }
        for (int i = 0; i < count; i++) {
            if (TieEnds.divergence(ends[i], end) == 0.0D) {
                return;
            }
        }
        if (count == ends.length) {
            all = false;
            return;
        }
        if (ends[count] == null) {
            ends[count] = new PlayerPhysics();
        }
        ends[count++].copyFrom(end);
    }

    /**
     * Whether nothing but air is where the client may have been in the tick, and, if it stood on the ground, flat ground
     * under every place it may have started from.
     */
    private boolean open(BlockStates w, ClientTick t) {
        PlayerPhysics s = search.start;
        double r = PlayerPhysics.HALF_WIDTH + near;
        int floorY = PlayerPhysics.floor(s.y) - 1;
        if (w.solids() != null || ground && (s.y != floorY + 1 || !Surroundings.openGround(w, floorY, PlayerPhysics.floor(s.x - r),
                PlayerPhysics.floor(s.x + r), PlayerPhysics.floor(s.z - r), PlayerPhysics.floor(s.z + r), floorY + 2))) {
            return false;
        }
        int y0 = ground ? PlayerPhysics.floor(Math.min(s.y, t.y)) : PlayerPhysics.floor(Math.min(s.y, t.y) - near) - 1;
        int y1 = PlayerPhysics.floor(Math.max(s.y, t.y) + near + PlayerPhysics.HEIGHT);
        int x1 = PlayerPhysics.floor(Math.max(s.x, t.x) + r);
        int z1 = PlayerPhysics.floor(Math.max(s.z, t.z) + r);
        for (int x = PlayerPhysics.floor(Math.min(s.x, t.x) - r); x <= x1; x++) {
            for (int z = PlayerPhysics.floor(Math.min(s.z, t.z) - r); z <= z1; z++) {
                if (w.borderWall(x, z) != 0) {
                    return false;
                }
                for (int y = y0; y <= y1; y++) {
                    int b = w.state(x, y, z);
                    if (b != 0 && (!BlockEffects.one(b) || !BlockEffects.open(w, b))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** Once the client is followed. */
    void follow(ClientTick t) {
        if (!all) {
            return;
        }
        if (count == 0) {
            if (least > Margins.EPSILON) {
                verdict.judged = true;
                verdict.shifted = false;
                verdict.tolerance = Margins.EPSILON;
                verdict.offset = least;
            }
            return;
        }
        client.state.copyFrom(ends[0]);
        client.state.x = t.x;
        client.state.y = t.y;
        client.state.z = t.z;
        for (int i = 1; i < count; i++) {
            client.setStart(i - 1, ends[i], t);
        }
        client.altStartCount = count - 1;
        client.altLearning = false;
        client.settle = count == 1 ? Margins.SETTLED : 0;
        client.motionSlack = 0.0D;
        client.otherStart = 0;
        client.groundUnsure = false;
        client.webUnsure = false;
    }
}
