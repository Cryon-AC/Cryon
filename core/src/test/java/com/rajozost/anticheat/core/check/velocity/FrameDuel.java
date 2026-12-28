package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.sim.HumanClicks;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * A 1.8.9 client that is hit again and again on flat ground, frame by frame on a line with a delay and jitter
 * ({@code Minecraft.runGameLoop}): a frame first handles every packet that has arrived, then runs the ticks that are due.
 * Its first tick reads every click and key since the last frame, so under 20 fps the ticks after it in the same frame
 * read none. The hands click and press at times in milliseconds.
 */
final class FrameDuel {

    /** How long each frame takes (ms). */
    interface Frames {
        double next(Random r);
    }

    static Frames fps(double fps) {
        return r -> 1000.0D / fps * (0.97D + 0.06D * r.nextDouble());
    }

    /** {@code fps}, and a share of frames that take {@code from} to {@code to} ms. */
    static Frames stutters(double fps, double share, double from, double to) {
        Frames calm = fps(fps);
        return r -> r.nextDouble() < share ? from + r.nextDouble() * (to - from) : calm.next(r);
    }

    static final int SELF = 1;
    static final int TARGET = 7;
    private static final double GROUND = 64.0D;
    private static final double JUMP = (double) 0.42F;

    /** The client's release: one that skips idle ticks sends nothing for a tick without a move or a turn. */
    int protocol = 47;
    /** The share of ticks in which the hand does not turn. */
    double still;

    // The fight.
    Frames frames = fps(60.0D);
    JumpKeyDuel.Fight fight = r -> 10 + r.nextInt(5);
    double downMs = 15.0D;
    double upMs = 15.0D;
    double jitterMs = 2.0D;
    /** The vertical motion of each velocity a hit writes, in the packet's 1/8000 (0.36). */
    int[] lifts = {2880};
    /** The hand's clicks a second, 0 for none, and how unevenly they come (ms). */
    double cps;
    double clickJitterMs = 15.0D;
    /** The hand of a recorded player instead ({@link HumanClicks}), or null. */
    HumanClicks.Skill skill;
    /** The hand on the jump key: times in ms ({@link JumpKeyDuel.Hand}, with 50 ms as one tick), or null. */
    JumpKeyDuel.Hand jumps;
    /** A module's hit, and its jump, in the knockback tick. */
    double hitModule;
    double jumpModule;

    // What came of it.
    final Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
    final Map<CheckType, Integer> failed = new EnumMap<>(CheckType.class);
    /** Knockbacks until the first confirmed flag. */
    final Map<CheckType, Integer> after = new EnumMap<>(CheckType.class);
    private int done;
    String last = "";
    VelocityHitChecks hits;
    JumpResetChecks resets;
    KnockbackDelayChecks delays;

    int confirmed(CheckType type) {
        return confirmed.getOrDefault(type, 0);
    }

    int failed(CheckType type) {
        return failed.getOrDefault(type, 0);
    }

    private static final class Arrival {
        final double at;
        final Runnable event;

        Arrival(double at, Runnable event) {
            this.at = at;
            this.event = event;
        }
    }

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
    private final ArrayDeque<Arrival> down = new ArrayDeque<>();
    private final ArrayDeque<Arrival> up = new ArrayDeque<>();
    private double lastDown;
    private long flushed;
    private long sent;
    private double lastUp;
    private Random random;
    private long now;
    private int transactions;

    private double y = GROUND;
    private double motionY;
    private boolean onGround = true;
    private double sentY = GROUND;
    private int unsent;
    private int jumpDelay;
    private boolean knockbackArrived;
    private float yaw = -90.0F;
    private boolean sentKey;

    private void toClient(Runnable event) {
        // What the server writes in the same ms arrives together.
        if (now != flushed) {
            flushed = now;
            lastDown = Math.max(lastDown, now + downMs + Math.abs(random.nextGaussian()) * jitterMs);
        }
        down.add(new Arrival(lastDown, event));
    }

    private void toServer(Runnable event) {
        if (now != sent) {
            sent = now;
            lastUp = Math.max(lastUp, now + upMs + Math.abs(random.nextGaussian()) * jitterMs);
        }
        up.add(new Arrival(lastUp, event));
    }

    private long nanos() {
        return now * 1_000_000L;
    }

    private void transaction() {
        short id = (short) -(1 + transactions++ % 32767);
        ctx.serverTransaction(nanos(), 0, id, false);
        toClient(() -> toServer(() -> ctx.clientTransaction(nanos(), 0, id, true)));
    }

    private void velocity(int lift) {
        transaction();
        ctx.serverEntityVelocity(nanos(), SELF, 3000, lift, 0);
        toClient(() -> {
            motionY = lift / 8000.0D;
            knockbackArrived = true;
        });
        transaction();
    }

    FrameDuel run(long seed, int knockbacks) {
        random = new Random(seed);
        Random r = new Random(seed * 31 + 7);
        CheckConfig config = CheckConfig.defaults();
        com.rajozost.anticheat.core.check.ViolationSink sink = v -> {
            failed.merge(v.check, 1, Integer::sum);
            if (v.confirmed) {
                confirmed.merge(v.check, 1, Integer::sum);
                after.putIfAbsent(v.check, done);
                last = v.check + ": " + v.detail;
            }
        };
        hits = new VelocityHitChecks(() -> config, sink);
        resets = new JumpResetChecks(() -> config, sink);
        delays = new KnockbackDelayChecks(() -> config, sink);
        ctx.addListeners(hits);
        ctx.addListeners(resets);
        ctx.addListeners(delays);
        now = 1L;
        ctx.clientVersion(nanos(), protocol);
        if (reportsKeys()) {
            ctx.clientTickEnd(nanos());
            ctx.clientInput(nanos(), InputKeys.STATE);
        }
        ctx.serverJoinGame(nanos(), SELF);
        if (skill != null || cps > 0.0D || hitModule > 0.0D) {
            ctx.serverSpawnPlayer(nanos(), TARGET, 80, 64 * 32, 16);
        }

        double nextFrame = 5.0D;
        double lastFrame = 0.0D;
        double partial = 0.0D;
        double nextClick = 500.0D;
        HumanClicks hand = skill == null ? null : new HumanClicks(skill, r);
        int queuedClicks = 0;
        int serverTick = 0;
        int nextHit = 30;
        int lastHit = 0;
        // Key presses still to come, with the time the key is let go.
        double press = aim(lastHit, nextHit, r);
        double latePress = Double.NaN;
        double release = -1.0D;
        for (; done <= knockbacks; now++) {
            if (now % 50 == 0) {
                serverTick++;
                transaction();
                if (serverTick == nextHit) {
                    for (int lift : lifts) {
                        velocity(lift);
                    }
                    done++;
                    lastHit = serverTick;
                    nextHit = serverTick + fight.next(r);
                    latePress = press;
                    press = aim(lastHit, nextHit, r);
                }
            }
            while (!up.isEmpty() && up.peek().at <= now) {
                up.poll().event.run();
            }
            if (hand != null && now >= nextClick) {
                queuedClicks++;
                nextClick += hand.interval();
            } else if (cps > 0.0D && now >= nextClick) {
                queuedClicks++;
                nextClick += Math.max(35.0D, 1000.0D / cps + r.nextGaussian() * clickJitterMs);
            }
            if (now < nextFrame) {
                continue;
            }
            nextFrame += frames.next(r);
            while (!down.isEmpty() && down.peek().at <= now) {
                down.poll().event.run();
            }
            partial += (now - lastFrame) / 50.0D;
            lastFrame = now;
            int ticks = Math.min(10, (int) partial);
            partial -= (int) partial;
            for (int i = 0; i < ticks; i++) {
                if (i == 0) {
                    if (latePress <= now) {
                        release = Math.max(release, latePress + 60.0D + r.nextDouble() * 90.0D);
                        latePress = Double.NaN;
                    }
                    if (press <= now) {
                        release = Math.max(release, press + 60.0D + r.nextDouble() * 90.0D);
                        press = Double.NaN;
                    }
                }
                boolean module = knockbackArrived && i == 0;
                int clicks = i == 0 ? queuedClicks : 0;
                if (i == 0) {
                    queuedClicks = 0;
                }
                if (module && clicks == 0 && hitModule > 0.0D && r.nextDouble() < hitModule) {
                    clicks = 1;
                }
                tick(clicks, release > now || module && onGround && jumpModule > 0.0D && r.nextDouble() < jumpModule);
            }
            if (ticks > 0) {
                knockbackArrived = false;
            }
        }
        return this;
    }

    /** When the hand presses for the hit of server tick {@code hit}, on the client's clock. */
    private double aim(int lastHit, int hit, Random r) {
        if (jumps == null) {
            return Double.NaN;
        }
        // The frame that gets the hit starts after it arrived: on average half a frame or tick later.
        return jumps.aim(lastHit, hit, r) * 50.0D + downMs + 25.0D;
    }

    /** The client sends its keys, and the end of every tick. */
    private boolean reportsKeys() {
        return protocol >= Protocols.V1_21_2;
    }

    /** One client tick: {@code EntityLivingBase.onLivingUpdate} on flat ground, then its packets. */
    private void tick(int clicks, boolean jumpKey) {
        for (int i = 0; i < clicks; i++) {
            toServer(() -> {
                ctx.clientSwing(nanos());
                ctx.clientAttack(nanos(), TARGET);
            });
        }
        if (reportsKeys() && jumpKey != sentKey) {
            sentKey = jumpKey;
            toServer(() -> ctx.clientInput(nanos(), jumpKey ? InputKeys.JUMP : 0));
        }
        if (jumpDelay > 0) {
            jumpDelay--;
        }
        if (!jumpKey) {
            jumpDelay = 0;
        } else if (onGround && jumpDelay == 0) {
            motionY = JUMP;
            jumpDelay = 10;
        }
        y += motionY;
        onGround = y <= GROUND;
        if (onGround) {
            y = GROUND;
            motionY = 0.0D;
        }
        motionY = (motionY - 0.08D) * 0.98D;
        boolean moved = (y - sentY) * (y - sentY) > 9.0E-4D || ++unsent >= 20;
        if (moved) {
            sentY = y;
            unsent = 0;
        }
        double at = y;
        boolean ground = onGround;
        boolean turned = still == 0.0D || random.nextDouble() >= still;
        if (turned) {
            yaw += 1.0F;
        }
        float look = yaw;
        if (moved || turned || !ctx.skipsTicks()) {
            toServer(() -> ctx.clientFlying(nanos(), moved, 0.5D, at, 0.5D, turned, look, 0.0F, ground));
        }
    }
}
