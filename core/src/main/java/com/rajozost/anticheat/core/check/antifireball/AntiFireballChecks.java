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

/** AntiFireball modules hit incoming fireballs by themselves. See {@code docs/checks/antifireball.md}. */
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
        int hits = player.fireballHits().fireballHitsThisTick();
        if (hits > 0) {
            judged += hits;
            CheckSettings s = settings(CheckType.ANTIFIREBALL_A);
            if (s.enabled) {
                double missing = player.fireballHits().fireballReachExpansion();
                if (missing > s.margin) {
                    unreachable.failWeighted(player, s, sink, WEIGHT, missing, unreachable(player));
                } else {
                    unreachable.pass(s);
                }
            }
        }
        int type = player.fireballHits().unpickableHitThisTick();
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
        double ray = player.fireballHits().fireballRayDistance();
        return ray == Intersections.MISS
                ? String.format("hit a fireball it was not looking at (its box would have to be %.2f larger)",
                player.fireballHits().fireballReachExpansion())
                : String.format("hit a fireball from %.2f blocks (limit %.1f)", ray,
                player.fireballHits().fireballReachLimit());
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.ANTIFIREBALL_A || type == CheckType.ANTIFIREBALL_B;
    }

    /** Hits on large fireballs AntiFireballA judged. */
    public long judged() {
        return judged;
    }
}
