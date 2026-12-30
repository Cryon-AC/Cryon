package com.rajozost.anticheat.core.tracking;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

/** Where a 1.19+ client may have been put back by the answer to a dig or a click the server refused. */
class PutBacksTest {

    private static final int STONE = 1;
    private static final double[] FALL = {3.9216D, 3.76636D, 3.53584D};

    private long nanos = 1_000_000_000L;
    private short transaction = -1;
    /** What the last tick's listeners saw. */
    private double backY = Double.NaN;
    private double backX = Double.NaN;
    private int skipped;

    private PlayerContext client(int protocol) {
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        player.clientVersion(0L, protocol);
        player.serverJoinGame(0L, 1);
        player.addTickListener((p, n) -> {
            backX = p.putBack() == null ? Double.NaN : p.putBack().x();
            backY = p.putBack() == null ? Double.NaN : p.putBack().y();
            skipped = p.spans().skippedBeforeTick();
        });
        return player;
    }

    private void tick(PlayerContext player, double x, double y) {
        silentTick(player);
        player.clientFlying(nanos, true, x, y, 0.5D, false, 0.0F, 0.0F, false);
    }

    /** Without a packet of its own: the client stood still. */
    private void silentTick(PlayerContext player) {
        short id = transaction--;
        player.serverTransaction(nanos, 0, id, false);
        player.clientTransaction(nanos + 1, 0, id, true);
        nanos += 50_000_000L;
    }

    private void dig(PlayerContext player, int x, int y, int z, int blockId) {
        player.clientDigging(nanos, ConnectionEvents.DIG_START);
        player.digTarget(nanos, x, y, z, blockId, 0, 0);
    }

    @Test
    void outOfTheBlockItDugIsCounted() {
        PlayerContext player = client(Protocols.V1_19);
        tick(player, 0.5D, 4.0D);
        dig(player, 0, 3, 0, STONE);
        for (double y : FALL) {
            tick(player, 0.5D, y);
        }
        assertEquals(0L, player.placements());
        tick(player, 0.5D, 4.0D);
        assertEquals(4.0D, backY);
        assertEquals(1L, player.placements());
    }

    @Test
    void anOlderClientIsNeverPutBack() {
        PlayerContext player = client(Protocols.V1_19 - 1);
        tick(player, 0.5D, 4.0D);
        dig(player, 0, 3, 0, STONE);
        for (double y : FALL) {
            tick(player, 0.5D, y);
        }
        tick(player, 0.5D, 4.0D);
        assertEquals(Double.NaN, backY);
        assertEquals(0L, player.placements());
    }

    @Test
    void onlyFromInsideABlockItChanged() {
        PlayerContext player = client(Protocols.V1_21);
        tick(player, 0.5D, 4.0D);
        // Another place, and a dig at air.
        dig(player, 5, 3, 0, STONE);
        dig(player, 0, 3, 0, 0);
        for (double y : FALL) {
            tick(player, 0.5D, y);
        }
        tick(player, 0.5D, 4.0D);
        assertEquals(Double.NaN, backY);
        assertEquals(0L, player.placements());
    }

    @Test
    void notLongAfterTheDig() {
        PlayerContext player = client(Protocols.V1_21);
        tick(player, 0.5D, 4.0D);
        dig(player, 0, 3, 0, STONE);
        for (int i = 0; i < 20; i++) {
            tick(player, 0.5D, 3.0D);
        }
        tick(player, 0.5D, 4.0D);
        assertEquals(0L, player.placements());
    }

    @Test
    void goingOnIsNot() {
        PlayerContext player = client(Protocols.V1_21);
        double x = 0.2D;
        tick(player, x, 3.0D);
        // Through blocks it breaks ahead of it, faster than any client walks.
        for (int i = 0; i < 40; i++) {
            dig(player, (int) x, 3, 0, STONE);
            dig(player, (int) x + 1, 3, 0, STONE);
            x += 0.4D;
            tick(player, x, 3.0D);
        }
        assertEquals(0L, player.placements());
    }

    @Test
    void outOfAGateItOpened() {
        PlayerContext player = client(Protocols.V1_21);
        tick(player, 0.5D, 4.0D);
        tick(player, 0.65D, 4.0D);
        player.clientBlockPlace(nanos, 4);
        player.placeTarget(nanos, 1, 4, 0, 0, 8, 8);
        tick(player, 0.85D, 4.0D);
        tick(player, 1.06D, 4.0D);
        tick(player, 1.27D, 4.0D);
        assertEquals(0L, player.placements());
        tick(player, 0.7D, 4.0D);
        assertEquals(4.0D, backY);
        assertEquals(1L, player.placements());
    }

    /** It digs what it placed before the server answered the click: back to where it stood at that one. */
    @Test
    void outOfTheBlockItPlacedAndDug() {
        for (boolean offhand : new boolean[] {false, true}) {
            assertEquals(0.3D, placedAndDug(offhand, 4));
            assertEquals(0.6D, placedAndDug(offhand, 14));
        }
    }

    /** Where it is put back to from the block, {@code later} ticks after it placed that at x = 0.3. */
    private double placedAndDug(boolean offhand, int later) {
        transaction = -1;
        PlayerContext player = client(Protocols.V1_21);
        player.serverVersion(nanos, Protocols.V1_21);
        tick(player, 0.3D, 4.0D);
        if (offhand) {
            player.clientOffhand(nanos, ConnectionEvents.OFFHAND_USE_ON, STONE, ConnectionEvents.USE_NONE, 2, 4, 0, 4);
        } else {
            player.clientBlockPlace(nanos, 4);
            player.placeTarget(nanos, 2, 4, 0, 0, 8, 8);
        }
        for (int i = 1; i <= later; i++) {
            tick(player, 0.3D + 0.3D * i / later, 4.0D);
        }
        dig(player, 1, 4, 0, STONE);
        tick(player, 0.8D, 4.0D);
        tick(player, 1.0D, 4.0D);
        tick(player, 0.4D, 4.0D);
        return backX;
    }

    @Test
    void notByAClickOutOfReach() {
        PlayerContext player = client(Protocols.V1_21);
        tick(player, 0.5D, 4.0D);
        player.placeTarget(nanos, 6, 4, 0, 8, 8, 8);
        for (double x = 0.5D; x < 7.0D; x += 1.0D) {
            tick(player, x, 4.0D);
        }
        tick(player, 1.5D, 4.0D);
        assertEquals(Double.NaN, backY);
    }

    /** The same click, by a client the server lets reach farther ({@code block_interaction_range}, a 1.20.5+ server). */
    @Test
    void byAClickAsFarAsTheServerLetsItReach() {
        for (double range : new double[] {5.0D, 8.0D}) {
            transaction = -1;
            PlayerContext player = client(Protocols.V1_21);
            player.serverVersion(nanos, Protocols.V1_21);
            player.serverEntityAttribute(nanos, 1, ConnectionEvents.ATTRIBUTE_BLOCK_RANGE, range);
            tick(player, 0.5D, 4.0D);
            tick(player, 0.5D, 4.0D);
            player.placeTarget(nanos, 6, 4, 0, 8, 8, 8);
            for (double x = 0.5D; x < 7.0D; x += 1.0D) {
                tick(player, x, 4.0D);
            }
            tick(player, 1.5D, 4.0D);
            assertEquals(range > 5.0D ? 0.5D : Double.NaN, backX, "range " + range);
        }
    }

    /** Put back, and in the same tick it digs the next block: that one puts it back to the same place. */
    @Test
    void twiceInARow() {
        PlayerContext player = client(Protocols.V1_21);
        tick(player, 0.7D, 4.0D);
        dig(player, 0, 3, 0, STONE);
        for (double y : FALL) {
            tick(player, 0.7D, y);
        }
        dig(player, 1, 4, 0, STONE);
        tick(player, 0.78D, 4.0D);
        assertEquals(1L, player.placements());
        tick(player, 0.86D, 4.0D);
        tick(player, 0.7D, 4.0D);
        assertEquals(4.0D, backY);
        assertEquals(2L, player.placements());
    }

    /** It digs while a teleport is on its way, answers it, and is put back to where it dug. */
    @Test
    void whileATeleportIsOnItsWay() {
        PlayerContext player = client(Protocols.V1_21);
        tick(player, 0.5D, 4.0D);
        player.serverPlayerPosLook(nanos, 2.5D, 4.0D, 0.5D, 0.0F, 0.0F, 0);
        dig(player, 2, 4, 0, STONE);
        player.clientFlying(nanos, true, 2.5D, 4.0D, 0.5D, true, 0.0F, 0.0F, false);
        tick(player, 2.45D, 4.0D);
        tick(player, 0.45D, 4.0D);
        assertEquals(4.0D, backY);
        // The answer and the way back.
        assertEquals(2L, player.placements());
    }

    /**
     * It stands still in a block it dug, digs the next one and is put back: the way back is no proof that it sent every
     * tick, and it dug the next one from where it stood, before.
     */
    @Test
    void fromWhereItStoodStill() {
        PlayerContext player = client(Protocols.V1_21);
        for (int i = 0; i < 25; i++) {
            tick(player, 0.45D + 0.05D * (i & 1), 4.0D);
        }
        tick(player, 0.5D, 4.0D);
        dig(player, 1, 4, 0, STONE);
        tick(player, 0.9D, 4.0D);
        tick(player, 1.3D, 4.0D);
        silentTick(player);
        dig(player, 2, 4, 0, STONE);
        silentTick(player);
        tick(player, 0.5D, 4.0D);
        assertEquals(0.5D, backX);
        assertEquals(2, skipped);
        tick(player, 0.9D, 4.0D);
        tick(player, 1.3D, 4.0D);
        tick(player, 1.75D, 4.0D);
        tick(player, 1.3D, 4.0D);
        assertEquals(1.3D, backX);
    }
}
