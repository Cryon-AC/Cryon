package com.rajozost.anticheat.core.check.autototem;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.sim.TotemBaitSimulation;
import com.rajozost.anticheat.core.sim.TotemBaitSimulation.Who;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.UUID;
import java.util.function.Consumer;

/** AutoTotemB on {@link TotemBaitSimulation}. */
class TotemBaitChecksTest {

    private String run(int runs, Consumer<TotemBaitSimulation.Config> tweak) {
        int caught = 0;
        long judged = 0;
        long pops = 0;
        long dips = 0;
        double worst = 0D;
        double[] popsTo = new double[runs];
        double[] secs = new double[runs];
        for (int seed = 0; seed < runs; seed++) {
            TotemBaitSimulation.Config c = new TotemBaitSimulation.Config();
            c.seed = seed;
            c.oneWay = new double[]{5D, 25D, 75D, 150D}[seed % 4];
            c.jitter = seed % 3 * 3D;
            tweak.accept(c);
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
            TotemBaitSimulation[] sim = new TotemBaitSimulation[1];
            double[] at = {-1D, -1D};
            double[] most = new double[1];
            TotemBaitChecks[] check = new TotemBaitChecks[1];
            long[] last = new long[1];
            check[0] = new TotemBaitChecks(CheckConfig::defaults, v -> {
                if (v.confirmed && at[0] < 0) {
                    at[0] = sim[0].pops;
                    at[1] = last[0] / 1E9D;
                }
            });
            ctx.addListeners(check[0]);
            ctx.addTickListener((p, n) -> {
                last[0] = n;
                most[0] = Math.max(most[0], check[0].evidence());
            });
            sim[0] = new TotemBaitSimulation(c, ctx);
            check[0].setTable(new TotemBaitChecks.Table() {
                @Override
                public boolean deal() {
                    return sim[0].deal();
                }

                @Override
                public void putBack() {
                    sim[0].putBack();
                }
            });
            sim[0].run();
            judged += check[0].judged();
            pops += sim[0].pops;
            dips += sim[0].dips;
            worst = Math.max(worst, most[0]);
            popsTo[seed] = at[0] < 0 ? 1E9 : at[0];
            secs[seed] = at[0] < 0 ? 1E9 : at[1];
            caught += at[0] >= 0 ? 1 : 0;
        }
        Arrays.sort(popsTo);
        Arrays.sort(secs);
        return caught + "/" + runs + " pops " + popsTo[runs / 2] + " s " + (long) secs[runs / 2] + " judged " + judged + " of " + pops
                + " pops, dips " + dips + " max " + worst;
    }

    @Test
    void probe() {
        for (Who who : new Who[]{Who.HAND, Who.TWICE, Who.MASH}) {
            System.out.println("PROBE " + who + " " + run(400, c -> c.who = who));
        }
        System.out.println("PROBE twice always " + run(400, c -> { c.who = Who.TWICE; c.twice = 1D; c.totems = 4; }));
        for (double heeds : new double[]{.5, .7, .8, .9, 1}) for (double reaction : new double[]{250, 400, 500}) {
            System.out.println("PROBE warned heeds " + heeds + " " + reaction + " " + run(400, c -> { c.who = Who.WARNED; c.heeds = heeds; c.reaction = reaction; c.totems = 3; }));
        }
        for (int[] d : new int[][]{{0, 0}, {1, 3}, {3, 6}, {2, 8}, {4, 12}, {6, 20}}) {
            for (int totems = 1; totems <= 3; totems++) {
                int t = totems;
                System.out.println("PROBE module " + d[0] + "-" + d[1] + " totems " + t + " " + run(200, c -> {
                    c.who = Who.MODULE; c.delayMin = d[0]; c.delayMax = d[1]; c.totems = t; }));
            }
        }
        System.out.println("PROBE module misses .2 " + run(200, c -> { c.who = Who.MODULE; c.misses = .2; }));
        System.out.println("PROBE module low .2 " + run(200, c -> { c.who = Who.MODULE; c.low = .2; }));
        System.out.println("PROBE module clicks " + run(200, c -> { c.who = Who.MODULE; c.clicks = true; }));
        System.out.println("PROBE module empty " + run(200, c -> { c.who = Who.MODULE_EMPTY; }));
    }
}
