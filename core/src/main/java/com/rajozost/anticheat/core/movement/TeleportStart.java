package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * Where a tick starts after the server moved the client: a teleport's answer, one that may have been, or its own block
 * that put it back.
 */
final class TeleportStart {

    private final Choice chosen;
    private final ClientState client;
    private final InputSearch search;
    private final Verdict verdict;

    /** The ticks that ended where a teleport's answer was ({@link ClientTick#resetDoubt}). */
    private final PlayerPhysics[] passing = {new PlayerPhysics(), new PlayerPhysics()};
    int passingCount;
    private final PlayerPhysics passer = new PlayerPhysics();
    /** The upward motion of a player at rest on slime or a bed: from a tick's fall to none. */
    private static final double BOUNCE_AT_REST = 0.08D;

    TeleportStart(Choice chosen, ClientState client, InputSearch search, Verdict verdict) {
        this.chosen = chosen;
        this.client = client;
        this.search = search;
        this.verdict = verdict;
    }

    /**
     * The client answered an S08 before this tick ({@code NetHandlerPlayClient.handlePlayerPosLook}): it stands at the
     * answer's position, and an absolute axis cleared its motion. The rest goes on: its on-ground and cobweb from the
     * last move, the motion of a relative axis ({@code /tp ~ ~1 ~}), and with them what is known about them.
     */
    void teleport(BlockStates w, ClientTick t) {
        boolean setback = t.setbackGround != 0 && t.resetKeeps == 0;
        // Settled, or one of a few exactly known states: so are the on-ground and the cobweb the client keeps.
        boolean exactBefore = client.known
                && (client.settle >= Margins.SETTLED || client.altStartCount > 0 && !client.altLearning);
        boolean eitherOf = !setback && !exactBefore && t.resetKeeps == 0 && t.depthStrider >= 0
                && !Protocols.newerThan18(t.protocol) && !mayPass(t);
        client.resetUnsure = !eitherOf && !setback && !(client.known && t.resetKeeps != 0) && !exactBefore;
        boolean doubt = exactBefore && t.resetDoubt != ClientTick.ANSWER_SURE;
        passingCount = 0;
        if (doubt && t.resetDoubt == ClientTick.ANSWER_OR_TICK) {
            passing(w, t);
        }
        if (eitherOf) {
            fewStates(w);
        }
        client.sinceVelocity = Integer.MAX_VALUE;
        client.sentX = t.resetSentX;
        client.sentY = t.resetSentY;
        client.sentZ = t.resetSentZ;
        if (client.known && t.resetKeeps != 0 && client.posSlack > 0.0D) {
            // Kept from a position the client left out, which may have been in a cobweb that near or out of it.
            client.webUnsure |= client.state.inside.webNear(w, client.posSlack + Margins.LANDED);
        }
        client.posSlack = 0.0D;
        if (client.known && (t.resetKeeps & 2) != 0 && t.ghosts > 0 && client.state.footing.bounce(w) != 0) {
            // At rest on slime or a bed every tick bounces a little, and how many went by unseen is not known.
            client.settle = 0;
            client.motionSlack = Math.max(client.motionSlack, BOUNCE_AT_REST);
        }
        if (!client.known) {
            client.altStartCount = 0;
            client.state.motionX = 0.0D;
            client.state.motionY = 0.0D;
            client.state.motionZ = 0.0D;
            client.state.inWeb = false;
            client.state.onGround = false;
        }
        place(w, client.state, t);
        int kept = 0;
        for (int k = 0; k < client.altStartCount; k++) {
            PlayerPhysics a = client.altStarts[k];
            place(w, a, t);
            boolean same = t.resetKeeps == 0 && sameKept(a, client.state);
            for (int o = 0; o < kept && !same; o++) {
                same = t.resetKeeps == 0 && sameKept(a, client.altStarts[o]);
            }
            if (!same) {
                client.altStarts[k] = client.altStarts[kept];
                client.altStarts[kept++] = a;
            }
        }
        client.altStartCount = kept;
        // An absolute axis cleared the motion along it, whichever it was.
        client.otherStart = client.known
                ? client.otherStart & (t.resetKeeps & 1 | t.resetKeeps >> 1 & 2 | t.resetKeeps << 1 & ClientState.OTHER_LIFT) : 0;
        if (t.resetKeeps != 0) {
            if (!client.known || t.velocity != 0 && t.resetDoubt == ClientTick.ANSWER_OR_NEXT_TICK
                    || t.resetUnseen) {
                // One of the answers was a tick's, which may have taken the knockback: held at an edge it sneaked at, it
                // stood still with any key. Or ticks unseen before the teleport changed the motion.
                client.resetUnsure |= client.known;
                client.motionSlack = Margins.MAX_SLACK;
                client.settle = 0;
            }
        } else {
            client.motionSlack = 0.0D;
            // The answer to the check's own setback starts from a state the server set itself: the position (S08), the
            // motion (0, then the S12 sent after it, tried both ways until the transaction after it is answered) and an
            // on-ground that is tried both ways (ClientTick.SETBACK_GROUND) or in the air (ClientTick.SETBACK_AIR).
            // Nothing is left to learn, so it is strict from its first tick: learning it loosely let a cheat keep up to
            // LOOSE + slack a tick for the first SETTLED ticks after every setback, and the next setback started from
            // there (#78).
            client.settle = setback || (exactBefore || eitherOf && client.known) && kept == 0 ? Margins.SETTLED : 0;
        }
        if (eitherOf && !client.known) {
            // Nothing told yet whether it stood on the ground.
            client.altStart(client.altStartCount++).copyFrom(client.state);
            client.altStarts[0].onGround = true;
        }
        client.known = true;
        if (doubt && t.resetDoubt == ClientTick.ANSWER_OR_NEXT_TICK) {
            passing(w, t);
            // Or an earlier answer was that tick's: the client is then off the ground.
            passer.copyFrom(client.state);
            passer.onGround = false;
            keepStart(passer);
        }
        for (int i = 0; i < passingCount; i++) {
            keepStart(passing[i]);
        }
        if (t.resetDoubt != ClientTick.ANSWER_SURE && (!exactBefore && !eitherOf || passingCount > 0)) {
            client.answerX = t.resetX;
            client.answerY = t.resetY;
            client.answerZ = t.resetZ;
            client.answerGap = Math.sqrt(client.toAnswer(client.sentX, client.sentY, client.sentZ));
        }
    }

    /**
     * Whether the packet taken for the answer may have been a tick's that ended there, from a start not exactly known:
     * only of a client that stood there already, since no key moves it there to the bit ({@link #passing}).
     */
    private boolean mayPass(ClientTick t) {
        double near = client.posSlack + Margins.LANDED;
        return t.resetDoubt == ClientTick.ANSWER_OR_NEXT_TICK || t.resetDoubt != ClientTick.ANSWER_SURE
                && (client.known ? Math.abs(client.state.x - t.resetX) <= near
                        && Math.abs(client.state.z - t.resetZ) <= near : client.lost);
    }

    /**
     * The answer clears position and motion, so a 1.8 client whose last tick was not exactly known is in one of a few
     * exact states after it: its on-ground is the one it last reported, and the cobweb and the sprint of its last tick
     * are tried both ways where they may be either.
     */
    private void fewStates(BlockStates w) {
        client.sprintUnsure = !client.known;
        client.altStartCount = 0;
        client.altLearning = false;
        if (client.known) {
            client.state.onGround = client.lastReportedGround;
            client.webUnsure |= client.state.uncertain
                    || client.state.inside.webNear(w, client.posSlack + Margins.LANDED);
        } else {
            client.webUnsure = client.lost;
        }
    }

    /**
     * The ticks from {@link ClientState#state} and {@link ClientState#altStarts} that end exactly where the teleport
     * put the client, off the ground as an answer says: standing still after an earlier answer there, or a jump on the
     * spot back at a height it passed before. No key moves the client there, so none is tried.
     */
    private void passing(BlockStates w, ClientTick t) {
        for (int i = 0; i <= client.altStartCount; i++) {
            PlayerPhysics from = i == 0 ? client.state : client.altStarts[i - 1];
            if (Math.abs(from.x - t.resetX) > Margins.LANDED || Math.abs(from.z - t.resetZ) > Margins.LANDED) {
                continue;
            }
            for (int jump = from.onGround ? 1 : 0; jump >= 0 && passingCount < passing.length; jump--) {
                passer.copyFrom(from);
                search.prepareIdle(passer, t, false, client.lastSneaking, client.preferTrig);
                passer.crouched = from.sneaking;
                passer.jumpTicks = 0;
                passer.dry = false;
                passer.tick(w, 0, 0, jump == 1, false);
                passer.poses.endPose(w);
                passer.thrown.push(w);
                search.runs.simulations++;
                if (!passer.uncertain && Math.abs(passer.y - t.resetY) <= Margins.LANDED
                        && Math.abs(passer.x - t.resetX) <= Margins.LANDED
                                && Math.abs(passer.z - t.resetZ) <= Margins.LANDED
                        && (!passer.onGround || Protocols.legacy(t.protocol))) {
                    passer.x = t.resetX;
                    passer.y = t.resetY;
                    passer.z = t.resetZ;
                    passing[passingCount++].copyFrom(passer);
                }
            }
        }
    }

    /**
     * Another state the client may be in ({@link ClientState#altStarts}), as exactly known as {@link
     * ClientState#state}.
     */
    private void keepStart(PlayerPhysics p) {
        double d = TieEnds.divergence(client.state, p);
        boolean same = d == 0.0D;
        for (int i = 0; i < client.altStartCount && !same; i++) {
            same = TieEnds.divergence(client.altStarts[i], p) == 0.0D;
        }
        if (same) {
            return;
        }
        client.settle = 0;
        client.motionSlack = Math.max(client.motionSlack, Math.min(d, Margins.MAX_SLACK));
        if (client.altStartCount == client.altStarts.length) {
            client.altStartCount = 0;
            client.motionSlack = Margins.MAX_SLACK;
            return;
        }
        client.altStart(client.altStartCount++).copyFrom(p);
    }

    /**
     * The client may stand at {@link ClientTick#backX} now, or where it was: each state it may be in is a start at
     * both.
     */
    void putBack(ClientTick t) {
        boolean exact = client.settle >= Margins.SETTLED || client.altStartCount > 0 && !client.altLearning;
        int n = client.altStartCount;
        if (2 * n + 1 > client.altStarts.length) {
            // Too many states (the Depth Strider level not known): the place its move fits.
            if (t.backLikely) {
                client.state.place(t.backX, t.backY, t.backZ);
                for (int i = 0; i < n; i++) {
                    client.altStarts[i].place(t.backX, t.backY, t.backZ);
                }
            }
            return;
        }
        for (int i = 0; i <= n; i++) {
            PlayerPhysics p = client.altStart(client.altStartCount++);
            p.copyFrom(i == 0 ? client.state : client.altStarts[i - 1]);
            p.place(t.backX, t.backY, t.backZ);
        }
        if (exact) {
            client.settle = 0;
        } else {
            client.altLearning = true;
        }
    }

    /**
     * After a tick whose packet may have been the last teleport's answer ({@link ClientTick#maybeAnswer}): the client
     * then stands there without motion, and the tick was the packet taken for that answer before. If no tick ends there
     * as the client reported it, it was the answer.
     */
    void maybeAnswered(ClientTick t) {
        boolean ticked = verdict.offset <= verdict.tolerance && chosen.end.onGround == t.onGround;
        if (!ticked) {
            verdict.judged = false;
            verdict.groundMismatch = false;
            client.altStartCount = 0;
            client.altLearning = false;
            client.settle = Margins.SETTLED;
            client.motionSlack = 0.0D;
            stand(client.state, t);
            return;
        }
        if (client.settle >= Margins.SETTLED || client.altStartCount > 0 && !client.altLearning) {
            stand(passer, t);
            keepStart(passer);
        } else {
            client.motionSlack =
                    Math.max(client.motionSlack,
                    Math.min(Margins.MAX_SLACK, Math.sqrt(client.state.motionX * client.state.motionX
                    + client.state.motionY * client.state.motionY + client.state.motionZ * client.state.motionZ)));
        }
    }

    /** {@code p} is {@link ClientState#state} right after a teleport there. */
    private void stand(PlayerPhysics p, ClientTick t) {
        if (p != client.state) {
            p.copyFrom(client.state);
        }
        p.placed();
        p.motionX = 0.0D;
        p.motionY = 0.0D;
        p.motionZ = 0.0D;
        p.onGround = t.onGround;
        p.ySize = 0.0F;
        p.fallDistance = Float.NaN;
    }

    /** Two states a teleport that cleared the motion leaves alike. */
    private static boolean sameKept(PlayerPhysics a, PlayerPhysics b) {
        return a.onGround == b.onGround && a.inWeb == b.inWeb && Body.same(a.body, b.body);
    }

    private static void place(BlockStates w, PlayerPhysics s, ClientTick t) {
        s.place(t.resetX, t.resetY, t.resetZ);
        if ((t.resetKeeps & 1) == 0) {
            s.motionX = t.resetMotionX;
        }
        if ((t.resetKeeps & 2) == 0) {
            s.motionY = t.resetMotionY;
        }
        if ((t.resetKeeps & 4) == 0) {
            s.motionZ = t.resetMotionZ;
        }
        if (t.setbackGround == ClientTick.SETBACK_AIR) {
            s.onGround = false;
        }
        if (t.resetKeeps == 0) {
            // 1.7.10's setPositionAndRotation (the S08) clears ySize.
            s.ySize = 0.0F;
            if (w.table() == null) {
                s.fallDistance = Float.NaN;
            }
        }
    }
}
