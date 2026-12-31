package com.rajozost.anticheat.core.movement;

/**
 * Searches a tick with the other shapes a client's chests and anvils may have: up to 1.8 they collide with the bounds of
 * the last one it ray-traced or rendered ({@link BlockStates#sharedBounds}).
 */
final class SharedSearch {

    private final DigView dig;
    private final Choice chosen;
    private final InputSearch search;
    private final StartSearch starts;

    SharedSearch(DigView dig, Choice chosen, InputSearch search, StartSearch starts) {
        this.dig = dig;
        this.chosen = chosen;
        this.search = search;
        this.starts = starts;
    }

    /**
     * The other variants, one block kind at a time, while nothing landed exactly. True if not every mix was tried. Each
     * with a block that is changing there and gone, as the client may have either. All of them for a client that may be
     * held at the edge of one ({@link #heldAtEdge}).
     */
    boolean search(BlockStates w, ClientTick t) {
        double enough = heldAtEdge(t) ? -1.0D : Margins.LANDED;
        if (search.bestScore <= enough) {
            return false;
        }
        int touched = dig.shared;
        for (int g = 0; g < DigView.KINDS && search.bestScore > enough; g++) {
            if ((touched & 1 << g) == 0) {
                continue;
            }
            int keep = dig.bounds[g];
            boolean air = dig.air;
            for (int v = 0; v < DigView.VARIANTS[g] && search.bestScore > enough; v++) {
                if (v != keep) {
                    dig.bounds[g] = v;
                    starts.searchFlights(w, t);
                    if (dig.touched > 0 && search.bestScore > enough) {
                        dig.air = !air;
                        starts.searchFlights(w, t);
                        dig.air = air;
                    }
                }
            }
            dig.bounds[g] = keep;
        }
        dig.unpack(chosen.shared);
        dig.air = chosen.air;
        // Two kinds each with another variant: only one kind at a time was tried.
        return Integer.bitCount(touched) > 1 && search.bestScore > Margins.LANDED;
    }

    /**
     * True if it sneaked on the ground and went nowhere along an axis: over the edge of one variant any key ends there
     * and keeps its motion, over that of another none does.
     */
    private boolean heldAtEdge(ClientTick t) {
        return t.exact && t.sneaking && search.start.onGround
                && (Math.abs(t.x - search.start.x) <= Margins.LANDED || Math.abs(t.z - search.start.z) <= Margins.LANDED);
    }
}
