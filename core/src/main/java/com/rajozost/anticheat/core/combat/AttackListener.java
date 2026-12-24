package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.PlayerContext;

/** Receives every attack once its geometry is known (at the end of the client tick it happened in). */
public interface AttackListener {

    void onAttack(PlayerContext player, AttackResult attack);

    /**
     * True if this listener judges attacks on mobs ({@link AttackResult#mob}) like attacks on players. False (the
     * default): such attacks reach it with {@link AttackResult.Status#UNKNOWN_TARGET}, as does one on an id the client was
     * never sent, which the server ignores: a listener that learns the calm time must not take it for a fight.
     */
    default boolean acceptsMobs() {
        return false;
    }
}
