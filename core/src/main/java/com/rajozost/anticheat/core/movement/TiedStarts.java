package com.rajozost.anticheat.core.movement;

/**
 * After a followed tick: other inputs, or other boots, that may have ended in the same place with another motion. Each
 * is a start of the next tick ({@link ClientState#altStarts}), or the motion is not known.
 *
 * <p>{@code plainLanded}: the corrected tick ends where the client did, and nothing hides what motion it has behind
 * that. {@code exactStart}: the client told where the tick started.
 */
final class TiedStarts {

    private final EitherBlocks blocks;
    private final Choice chosen;
    private final ClientState client;
    private final InputSearch search;
    private final Verdict verdict;
    private final TickStart from;

    TiedStarts(EitherBlocks blocks, Choice chosen, ClientState client, InputSearch search, Verdict verdict,
            TickStart from) {
        this.blocks = blocks;
        this.chosen = chosen;
        this.client = client;
        this.search = search;
        this.verdict = verdict;
        this.from = from;
    }

    /** Another input may have ended here too, stopped or grazed by a wall this one met: it left another motion. */
    void besideWalls(BlockStates w, ClientTick t, double slack, boolean plainLanded) {
        int sides = search.faces & (WallProbe.FACE_X | WallProbe.FACE_Z);
        if (!plainLanded || chosen.end.uncertain || sides == 0) {
            return;
        }
        if (search.uncertainScore <= Margins.LANDED + slack) {
            // Another input may have been stopped here by a block not known: without its motion that way, and
            // lifted by it in a liquid or on a ladder.
            client.otherStart = sides;
            if (search.start.inWater || search.start.inLava || chosen.end.movedInLiquid() || chosen.end.onLadder
                    || blocks.endsOnLadder(chosen.end)) {
                client.otherStart |= ClientState.OTHER_LIFT;
                client.liftedY = chosen.end.otherMotionY;
            }
        }
        int graze = chosen.end.walls.grazes(w, search.start.x, search.start.z) & sides;
        for (int g = 1; g <= graze; g++) {
            if ((g & ~graze) != 0) {
                continue;
            }
            search.phase.corrX = 0.0D;
            search.phase.corrY = 0.0D;
            search.phase.corrZ = 0.0D;
            search.start.grazed = g;
            search.runChosen(w, t, search.phase);
            search.start.grazed = 0;
            double d = TieEnds.divergence(chosen.end, search.phase);
            if (d > 0.0D && InputSearch.distance(t, search.phase) <= Margins.LANDED) {
                verdict.spread = Math.max(verdict.spread, d);
                search.ties.keep(search.phase);
            }
        }
    }

    /** Inputs that end alike and leave different motions: each a start of the next tick, or not known. */
    void keep(BlockStates w, ClientTick t, boolean plainLanded, boolean exactStart) {
        boolean known = verdict.strict || from.pinned;
        if (verdict.spread > 0.0D) {
            // Still learning, a tick explained to the last bit counts on a modern server: each end goes on learning.
            boolean learns = !known && w.table() != null && client.settle > 0 && !verdict.shifted
                    && verdict.offset <= Margins.LANDED;
            if (plainLanded && (known || learns) && exactStart && search.ties.count > 0
                    && !search.ties.overflow
                    && !chosen.end.uncertain && !from.mixedBlocks) {
                // Inputs that end alike and leave different states (a jump and a step onto a slab, keys against
                // a wall in water): all of them were tried and kept, so the next tick starts from each of them
                // and is judged at once (before 2026-12-20 it learned the motion again over three ticks).
                for (int i = 0; i < search.ties.count; i++) {
                    client.setStart(i, search.ties.ends[i], t);
                }
                client.altStartCount = search.ties.count;
                client.altLearning = learns;
                if (learns) {
                    return;
                }
            }
            client.settle = 0;
            client.motionSlack = Math.max(client.motionSlack, Math.min(verdict.spread, Margins.MAX_SLACK));
        }
    }

    /** What was learned from a tick that may have begun in another place or body. */
    void either(BlockStates w, ClientTick t, boolean landed) {
        eitherPlace(w, t, landed);
        eitherBody(w, t, landed);
    }

    /**
     * The motion learned from a tick whose client may have been put back before it ({@link ClientTick#back}): from the
     * other place the same keys leave another one, which is a start of the next tick too.
     */
    private void eitherPlace(BlockStates w, ClientTick t, boolean landed) {
        if (!landed || !t.back || t.reset || !from.fuzzy && !t.noJudge || from.others == 0 || client.altStartCount > 0) {
            return;
        }
        PlayerPhysics start = search.start;
        double x = start.x;
        double y = start.y;
        double z = start.z;
        boolean back = t.putBack(start);
        start.x = back ? client.sentX : t.backX;
        start.y = back ? client.sentY : t.backY;
        start.z = back ? client.sentZ : t.backZ;
        boolean fits = correct(w, t) <= (t.noJudge ? Margins.MAX_SLACK : search.looseSlack);
        start.x = x;
        start.y = y;
        start.z = z;
        otherStart(t, fits);
    }

    /**
     * The motion learned from a tick that began with a swim or without one ({@link Body#SWIM_UNSEEN}): in the other body
     * the same keys leave another one, as where a swimmer beside a wall climbs out and one that stands does not.
     */
    private void eitherBody(BlockStates w, ClientTick t, boolean landed) {
        int body = search.start.body;
        if (!landed || !from.fuzzy || from.swimShown || client.altStartCount > 0
                || (chosen.startBody & Body.SWIM_UNSEEN) == 0) {
            return;
        }
        search.start.body = Body.other(chosen.startBody);
        search.start.start = null;
        boolean fits = correct(w, t) <= search.looseSlack;
        search.start.body = body;
        search.start.start = null;
        otherStart(t, fits);
    }

    /** {@link InputSearch#phase} is a start of the next tick too, if it {@code fits} and has another motion. */
    private void otherStart(ClientTick t, boolean fits) {
        double d = fits ? TieEnds.divergence(client.state, search.phase) : 0.0D;
        if (d == 0.0D) {
            return;
        }
        boolean learned = client.motionSlack <= Margins.LANDED;
        if (learned || client.settle > 0) {
            client.setStart(client.altStartCount++, search.phase, t);
            client.altLearning = !learned;
        }
        if (learned || client.settle == 0) {
            client.settle = 0;
            client.motionSlack = Math.max(client.motionSlack, Math.min(d, Margins.MAX_SLACK));
        }
    }

    /** The chosen input from {@link InputSearch#start}, corrected to the client's place: by how much. */
    private double correct(BlockStates w, ClientTick t) {
        search.phase.corrX = 0.0D;
        search.phase.corrY = 0.0D;
        search.phase.corrZ = 0.0D;
        search.runChosen(w, t, search.phase);
        double off = InputSearch.distance(t, search.phase);
        double dx = t.x - search.phase.x;
        double dy = t.y - search.phase.y;
        double dz = t.z - search.phase.z;
        search.phase.corrX = Math.abs(dx) <= Margins.LANDED ? 0.0D : dx;
        search.phase.corrY = Math.abs(dy) <= Margins.LANDED ? 0.0D : dy;
        search.phase.corrZ = Math.abs(dz) <= Margins.LANDED ? 0.0D : dz;
        search.runChosen(w, t, search.phase);
        return InputSearch.distance(t, search.phase) <= Margins.LANDED ? off : Double.MAX_VALUE;
    }

    /** Boots the server is not sure of, in water. */
    void boots(BlockStates w, ClientTick t, boolean plainLanded, boolean exactStart) {
        boolean pinned = from.pinned;
        if (from.options.anyStrider() && chosen.end.inWater && !chosen.end.flying) {
            // Boots not known in water: each Depth Strider level has its own friction. From an exact start the levels
            // that land are the ones the client may have (kept above if they differ). A correction ends in the same
            // place with every level: each leaves its own motion, all of them starts of the next tick.
            boolean landed = plainLanded && exactStart && verdict.offset <= Margins.LANDED;
            client.poseLost = landed ? verdict.spread > 0.0D
                    && (client.poseLost || search.ties.overflow && verdict.spread >= Margins.MAX_SLACK)
                    : client.poseLost;
            if (landed ? verdict.spread > 0.0D && (search.ties.overflow || !verdict.strict && !pinned)
                    : client.poseLost || !plainLanded || !exactStart || verdict.spread > 0.0D || client.settle == 0
                            || client.otherStart != 0
                    || !striderStarts(w, t)) {
                client.altStartCount = 0;
                client.settle = 0;
                client.motionSlack = Math.max(client.motionSlack, Margins.STRIDER_SLACK);
            } else if (!landed && client.altStartCount > 0) {
                client.altLearning = client.settle < Margins.SETTLED;
                if (!client.altLearning) {
                    client.settle = 0;
                    client.motionSlack = Margins.STRIDER_SLACK;
                }
            }
        } else {
            client.poseLost = false;
        }
    }

    /**
     * The followed tick again with each other Depth Strider level the client may have, corrected to the same place: a
     * start of the next tick where it leaves another motion. False if one ends elsewhere, or there are too many.
     */
    private boolean striderStarts(BlockStates w, ClientTick t) {
        int level = search.start.depthStrider;
        client.altStartCount = 0;
        boolean all = true;
        for (int ds = 0; ds <= 3 && all; ds++) {
            if (ds == level || t.otherStrider(ds)) {
                continue;
            }
            search.start.depthStrider = ds;
            all = correct(w, t) < Double.MAX_VALUE;
            if (all && TieEnds.divergence(client.state, search.phase) > 0.0D) {
                all = client.altStartCount < search.ties.most;
                if (all) {
                    client.setStart(client.altStartCount++, search.phase, t);
                }
            }
        }
        search.start.depthStrider = level;
        return all;
    }
}
