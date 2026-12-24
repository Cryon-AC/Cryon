package com.rajozost.anticheat.core.movement;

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

    /** Ticks a client gets to land {@link #CLEAN} times in a row after {@link #lost}, before it is judged as it is. */
    private static final int LEARN_TICKS = 8;
    private static final int CLEAN = 2;
    private int learn;
    private int clean;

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
        if (dig.groups > 1 && search.bestScore > Margins.LANDED) {
            // An input that was not the closest may land in a mix.
            return true;
        }
        search.runChosen(dig, t, one);
        boolean differs = one.uncertain || differs(t, true, false);
        if (!differs && dig.groups == 2) {
            differs = differs(t, false, true) || differs(t, true, true);
        }
        // More than two groups: too many mixes to play.
        return differs || dig.groups > 2;
    }

    /** After a tick that was {@link #unsure}: the motion followed may be that of the wrong blocks. */
    void lost() {
        learn = LEARN_TICKS;
        clean = 0;
    }

    /** Whether the followed motion may still be the wrong one, now also after this tick. */
    boolean learning(Verdict verdict, ClientTick t) {
        if (learn > 0 && t.exact) {
            learn--;
            clean = verdict.offset <= Margins.LANDED ? clean + 1 : 0;
            if (clean == CLEAN) {
                learn = 0;
            }
        }
        return learn > 0;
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
        return other.uncertain || InputSearch.divergence(one, other) > 0.0D
                || !InputSearch.within(one.x - other.x, one.y - other.y, one.z - other.z, Margins.LANDED);
    }
}
