package com.rajozost.anticheat.core.check.antifireball;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.geometry.Intersections;

import java.util.function.Supplier;

/**
 * AntiFireball modules hit incoming fireballs by themselves. See {@code docs/checks/antifireball.md}.
 *
 * <ul>
 *   <li><b>AntiFireballA</b>: a hit on a large fireball no crosshair of the tick could have picked. The 1.8.9
 *       mouse-over picks an entity only where the look meets its box, grown by {@code getCollisionBorderSize} (1.0 for
 *       a fireball), within 3.0 blocks of the eye (6.0 in creative). Judged with Reach's geometry against every
 *       position the client may show the fireball at ({@link Fireballs}); the first hit of each fireball counts, as
 *       the client deflects it itself afterwards.</li>
 *   <li><b>AntiFireballB</b>: a hit on a small fireball or a wither skull. Both return false from
 *       {@code canBeCollidedWith}, so no mouse-over ever picks them; a module that hits every {@code EntityFireball}
 *       does.</li>
 * </ul>
 * Both are exact: a failure weighs 2 and the second is confirmed. O(1) per tick, no allocation unless one fails.
 */
public final class AntiFireballChecks extends CheckFamily implements PlayerContext.TickListener {

    private static final double WEIGHT = 2.0D;

    private final SubCheck unreachable = sub(CheckType.ANTIFIREBALL_A);
    private final SubCheck unpickable = sub(CheckType.ANTIFIREBALL_B);
    private long judged;

    public AntiFireballChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.ANTIFIREBALL_A, CheckType.ANTIFIREBALL_B);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        int hits = player.fireballHitsThisTick();
        if (hits > 0) {
            judged += hits;
            CheckSettings s = settings(CheckType.ANTIFIREBALL_A);
            if (s.enabled) {
                double missing = player.fireballReachExpansion();
                if (missing > s.margin) {
                    unreachable.failWeighted(player, s, sink, WEIGHT, missing, unreachable(player));
                } else {
                    unreachable.pass(s);
                }
            }
        }
        int type = player.unpickableHitThisTick();
        if (type >= 0) {
            CheckSettings s = settings(CheckType.ANTIFIREBALL_B);
            if (s.enabled) {
                unpickable.failWeighted(player, s, sink, WEIGHT, 1.0D, type == Fireballs.SMALL
                        ? "hit a small fireball, which no crosshair can pick"
                        : "hit a wither skull, which no crosshair can pick");
            }
        }
    }

    private static String unreachable(PlayerContext player) {
        double ray = player.fireballRayDistance();
        return ray == Intersections.MISS
                ? String.format("hit a fireball it was not looking at (its box would have to be %.2f larger)",
                player.fireballReachExpansion())
                : String.format("hit a fireball from %.2f blocks (limit %.1f)", ray, player.fireballReachLimit());
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.ANTIFIREBALL_A || type == CheckType.ANTIFIREBALL_B;
    }

    /** Hits on large fireballs AntiFireballA judged. */
    public long judged() {
        return judged;
    }
}
