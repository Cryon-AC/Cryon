package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * End crystals a client has hit. Vanilla waits for the server to remove the crystal; the widely used "crystal
 * optimizer" mods take it out of the client's world at the hit and pick again, so the tick's next click meets what is
 * behind it. "One target per tick" does not hold after such a hit. Network thread only.
 */
public final class HitCrystals {

    private HitCrystals() {
    }

    /** True if a later click of the tick in which the player attacked entity {@code id} may meet something else. */
    public static boolean opensUp(PlayerContext player, int id) {
        if (!Protocols.newerThan18(player.protocol())) {
            return false;
        }
        TrackedPlayer mob = player.mobs().get(id);
        return mob != null && mob.mobType() == MobSizes.ENDER_CRYSTAL;
    }
}
