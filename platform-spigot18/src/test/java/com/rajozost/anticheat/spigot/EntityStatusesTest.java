package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** {@link EntityStatuses}: which of the server's {@code S19}s end the player's meal and its life. */
class EntityStatusesTest {

    private static final int SELF = 1;

    @Test
    void onlyThePlayersOwnMealEnds() {
        SlotWire wire = new SlotWire();
        List<String> told = new ArrayList<>();
        wire.session.context().addListeners(new PlayerContext.ItemUseListener() {
            @Override
            public void onItemUse(PlayerContext player, int kind) {
            }

            @Override
            public void onItemUseEnd(PlayerContext player, boolean fromServer) {
                told.add("use ended, from the server " + fromServer);
            }
        });
        wire.session.context().addListeners((PlayerContext.DeathListener) (player, nanos) -> told.add("died"));
        status(wire, SELF + 1, 9);
        status(wire, SELF, 2);
        assertEquals(new ArrayList<>(), told);
        status(wire, SELF, 9);
        status(wire, SELF, 3);
        assertEquals(Arrays.asList("use ended, from the server true", "died"), told);
    }

    private static void status(SlotWire wire, int entity, int status) {
        wire.write(PacketType.Play.Server.ENTITY_STATUS, buf -> buf.writeInt(entity).writeByte(status));
    }
}
