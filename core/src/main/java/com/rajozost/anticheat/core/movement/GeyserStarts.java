package com.rajozost.anticheat.core.movement;

/**
 * What {@link Geysers} make of the client at the end of its tick, for {@link MovementPredictor}. Where it is known whether
 * they pushed it, every start of the next tick goes on with that; where it is not (an eruption's start or end is on its
 * way, the client is at the edge of the column, two geysers push in an order nobody tells), each speed it may have is a
 * start of its own.
 */
final class GeyserStarts {

    private final ClientState client;
    /** A geyser may have pushed the client after its last tick. */
    private boolean pushed;

    GeyserStarts(ClientState client) {
        this.client = client;
    }

    /** Whether one may have before the tick that runs now. */
    boolean pushed() {
        return pushed;
    }

    /** At the end of the client's tick {@code t}; {@code world} gives both states of a block that has two. */
    void end(BlockStates world, ClientTick t) {
        pushed = false;
        if (Geysers.none(world, t.protocol) || !client.known) {
            return;
        }
        boolean exact = client.exact();
        double unsure = 0.0D;
        int starts = client.altStartCount;
        // One with no geyser near: most of the others are in the same place.
        PlayerPhysics clear = null;
        for (int i = starts; i >= 0; i--) {
            PlayerPhysics p = client.start(i);
            if (clear != null && p.x == clear.x && p.y == clear.y && p.z == clear.z) {
                continue;
            }
            double slack = t.exact && p.x == t.x && p.y == t.y && p.z == t.z ? 0.0D : client.posSlack + Geysers.HAIR;
            if (!p.thrown.near(world, slack)) {
                clear = p;
            } else if (p.thrown.find(world, slack)) {
                pushed = true;
                unsure = Math.max(unsure, push(p, t.fly != ClientFlight.WALKING, exact, exact ? 0.0D : client.motionSlack));
            }
        }
        client.opened(starts, exact);
        if (unsure > 0.0D) {
            client.settle = 0;
            client.motionSlack = Math.min(Margins.MAX_SLACK, client.motionSlack + unsure);
        }
    }

    /**
     * {@code flies}: it may fly, and no geyser moves it then. Returns by how much the client may be faster than any of the
     * starts.
     */
    private double push(PlayerPhysics p, boolean flies, boolean exact, double slack) {
        double least = flies ? p.motionY : p.thrown.least(p.motionY, slack);
        double most = p.thrown.most(p.motionY, slack);
        if (p == client.state && (client.otherStart & ClientState.OTHER_LIFT) != 0) {
            double lifted = flies ? client.liftedY : p.thrown.least(client.liftedY, slack);
            most += lifted == p.thrown.most(client.liftedY, slack) ? 0.0D : Geysers.FORCE;
            client.liftedY = lifted;
        }
        p.thrown.land(least, flies, slack);
        double reached = least;
        while (most > reached + Margins.LANDED && (exact || client.settle > 0)) {
            PlayerPhysics other = client.addStart(p);
            if (other == null) {
                break;
            }
            reached += Geysers.FORCE;
            other.motionY = reached;
        }
        return Math.max(0.0D, most - reached);
    }
}
