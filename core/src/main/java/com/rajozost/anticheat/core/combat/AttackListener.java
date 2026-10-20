package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.PlayerContext;

/** Receives every attack once its geometry is known (at the end of the client tick it happened in). */
public interface AttackListener {

    void onAttack(PlayerContext player, AttackResult attack);
}
