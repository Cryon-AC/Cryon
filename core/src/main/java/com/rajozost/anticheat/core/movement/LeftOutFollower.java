package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * {@link TickFollower} after a tick whose position the client left out: near the last one it sent, no more is known.
 */
final class LeftOutFollower {

    private static final double DRAG = TickFollower.DRAG;
    /** A face this near the box is one it touches: a teleport's box may be an ulp past it. */
    private static final double ROUNDING = 1.0E-6D;

    private final DigView dig;
    private final EitherBlocks blocks;
    private final WebHold webs;
    private final Choice chosen;
    private final ClientState client;
    private final InputSearch search;
    private final TeleportStart teleports;
    private final Verdict verdict;
    private final TickStart from;

    LeftOutFollower(DigView dig, EitherBlocks blocks, WebHold webs, Choice chosen, ClientState client, InputSearch search,
            TeleportStart teleports, Verdict verdict, TickStart from) {
        this.dig = dig;
        this.blocks = blocks;
        this.webs = webs;
        this.chosen = chosen;
        this.client = client;
        this.search = search;
        this.teleports = teleports;
        this.verdict = verdict;
        this.from = from;
    }

    /**
     * After a tick whose position the client left out: {@link ClientState#state} becomes the chosen tick, within {@link
     * ClientState#posSlack}.
     */
    void follow(BlockStates w, ClientTick t) {
        double startSlack = from.posSlack;
        // Judged as how far beyond the 0.03 sphere around the last sent position the closest tick ends.
        verdict.offset = Math.max(0.0D, verdict.score - (chosen.end.onGround == t.onGround ? 0.0D : search.groundTie));
        verdict.groundMismatch = chosen.end.onGround != t.onGround;
        client.state.copyFrom(chosen.end);
        client.settle = 0;
        double unsure = client.answerGap > 0.0D ? besideAnswer() : 0.0D;
        if (from.pistons == 0 && startedAtSent(startSlack) && shownMotion(w, t, startSlack)) {
            shown(w, t, startSlack, unsure);
        } else {
            hidden(w, t, startSlack, unsure);
        }
        if (search.reach.cornerHides(t, from) || search.reach.edgeHides(w, t, from)
                && search.reach.edgeHidesAll(w, t, from)) {
            client.motionSlack = Margins.MAX_SLACK;
        }
        PlayerPhysics end = client.state;
        if (end.box.overlaps() != 0 && !end.walls.sweepFree(w, end.x, end.y, end.z, ROUNDING)) {
            end.box.unsure();
        }
    }

    /**
     * The position this one is near is the one it was left out after: the last sent one or a teleport's place. Returns
     * how far off that may be: near the last sent one, a client whose tick passed the teleport's place may still have
     * been there.
     */
    private double besideAnswer() {
        if (MoveReach.within(chosen.end.x - client.sentX, chosen.end.y - client.sentY, chosen.end.z - client.sentZ,
                client.omit)) {
            return teleports.passingCount > 0 ? client.answerGap : 0.0D;
        }
        if (client.toAnswer(chosen.end.x, chosen.end.y, chosen.end.z) <= client.omit * client.omit) {
            client.sentX = client.answerX;
            client.sentY = client.answerY;
            client.sentZ = client.answerZ;
        }
        return 0.0D;
    }

    /**
     * The move shows the motion behind it, whatever it was before: after the tick it is the move times the friction (0
     * on an axis a block stopped). The client moved from within the slack of the last sent position to within the
     * threshold of it, so that is the start, with no motion but what the move can hide. 1.9+: ticks before it may have
     * been left out too, and others push the player after the move.
     */
    private void shown(BlockStates w, ClientTick t, double startSlack, double unsure) {
        client.state.x = client.sentX;
        client.state.y = client.sentY;
        client.state.z = client.sentZ;
        client.state.motionX = 0.0D;
        client.state.motionY = t.own.fallsOn(0.0D);
        client.state.motionZ = 0.0D;
        client.posSlack = client.omit + unsure;
        boolean pushed = Protocols.newerThan18(t.protocol);
        double longest = client.omit + unsure + (t.ghosts > 0 ? Math.max(startSlack, client.omit) : startSlack);
        // A sneak that holds the player at an edge keeps the motion behind it. The floor is looked at now: a block
        // placed before the next position hides the edge (bridging), and a block that may be dug is one or none.
        boolean atEdge = (t.sneaking || search.start.sneaking || t.sneakEither)
                && (!client.plainFloorUnder(w) || dig.touched > 0);
        double edge = chosen.end.onGround && atEdge ? Margins.EDGE_SLACK : 0.0D;
        if (edge > 0.0D && chosen.end.edged) {
            // A knockback behind it is far more than the keys' motion.
            client.state.motionX = chosen.end.motionX;
            client.state.motionZ = chosen.end.motionZ;
        }
        client.motionSlack = DRAG * longest + edge;
        if (t.velocity != 0 && chosen.startGround && atEdge) {
            // A knockback or explosion it may have taken in this very tick is held there whole.
            client.motionSlack = Margins.MAX_SLACK;
        }
        if (pushed) {
            client.motionSlack = Math.max(client.motionSlack, 2.0D * client.omit + 0.08D);
        }
        // The friction is that of the ground before the tick, the bound is used where it is still the same floor.
        client.leftOutMove = chosen.startGround && chosen.end.onGround && !pushed && edge == 0.0D ? longest : -1.0D;
        inWeb(w, t, startSlack);
        client.addFallSlack(client.posSlack);
    }

    /** A cobweb the tick started in cleared its motion. */
    private void inWeb(BlockStates w, ClientTick t, double startSlack) {
        if (webs.clears(w, search.start, chosen.end, startSlack)) {
            client.motionSlack = 0.0D;
            client.leftOutMove = -1.0D;
            webs.sink(w, client, t, search.start, chosen.end, startSlack);
        }
    }

    /** The motion goes on from the closest tick's, off by what its move may have hidden. */
    private void hidden(BlockStates w, ClientTick t, double startSlack, double unsure) {
        double slack = client.motionSlack * Margins.SLACK_DECAY;
        double mx = chosen.end.x - search.start.x;
        double my = chosen.end.y - search.start.y;
        double mz = chosen.end.z - search.start.z;
        if (verdict.offset > 0.0D) {
            // No legit tick ends where the client must be: continue from the last sent position.
            client.state.x = client.sentX;
            client.state.y = client.sentY;
            client.state.z = client.sentZ;
        }
        double dx = client.state.x - client.sentX;
        double dy = client.state.y - client.sentY;
        double dz = client.state.z - client.sentZ;
        client.posSlack = client.omit + unsure + Math.sqrt(dx * dx + dy * dy + dz * dz);
        client.addFallSlack(client.posSlack);
        client.motionSlack =
                Math.max(slack, 2.0D * client.omit + unsure + 0.08D + Math.sqrt(mx * mx + my * my + mz * mz));
        inWeb(w, t, startSlack);
        if (search.start.inWater || search.start.inLava || Surroundings.liquidWithin(w, search.start, startSlack)) {
            // In a liquid an input against a wall climbs out (0.3 up after the move), one that stays clear does
            // not: within the 0.03 the client may have done either. Only from a start that may have been in one
            // (EntityLivingBase.moveEntityWithHeading tests isInWater before the move), not merely beside one.
            client.otherStart = ClientState.OTHER_LIFT;
            client.liftedY = chosen.end.movedInLiquid() ? chosen.end.otherMotionY : PlayerPhysics.LIFT;
        } else if ((chosen.end.onLadder || blocks.endsOnLadder(chosen.end))
                && (t.protocol >= Protocols.V1_14 || !search.start.walls.sweepFree(w, chosen.end.x, chosen.end.y,
                        chosen.end.z, startSlack + 2.0D * client.omit))) {
            // On a ladder too: a wall within reach of the inputs that stay within the 0.03 climbs, or not. 1.14+ climb
            // by the jump key alone.
            client.otherStart = ClientState.OTHER_LIFT;
            client.liftedY = chosen.end.otherMotionY;
        }
        if (chosen.end.flying && search.start.inWeb) {
            // Flying in a cobweb a position shows 0.05 of the vertical motion, which outlives the web: up to the
            // whole fly lift (flySpeed x 3 / 0.4) is hidden in the 0.03 a position may be left out for.
            client.motionSlack = Math.max(client.motionSlack, 7.5D * t.flySpeed + 2.0D * client.omit);
        }
    }

    /**
     * True unless a teleport moved the client since the last position it sent: 1.8.9 measures the 0.03 from that
     * position, so a tick that walked back from the teleport to it is left out too, however far it went.
     */
    private boolean startedAtSent(double startSlack) {
        return MoveReach.within(search.start.x - client.sentX, search.start.y - client.sentY, search.start.z
                - client.sentZ, startSlack + Margins.LANDED);
    }

    /**
     * True if a tick's move shows the motion behind it: no liquid, ladder, slime or flight on either end, and no block
     * not known (1.9+ no cobweb either; before, one only leaves less than the move). Nor a sneak that may have held it
     * at an edge in the air (1.16.2+): a knockback goes on behind it.
     */
    private boolean shownMotion(BlockStates w, ClientTick t, double startSlack) {
        return !chosen.end.uncertain && !chosen.end.bounced && !chosen.end.flying && !search.start.flying
                && (!search.start.inWeb && !chosen.end.inWeb || !Protocols.newerThan18(t.protocol))
                && !search.start.inWater && !search.start.inLava && !chosen.end.inWater && !chosen.end.inLava
                        && !chosen.end.onLadder
                && !blocks.endsOnLadder(chosen.end) && !Surroundings.liquidWithin(w, search.start, startSlack)
                        && !client.liftsNear(w, startSlack + client.omit)
                && (chosen.end.onGround || !search.reach.edgeMayHold(w, t));
    }
}
