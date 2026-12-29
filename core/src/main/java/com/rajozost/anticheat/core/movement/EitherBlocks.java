package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * Questions whose answer hangs on blocks the client may have as either of two states ({@link DigView}): asked with
 * both, by {@link MovementPredictor} and {@link StartSearch}.
 */
final class EitherBlocks {

    private final DigView dig;
    private final InputSearch search;
    /** The chosen input as the search played it, and in another world. */
    private final PlayerPhysics one = new PlayerPhysics();
    private final PlayerPhysics other = new PlayerPhysics();

    /** Ticks a client gets to land {@link #CLEAN} times in a row after an {@link #unsure} one, before it is judged as it is. */
    private static final int LEARN_TICKS = 16;
    private static final int CLEAN = 2;
    private int learn;
    private int clean;
    /** How far the motion followed may be off, if it is that of the wrong blocks. */
    private double wrongBy;
    /** The last time to learn ended before the client landed {@link #CLEAN} times. */
    private boolean spent;

    EitherBlocks(DigView dig, InputSearch search) {
        this.dig = dig;
        this.search = search;
    }

    /** {@link Surroundings#nearLiquid} at {@code p}: where the client may swim, the jump key matters. */
    boolean nearLiquid(PlayerPhysics p) {
        boolean near = Surroundings.nearLiquid(dig, p);
        if (!near && dig.touched > 0) {
            dig.air = !dig.air;
            near = Surroundings.nearLiquid(dig, p);
            dig.air = !dig.air;
        }
        return near;
    }

    /** Whether there may be a ladder or vine where {@code p} ended: it lifts the player off a wall after the move. */
    boolean endsOnLadder(PlayerPhysics p) {
        boolean ladder = p.around.endsOnLadder(dig);
        if (!ladder && dig.touched > 0) {
            dig.air = !dig.air;
            ladder = p.around.endsOnLadder(dig);
            dig.air = !dig.air;
        }
        return ladder;
    }

    /** {@link #endsOnLadder}, or it would where the client ended: a 1.14+ one climbs there by the jump key alone. */
    boolean liftedAt(PlayerPhysics end, ClientTick t) {
        if (endsOnLadder(end) || t.protocol < Protocols.V1_14) {
            return endsOnLadder(end);
        }
        double x = end.x;
        double y = end.y;
        double z = end.z;
        end.x = t.x;
        end.y = t.y;
        end.z = t.z;
        boolean there = endsOnLadder(end);
        end.x = x;
        end.y = y;
        end.z = z;
        return there;
    }

    /** Whether {@code p} may have ended in a cobweb: with either state of the blocks there, or one is not known. */
    boolean mayEndInWeb(PlayerPhysics p) {
        boolean air = dig.air;
        dig.air = false;
        boolean web = p.inside.webAt(dig) != 0;
        dig.air = true;
        web |= p.inside.webAt(dig) != 0;
        dig.air = air;
        return web;
    }

    /**
     * After the search: the tick met blocks that make a difference to it, and neither world it was played in need be the
     * client's (they do not change together), or the position does not tell which one is: the client left it out, or
     * its start is only known to within a slack ({@code fuzzy}).
     */
    boolean unsure(ClientTick t, boolean fuzzy) {
        if (dig.touched == 0 || dig.groups < 2 && t.exact && !fuzzy) {
            return false;
        }
        double before = learn > 0 ? wrongBy : 0.0D;
        wrongBy = Margins.MAX_SLACK;
        if (dig.groups > 1 && search.bestScore > Margins.LANDED || dig.groups > 2) {
            // An input that was not the closest may land in a mix, or there are too many mixes to play.
            return true;
        }
        wrongBy = before;
        search.runChosen(dig, t, one);
        boolean differs = differs(t, true, false);
        if (dig.groups == 2) {
            differs |= differs(t, false, true);
            differs |= differs(t, true, true);
        }
        return differs;
    }

    /**
     * After every tick. {@code unsure}: the motion followed after it may be that of the wrong blocks, and goes on being so
     * until the client lands {@link #CLEAN} times in a row, for {@link #LEARN_TICKS} at most. A client that did not is
     * judged as it is until it does: one that moves as it likes beside a block it digs is unsure in every tick.
     * Returns whether the motion may be the wrong one now.
     */
    boolean follow(boolean unsure, Verdict verdict, ClientTick t) {
        if (learn == 0 && unsure && !spent) {
            learn = LEARN_TICKS;
            clean = 0;
            return true;
        }
        if (t.exact) {
            clean = !unsure && verdict.offset <= Margins.LANDED ? clean + 1 : 0;
        }
        if (clean >= CLEAN) {
            learn = 0;
            spent = false;
        } else if (learn > 0 && (t.exact || unsure) && --learn == 0) {
            spent = true;
        }
        return learn > 0;
    }

    /** The motion is known, whichever blocks the client had. */
    void known() {
        learn = 0;
        spent = false;
    }

    /** Whether the tick misses by more than the wrong blocks' motion explains. */
    boolean missed(Verdict verdict) {
        return verdict.judged && verdict.offset > verdict.tolerance + wrongBy;
    }

    double wrongBy() {
        return wrongBy;
    }

    /**
     * After a tick followed to a sent position that it reached with none of the blocks: the correction fits each of the
     * worlds, and each leaves another motion (water slows a move, air hardly), a start of the next tick too. So it is
     * after one that ended there with blocks that do not change together: a mix of them the search does not play may
     * have as well.
     */
    void eitherMotion(ClientTick t, ClientState client, Verdict verdict, TickStart from) {
        boolean mixed = dig.groups > 1 && verdict.offset <= Margins.EPSILON;
        if (dig.touched == 0 || !mixed && (verdict.strict || from.pinned || verdict.offset <= Margins.LANDED)
                || client.settle == 0 || client.altStartCount > 0) {
            return;
        }
        double apart = 0.0D;
        boolean air = dig.air;
        for (int i = 1; i < (dig.groups < 2 ? 2 : 4); i++) {
            dig.air = air == ((i & 1) == 0);
            dig.split = i > 1;
            double d = corrected(t) && !other.uncertain ? TieEnds.divergence(client.state, other) : 0.0D;
            if (d > 0.0D) {
                client.setStart(client.altStartCount++, other, t);
                apart = Math.max(apart, d);
            }
        }
        dig.split = false;
        dig.air = air;
        if (apart > 0.0D) {
            client.altLearning = client.settle < Margins.SETTLED;
            client.settle = client.altLearning ? client.settle : 0;
            client.motionSlack = Math.min(Margins.MAX_SLACK, Math.max(client.motionSlack, apart));
        }
    }

    /** The chosen input as {@link #other}, corrected to end where the client did: whether it does. */
    private boolean corrected(ClientTick t) {
        search.runChosen(dig, t, other);
        double dx = t.x - other.x;
        double dy = t.y - other.y;
        double dz = t.z - other.z;
        other.corrX = Math.abs(dx) <= Margins.LANDED ? 0.0D : dx;
        other.corrY = Math.abs(dy) <= Margins.LANDED ? 0.0D : dy;
        other.corrZ = Math.abs(dz) <= Margins.LANDED ? 0.0D : dz;
        search.runChosen(dig, t, other);
        // The next one played as it starts without one.
        other.corrX = 0.0D;
        other.corrY = 0.0D;
        other.corrZ = 0.0D;
        return InputSearch.distance(t, other) <= Margins.LANDED;
    }

    boolean learning() {
        return learn > 0;
    }

    /** Whether the chosen input ends otherwise than {@link #one} in another of the worlds. */
    private boolean differs(ClientTick t, boolean flip, boolean split) {
        boolean air = dig.air;
        dig.air = air != flip;
        dig.split = split;
        search.runChosen(dig, t, other);
        dig.split = false;
        dig.air = air;
        if (one.uncertain || other.uncertain) {
            wrongBy = Margins.MAX_SLACK;
            return true;
        }
        double x = Math.abs(one.x - other.x) + Math.abs(one.motionX - other.motionX);
        double y = Math.abs(one.y - other.y) + Math.abs(one.motionY - other.motionY);
        double z = Math.abs(one.z - other.z) + Math.abs(one.motionZ - other.motionZ);
        wrongBy = Math.min(Margins.MAX_SLACK, Math.max(wrongBy, Math.sqrt(x * x + y * y + z * z)));
        return TieEnds.divergence(one, other) > 0.0D
                || !MoveReach.within(one.x - other.x, one.y - other.y, one.z - other.z, Margins.LANDED);
    }
}
