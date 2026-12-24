package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.punish.SetbackRotation;
import java.lang.reflect.Proxy;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/**
 * A setback teleport another plugin cancels or redirects (PR #170 review): cancelled, nothing counts and no position
 * is taken from it; redirected, the position recorded is where the server put the player, not the setback target.
 */
class SetbackTeleportTest {

    /** A player whose teleport a listener cancels, redirects to 0.5 70 0.5, or lets land on its target. */
    private static Player player(Location[] stands, boolean redirect, boolean cancel) {
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "teleport":
                            if (cancel) {
                                return false;
                            }
                            Location to = (Location) args[0];
                            stands[0] = redirect ? new Location(null, 0.5, 70.0, 0.5) : to.clone();
                            return true;
                        case "getLocation":
                            Location into = (Location) args[0];
                            into.setX(stands[0].getX());
                            into.setY(stands[0].getY());
                            into.setZ(stands[0].getZ());
                            return into;
                        case "hashCode":
                            return 0;
                        case "equals":
                            return proxy == args[0];
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    @Test
    void aCancelledSetbackRecordsNothing() {
        Location[] stands = {new Location(null, 10.5, 4.0, 10.5)};
        Location landed = new Location(null, -1, -1, -1);
        assertFalse(SetbackTeleport.send(player(stands, false, true), new Location(null, 3.5, 4.0, 3.5), landed, null));
        assertEquals(-1.0, landed.getX());
        assertEquals(10.5, stands[0].getX());
    }

    @Test
    void aRedirectedSetbackRecordsWhereThePlayerLanded() {
        Location[] stands = {new Location(null, 10.5, 4.0, 10.5)};
        Location landed = new Location(null, -1, -1, -1);
        assertTrue(SetbackTeleport.send(player(stands, true, false), new Location(null, 3.5, 4.0, 3.5), landed, null));
        assertEquals(0.5, landed.getX());
        assertEquals(70.0, landed.getY());
    }

    @Test
    void aSetbackLandsOnItsTarget() {
        Location[] stands = {new Location(null, 10.5, 4.0, 10.5)};
        Location landed = new Location(null, -1, -1, -1);
        assertTrue(SetbackTeleport.send(player(stands, false, false), new Location(null, 3.5, 4.0, 3.25), landed, null));
        assertEquals(3.5, landed.getX());
        assertEquals(3.25, landed.getZ());
    }

    /** The S08 of a setback that went out keeps the client's look; a cancelled one leaves nothing to match. */
    @Test
    void onlyASetbackThatWentOutKeepsTheLook() {
        Location[] stands = {new Location(null, 10.5, 4.0, 10.5)};
        Location landed = new Location(null, -1, -1, -1);
        SetbackRotation rotation = new SetbackRotation();
        assertFalse(SetbackTeleport.send(player(stands, false, true), new Location(null, 3.5, 4.0, 3.5), landed,
                rotation));
        assertFalse(rotation.take(3.5, 4.0, 3.5));
        assertTrue(SetbackTeleport.send(player(stands, false, false), new Location(null, 3.5, 4.0, 3.5), landed,
                rotation));
        assertTrue(rotation.take(3.5, 4.0, 3.5));
    }
}
