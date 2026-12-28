package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Random;
import java.util.UUID;

/**
 * A 1.21.11 client on flat ground that is hit again and again, with its jump key: {@code LocalPlayer.tick} reads the
 * key, jumps from the ground with the delay of 10 ticks and a rise of {@code max(power, motionY)}, sends the key if it
 * changed and then the movement. The hand presses at a time in milliseconds, not in a tick, and holds the key.
 */
final class JumpKeyDuel {

    /** The hand and the module on the jump key. Times are in ticks, with a fraction. */
    interface Hand {
        /** The next hit lands in the tick that ends at {@code hit}: when to press for it, or NaN. */
        default double aim(double hit, Random r) {
            return Double.NaN;
        }

        /** The same for a hand that also knows the last hit's tick: one that keeps the beat does not see the next hit. */
        default double aim(double last, double hit, Random r) {
            return aim(hit, r);
        }

        /** The player lands in the tick that ends at {@code landing}: when to press for it, or NaN. */
        default double land(double landing, Random r) {
            return Double.NaN;
        }

        /** Presses at random, per tick in the fight. */
        default double noise() {
            return 0.0D;
        }

        /** Never lets go of the key. */
        default boolean holds() {
            return false;
        }

        /** A module's press in the knockback tick, one tick long. */
        default double module() {
            return 0.0D;
        }
    }

    /** Ticks from one hit to the next. */
    interface Fight {
        int next(Random r);
    }

    static final class Result {
        int failed;
        int confirmed;
        /** Knockbacks until VelocityI confirmed, or -1. */
        int confirmedAfter = -1;
        int confirmedE;
        int resets;
        int onGround;
        double lowest;
    }

    private static final int SELF = 7;
    private static final double GROUND = 64.0D;
    private static final double POWER = (double) 0.42F;
    private static final CheckConfig CONFIG = CheckConfig.defaults();

    /** How long a press lasts (ticks): 60 to 150 ms. */
    private static double held(Random r) {
        return 1.2D + r.nextDouble() * 1.8D;
    }

    /**
     * @param keys   the server sees the keys
     * @param rhythm ticks between hits: this many and up to {@code spread} more
     * @param lift   the knockback's vertical motion
     */
    static Result run(long seed, Hand hand, boolean keys, int knockbacks, int rhythm, int spread, double lift) {
        return run(seed, hand, keys, knockbacks, r -> rhythm + r.nextInt(spread + 1), lift);
    }

    static Result run(long seed, Hand hand, boolean keys, int knockbacks, Fight fight, double lift) {
        Random r = new Random(seed);
        Result result = new Result();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        ctx.clientVersion(0L, Protocols.V1_21_11);
        ctx.clientTickEnd(0L);
        if (keys) {
            ctx.clientInput(0L, InputKeys.STATE);
        }
        int[] hits = {0};
        JumpResetChecks checks = new JumpResetChecks(() -> CONFIG, v -> {
            if (v.check == CheckType.VELOCITY_I) {
                result.failed++;
                if (v.confirmed) {
                    result.confirmed++;
                    if (result.confirmedAfter < 0) {
                        result.confirmedAfter = hits[0];
                    }
                }
            } else if (v.check == CheckType.VELOCITY_E && v.confirmed) {
                result.confirmedE++;
            }
        });
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, SELF);

        double x = 0.0D;
        double y = GROUND;
        double mx = 0.0D;
        double my = 0.0D;
        double sentX = 0.0D;
        double sentY = 0.0D;
        int unsent = 0;
        boolean onGround = true;
        int delay = 0;
        short id = -1;
        int tick = 0;
        int nextHit = 30;
        double press = hand.aim(0.0D, nextHit, r);
        double latePress = Double.NaN;
        double landPress = Double.NaN;
        double release = -1.0D;
        boolean sentKey = false;
        while (hits[0] < knockbacks) {
            tick++;
            long t = tick * 50_000_000L;
            boolean knockback = tick == nextHit;
            // The hand: presses since the last tick are read now; a key is down in every tick until it is let go.
            if (press <= tick) {
                release = Math.max(release, press + held(r));
                press = Double.NaN;
            }
            if (latePress <= tick) {
                release = Math.max(release, latePress + held(r));
                latePress = Double.NaN;
            }
            if (landPress <= tick) {
                release = Math.max(release, landPress + held(r));
                landPress = Double.NaN;
            }
            if (r.nextDouble() < hand.noise()) {
                release = Math.max(release, tick - r.nextDouble() + held(r));
            }
            boolean key = hand.holds() || release > tick || knockback && onGround && r.nextDouble() < hand.module();

            short before = id--;
            short after = id--;
            ctx.serverTransaction(t, 0, before, false);
            if (knockback) {
                ctx.serverEntityVelocity(0, SELF, 3200, (int) (lift * 8000.0D), 0);
                mx = 0.4D;
                my = (int) (lift * 8000.0D) / 8000.0D;
                hits[0]++;
                result.onGround += onGround ? 1 : 0;
                nextHit = tick + fight.next(r);
                latePress = press; // aimed at this hit, and still to come
                press = hand.aim(tick, nextHit, r);
            }
            ctx.serverTransaction(t, 0, after, false);
            ctx.clientTransaction(t, 0, before, true);
            ctx.clientTransaction(t, 0, after, true);

            if (delay > 0) {
                delay--;
            }
            if (!key) {
                delay = 0;
            } else if (onGround && delay == 0) {
                my = Math.max(POWER, my);
                delay = 10;
                result.resets += knockback ? 1 : 0;
            }
            boolean wasOnGround = onGround;
            x += mx;
            y += my;
            onGround = y <= GROUND;
            if (onGround) {
                y = GROUND;
                my = 0.0D;
            } else if (wasOnGround) {
                landPress = hand.land(tick + airTicks(my), r);
            }
            mx *= wasOnGround ? 0.6D * 0.91D : 0.91D;
            my = (my - 0.08D) * 0.98D;

            if (keys && key != sentKey) {
                ctx.clientInput(t, key ? InputKeys.JUMP : 0);
                sentKey = key;
            }
            boolean moved = (x - sentX) * (x - sentX) + (y - sentY) * (y - sentY) > 4.0E-8D || ++unsent >= 20;
            if (moved) {
                sentX = x;
                sentY = y;
                unsent = 0;
            }
            ctx.clientFlying(t, moved, x, y, 0.0D, true, 0.0F, 0.0F, onGround);
        }
        result.lowest = checks.jumpTimingLowestLog();
        return result;
    }

    /** Ticks from a take-off with this motion until the feet are down again. */
    private static int airTicks(double motion) {
        double height = motion;
        int n = 0;
        while (height > 0.0D) {
            motion = (motion - 0.08D) * 0.98D;
            height += motion;
            n++;
        }
        return n;
    }

    private JumpKeyDuel() {
    }
}
