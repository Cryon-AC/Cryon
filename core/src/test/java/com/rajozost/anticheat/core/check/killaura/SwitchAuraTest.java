package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Aura;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Profile;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A switch aura over two players (red team, 2026-12-20): KillAuraB needs both in one tick and KillAuraM three players,
 * so neither sees it. What catches it is the rotation: a silent or visible snap onto each target in turn (KillAuraG
 * for one or two ticks per target, KillAuraF from about four), with or without rounding to mouse steps, 25-70 degrees
 * apart. A smoothed switch is the aim-smoothing hole (AimM, red team {@code aim-smoothing-frames}), not a switch one.
 */
class SwitchAuraTest {

    private static final CheckType[] SWITCH_CHECKS = {CheckType.KILLAURA_B, CheckType.KILLAURA_F,
            CheckType.KILLAURA_G, CheckType.KILLAURA_M, CheckType.KILLAURA_N};

    private static Map<CheckType, Integer> confirmed(Profile p, long seed) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
        ctx.addListeners(new KillAuraChecks(CheckConfig::defaults, v -> {
            if (v.confirmed) {
                confirmed.merge(v.check, 1, Integer::sum);
            }
        }));
        new KillAuraSimulation(p, seed).run(ctx);
        return confirmed;
    }

    private static int switchConfirmed(Map<CheckType, Integer> confirmed) {
        int n = 0;
        for (CheckType t : SWITCH_CHECKS) {
            n += confirmed.getOrDefault(t, 0);
        }
        return n;
    }

    @Test
    void handFightingNextToASecondPlayerPasses() {
        for (double yaw : new double[]{25, 40, 70}) {
            for (long seed = 1; seed <= 3; seed++) {
                Profile p = new Profile().named("vanilla, second player at " + yaw);
                p.secondYawDeg = yaw;
                Map<CheckType, Integer> c = confirmed(p, seed);
                assertTrue(switchConfirmed(c) == 0, p.name + " seed " + seed + ": " + c);
            }
        }
    }

    @Test
    void switchAuraOverTwoPlayersIsConfirmed() {
        for (double yaw : new double[]{25, 40, 70}) {
            for (int ticks : new int[]{1, 2, 4, 8}) {
                for (int mode = 0; mode < 3; mode++) {
                    Profile p = new Profile().named("switch " + ticks + " ticks, " + yaw + " deg, "
                            + (mode == 0 ? "silent" : mode == 1 ? "visible" : "visible, mouse steps")).aura(Aura.SWITCH);
                    p.secondYawDeg = yaw;
                    p.switchTicks = ticks;
                    p.switchVisible = mode > 0;
                    p.switchGcd = mode == 2;
                    for (long seed = 1; seed <= 2; seed++) {
                        Map<CheckType, Integer> c = confirmed(p, seed);
                        assertTrue(switchConfirmed(c) > 0, p.name + " seed " + seed + ": " + c);
                    }
                }
            }
        }
    }
}
