package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.BooleanSupplier;

/**
 * Reach/Hitbox for a client whose version is named after it joined (ViaVersion on the proxy): it was attached as 1.8,
 * so this stays idle until {@code active} says it is a 1.9+ client, and then routes its attacks as for a client the
 * server's own ViaVersion translates: straight to the delegate when its release ends every tick with a flying packet
 * (1.21.2+), through a {@link SteadyTickGate} when it skips idle ticks (1.9-1.21.1). The geometry follows the version
 * by itself ({@code PlayerContext.clientVersion}). Mob attacks reach it as unknown targets (1.9+ mobs have other
 * boxes). No allocation.
 */
public final class LateViaCombat implements AttackListener, PlayerContext.TickListener {

    private final BooleanSupplier active;
    private final AttackListener delegate;
    private final SteadyTickGate gate;

    public LateViaCombat(BooleanSupplier active, AttackListener delegate) {
        this.active = active;
        this.delegate = delegate;
        this.gate = new SteadyTickGate(delegate);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        gate.onClientTick(player, nanos);
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        if (!active.getAsBoolean()) {
            return;
        }
        if (Protocols.skipsTicks(player.protocol())) {
            gate.onAttack(player, attack);
        } else {
            delegate.onAttack(player, attack);
        }
    }
}
