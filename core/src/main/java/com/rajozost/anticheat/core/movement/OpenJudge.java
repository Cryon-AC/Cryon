package com.rajozost.anticheat.core.movement;

/**
 * A tick no input was proved to miss, because its start is only known to within the slack of the positions the client left
 * out: its height alone ({@link OpenHeight}) or its way sideways alone ({@link OpenWay}) may still be one no client makes.
 */
final class OpenJudge {

    private final DigView dig;
    private final Choice chosen;
    private final ClientState client;
    private final GeyserStarts geysers;
    private final Verdict verdict;
    private final OpenHeight height = new OpenHeight();
    private final OpenHang hang = new OpenHang();
    private final OpenWay way = new OpenWay();
    /** The client may have glided or spun in this tick. */
    private boolean flew;

    OpenJudge(DigView dig, Choice chosen, ClientState client, GeyserStarts geysers, Verdict verdict) {
        this.dig = dig;
        this.chosen = chosen;
        this.client = client;
        this.geysers = geysers;
        this.verdict = verdict;
    }

    void forget() {
        height.forget();
        hang.forget();
        way.forget();
    }

    /** Before the tick is searched. */
    void begin(ClientTick t) {
        if (t.unknown || t.reset || t.maybeAnswer) {
            height.forget();
            hang.forget();
        } else if (geysers.pushed()) {
            height.calm(1);
        }
        way.remember(client);
        flew = client.flies();
    }

    /** After it. {@code inside}: {@link PlayerBox#overlaps()} before the tick or after it. */
    void judge(BlockStates world, ClientTick t, EitherBlocks blocks, int inside) {
        boolean ladder = client.known && (client.state.onLadder || blocks.endsOnLadder(client.state));
        boolean pistons = world instanceof PredictionWorld && ((PredictionWorld) world).pistonMoves() > 0;
        if (blocks.learning()) {
            // Not this height nor the one that follows from it.
            height.calm(2);
        }
        flew |= t.startsGlide || t.riptide > 0 || t.otherRiptide > 0 || client.flies();
        dig.either = true;
        height(t, pistons, inside);
        boolean calm = !t.unknown && !t.pending && !t.reset && !t.back && !t.maybeAnswer && t.setbackGround == 0
                && t.fly == ClientFlight.WALKING && !t.noJudge && !t.besideVehicle && t.pushSlack == 0.0D
                && t.ghosts == 0 && !pistons && !flew;
        missed(way.miss(dig, t, client, calm));
        // The move out of a cobweb leaves no motion, whatever its height was, and one of two blocks (water that comes as the
        // client falls past) may slow what comes after it.
        height.next(dig, t, client.state.onGround, client.known && (chosen.startWeb || client.mayBeHeld()
                || dig.touched > 0 && verdict.spread > 0.0D), ladder);
        dig.either = false;
    }

    private void height(ClientTick t, boolean pistons, int inside) {
        if (t.unknown || t.velocity != 0 || t.setbackGround != 0 || t.fly != ClientFlight.WALKING || pistons
                || !t.own.fallsPlainly() || flew) {
            height.calm(OpenHeight.CALM_TICKS);
        } else if (t.noJudge) {
            height.calm(2);
        }
        double miss = height.miss(dig, t, Margins.EPSILON);
        if (miss == 0.0D) {
            miss = height.climbed(dig, t, Margins.EPSILON, inside);
        }
        if (miss == 0.0D) {
            miss = height.cut(dig, t, Margins.EPSILON, inside);
        }
        double stayed = hang.miss(dig, t, !height.waits() && !t.noJudge && !t.besideVehicle
                        && t.pushSlack == 0.0D,
                client.known && client.state.onGround, client.omit, Margins.EPSILON, inside);
        miss = miss == 0.0D ? stayed : miss;
        if (missed(Math.abs(miss))) {
            verdict.predictedY = t.y - miss;
        }
    }

    /** A tick {@code by} off by one of these rules is a miss, unless it was one already. */
    private boolean missed(double by) {
        if (!(by > Margins.EPSILON) || verdict.judged && verdict.offset > verdict.tolerance) {
            return false;
        }
        if (!verdict.judged) {
            verdict.judged = true;
            verdict.judgedTicks++;
        }
        verdict.tolerance = Margins.EPSILON;
        verdict.offset = by;
        return true;
    }
}
