package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * A tick that certainly starts in a cobweb leaves no motion of its own ({@code Entity.moveEntity} clears it once the web
 * has shortened the move), so the motion after it is known however little is known of the move: 1.8 clients and older.
 */
final class WebHold {

    private static final int WEB = 30;
    /** What a move up or down in powder snow is multiplied by ({@link ModernMove}). */
    static final double SNOW_UP = 1.5D;

    private final DigView dig;
    private final EitherBlocks blocks;
    /** The start of the tick being run is certainly in a cobweb. */
    private boolean held;
    /** The height after a tick whose position was left out is known, as is the one the next such tick starts at. */
    private boolean height;
    private boolean heightBefore;
    /** Every state the last tick may have left is at the same height. */
    private boolean level;

    WebHold(DigView dig, EitherBlocks blocks) {
        this.dig = dig;
        this.blocks = blocks;
    }

    /** Before the tick: {@code client} is what the last one left. */
    void begin(ClientState client, ClientTick t) {
        heightBefore = height;
        height = false;
        level = true;
        boolean web = client.state.inWeb;
        if (client.state.stuckIn == BlockTable.POWDER_SNOW && (web || client.webUnsure)) {
            // It takes the player up and down farther than the motion does, and what is not known of it as well.
            client.motionSlack = Math.min(Margins.MAX_SLACK, client.motionSlack * SNOW_UP);
        }
        for (int i = 0; i < client.altStartCount; i++) {
            PlayerPhysics other = client.altStart(i);
            web &= other.inWeb;
            level &= other.y == client.state.y && other.onGround == client.state.onGround;
        }
        held = client.known && web && !client.webUnsure && !client.resetUnsure && !t.reset && !t.back
                && !t.maybeAnswer && !t.mayFly() && !Protocols.newerThan18(t.protocol);
    }

    boolean held() {
        return held;
    }

    /**
     * In a cobweb or beside it when the tick started, and the client ended as neither: still not known which, nor
     * whether the motion is the move's or none.
     */
    boolean either(TickStart from, Verdict verdict) {
        return from.webUnsure && !verdict.strict && !from.pinned && dig.touched == 0 && verdict.offset > Margins.LANDED;
    }

    /** Whether the tick from {@code start} to {@code end} left no motion but gravity's. */
    boolean clears(BlockStates w, PlayerPhysics start, PlayerPhysics end, double slack) {
        return held && start.inWeb && !end.uncertain && !end.flying && !end.bounced && !start.inWater && !start.inLava
                && !end.inWater && !end.inLava && !blocks.endsOnLadder(end) && !climbs(w, end, slack)
                && !mayBeWet(start, slack) && gravity(w, end);
    }

    /** Whether the client may have been in a liquid within {@code slack} of {@code p}, whichever blocks it had. */
    private boolean mayBeWet(PlayerPhysics p, double slack) {
        boolean wet = Surroundings.liquidWithin(dig, p, slack);
        if (!wet && dig.touched > 0) {
            dig.air = !dig.air;
            wet = Surroundings.liquidWithin(dig, p, slack);
            dig.air = !dig.air;
        }
        return wet;
    }

    /** Whether the client may be on a ladder: {@code slack} from {@code p}, which is a left-out move from it. */
    private static boolean climbs(BlockStates w, PlayerPhysics p, double slack) {
        double m = slack + Protocols.movementThreshold(p.protocol) + Margins.LANDED;
        return Surroundings.climbWithin(w, p.x, p.y, p.z, m, m);
    }

    /** Whether gravity made the motion wherever within the threshold the tick ended: not in a chunk it may not have. */
    private static boolean gravity(BlockStates w, PlayerPhysics end) {
        double m = Protocols.movementThreshold(end.protocol) + Margins.LANDED;
        for (int side = 0; side < 4; side++) {
            if (!OpenHeight.falls(w, end.protocol, end.x + ((side & 1) == 0 ? m : -m), end.y,
                    end.z + ((side & 2) == 0 ? m : -m))) {
                return false;
            }
        }
        return true;
    }

    /**
     * After a tick whose position was left out: the client sinks the same whatever its keys are, unless it left the floor
     * (over an edge or by a jump), was knocked up or held on to a ladder.
     */
    void sink(BlockStates w, ClientState client, ClientTick t, PlayerPhysics start, PlayerPhysics end,
            double startSlack) {
        height = (startSlack == 0.0D ? level : heightBefore) && t.velocity == 0 && end.onGround == t.onGround
                && (end.onGround || !start.onGround) && !climbs(w, start, startSlack);
        if (height) {
            client.state.y = end.y;
        }
    }

    /**
     * After the move behind a teleport that kept a motion not known: a 1.14+ client takes along what held it, and a held
     * move leaves no motion but gravity's, where what was learned from it goes on. And one that sneaks its on-ground,
     * with which an edge may have held it with all of its motion.
     */
    void maybeKept(ClientState client, ClientTick t, InputSearch search) {
        if (!client.resetUnsure || t.resetKeeps == 0 || search.start.inWeb || !Protocols.modernCollision(t.protocol)) {
            return;
        }
        if (search.start.sneaking) {
            client.motionSlack = Margins.MAX_SLACK;
            client.settle = 0;
        }
        search.trial.copyFrom(search.start);
        search.trial.inWeb = true;
        search.runChosen(dig, t, search.trial);
        client.otherStart = 3 | ClientState.OTHER_LIFT;
        client.liftedY = search.trial.motionY;
    }

    /** After a tick followed to a sent position: the client's motion is known again. */
    void settle(BlockStates w, ClientState client, ClientTick t, PlayerPhysics start, PlayerPhysics end) {
        if (client.altStartCount == 0 && client.state.onGround == t.onGround && clears(w, start, end, client.posSlack)) {
            client.settle = Margins.SETTLED;
            client.motionSlack = 0.0D;
            client.otherStart = 0;
        }
    }

    /**
     * Whether {@code p} is in a cobweb wherever within {@code m} of it the client is: one of the blocks there reaches
     * that far into the box, whichever state a block that may be either has.
     */
    boolean sure(PlayerPhysics p, double m) {
        if (Protocols.newerThan18(p.protocol) || p.flying) {
            return false;
        }
        boolean air = dig.air;
        dig.air = false;
        boolean sure = webInside(p, m);
        dig.air = true;
        sure &= webInside(p, m);
        dig.air = air;
        return sure;
    }

    private boolean webInside(PlayerPhysics p, double m) {
        double in = 0.001D + m;
        int x1 = PlayerPhysics.floor(p.x + PlayerPhysics.HALF_WIDTH - in);
        int y1 = PlayerPhysics.floor(p.y + p.box.height() - in);
        int z1 = PlayerPhysics.floor(p.z + PlayerPhysics.HALF_WIDTH - in);
        for (int x = PlayerPhysics.floor(p.x - PlayerPhysics.HALF_WIDTH + in); x <= x1; x++) {
            for (int y = PlayerPhysics.floor(p.y + in); y <= y1; y++) {
                for (int z = PlayerPhysics.floor(p.z - PlayerPhysics.HALF_WIDTH + in); z <= z1; z++) {
                    int s = dig.state(x, y, z);
                    if (s != BlockStates.UNKNOWN && (s & BlockStates.OR_AIR) == 0 && s >>> 4 == WEB) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
