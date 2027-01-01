package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * KillAuraQ: a spear's stab before it was charged. A 1.21.11+ client sends none ({@code Minecraft.startAttack} asks
 * {@code Player.cannotAttackWithItem(stack, 0)}), while the server lets one through up to five ticks early. Every attack
 * and every stab sets the client's ticker to 0 and every tick adds 1, so the ticks since the last one are the most it can
 * have; the highest attack speed the client may know gives the least it needs. A change of the item sets it back as
 * well, which only makes the client wait longer.
 *
 * <p>Such a client ends every tick with a packet, so the ticks are counted, not guessed. On the network thread.
 */
public final class SpearChecks extends CheckFamily implements PlayerContext.LeftClickListener {

    private static final double TICKS = 20D;
    /** The client divides floats. */
    private static final double ROUNDING = 1.0E-3D;

    private final SubCheck early = sub(CheckType.KILLAURA_Q);

    public SpearChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.KILLAURA_Q);
    }

    @Override
    public void onAttackClick(PlayerContext player, int entityId, long nanos) {
    }

    @Override
    public void onStab(PlayerContext player, boolean full, long nanos) {
        if (!full || player.modernSelf() == null || player.skipsTicks() || !early.settings().enabled) {
            return;
        }
        long ticks = player.attackCharge().ticksSinceAttack();
        double needs = TICKS / player.modernSelf().attribute(ConnectionEvents.ATTRIBUTE_ATTACK_SPEED).high();
        early.judged++;
        if ((double) ticks + ROUNDING < needs) {
            early.fail(player, 1.0D, String.format("stabbed %d ticks after its last attack, the spear takes %.1f", ticks,
                    needs));
        } else {
            early.pass();
        }
    }
}
