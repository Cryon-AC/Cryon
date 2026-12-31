package com.rajozost.anticheat.core.movement;

/**
 * The chosen tick once more with another vertical motion, where a floor, a step or a ceiling took part of the one it
 * had: replaces {@link InputSearch#trial} if it ends on the client's position.
 */
final class VerticalRetry {

    /** The vertical motions a player standing still on a floor starts a tick with: none, or one tick of gravity. */
    private static final double[] GROUND_PHASES = {0.0D, -0.0784000015258789D};
    /** How much farther a fall is followed to see whether a floor stops it on the sent position. */
    private static final double INTO_FLOOR = 0.001D;

    private final Choice chosen;
    private final InputSearch search;

    VerticalRetry(Choice chosen, InputSearch search) {
        this.chosen = chosen;
        this.search = search;
    }

    /**
     * The chosen tick from a start with the other vertical motion a standing player can have (none, or one tick of
     * gravity): if it lands on the client's position with the client's on-ground, it replaces {@link
     * InputSearch#trial}.
     */
    void standing(BlockStates w, ClientTick t) {
        double motionY = search.start.motionY;
        for (int i = 0; i < GROUND_PHASES.length; i++) {
            if (GROUND_PHASES[i] == motionY) {
                continue;
            }
            search.start.motionY = GROUND_PHASES[i];
            search.phase.corrX = 0.0D;
            search.phase.corrY = 0.0D;
            search.phase.corrZ = 0.0D;
            search.runChosen(w, t, search.phase);
            search.phase.corrX = t.x - search.phase.x;
            search.phase.corrY = t.y - search.phase.y;
            search.phase.corrZ = t.z - search.phase.z;
            search.runChosen(w, t, search.phase);
            double ex = t.x - search.phase.x;
            double ey = t.y - search.phase.y;
            double ez = t.z - search.phase.z;
            if (Math.sqrt(ex * ex + ey * ey + ez * ez) <= Margins.LANDED && search.phase.onGround == t.onGround
                    && !search.phase.uncertain) {
                search.trial.copyFrom(search.phase);
                break;
            }
        }
        search.start.motionY = motionY;
    }

    /**
     * The followed tick ends on the client's position in the air, but the client landed there: its fall went on into
     * the floor, which took the rest. The same tick a little faster, if the floor stops it on that position, replaces
     * {@link InputSearch#trial} (the vertical motion after it is the floor's, not the move's).
     */
    void landing(BlockStates w, ClientTick t) {
        search.phase.corrX = search.trial.corrX;
        search.phase.corrY = search.trial.corrY - INTO_FLOOR;
        search.phase.corrZ = search.trial.corrZ;
        search.runChosen(w, t, search.phase);
        if (InputSearch.distance(t, search.phase) <= Margins.LANDED && search.phase.onGround
                && !search.phase.uncertain) {
            search.trial.copyFrom(search.phase);
        }
    }

    /**
     * The followed tick rises to just under a ceiling, from a vertical motion not known (a wall in a liquid lifted the
     * client in a position it left out): the ceiling, over where the tick began, took the rest of it, as
     * {@link #landing} for the floor.
     */
    void underCeiling(BlockStates w, ClientTick t) {
        search.phase.corrX = search.trial.corrX;
        search.phase.corrY = search.trial.corrY + INTO_FLOOR;
        search.phase.corrZ = search.trial.corrZ;
        search.runChosen(w, t, search.phase);
        if (InputSearch.distance(t, search.phase) <= Margins.LANDED && search.phase.onGround == search.trial.onGround
                && !search.phase.uncertain) {
            search.trial.copyFrom(search.phase);
        }
    }

    /**
     * The followed tick rose to the client's position through the air, but the client is on the ground there: it walked
     * up a step (or a slab, a stair), which leaves no vertical motion. The same keys without a jump, with the
     * horizontal motion that reaches it, replace {@link InputSearch#trial} if the step ends on that position.
     * {@code anyFall}: how fast it fell is not known, so the step may stand on a floor farther below.
     */
    void stepUp(BlockStates w, ClientTick t, boolean anyFall) {
        if (!stepUp(w, t, Math.min(search.start.motionY, -0.08D * TickFollower.DRAG)) && anyFall) {
            stepUp(w, t, -(double) search.start.own.stepHeight);
        }
    }

    private boolean stepUp(BlockStates w, ClientTick t, double fall) {
        double motionY = search.start.motionY;
        search.runs.velCand = chosen.usedCand;
        search.runs.effCombo = chosen.effects;
        search.start.motionY = fall;
        for (int i = 0; i < 2; i++) {
            double cx = i == 0 ? 0.0D : t.x - search.start.x - search.phase.wantedX;
            double cz = i == 0 ? 0.0D : t.z - search.start.z - search.phase.wantedZ;
            search.runs.run(w, t, search.phase, chosen.usedVelocity, chosen.slowdowns, chosen.end.trig,
                    chosen.sprintSpeed, chosen.playedItem, InputRun.NO_JUMP, chosen.keys, cx, 0.0D, cz);
        }
        search.runs.velCand = 0;
        search.start.motionY = motionY;
        if (InputSearch.distance(t, search.phase) > Margins.LANDED || !search.phase.onGround
                || search.phase.uncertain) {
            return false;
        }
        search.trial.copyFrom(search.phase);
        return true;
    }
}
