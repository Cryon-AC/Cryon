package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.ModernCheckSet;
import com.rajozost.anticheat.core.check.client.ClientRules;
import com.rajozost.anticheat.core.sight.Occluders;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import java.util.function.Supplier;

/** A client of a modern server without a platform: what registers the checks of a {@link ModernCheckSet} on its context. */
public class ModernHost implements ModernCheckSet.Host {

    private final PlayerContext player;
    private final CameraWatch camera = new CameraWatch();
    /** Reach and Hitbox, once registered. */
    public CombatChecks combat;

    public ModernHost(PlayerContext player) {
        this.player = player;
    }

    @Override
    public void add(Object check) {
        player.addListeners(check);
    }

    @Override
    public void addFights(CombatChecks checks) {
        combat = checks;
        player.addAttackListener(checks);
        player.addTickListener(checks);
    }

    @Override
    public CameraWatch camera() {
        return camera;
    }

    @Override
    public Occluders occluders() {
        return Occluders.PACKETS_ONLY;
    }

    @Override
    public Supplier<ClientRules> clientRules() {
        return null;
    }

    @Override
    public ClientBlocks blocks() {
        return null;
    }
}
