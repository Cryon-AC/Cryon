package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * Every state a tick without a position may have left, from a start known exactly. The client sends none within 0.03 of
 * the last one it sent, which only the few inputs that hardly move it stay within: each of them is played to its end and
 * kept, so the next tick starts from all of them and is judged as exactly as after a sent position. Where they are too
 * many, or one of them met something not known, nothing is kept and the slack of {@link LeftOutFollower} applies. A
 * 1.21.2+ client on a modern server tells of each tick too, and stays within 0.0002.
 */
final class LeftOutStates {

    /**
     * Most states kept: standing leaves one, a tapped key while sneaking or eating up to nine, the top of a jump, a
     * liquid or a ladder more.
     */
    static final int MAX = 27;
    /** Beyond the threshold by this much an end is kept too: rounding decides there whether the client sent it. */
    private static final double ROUNDING = 1.0E-6D;

    private final DigView dig;
    private final ClientState client;
    private final PlayerPhysics[] ends = new PlayerPhysics[MAX];
    private int count;
    /** The tick being searched is such a one, and every end so far was kept. */
    private boolean open;
    /** An input that explains the tick was found: the rest is only played for the other states it may have left. */
    boolean explained;
    /** An input with a key pressed may have stayed near ({@link InputSearch}'s keys). */
    boolean keyed;
    /** {@link #openSides} of the start being searched: 0 not looked at yet, 1 open, -1 not. */
    private int sides;

    LeftOutStates(DigView dig, ClientState client) {
        this.dig = dig;
        this.client = client;
    }

    /** Before the search of a tick. {@code learning}: {@link EitherBlocks#learning}. */
    void begin(ClientTick t, TickStart from, boolean learning) {
        count = 0;
        explained = false;
        sides = 0;
        open = !t.exact && !from.fuzzy && !learning && !from.webUnsure && !from.groundOpen && from.wallMotions == 0
                && from.pistons == 0 && t.ghosts == 0 && t.velocity == 0 && !t.reset && !t.maybeAnswer && !t.noJudge
                && !t.besideVehicle && t.setbackGround == 0 && t.depthStrider >= 0 && !t.mayFly()
                && !client.resetUnsure && !client.sprintUnsure && client.answerGap == 0.0D && client.posSlack == 0.0D
                // 1.9+ others push it after the move: only a modern server's ticks say where nobody may have (noJudge).
                && (dig.table() != null || !Protocols.newerThan18(t.protocol));
    }

    boolean open() {
        return open;
    }

    /** Another start is searched. */
    void from() {
        sides = 0;
    }

    /**
     * Whether an input need not be played for the other states: a jump off the ground leaves it, and the client says it
     * is on it; not where a block may be water or none, in which the key swims. Also looks once whether walls can keep a pressed key near.
     */
    boolean skips(BlockStates w, PlayerPhysics start, ClientTick t, int jump) {
        if (!open || !explained || count == 0) {
            return false;
        }
        boolean rests = start.onGround && t.onGround && !start.inWeb && !start.inWater && !start.inLava
                && !start.onLadder && dig.touched == 0;
        if (sides == 0) {
            sides = rests && !t.sneaking && ends[0].y == start.y
                    && start.walls.sweepFree(w, client.sentX, start.y, client.sentZ, 2.0D * client.omit + ROUNDING) ? 1 : -1;
        }
        return jump != InputRun.NO_JUMP && rests && !ends[0].inWater && !ends[0].inLava && !ends[0].onLadder;
    }

    /** No block stops the start's moves sideways near the last sent position. */
    boolean openSides() {
        return sides > 0;
    }

    /** Not every state the tick may have left can be told. */
    void fail() {
        open = false;
    }

    /** An input played to its end; {@code least}: how near the last sent position it may have ended. */
    void note(PlayerPhysics p, ClientTick t, double least) {
        double reach = client.omit + ROUNDING;
        if (p.uncertain) {
            open &= least > reach;
            return;
        }
        if (p.onGround != t.onGround || client.fromSent(p.x, p.y, p.z) > reach * reach) {
            return;
        }
        for (int i = 0; i < count; i++) {
            PlayerPhysics e = ends[i];
            if (MoveReach.within(e.x - p.x, e.y - p.y, e.z - p.z, Margins.LANDED)
                    && TieEnds.divergence(e, p) == 0.0D) {
                return;
            }
        }
        if (count == MAX) {
            open = false;
            return;
        }
        if (ends[count] == null) {
            ends[count] = new PlayerPhysics();
        }
        ends[count++].copyFrom(p);
    }

    /** After the search: whether the states kept are all there are. */
    boolean complete(boolean capped) {
        open &= count > 0 && !capped && dig.groups < 2 && dig.shared == 0;
        return open;
    }

    /** The next tick starts from each of them. */
    void follow() {
        client.state.copyFrom(ends[0]);
        for (int i = 1; i < count; i++) {
            client.altStart(i - 1).copyFrom(ends[i]);
        }
        client.altStartCount = count - 1;
        client.altLearning = false;
        client.settle = count == 1 ? Margins.SETTLED : 0;
        client.posSlack = 0.0D;
        client.motionSlack = 0.0D;
        client.leftOutMove = -1.0D;
    }
}
