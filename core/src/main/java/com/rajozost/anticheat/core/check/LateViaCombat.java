package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;

import java.util.function.BooleanSupplier;

/**
 * Reach/Hitbox for a client whose version is named after it joined (ViaVersion on the proxy): it was attached as 1.8,
 * so this stays idle until {@code active} says it is a 1.9+ client, and then passes its attacks and ticks to the
 * delegate as for a client the server's own ViaVersion translates. The geometry follows the version by itself
 * ({@code PlayerContext.clientVersion}), and so do the ticks it may skip ({@code PlayerContext.coverSkippedTicks}:
 * the proxy's ViaVersion is not known to end 1.21.2+ ticks with a flying packet, so those count as skipping too).
 * Mob attacks reach it as unknown targets (1.9+ mobs have other boxes). No allocation.
 */
public final class LateViaCombat implements AttackListener, PlayerContext.TickListener {

    private final BooleanSupplier active;
    private final AttackListener attacks;
    private final PlayerContext.TickListener ticks;

    /** {@code delegate}: the Reach/Hitbox checks ({@link CombatChecks}), which also listen to ticks. */
    public <T extends AttackListener & PlayerContext.TickListener> LateViaCombat(BooleanSupplier active, T delegate) {
        this.active = active;
        this.attacks = delegate;
        this.ticks = delegate;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (active.getAsBoolean()) {
            // Releases the reports CombatChecks holds while an attack's owner is undecided.
            ticks.onClientTick(player, nanos);
        }
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        if (active.getAsBoolean()) {
            attacks.onAttack(player, attack);
        }
    }
}
