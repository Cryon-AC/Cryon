package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Small wire models of cheats that only one timing rule sees, for the simulator: knockback held a little or behind a
 * frozen client, a game slowed on the way down, hits sent in the knockback tick, and a mouse step of another sensitivity. The same models as those rules'
 * unit tests, written as a trace, so that a measurement of what a rule adds sees them.
 */
final class TimingScenarios {

    /** What {@link #heldKnockback} models: when the own knockback is answered, not where it moves the player. */
    static final String[] KNOCKBACK_SCOPE = {"KnockbackDelay", "Timer"};
    /** What {@link #slowFalls} models: tick times and heights against the transactions. */
    static final String[] FALL_SCOPE = {"Criticals", "Timer"};
    /** What {@link #hitsInTheKnockbackTick} models: which tick a hit comes in; the player does not move. */
    static final String[] KNOCKBACK_HIT_SCOPE = {"VelocityG"};

    /** What {@link #mouseSteps} models: only the size of the pitch's steps. */
    static final String[] MOUSE_SCOPE = {"AimG"};

    private static final long MS = 1_000_000L;
    private static final long TICK = 50 * MS;
    private static final int SELF = 1;
    private static final int TARGET = 7;

    private TimingScenarios() {
    }

    /** One event of a model; events are written in the order of {@code nanos}, then of {@code order}. */
    private static final class Event {
        final long nanos;
        final long order;
        final Runnable write;

        Event(long nanos, long order, Runnable write) {
            this.nanos = nanos;
            this.order = order;
            this.write = write;
        }
    }

    private static void write(List<Event> events) {
        events.sort((a, b) -> a.nanos != b.nanos ? Long.compare(a.nanos, b.nanos) : Long.compare(a.order, b.order));
        for (Event e : events) {
            e.write.run();
        }
    }

    private static short next(short id) {
        return (short) (id == Short.MIN_VALUE + 1 ? -1 : id - 1);
    }

    /**
     * A minute of knockbacks every 700 ms on a 40 ms line. The client handles nothing for {@code holdMs} from each one
     * on; {@code frozen}: it does not tick either (the held tick comes with the answer, answers first).
     */
    static void heldKnockback(ConnectionEvents out, long seed, long holdMs, boolean frozen) {
        Random random = new Random(seed);
        long end = 60_000;
        long oneWay = 20;
        List<Long> knockbacks = new ArrayList<>();
        for (long t = 5_000; t < end - 1_000; t += 700) {
            knockbacks.add(t + 1 + random.nextInt(48));
        }
        List<Event> events = new ArrayList<>();
        out.serverJoinGame(0, SELF);
        for (long t = 25; t < end; t += 50) {
            long at = (release(knockbacks, t, oneWay, frozen ? holdMs : 0) + oneWay) * MS;
            events.add(new Event(at, 1L << 40, () -> out.clientFlying(at, true, 0, 70, 0, true, 0, 0, false)));
        }
        List<long[]> written = new ArrayList<>();
        for (long t = 0; t < end; t += 50) {
            written.add(new long[]{t, 0});
        }
        for (long k : knockbacks) {
            written.add(new long[]{k, 1});
        }
        written.sort((a, b) -> Long.compare(a[0], b[0]));
        short id = -1;
        long order = 0;
        for (long[] w : written) {
            long at = w[0] * MS;
            if (w[1] == 1) {
                events.add(new Event(at, order++, () -> out.serverEntityVelocity(at, SELF, 3200, 3000, 0)));
            }
            short sent = id;
            id = next(id);
            events.add(new Event(at, order++, () -> out.serverTransaction(at, 0, sent, false)));
            long answered = (release(knockbacks, w[0] + oneWay, oneWay, holdMs) + oneWay) * MS;
            events.add(new Event(answered, order++, () -> out.clientTransaction(answered, 0, sent, true)));
        }
        write(events);
    }

    /** When something due at {@code t} (client time) happens, if every knockback starts a hold of {@code holdMs}. */
    private static long release(List<Long> knockbacks, long t, long oneWay, long holdMs) {
        for (long k : knockbacks) {
            if (t >= k + oneWay && t < k + oneWay + holdMs) {
                return k + oneWay + holdMs;
            }
        }
        return t;
    }

    /**
     * A minute of jumping and hitting on a 40 ms line with 15 ms of jitter: ticks run at {@code airSpeed} on the way
     * down, and at double speed on the ground until the client has caught up, for at most 250 ms (Slinky's Timer mode).
     */
    static void slowFalls(ConnectionEvents out, long seed, double airSpeed) {
        Random random = new Random(seed);
        List<Event> events = new ArrayList<>();
        out.serverJoinGame(0, SELF);
        out.serverSpawnPlayer(0, TARGET, 80, 64 * 32, 16);
        long oneWay = 20 * MS;
        long frame = 10 * MS;
        long end = 60_000 * MS;
        long lastDown = 0;
        long lastUp = 0;
        long order = 0;
        List<long[]> downlink = new ArrayList<>();
        short id = -1;
        for (long t = 0; t < end; t += TICK) {
            long at = t;
            short sent = id;
            id = next(id);
            events.add(new Event(at, order++, () -> out.serverTransaction(at, 0, sent, false)));
            lastDown = Math.max(lastDown, t + oneWay + (long) (random.nextDouble() * 15 * MS));
            downlink.add(new long[]{lastDown, sent});
        }
        int handled = 0;
        double timer = 0;
        double debtMs = 0;
        long boostLeft = 0;
        double x = 0;
        double y = 64;
        double motion = 0;
        boolean onGround = true;
        int groundTicks = 0;
        for (long t = 0; t < end - 2_000 * MS; t += frame) {
            while (handled < downlink.size() && downlink.get(handled)[0] <= t) {
                lastUp = Math.max(lastUp, t + oneWay + (long) (random.nextDouble() * 15 * MS));
                long at = lastUp;
                short answered = (short) downlink.get(handled++)[1];
                events.add(new Event(at, order++, () -> out.clientTransaction(at, 0, answered, true)));
            }
            double speed = 1.0D;
            if (!onGround && motion < 0) {
                speed = airSpeed;
                debtMs += frame / 1e6 * (1.0D - airSpeed);
            } else if (debtMs > 0 && boostLeft > 0) {
                speed = 2.0D;
                debtMs -= frame / 1e6;
                boostLeft -= frame;
            }
            timer += frame / 1e6 * speed / 50.0D;
            while (timer >= 1.0D) {
                timer -= 1.0D;
                boolean attack = false;
                if (onGround && ++groundTicks >= 4 + random.nextInt(4)) {
                    motion = 0.42D;
                    groundTicks = 0;
                }
                if (motion != 0 || !onGround) {
                    y += motion;
                    motion = (motion - 0.08D) * 0.98D;
                    onGround = y <= 64;
                    if (onGround) {
                        y = 64;
                        motion = 0;
                        boostLeft = 250 * MS;
                    } else {
                        attack = motion < 0 && random.nextInt(3) == 0;
                    }
                }
                x += 0.25D;
                lastUp = Math.max(lastUp, t + oneWay + (long) (random.nextDouble() * 15 * MS));
                long at = lastUp;
                double px = x;
                double py = y;
                boolean ground = onGround;
                boolean hit = attack;
                events.add(new Event(at, order++, () -> {
                    if (hit) {
                        out.clientSwing(at);
                        out.clientAttack(at, TARGET);
                    }
                    out.clientFlying(at, true, px, py, 0, false, 0, 0, ground);
                }));
            }
        }
        write(events);
    }

    /**
     * Six rounds of 6 s calm and 10 s fighting at a still target: pitch turns of 1-6 whole mouse steps, at sensitivity
     * {@code calm} outside fights and {@code fight} in them (an assist that rounds to a sensitivity of its own).
     */
    static void mouseSteps(ConnectionEvents out, long seed, double calm, double fight) {
        Random random = new Random(seed);
        out.serverJoinGame(0, SELF);
        out.serverSpawnPlayer(MS, TARGET, 80, 64 * 32, 16);
        out.serverTransaction(MS, 0, (short) -1, false);
        out.clientTransaction(2 * MS, 0, (short) -1, true);
        float pitch = 0;
        for (int i = 1; i <= 6 * 320; i++) {
            long t = i * TICK;
            boolean fighting = i % 320 >= 120;
            double f = (fighting ? fight : calm) * 0.6D + 0.2D;
            double step = 0.15D * f * f * f * 8.0D;
            int counts = 1 + random.nextInt(6);
            boolean down = pitch <= 20.0F && (pitch < -20.0F || random.nextBoolean());
            pitch = (float) (pitch + (down ? counts : -counts) * step);
            if (fighting && i % 5 == 0) {
                out.clientSwing(t);
                out.clientAttack(t, TARGET);
            }
            out.clientFlying(t, true, 0.5D, 64, 0.5D, true, -90.0F, pitch, true);
        }
    }

    /**
     * Two minutes of clicking at {@code cps} at a target 2 blocks away that knocks the player back every 10-14 ticks. A
     * module adds a hit in the knockback tick with chance {@code module}, if the hand did not hit in it.
     */
    static void hitsInTheKnockbackTick(ConnectionEvents out, long seed, double cps, double module) {
        Random random = new Random(seed);
        out.serverJoinGame(0, SELF);
        out.serverSpawnPlayer(MS, TARGET, 80, 64 * 32, 16);
        out.serverTransaction(MS, 0, (short) -1, false);
        out.clientTransaction(2 * MS, 0, (short) -1, true);
        short id = -2;
        int nextClick = 1;
        int nextKnockback = 12;
        int since = 100;
        for (int i = 1; i <= 2_400; i++) {
            long t = i * TICK;
            boolean knockback = --nextKnockback <= 0;
            since = knockback ? 0 : since + 1;
            boolean click = false;
            if (--nextClick <= 0) {
                double mean = 20.0D / cps * (since >= 3 && since < 7 ? 0.6D : 1.0D);
                nextClick = Math.max(1, (int) Math.round(mean + random.nextGaussian() * 0.8D));
                click = true;
            }
            if (knockback) {
                nextKnockback = 10 + random.nextInt(5);
                click |= random.nextDouble() < module;
                short before = id;
                short after = next(before);
                id = next(after);
                out.serverTransaction(t - 40 * MS, 0, before, false);
                out.serverEntityVelocity(t - 40 * MS, SELF, 3000, 3600, 1000);
                out.serverTransaction(t - 40 * MS, 0, after, false);
                out.clientTransaction(t, 0, before, true);
                out.clientTransaction(t, 0, after, true);
            }
            if (click) {
                out.clientSwing(t);
                out.clientAttack(t, TARGET);
            }
            out.clientFlying(t, true, 0.5D, 64, 0.5D, true, -90.0F, 0, true);
        }
    }
}
