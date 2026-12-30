package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.PredictionWorld;

import org.junit.jupiter.api.Test;

/**
 * What the server gave a client that walks on flat stone: many speed modifiers, a weaker effect after a stronger one,
 * many slowed hits in a tick, a new entity. The motion is 1.8.9's own, written out here.
 */
class FlatStoneTest {

    private static final int JUMP = 8;
    private static final int HASTE = 3;

    private static final class Client implements PredictionWorld {
        final PlayerContext ctx = new PlayerContext(new UUID(1, 2), "t");
        final List<String> flags = new ArrayList<>();
        final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.PREDICTION_A) {
                flags.add(v.detail);
            }
        });
        int haste = -99;
        long ns = 1_000_000_000L;
        short id = -1;
        double x = 0.5D;
        double y = 64.0D;
        double z = 0.5D;
        double mx;
        double my;
        double mz;
        double sentX;
        double sentY;
        double sentZ;
        boolean ground = true;
        boolean first = true;
        int since;

        Client(int protocol) {
            ctx.addListeners(checks);
            ctx.clientVersion(0L, protocol);
            ctx.serverJoinGame(0L, 1);
        }

        @Override
        public void clientHaste(int amplifier) {
            haste = amplifier;
        }

        @Override
        public int state(int bx, int by, int bz) {
            return by < 64 ? 1 << 4 : 0;
        }

        @Override
        public void at(long acked) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        @Override
        public boolean knockbackItem() {
            return true;
        }

        void frame(Runnable updates) {
            short before = id--;
            short after = id--;
            ctx.serverTransaction(ns++, 0, before, false);
            updates.run();
            ctx.serverTransaction(ns++, 0, after, false);
            ctx.clientTransaction(ns++, 0, before, true);
            ctx.clientTransaction(ns++, 0, after, true);
        }

        /** One tick forward at {@code speed} (0: no key), with a jump at that level of Jump Boost, or -1. */
        void step(float speed, int jumpLevel) {
            mx = Math.abs(mx) < 0.005D ? 0.0D : mx;
            my = Math.abs(my) < 0.005D ? 0.0D : my;
            mz = Math.abs(mz) < 0.005D ? 0.0D : mz;
            if (jumpLevel >= 0 && ground) {
                my = (double) 0.42F + (double) (0.1F * jumpLevel);
            }
            float drag = ground ? 0.6F * 0.91F : 0.91F;
            if (speed > 0.0F) {
                mz += 0.98F * (ground ? speed * (0.16277136F / (drag * drag * drag)) : 0.02F);
            }
            x += mx;
            y += my;
            z += mz;
            ground = y < 64.0D;
            if (ground) {
                y = 64.0D;
                my = 0.0D;
            }
            mx *= drag;
            mz *= drag;
            my = (my - 0.08D) * 0.9800000190734863D;
            double dx = x - sentX;
            double dy = y - sentY;
            double dz = z - sentZ;
            boolean sends = first || dx * dx + dy * dy + dz * dz > 0.0009D || since >= 20;
            ctx.clientFlying(ns++, sends, x, y, z, first, 0.0F, 0.0F, ground);
            since++;
            if (sends) {
                sentX = x;
                sentY = y;
                sentZ = z;
                since = 0;
            }
            first = false;
            checks.drain(this);
            ns = (ns / 50_000_000L + 1L) * 50_000_000L;
        }

        void walk(int ticks) {
            for (int i = 0; i < ticks; i++) {
                frame(() -> { });
                step(0.1F, -1);
            }
        }

        void effect(int effect, int amplifier) {
            ctx.serverEntityEffect(ns++, 1, effect, amplifier);
        }

        void explained(String what) {
            assertEquals(0, flags.size(), what + ": " + flags);
            assertEquals(0L, checks.failures(), what);
            assertFalse(checks.holdsSetback(), what);
        }
    }

    @Test
    void everyModifierCounts() {
        for (int op = 0; op <= 2; op++) {
            for (int n : new int[]{1, 16, 17, 40}) {
                Client c = new Client(47);
                c.walk(12);
                double sum = op == 0 ? 0.1D : 1.0D;
                long[] most = new long[n];
                long[] least = new long[n];
                double[] amounts = new double[n];
                int[] ops = new int[n];
                for (int i = 0; i < n; i++) {
                    least[i] = i + 1;
                    ops[i] = op;
                    amounts[i] = op == 0 ? 0.01D : 0.03D;
                    sum = op == 2 ? sum * (1.0D + amounts[i]) : sum + amounts[i];
                }
                float speed = (float) (op == 0 ? sum : 0.1D * sum);
                c.frame(() -> c.ctx.serverMovementSpeed(c.ns++, 0.1D, most, least, amounts, ops));
                for (int i = 0; i < 6; i++) {
                    c.step(speed, -1);
                    c.frame(() -> { });
                }
                c.explained(n + " modifiers, operation " + op);
            }
        }
    }

    /** Jump Boost II, then I: a client before 1.16 keeps II ({@code PotionEffect.combine}), a newer one takes I. */
    @Test
    void aWeakerJumpBoostReplacesAStrongerOneOnlyFrom116() {
        jumpsAt(47, false, 2, true);
        jumpsAt(47, false, 1, false);
        jumpsAt(47, true, 1, true);
        jumpsAt(47, true, 2, false);
    }

    private static void jumpsAt(int protocol, boolean removed, int level, boolean vanilla) {
        Client c = new Client(protocol);
        c.walk(12);
        c.frame(() -> c.effect(JUMP, 1));
        c.step(0.1F, -1);
        c.frame(() -> {
            if (removed) {
                c.ctx.serverRemoveEntityEffect(c.ns++, 1, JUMP);
            }
            c.effect(JUMP, 0);
        });
        c.step(0.1F, level);
        c.walk(3);
        String what = "II" + (removed ? ", removed" : "") + ", I, jump with " + level;
        if (vanilla) {
            c.explained(what);
        } else {
            assertTrue(c.checks.maxOffset() > 0.05D, what + " is no vanilla jump: " + c.checks.maxOffset());
        }
    }

    /** With Knockback on the sword each hit takes 40 %; after a frame that took long there are many in a tick. */
    @Test
    void everyHitOfTheTickSlows() {
        for (int hits : new int[]{1, 7, 8, 9, 10, 14, 30, 80}) {
            Client c = new Client(47);
            c.ctx.serverSpawnPlayer(2, 8, 16, 64 * 32, 151);
            c.ctx.serverHeldItemChange(c.ns++, 0);
            c.ctx.serverSlotKnockback(c.ns++, 36);
            c.ctx.serverSetSlot(c.ns++, 0, 36);
            c.walk(12);
            assertTrue(c.ctx.hand().surelyKnockback());
            c.ns += 450_000_000L;
            c.frame(() -> c.ctx.serverEntityVelocity(c.ns++, 1, 3200, 2880, 0));
            c.mx = 0.4D;
            c.my = 0.36D;
            c.mz = 0.0D;
            for (int i = 0; i < hits; i++) {
                c.ctx.clientSwing(c.ns++);
                c.ctx.clientAttack(c.ns++, 8);
                c.mx *= 0.6D;
            }
            c.step(0.0F, -1);
            for (int i = 0; i < 3; i++) {
                c.frame(() -> { });
                c.step(0.0F, -1);
            }
            c.explained(hits + " hits");
        }
    }

    /** {@code S07}: the new entity has no Haste, also one still on its way to the old entity, until a new S1D. */
    @Test
    void aNewEntityHasNoHaste() {
        for (boolean onItsWay : new boolean[]{false, true}) {
            Client c = new Client(47);
            c.walk(10);
            if (!onItsWay) {
                c.frame(() -> c.effect(HASTE, 1));
                c.step(0.1F, -1);
                c.walk(8);
                assertEquals(1, c.haste);
            }
            short before = c.id--;
            short after = c.id--;
            c.ctx.serverTransaction(c.ns++, 0, before, false);
            if (onItsWay) {
                c.effect(HASTE, 1);
            }
            c.ctx.serverRespawn(c.ns++);
            c.ctx.serverPlayerPosLook(c.ns++, c.x, c.y, c.z, 0.0F, 0.0F, 0);
            c.ctx.serverTransaction(c.ns++, 0, after, false);
            c.ctx.clientTransaction(c.ns++, 0, before, true);
            c.ctx.clientFlying(c.ns++, true, c.x, c.y, c.z, true, 0.0F, 0.0F, false);
            c.ctx.clientTransaction(c.ns++, 0, after, true);
            c.ground = false;
            c.mx = 0.0D;
            c.my = 0.0D;
            c.mz = 0.0D;
            c.first = true;
            c.step(0.1F, -1);
            c.walk(10);
            assertEquals(-1, c.haste);
            c.frame(() -> c.effect(HASTE, 0));
            c.step(0.1F, -1);
            c.walk(8);
            assertEquals(0, c.haste);
            c.explained("respawn");
        }
    }
}
