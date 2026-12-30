package com.rajozost.anticheat.core.self;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.Body;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Which of the server's words on a player's own sprint, swim and pose may have come before a tick. */
class SelfWordTest {

    private static final int SPRINT = 8;
    private static final int SWIM = 16;

    private final SelfWord word = new SelfWord();

    /** The states before the tick of a client that has answered {@code acked}, as sprint, swim and pose. */
    private List<String> tick(long acked) {
        List<String> states = new ArrayList<>();
        for (long s = word.tick(acked); SelfWord.state(s) != 0; s = SelfWord.rest(s)) {
            int one = SelfWord.state(s);
            String flags = !SelfWord.flags(one) ? "-" : (SelfWord.sprints(one) ? "sprints" : "walks")
                    + ((SelfWord.body(one, 0) & Body.SWIMS) != 0 ? " swims" : "")
                    + ((SelfWord.body(one, 0) & Body.GLIDES) != 0 ? " glides" : "");
            // The pose is only said if it takes the place of both others.
            int from = SelfWord.body(one, Body.CROUCHING) & Body.POSE;
            int to = SelfWord.body(one, Body.SWIMMING) & Body.POSE;
            states.add(flags + (from == to ? " pose " + from : ""));
        }
        return states;
    }

    @Test
    void nothingSaidIsNoState() {
        assertEquals(0, word.tick(1L));
        assertEquals(Body.SWIMMING | Body.EYES_WET, SelfWord.body(0, Body.SWIMMING | Body.EYES_WET));
    }

    /** Who may swim or not is then one that does not, also in this tick: its eyes were dry. The swim is the other start. */
    @Test
    void aWordThatStopsASwimLeavesNoneToBegin() {
        word.onFlags(SPRINT, 5L);
        int walks = SelfWord.state(word.tick(5L));
        int swims = Body.SWIMMING | Body.SWIMS | Body.EYES_WET;
        assertEquals(Body.SWIMMING | Body.EYES_WET, SelfWord.body(walks, swims));
        assertEquals(Body.SWIMMING | Body.SWIM_UNSEEN, SelfWord.body(walks, swims | Body.SWIM_UNSEEN));
    }

    /** Written after ping 5: with the answer to 5 it may be there, with the one to 6 it is, in that tick or before. */
    @Test
    void aWordMayComeWithTheAnswerBeforeItAndIsThereWithTheNext() {
        word.tick(4L);
        word.onFlags(SPRINT | SWIM, 5L);
        assertEquals(Arrays.asList("sprints swims"), tick(5L));
        assertEquals(Arrays.asList("sprints swims"), tick(6L));
        assertEquals(Arrays.asList(), tick(7L));
    }

    @Test
    void aPacketOnPoseAndFlagsIsOneState() {
        word.onFlags(0, 5L);
        word.onPose(ConnectionEvents.POSE_STANDING, 5L);
        assertEquals(Arrays.asList("walks pose " + Body.STANDING), tick(5L));
    }

    /** The later word is all there is, or it is still on its way: then the one before it. */
    @Test
    void twoWordsAreEveryStateTheyMayLeave() {
        word.tick(3L);
        word.onFlags(SPRINT, 4L);
        word.onPose(ConnectionEvents.POSE_SWIMMING, 5L);
        word.onFlags(0, 6L);
        assertEquals(Arrays.asList("sprints pose " + Body.SWIMMING, "walks pose " + Body.SWIMMING), tick(6L));
        assertEquals(Arrays.asList("walks"), tick(7L));
    }

    /** One came before the last tick or after it, the other came since or is still on its way. */
    @Test
    void everyMixOfTheFirstAndTheLastWordIsAState() {
        word.onPose(ConnectionEvents.POSE_CROUCHING, 5L);
        word.tick(5L);
        word.onFlags(SPRINT, 6L);
        assertEquals(Arrays.asList("- pose " + Body.CROUCHING, "sprints", "sprints pose " + Body.CROUCHING), tick(6L));
    }

    /** What came for certain starts and ends a glide, unless the client did the other since. */
    @Test
    void aCertainWordSettlesTheGlide() {
        word.tick(4L);
        word.onFlags(ConnectionEvents.FLAG_GLIDING, 5L);
        long maybe = word.tick(5L);
        assertEquals(0, SelfWord.settled(maybe, 0, false, false), "it may still be on its way");
        assertEquals(Body.GLIDES, SelfWord.body(SelfWord.state(maybe), 0));
        long there = word.tick(6L);
        assertEquals(Body.GLIDES, SelfWord.settled(there, 0, false, false));
        assertEquals(0, SelfWord.settled(there, 0, false, true), "it may have come before the client ended it");
        word.onFlags(0, 6L);
        word.tick(7L);
        word.onFlags(ConnectionEvents.FLAG_GLIDING, 8L);
        word.onFlags(0, 9L);
        long ended = word.tick(10L);
        assertEquals(0, SelfWord.settled(ended, Body.GLIDES, false, false));
        assertEquals(0, SelfWord.settled(ended, Body.GLIDES, true, false), "all of it came after the client's start");
    }

    /** Only the server ends the pose of a spin. */
    @Test
    void theSpinIsTheServers() {
        word.tick(4L);
        word.onUse(ConnectionEvents.USE_FLAG_SPIN, 5L);
        long there = word.tick(6L);
        assertEquals(Body.SPINS, SelfWord.settled(there, 0, false, false));
        word.onUse(0, 6L);
        assertEquals(0, SelfWord.settled(word.tick(8L), Body.SPINS, false, false));
    }

    /** A tick that was not played takes the glide over as the server said it last. */
    @Test
    void aGlideGoesOnThroughATickThatIsNotPlayed() {
        assertEquals(Body.GLIDES, SelfWord.skipped(0L, Body.GLIDES));
        word.tick(4L);
        word.onFlags(0, 5L);
        assertEquals(0, SelfWord.skipped(word.tick(6L), Body.GLIDES));
    }

    /** A server that says more than fits before the client answers: the oldest go, none of the others changes. */
    @Test
    void theNewestWordsAreKept() {
        for (int i = 0; i < 100; i++) {
            word.onFlags(i % 2 == 0 ? SPRINT : 0, i);
        }
        assertEquals(Arrays.asList("walks"), tick(100L));
        assertEquals(Arrays.asList(), tick(101L));
    }
}
