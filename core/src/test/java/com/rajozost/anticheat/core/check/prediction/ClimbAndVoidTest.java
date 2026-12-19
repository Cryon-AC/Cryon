package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.movement.PlayerPhysics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Spider, FastLadder and AntiVoid against PredictionA and FastLadderA ({@link LadderClimb}). A scripted 1.8.9 client
 * climbs a ladder, a vine and a plain wall, and falls into a pit. PredictionA explains every legit tick it judges and
 * sees AntiVoid (a bounce in open air); it never judges a climb (each tick against the wall is a bump it only judges
 * strictly, and climbing and non-climbing keys tie), which is why FastLadderA exists. Spider on a plain wall is FlyA's
 * (gravity in open air; a wall is no ladder), see {@code FlyChecksTest} FLY_UP.
 */
class ClimbAndVoidTest {

    /** Stone floor, a stone wall along x = 0, a ladder column at z = 4, a vine column at z = 8, a 12 deep pit at x 6-8. */
    static final class Course implements BlockStates {
        @Override
        public int state(int x, int y, int z) {
            if (x >= 6 && x <= 8 && z >= 2 && z <= 10) {
                return y < -12 ? 1 << 4 : 0; // the pit (no floor until y = -12)
            }
            if (y < 0) {
                return 1 << 4;
            }
            if (x == 0 && y <= 12) {
                return 1 << 4; // the wall
            }
            if (x == 1 && y >= 0 && y <= 9) {
                if (z == 4) {
                    return 65 << 4 | 5; // ladder facing east, on the wall
                }
                if (z == 8) {
                    return 106 << 4 | 2; // vine on its west side, against the wall
                }
            }
            return 0;
        }
    }

    enum Cheat { NONE, FAST_LADDER, SPIDER, ANTI_VOID }

    static final class Result {
        long judged;
        long failed;
        long ladderJudged;
        long ladderFailed;
        double maxLegitRise;
        double maxY;
    }

    /**
     * Pushes into the wall (yaw 90 = west) at {@code z} for {@code ticks}, or walks east into the pit when
     * {@code pit}.
     */
    static Result run(double startX, double startZ, boolean pit, int ticks, Cheat cheat) {
        Course w = new Course();
        PlayerPhysics c = new PlayerPhysics();
        c.x = startX;
        c.y = 0.0;
        c.z = startZ;
        c.onGround = true;
        float yaw = pit ? -90.0F : 90.0F;
        MovementPredictor p = new MovementPredictor();
        LadderClimb climb = new LadderClimb();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        Result out = new Result();
        boolean bounced = false;
        for (int i = 0; i < ticks; i++) {
            c.yaw = yaw;
            c.sprinting = false;
            c.airSprinting = false;
            c.sneaking = false;
            c.moveSpeed = 0.1F;
            c.jumpTicks = 0;
            double by = c.y;
            c.tick(w, 1, 0, false, false);
            switch (cheat) {
                case FAST_LADDER:
                    if (c.onLadder && c.y > by) {
                        c.y = by + (c.y - by) * 1.5;
                    }
                    break;
                case SPIDER:
                    if (c.collidedHorizontally && !c.onLadder) {
                        c.y = by + 0.2;
                        c.motionY = 0.2;
                    }
                    break;
                case ANTI_VOID:
                    if (!bounced && c.motionY < -0.6) {
                        // Bounce mode: motion set back up once the fall gets deep.
                        bounced = true;
                        c.y = by + 0.42;
                        c.motionY = 0.42;
                    }
                    break;
                default:
                    break;
            }
            t.unknown = false;
            t.reset = false;
            t.noJudge = c.uncertain;
            t.velocity = 0;
            t.exact = true;
            t.x = c.x;
            t.y = c.y;
            t.z = c.z;
            t.yaw = yaw;
            t.onGround = c.onGround;
            t.sprinting = false;
            t.sneaking = false;
            t.itemUse = 0;
            t.attacks = 0;
            double excess = climb.tick(w, t, false);
            if (!Double.isNaN(excess)) {
                out.ladderJudged++;
                if (excess > 0.0D) {
                    out.ladderFailed++;
                } else {
                    out.maxLegitRise = Math.max(out.maxLegitRise, climb.lastRise());
                }
            }
            p.tick(w, t);
            out.maxY = Math.max(out.maxY, c.y);
            if (p.judged()) {
                out.judged++;
                if (p.offset() > p.tolerance()) {
                    out.failed++;
                }
            }
        }
        return out;
    }

    @Test
    void legitLadderVineAndFallAreExplained() {
        Result ladder = run(1.6, 4.5, false, 80, Cheat.NONE);
        Result vine = run(1.6, 8.5, false, 80, Cheat.NONE);
        Result wall = run(1.6, 12.5, false, 40, Cheat.NONE);
        Result fall = run(4.5, 6.5, true, 60, Cheat.NONE);
        System.out.println("legit: ladder " + ladder.ladderJudged + " climbing ticks (max rise " + ladder.maxLegitRise
                + "), vine " + vine.ladderJudged + ", PredictionA judged wall " + wall.judged + ", fall " + fall.judged);
        assertTrue(ladder.maxY > 5.0, "climbed " + ladder.maxY);
        assertTrue(vine.maxY > 5.0, "climbed " + vine.maxY);
        assertTrue(wall.maxY < 0.01, "a plain wall is not climbable");
        assertTrue(ladder.ladderJudged > 40 && vine.ladderJudged > 40 && fall.judged > 20 && wall.judged > 20);
        assertEquals(0, ladder.ladderFailed);
        assertEquals(0, vine.ladderFailed);
        assertEquals(0, ladder.failed);
        assertEquals(0, vine.failed);
        assertEquals(0, wall.failed);
        assertEquals(0, fall.failed);
    }

    @Test
    void fastLadderAndAntiVoidFail() {
        Result fastLadder = run(1.6, 4.5, false, 80, Cheat.FAST_LADDER);
        Result fastVine = run(1.6, 8.5, false, 80, Cheat.FAST_LADDER);
        Result spider = run(1.6, 12.5, false, 40, Cheat.SPIDER);
        Result antiVoid = run(4.5, 6.5, true, 60, Cheat.ANTI_VOID);
        System.out.println("FastLadderA ladder " + fastLadder.ladderFailed + "/" + fastLadder.ladderJudged + ", vine "
                + fastVine.ladderFailed + "/" + fastVine.ladderJudged + "; PredictionA AntiVoid " + antiVoid.failed
                + "/" + antiVoid.judged + "; Spider judged by PredictionA " + spider.judged + " (FlyA's)");
        assertTrue(fastLadder.ladderFailed > 20, "FastLadder");
        assertTrue(fastVine.ladderFailed > 20, "FastLadder on a vine");
        assertEquals(0, fastLadder.failed, "PredictionA cannot judge a climb");
        assertEquals(0, spider.ladderFailed, "a plain wall is not FastLadderA's");
        assertTrue(antiVoid.failed >= 1, "AntiVoid");
    }
}
