package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.interact.BlockClickChecks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Clicks and digs on a modern server: the player of {@link ModernWallTest} looks around among the changing blocks,
 * clicks what the 1.21.11 client's crosshair is on, digs it and builds against it. A cheat's click names something else.
 */
class ModernClickTest {

    enum Cheat {
        NONE(null, null),
        /** The second block along the look. */
        THROUGH(CheckType.INTERACT_A, CheckType.INTERACT_A),
        /** An empty cell before the block, where the look enters it. */
        AIR(CheckType.SCAFFOLD_F, CheckType.NUKER_B),
        /** A point that the look only comes to inside the block; a dig on a side that the look does not meet. */
        POINT(CheckType.SCAFFOLD_H, CheckType.INTERACT_D);

        final CheckType click;
        final CheckType dig;

        Cheat(CheckType click, CheckType dig) {
            this.click = click;
            this.dig = dig;
        }
    }

    private static final double REACH = 4.5D;

    @Test
    void whatTheCrosshairIsOnNeverFails() {
        long clicks = 0;
        long judged = 0;
        for (int seed = 0; seed < 300; seed++) {
            Builder b = new Builder(seed, Cheat.NONE);
            b.run(1200);
            assertEquals(new ArrayList<>(), b.failed, "seed " + seed);
            clicks += b.clicks;
            judged += b.checks.judged();
        }
        assertTrue(judged > 100_000 && judged > 0.8D * clicks, judged + " of " + clicks);
    }

    @Test
    void aClickOnAnythingElseFails() {
        for (Cheat cheat : Cheat.values()) {
            if (cheat == Cheat.NONE) {
                continue;
            }
            long clicked = 0;
            long clicksFailed = 0;
            long dug = 0;
            long digsFailed = 0;
            for (int seed = 0; seed < 300; seed++) {
                Builder b = new Builder(seed, cheat);
                b.run(200);
                clicked += b.cheatedClicks;
                dug += b.cheatedDigs;
                clicksFailed += b.checks.failures(cheat.click);
                digsFailed += b.checks.failures(cheat.dig) + (cheat == Cheat.POINT
                        ? b.checks.failures(CheckType.INTERACT_E) : 0L);
            }
            if (cheat.click == cheat.dig) {
                clicked += dug; // both counts hold both
                digsFailed = clicksFailed;
                dug = clicked;
            }
            String failed = cheat + ": " + clicksFailed + " of " + clicked + " clicks, " + digsFailed + " of " + dug
                    + " digs";
            assertTrue(clicked > 1000 && clicksFailed > 0.85D * clicked, failed);
            assertTrue(dug > 500 && digsFailed > 0.8D * dug, failed);
        }
    }

    private static final class Click {
        final int x;
        final int y;
        final int z;
        final int side;
        final float[] at;

        Click(int x, int y, int z, int side, double px, double py, double pz) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.side = side;
            at = new float[] {(float) (px - x), (float) (py - y), (float) (pz - z)};
        }
    }

    static final class Builder extends ModernWallTest.Fight {
        final List<String> failed = new ArrayList<>();
        final BlockClickChecks checks = new BlockClickChecks(CheckConfig::defaults, v -> failed.add(now + " " + v.check
                + " " + v.detail));
        final Cheat cheats;
        final ArrayDeque<Click> sent = new ArrayDeque<>();
        final ArrayDeque<Boolean> digs = new ArrayDeque<>();
        /** What the crosshair is on in this tick. */
        private Click pick;
        /** What the packets of the tick name. */
        private Click named;
        int clicks;
        int cheatedClicks;
        int cheatedDigs;

        Builder(int seed, Cheat cheat) {
            super(seed, ModernWallTest.Cheat.NONE);
            cheats = cheat;
            ctx.addListeners(checks);
        }

        @Override
        void picks(long tick) {
            double ex = mover.x;
            double ey = mover.eyeY();
            double ez = mover.z;
            float yaw = random.nextFloat() * 360F - 180F;
            float pitch = random.nextInt(3) == 0 ? random.nextFloat() * 180F - 90F : 20F + random.nextFloat() * 65F;
            LookVector.variant(Protocols.lookFormula(Protocols.V1_21_11), 0, yaw, pitch, look);
            looks.put(tick, new float[] {yaw, pitch, 0});
            pick = arrived ? cast(ex, ey, ez, 0) : null;
            named = pick;
            if (pick != null && cheats != Cheat.NONE) {
                named = random.nextInt(4) == 0 ? cheated(ex, ey, ez) : null;
            }
            if (named != null && random.nextInt(3) == 0) {
                sends(random.nextInt(3) == 0);
            }
        }

        /** The first block of the look, behind {@code behind} others. */
        private Click cast(double ex, double ey, double ez, int behind) {
            double dx = look.x * REACH;
            double dy = look.y * REACH;
            double dz = look.z * REACH;
            List<int[]> passed = new ArrayList<>();
            while (ray.cast(TABLE, (x, y, z) -> {
                for (int[] p : passed) {
                    if (p[0] == x && p[1] == y && p[2] == z) {
                        return 0;
                    }
                }
                return sees(x, y, z);
            }, false, ex, ey, ez, dx, dy, dz)) {
                double t = ray.nearest == 0.0D ? 0.001D : ray.nearest;
                if (passed.size() == behind) {
                    return new Click(ray.x, ray.y, ray.z, ray.face, ex + dx * t, ey + dy * t, ez + dz * t);
                }
                passed.add(new int[] {ray.x, ray.y, ray.z});
            }
            return null;
        }

        private Click cheated(double ex, double ey, double ez) {
            if (cheats == Cheat.THROUGH) {
                return cast(ex, ey, ez, 1);
            }
            double t = random.nextDouble() * REACH;
            if (cheats == Cheat.POINT) {
                double far = (pick.x + pick.at[0] - ex) * look.x + (pick.y + pick.at[1] - ey) * look.y
                        + (pick.z + pick.at[2] - ez) * look.z + 0.02D + random.nextDouble() * 0.2D;
                return new Click(pick.x, pick.y, pick.z, pick.side, ex + look.x * far, ey + look.y * far,
                        ez + look.z * far);
            }
            // The cell of a point on the way, on the side the look comes in by.
            int x = (int) Math.floor(ex + look.x * t);
            int y = (int) Math.floor(ey + look.y * t);
            int z = (int) Math.floor(ez + look.z * t);
            double tx = ((look.x > 0 ? x : x + 1) - ex) / look.x;
            double ty = ((look.y > 0 ? y : y + 1) - ey) / look.y;
            double tz = ((look.z > 0 ? z : z + 1) - ez) / look.z;
            double in = Math.max(tx, Math.max(ty, tz));
            boolean before = in > 0.0D && in < (pick.x + pick.at[0] - ex) * look.x + (pick.y + pick.at[1] - ey) * look.y
                    + (pick.z + pick.at[2] - ez) * look.z - 1.0E-3D;
            return !before || sees(x, y, z) != 0 ? null : new Click(x, y, z, in == tx ? look.x > 0 ? 4 : 5 : in == ty
                    ? look.y > 0 ? 0 : 1 : look.z > 0 ? 2 : 3, ex + look.x * in, ey + look.y * in, ez + look.z * in);
        }

        /** A click or a dig that changes nothing. */
        private void sends(boolean dig) {
            Click c = counts(dig);
            toServer(() -> arrives(c, dig, arrival));
        }

        private Click counts(boolean dig) {
            clicks++;
            cheatedClicks += cheats != Cheat.NONE && !dig ? 1 : 0;
            cheatedDigs += cheats != Cheat.NONE && dig ? 1 : 0;
            Click c = named;
            return cheats != Cheat.POINT || !dig ? c : new Click(c.x, c.y, c.z, (c.side + 1 + random.nextInt(5)) % 6,
                    0, 0, 0);
        }

        /** As {@code ModernInboundBridge} tells it. */
        private void arrives(Click c, boolean dig, long nanos) {
            if (dig) {
                int action = random.nextBoolean() ? ConnectionEvents.DIG_START : ConnectionEvents.DIG_FINISH;
                ctx.clientRawFields(nanos, ConnectionEvents.RAW_DIG, action, c.x, c.y, c.z, c.side);
                ctx.clientDigging(nanos, action);
                ctx.digTarget(nanos, c.x, c.y, c.z, -1, 0, 0);
            } else {
                ctx.clientClickPoint(nanos, false, c.x, c.y, c.z, c.side, c.at[0], c.at[1], c.at[2]);
                ctx.clientBlockPlace(nanos, c.side);
            }
        }

        /** The block under the crosshair, or the cell before it to build in. */
        @Override
        int aims() {
            if (named == null) {
                return super.aims();
            }
            int s = named.side;
            int x = named.x + (s == 4 ? -1 : s == 5 ? 1 : 0);
            int y = named.y + (s == 0 ? -1 : s == 1 ? 1 : 0);
            int z = named.z + (s == 2 ? -1 : s == 3 ? 1 : 0);
            if (random.nextInt(3) > 0 && !outside(x, y, z) && shown[index(x, y, z)] == 0) {
                return index(x, y, z);
            }
            return outside(named.x, named.y, named.z) ? super.aims() : index(named.x, named.y, named.z);
        }

        @Override
        void clicks(int i, boolean dig) {
            boolean own = named != null && (dig ? x(i) == named.x && y(i) == named.y && z(i) == named.z
                    : Math.abs(x(i) - named.x) + Math.abs(y(i) - named.y) + Math.abs(z(i) - named.z) == 1);
            digs.add(dig);
            sent.add(own ? counts(dig) : NOBODY);
            // One that the checks are not told of: nor of another in its tick.
            named = own ? named : null;
        }

        private static final Click NOBODY = new Click(0, 0, 0, 0, 0, 0, 0);

        @Override
        void acted(long nanos) {
            super.acted(nanos);
            Click c = sent.poll();
            boolean dig = digs.poll();
            if (c != NOBODY) {
                arrives(c, dig, nanos);
            }
        }

        @Override
        void moves(long tick) {
            // The second click of a tick is on what the first one was.
            if (named != null && random.nextInt(4) == 0) {
                sends(random.nextBoolean());
            }
            super.moves(tick);
        }

        @Override
        void judged() {
            super.judged();
            checks.drain(lane);
        }
    }
}
