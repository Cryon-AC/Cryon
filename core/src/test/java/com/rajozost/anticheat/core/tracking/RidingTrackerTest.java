package com.rajozost.anticheat.core.tracking;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RidingTrackerTest {

    private static final int VEHICLE = 900;

    private final RidingTracker riding = new RidingTracker();

    @Test
    void ridersAreFoundByTheirVehicleUntilTheyLeaveIt() {
        assertEquals(-1, riding.riderOf(VEHICLE));
        riding.onAttach(1, VEHICLE, 10, 10);
        riding.onAttach(2, VEHICLE + 1, 10, 10);
        assertEquals(1, riding.riderOf(VEHICLE));
        assertEquals(2, riding.riderOf(VEHICLE + 1));
        riding.onAttach(1, -1, 11, 10);
        assertEquals(-1, riding.riderOf(VEHICLE));
        assertEquals(2, riding.riderOf(VEHICLE + 1));
        riding.clear();
        assertEquals(-1, riding.riderOf(VEHICLE + 1));
    }

    @Test
    void aRemovedRiderIsOnFootOnceTheClientHasSeenIt() {
        riding.onAttach(1, VEHICLE, 10, 10);
        riding.onRemoved(1, 20, 15);
        assertFalse(riding.riding(1));
        assertTrue(riding.possiblyRiding(1, 20), "not processed yet");
        assertFalse(riding.possiblyRiding(1, 21));
        riding.onRemoved(7, 20, 15);
        assertEquals(1, riding.size(), "an entity that never rode gets no state");
    }

    @Test
    void anUnplacedRiderCountsAsRidingUntilATickThatMayHaveItsPlace() {
        riding.onAttach(1, VEHICLE, 10, 10);
        riding.onAttach(1, -1, 20, 15);
        riding.unplace(1);
        riding.onTick(1_000);
        assertTrue(riding.possiblyRiding(1, 1_000), "no position was written");
        riding.placed(1, 1_010);
        riding.placed(1, 1_020);
        riding.onTick(1_009);
        assertTrue(riding.unplaced(1), "the first position is not processed");
        assertTrue(riding.possiblyRiding(1, 1_010), "shown where the tick before left it");
        riding.onTick(1_010);
        assertFalse(riding.unplaced(1));
        assertFalse(riding.possiblyRiding(1, 1_010));

        riding.onAttach(1, VEHICLE, 1_030, 1_025);
        riding.unplace(1);
        assertFalse(riding.unplaced(1), "it rides");
        riding.onAttach(1, -1, 1_040, 1_035);
        riding.unplace(1);
        riding.onRemoved(1, 1_041, 1_035);
        assertFalse(riding.unplaced(1), "gone from the client's world");
    }

    @Test
    void theOwnClientIsPlacedByItsFirstTickAfterTheDismount() {
        riding.onAttach(1, VEHICLE, 10, 10);
        riding.onAttach(1, -1, 20, 15);
        riding.unplace(1);
        riding.onOwnTick(1, 20);
        assertTrue(riding.unplaced(1), "a tick before the dismount was certainly processed says nothing");
        riding.onOwnTick(1, 21);
        assertFalse(riding.possiblyRiding(1, 21));
    }

    /** Every state is a few fields, but one was kept for each entity that ever rode, until the next world. */
    @Test
    void settledStatesAreDropped() {
        int most = 0;
        for (int id = 0; id < 100_000; id++) {
            riding.onAttach(id, VEHICLE, 2L * id, 2L * id - 20);
            riding.onAttach(id, -1, 2L * id + 1, 2L * id - 20);
            most = Math.max(most, riding.size());
        }
        assertTrue(most <= 64, "states kept: " + most);
    }

    /** Current riders are never dropped, however many. */
    @Test
    void currentRidersAreKept() {
        for (int id = 0; id < 1_000; id++) {
            riding.onAttach(id, VEHICLE + id, id, id - 5);
        }
        for (int id = 0; id < 1_000; id++) {
            assertEquals(VEHICLE + id, riding.vehicle(id));
            assertEquals(id, riding.riderOf(VEHICLE + id));
        }
    }

    /**
     * Dropping settled states changes no answer: random mounts, dismounts and removals of 400 entities against one
     * tracker per entity, which never has enough states to drop any.
     */
    @Test
    void droppingSettledStatesChangesNoAnswer() {
        int entities = 400;
        Random r = new Random(9);
        RidingTracker[] alone = new RidingTracker[entities];
        for (int i = 0; i < entities; i++) {
            alone[i] = new RidingTracker();
        }
        long sent = 0;
        long acked = 0;
        for (int step = 0; step < 200_000; step++) {
            sent += r.nextInt(3);
            acked = Math.min(sent, acked + r.nextInt(4));
            int id = r.nextInt(entities);
            int what = r.nextInt(11);
            if (what < 3) {
                int vehicle = VEHICLE + r.nextInt(3);
                riding.onAttach(id, vehicle, sent, acked);
                alone[id].onAttach(id, vehicle, sent, acked);
            } else if (what < 8) {
                boolean rode = riding.riding(id);
                riding.onAttach(id, -1, sent, acked);
                alone[id].onAttach(id, -1, sent, acked);
                if (rode && what == 7) {
                    riding.unplace(id);
                    alone[id].unplace(id);
                }
            } else if (what == 8) {
                riding.onRemoved(id, sent, acked);
                alone[id].onRemoved(id, sent, acked);
            } else if (what == 9) {
                riding.placed(id, sent);
                alone[id].placed(id, sent);
            } else {
                riding.onTick(acked);
                for (RidingTracker each : alone) {
                    each.onTick(acked);
                }
            }
            int ask = r.nextInt(entities);
            RidingTracker one = alone[ask];
            long at = acked + r.nextInt(3);
            assertEquals(one.possiblyRiding(ask, at), riding.possiblyRiding(ask, at));
            assertEquals(one.riding(ask), riding.riding(ask));
            assertEquals(one.vehicle(ask), riding.vehicle(ask));
            assertEquals(one.known(ask, at), riding.known(ask, at));
            assertEquals(one.possiblyOnFoot(ask, at), riding.possiblyOnFoot(ask, at));
            assertEquals(one.possibleVehicle(ask, at, 0), riding.possibleVehicle(ask, at, 0));
            assertEquals(one.possibleVehicle(ask, at, 1), riding.possibleVehicle(ask, at, 1));
            assertEquals(one.unplaced(ask), riding.unplaced(ask));
        }
    }
}
