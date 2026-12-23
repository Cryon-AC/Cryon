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
 * strictly, and climbing and non-climbing keys tie), which is why FastLadderA exists. Spider on a plain wall is
 * PredictionA's: gravity alone decides how high a client in the air gets, whatever its keys do against the wall.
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
        return run(startX, startZ, pit, ticks, cheat, false, 0, (i, c) -> 1);
    }

    /** The forward key (1, 0 or -1) the scripted client holds in tick {@code i}, after the client's last tick. */
    interface Script {
        int forward(int i, PlayerPhysics client);
    }

    /**
     * With {@code ulp}, a position flush with the wall is sent an ulp into it, as the client sends it: it keeps its
     * bounding box (clipped to the block edge) and derives the position from it, an ulp from the box rebuilt from it.
     * The course is moved {@code west} blocks west: how the rebuilt box rounds depends on the magnitude.
     */
    static Result run(double startX, double startZ, boolean pit, int ticks, Cheat cheat, boolean ulp, int west,
                      Script keys) {
        Course course = new Course();
        BlockStates w = west == 0 ? course : (x, y, z) -> course.state(x + west, y, z);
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
            c.tick(w, keys.forward(i, c), 0, false, false);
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
            t.x = ulp && Math.abs(c.x - PlayerPhysics.HALF_WIDTH - (1 - west)) < 1.0E-12D ? Math.nextDown(c.x) : c.x;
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
    void ladderSentAnUlpIntoTheWallIsExplained() {
        // Found by the vanilla client (live-test VanillaClientTest, ladder-shaft). Up the vine to its top: the ulp
        // makes no key the closest input, and a tick that falls back onto the vine climbs only with the keys against
        // the wall (the lift tests the ladder after the move, where the tick ends).
        Result top = run(1.6, 8.5, false, 200, Cheat.NONE, true, 0, (i, c) -> 1);
        assertTrue(top.maxY > 9.0, "reached the top: " + top.maxY);
        // Half way up: back off, drift back into the wall without a key, and slide down against it. The followed
        // tick's correction of the ulp must not hit the wall (a climb the client did not make).
        int[] phase = {0};
        Result slide = run(0.6, 8.5, false, 160, Cheat.NONE, true, 1, (i, c) -> {
            if (phase[0] == 0 && c.y > 5.0D) {
                phase[0] = 1;
            } else if (phase[0] == 1 && c.x - PlayerPhysics.HALF_WIDTH > 0.1D) {
                phase[0] = 2;
            } else if (phase[0] == 2 && c.motionX < -0.02D) {
                phase[0] = 3;
            }
            return phase[0] == 0 || phase[0] == 2 ? 1 : phase[0] == 1 ? -1 : 0;
        });
        assertEquals(3, phase[0], "drifted back");
        for (Result r : new Result[] {top, slide}) {
            assertTrue(r.judged > 20, "judged " + r.judged);
            assertEquals(0, r.failed, "PredictionA");
            assertEquals(0, r.ladderFailed, "FastLadderA");
        }
    }

    @Test
    void fastLadderAndAntiVoidFail() {
        Result fastLadder = run(1.6, 4.5, false, 80, Cheat.FAST_LADDER);
        Result fastVine = run(1.6, 8.5, false, 80, Cheat.FAST_LADDER);
        Result spider = run(5.0, 12.5, false, 80, Cheat.SPIDER);
        Result antiVoid = run(4.5, 6.5, true, 60, Cheat.ANTI_VOID);
        System.out.println("FastLadderA ladder " + fastLadder.ladderFailed + "/" + fastLadder.ladderJudged + ", vine "
                + fastVine.ladderFailed + "/" + fastVine.ladderJudged + "; PredictionA AntiVoid " + antiVoid.failed
                + "/" + antiVoid.judged + ", Spider " + spider.failed + "/" + spider.judged);
        assertTrue(fastLadder.ladderFailed > 20, "FastLadder");
        assertTrue(fastVine.ladderFailed > 20, "FastLadder on a vine");
        assertEquals(0, fastLadder.failed, "PredictionA cannot judge a climb");
        assertEquals(0, spider.ladderFailed, "a plain wall is not FastLadderA's");
        assertTrue(spider.failed > 50, "Spider " + spider.failed);
        assertTrue(antiVoid.failed >= 1, "AntiVoid");
        assertTrue(spider.failed >= 30, "Spider failed " + spider.failed + " of 40 ticks");
    }
}
