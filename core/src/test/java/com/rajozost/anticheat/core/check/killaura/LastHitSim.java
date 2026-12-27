package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.sim.VanillaCombatSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KillAuraL end to end against a 1.8.9 client model. The server is the core: {@link PlayerContext} and
 * {@link LastHitChecks}, which writes the copy's moves. The guard is healthy, then weak, over and over: the copy waits
 * below the ground, comes up behind the guard and goes down again. The client handles packets at the start of a tick,
 * interpolates the guard and the clone over 3 ticks as {@code EntityOtherPlayerMP} does, picks with
 * {@code getMouseOver} (the nearest box grown by the collision border along the head yaw of the previous tick and the
 * live pitch; nothing if that is beyond 3.0), attacks, steps the entities, moves and sends its flying packet. Packets
 * travel in order with ping and jitter. The guard strafes; the attacker strafes and keeps 1.6-2.9 blocks away.
 *
 * <p>A legit player attacks only what its mouse-over holds, so it never fails KillAuraL, whatever its ping, movement
 * or aim; that includes a player who sees the clone peek out and aims at it. A lowest-health aura that attacks the
 * clone is confirmed.
 *
 * <p>{@code protocol}: a 1.9+ client through ViaVersion instead, by its release's rules: the pick without the border
 * and with the current yaw from 1.11, its look formula, sneaking eye and sneaking boxes, the 1.21.11+ item pick, the
 * attack before its swing, its move threshold, and no flying packet for a tick that neither moved nor turned.
 */
final class LastHitSim {

    private static final int GUARD = 7;
    private static final int CLONE = 9_000;
    private static final double DEPTH = 0.5D;
    private static final double EYE = 1.62D;
    /** Ticks an AntiBot waits before it takes a new player for a real one. */
    private static final int ANTIBOT_TICKS = 40;

    enum Attacker {
        /** Aims at the guard, edges included; attacks what the mouse-over holds. */
        LEGIT,
        /** Aims at the clone wherever it shows; attacks what the mouse-over holds (the guard, mostly). */
        LEGIT_AT_CLONE,
        /** Lowest-health aura behind an AntiBot: attacks the weakest player its filter lets through, in its range. */
        AURA
    }

    int protocol = Protocols.V1_8;
    /** Sneaking players and ticks without input (always for 1.9+; the 1.8.9 runs keep to the fight). */
    boolean idles;
    double rttMs = 100;
    double jitterMs = 0;
    int ticks = 1200;
    long seed = 1;
    /** Client ticks the copy waits below, then stands behind the guard, over and over. */
    int waitTicks = 40;
    int behindTicks = 60;
    Attacker attacker = Attacker.LEGIT;
    double attackerSpeed = 0.2;
    double guardSpeed = 0.2;
    /** Aim offset from the guard's middle, blocks (LEGIT). */
    double aimSpread = 0.4;
    boolean auraRotates = true;
    /** Distance from the eye to the clone's nearest point within which the aura attacks. */
    double auraRange = 3.4;
    double auraNoise = 0.05;
    double clickChance = 0.5;
    double depth = DEPTH;
    private int serverTicks;
    private int cloneAge;

    int clicks;
    int guardAttacks;
    int cloneAttacks;
    final int[] verdicts = new int[LastHitVerdict.values().length];
    /** How many times the copy had come up when the attacker was confirmed; 0: never. */
    int risesToConfirm;
    /** Hits that reached nobody. */
    int lostHits;
    final List<Violation> raised = new ArrayList<>();
    LastHitChecks checks;

    private final ArrayDeque<long[]> toClientAt = new ArrayDeque<>();
    private final ArrayDeque<Runnable> toClient = new ArrayDeque<>();
    private final ArrayDeque<long[]> toServerAt = new ArrayDeque<>();
    private final ArrayDeque<Runnable> toServer = new ArrayDeque<>();
    private long lastClientArrival;
    private long lastServerArrival;
    private Random r;
    private PlayerContext ctx;
    private long nowMs;
    private boolean skips;

    // server
    private int gx = 112;
    private final int gy = 64 * 32;
    private int gz = 16;
    private double guardZ = 0.5;
    private int guardDir = 1;
    private int guardTurnIn = 10;
    private short nextTransaction = -100;

    // client
    private double px = 0.5;
    private double pz = 0.5;
    private boolean sneaking;
    private boolean sentSneaking;
    private int idleFor;
    private float sentYaw = -90F;
    private float sentPitch;
    private int guardFlags;
    private float yaw = -90F;
    private float pitch = 0F;
    private double sentX = 0.5;
    private double sentZ = 0.5;
    private int unsent;
    private int strafeDir = 1;
    private int strafeTurnIn = 8;
    private double keep = 2.3;
    private double aimX;
    private double aimY = 0.9;
    private double aimZ;
    private int aimFor;
    private final Entity guard = new Entity();
    private final Entity clone = new Entity();
    private final Vec3 look = new Vec3();
    private final Aabb box = new Aabb();

    /** One other player on the client: its position, the server position it was told and the 3-tick lerp. */
    private static final class Entity {
        boolean spawned;
        int fx;
        int fy;
        int fz;
        double x;
        double y;
        double z;
        double tx;
        double ty;
        double tz;
        int steps;
        boolean sneaks;
        double height = 1.8F;

        /** The box height the release gives a player with this sneak flag. */
        void resize(int protocol) {
            height = !sneaks ? 1.8F : Protocols.othersCrouch(protocol) ? 1.5F
                    : Protocols.othersShrink(protocol) ? 1.65F : 1.8F;
        }

        void spawn(int fx, int fy, int fz) {
            spawned = true;
            this.fx = fx;
            this.fy = fy;
            this.fz = fz;
            x = tx = fx / 32.0D;
            y = ty = fy / 32.0D;
            z = tz = fz / 32.0D;
            steps = 0;
        }

        void move(int dx, int dy, int dz) {
            fx += dx;
            fy += dy;
            fz += dz;
            target();
        }

        void teleport(int fx, int fy, int fz) {
            this.fx = fx;
            this.fy = fy;
            this.fz = fz;
            target();
        }

        private void target() {
            tx = fx / 32.0D;
            ty = fy / 32.0D;
            tz = fz / 32.0D;
            steps = 3;
        }

        void step(int protocol) {
            resize(protocol);
            if (steps > 0 && protocol >= Protocols.V1_20_2) {
                // Mth.lerp(1.0 / steps, x, target)
                double f = 1.0D / steps;
                x = x + f * (tx - x);
                y = y + f * (ty - y);
                z = z + f * (tz - z);
                steps--;
            } else if (steps > 0) {
                x += (tx - x) / steps;
                y += (ty - y) / steps;
                z += (tz - z) / steps;
                steps--;
            }
        }
    }

    LastHitSim run() {
        r = new Random(seed);
        ctx = new PlayerContext(UUID.randomUUID(), "t");
        checks = new LastHitChecks(CheckConfig::defaults, raised::add, EntityWallChecks.Occluders.PACKETS_ONLY);
        checks.setClient(new LastHitChecks.Client() {
            @Override
            public void moved(int id, int dx, int dy, int dz, boolean far) {
                int x = checks.copyX();
                int y = checks.copyY();
                int z = checks.copyZ();
                toClient(far ? () -> clone.teleport(x, y, z) : () -> clone.move(dx, dy, dz));
            }

            @Override
            public void turned(int id) {
                toClient(() -> clone.move(0, 0, 0));
            }

            @Override
            public void judged(LastHitVerdict verdict, boolean behind, long nanos) {
                verdicts[verdict.ordinal()]++;
                if (risesToConfirm == 0 && checks.violations() > 0) {
                    risesToConfirm = (serverTicks + waitTicks + behindTicks - 1) / (waitTicks + behindTicks);
                }
            }
        });
        ctx.addListeners(checks);
        boolean tickEnd = protocol >= Protocols.V1_21_2;
        skips = Protocols.skipsTicks(protocol, tickEnd);
        idles |= Protocols.newerThan18(protocol);
        if (protocol != Protocols.V1_8) {
            ctx.clientVersion(0, protocol);
            if (tickEnd) {
                ctx.clientTickEnd(0);
            }
        }
        // Joined, standing, the guard known on both sides before the fight starts.
        ctx.serverJoinGame(0, 1);
        ctx.serverPlayerPosLook(0, px, 64, pz, yaw, 0F, 0);
        ctx.clientFlying(1_000_000L, true, px, 64, pz, true, yaw, 0F, false);
        ctx.serverSpawnPlayer(1_000_000L, GUARD, gx, gy, gz);
        guard.spawn(gx, gy, gz);
        ctx.serverTransaction(2_000_000L, 0, (short) -1, false);
        ctx.clientTransaction(3_000_000L, 0, (short) -1, true);
        nowMs = 10;
        ctx.serverDecoy(nanos(), ConnectionEvents.DECOY_WAITS, CLONE, GUARD, 0);
        assertTrue(checks.shown());
        int cfx = checks.copyX();
        int cfy = checks.copyY();
        int cfz = checks.copyZ();
        toClient(() -> clone.spawn(cfx, cfy, cfz));
        int serverPhase = 3;
        int clientPhase = 3 + r.nextInt(50);
        long end = nowMs + ticks * 50L;
        for (long t = nowMs; t <= end; t++) {
            nowMs = t;
            while (!toServerAt.isEmpty() && toServerAt.peekFirst()[0] <= t) {
                toServerAt.pollFirst();
                toServer.pollFirst().run();
            }
            if (t % 50 == serverPhase) {
                serverTick();
            }
            if (t % 50 == clientPhase % 50) {
                clientTick();
            }
        }
        return this;
    }

    private long nanos() {
        return nowMs * 1_000_000L;
    }

    private long delay() {
        return Math.round(rttMs / 2.0D + r.nextDouble() * jitterMs);
    }

    private void toClient(Runnable packet) {
        long at = Math.max(lastClientArrival, nowMs + delay());
        lastClientArrival = at;
        toClientAt.addLast(new long[]{at});
        toClient.addLast(packet);
    }

    private void toServer(Runnable packet) {
        long at = Math.max(lastServerArrival, nowMs + delay());
        lastServerArrival = at;
        toServerAt.addLast(new long[]{at});
        toServer.addLast(packet);
    }

    private void serverTick() {
        int phase = serverTicks++ % (waitTicks + behindTicks);
        if (phase == waitTicks || phase == 0 && serverTicks > 1) {
            ctx.serverDecoy(nanos(), phase == 0 ? ConnectionEvents.DECOY_BELOW : ConnectionEvents.DECOY_BEHIND, CLONE,
                    GUARD, (int) (depth * 32));
        }
        // The guard strafes side to side.
        if (--guardTurnIn <= 0 || guardZ > 2.0 && guardDir > 0 || guardZ < -1.0 && guardDir < 0) {
            guardDir = -guardDir;
            guardTurnIn = 6 + r.nextInt(15);
        }
        guardZ += guardDir * guardSpeed;
        int nz = LastHitPlace.fixed(guardZ);
        int dz = nz - gz;
        if (dz != 0) {
            gz = nz;
            ctx.serverEntityRelativeMove(nanos(), GUARD, 0, 0, dz, true);
            toClient(() -> guard.move(0, 0, dz));
        }
        if (idles && r.nextInt(30) == 0) {
            guardFlags ^= 2;
            int flags = guardFlags;
            ctx.serverEntityFlags(nanos(), GUARD, flags);
            ctx.serverEntityFlags(nanos(), CLONE, flags);
            toClient(() -> {
                guard.sneaks = flags != 0;
                clone.sneaks = flags != 0;
                if (Protocols.othersCrouch(protocol)) {
                    guard.resize(protocol);
                    clone.resize(protocol);
                }
            });
        }
        short id = nextTransaction--;
        ctx.serverTransaction(nanos(), 0, id, false);
        toClient(() -> toServer(() -> ctx.clientTransaction(nanos(), 0, id, true)));
    }

    private void clientTick() {
        while (!toClientAt.isEmpty() && toClientAt.peekFirst()[0] <= nowMs) {
            toClientAt.pollFirst();
            toClient.pollFirst().run();
        }
        float headYaw = yaw;
        if (idles && idleFor <= 0 && r.nextInt(40) == 0) {
            idleFor = 1 + r.nextInt(12);
        }
        boolean idle = idleFor-- > 0;
        if (!idle) {
            aim();
        }
        double ex = px;
        double ey = 64 + eye();
        double ez = pz;
        int picked = pick(ex, ey, ez, headYaw);
        if (r.nextDouble() < clickChance) {
            clicks++;
            int target = -1;
            if (attacker == Attacker.AURA) {
                if (cloneAge >= ANTIBOT_TICKS && nearest(ex, ey, ez, clone) <= auraRange) {
                    target = CLONE;
                }
            } else {
                target = picked;
            }
            boolean swingsAfter = Protocols.swingsAfterAttack(protocol);
            if (!swingsAfter) {
                toServer(() -> ctx.clientSwing(nanos()));
            }
            if (target == GUARD) {
                guardAttacks++;
                toServer(() -> ctx.clientAttack(nanos(), GUARD));
            } else if (target == CLONE) {
                cloneAttacks++;
                toServer(() -> {
                    ctx.clientHiddenAttack(nanos(), CLONE);
                    if (checks.dropped()) {
                        lostHits++;
                    }
                });
            }
            if (swingsAfter) {
                toServer(() -> ctx.clientSwing(nanos()));
            }
        }
        guard.step(protocol);
        clone.step(protocol);
        cloneAge += clone.spawned ? 1 : 0;
        if (!idle) {
            moveSelf();
            sneaking ^= idles && r.nextInt(50) == 0;
        }
        if (sneaking != sentSneaking) {
            sentSneaking = sneaking;
            int action = sneaking ? ConnectionEvents.ACTION_START_SNEAKING : ConnectionEvents.ACTION_STOP_SNEAKING;
            toServer(() -> ctx.clientEntityAction(nanos(), action));
        }
        double mx = px - sentX;
        double mz = pz - sentZ;
        boolean hasPos = mx * mx + mz * mz > Protocols.movementThresholdSquared(protocol) || ++unsent >= 20;
        if (hasPos) {
            sentX = px;
            sentZ = pz;
            unsent = 0;
        }
        double fx = px;
        double fz = pz;
        float fy = yaw;
        float fp = pitch;
        boolean hasLook = !idles || yaw != sentYaw || pitch != sentPitch;
        sentYaw = yaw;
        sentPitch = pitch;
        if (hasPos || hasLook || !skips) {
            toServer(() -> ctx.clientFlying(nanos(), hasPos, fx, 64, fz, hasLook, fy, fp, true));
        }
    }

    private double eye() {
        return sneaking ? Protocols.sneakEyeHeight(protocol) : EYE;
    }

    private void aim() {
        double tx;
        double ty;
        double tz;
        if (attacker == Attacker.AURA) {
            if (!auraRotates || !clone.spawned) {
                tx = guard.x;
                ty = guard.y + 1.2;
                tz = guard.z;
            } else {
                tx = clone.x + (r.nextDouble() * 2 - 1) * auraNoise;
                ty = clone.y + 0.9 + (r.nextDouble() * 2 - 1) * auraNoise;
                tz = clone.z + (r.nextDouble() * 2 - 1) * auraNoise;
            }
        } else {
            if (--aimFor <= 0) {
                aimX = (r.nextDouble() * 2 - 1) * aimSpread;
                aimZ = (r.nextDouble() * 2 - 1) * aimSpread;
                aimY = 0.1 + r.nextDouble() * 1.7;
                aimFor = 3 + r.nextInt(10);
            }
            Entity e = attacker == Attacker.LEGIT_AT_CLONE && clone.spawned ? clone : guard;
            tx = e.x + aimX + (r.nextDouble() * 2 - 1) * 0.03;
            ty = e.y + aimY;
            tz = e.z + aimZ + (r.nextDouble() * 2 - 1) * 0.03;
        }
        double dx = tx - px;
        double dy = ty - (64 + eye());
        double dz = tz - pz;
        yaw = (float) -Math.toDegrees(Math.atan2(dx, dz));
        pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
    }

    /** The mouse-over: the nearest of the guard and the clone along the look, if within 3.0; else -1. */
    private int pick(double ex, double ey, double ez, float headYaw) {
        int formula = Protocols.lookFormula(protocol);
        if (Protocols.picksWithItemRange(protocol)) {
            // LocalPlayer.raycastHitResult with an item in hand: the nearest hit point, sent if within 3.1.
            LookVector.variant(formula, 0, headYaw, pitch, look);
            double best = Double.POSITIVE_INFINITY;
            int id = -1;
            for (int i = 0; i < 2; i++) {
                Entity e = i == 0 ? guard : clone;
                double[] p = !e.spawned ? null : VanillaCombatSimulation.itemPick(ex, ey, ez, look, box(e, 0.0D), 3.0D);
                double d = p == null ? Double.POSITIVE_INFINITY : Math.sqrt((p[0] - ex) * (p[0] - ex)
                        + (p[1] - ey) * (p[1] - ey) + (p[2] - ez) * (p[2] - ez));
                if (d < best) {
                    best = d;
                    id = i == 0 ? GUARD : CLONE;
                }
            }
            if (id >= 0) {
                return best <= 3.0F + 0.1F ? id : -1;
            }
        }
        LookVector.variant(formula, 0, Protocols.picksWithHeadYaw(protocol) ? headYaw : yaw, pitch, look);
        double best = 4.5D;
        int id = -1;
        for (int i = 0; i < 2; i++) {
            Entity e = i == 0 ? guard : clone;
            if (!e.spawned) {
                continue;
            }
            double d = Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z,
                    box(e, Protocols.pickBorder(protocol)));
            if (d >= 0 && d < best) {
                best = d;
                id = i == 0 ? GUARD : CLONE;
            }
        }
        return best <= 3.0D ? id : -1;
    }

    private Aabb box(Entity e, double border) {
        return box.set(e.x - 0.3F, e.y, e.z - 0.3F, e.x + 0.3F, e.y + e.height, e.z + 0.3F).expand(border);
    }

    private double nearest(double ex, double ey, double ez, Entity e) {
        return Intersections.pointDistance(ex, ey, ez, box(e, Protocols.pickBorder(protocol)));
    }

    private void moveSelf() {
        if (--strafeTurnIn <= 0) {
            strafeDir = r.nextInt(3) - 1;
            strafeTurnIn = 3 + r.nextInt(14);
        }
        if (r.nextInt(40) == 0) {
            keep = 1.6 + r.nextDouble() * 1.3;
        }
        double lateral = strafeDir * attackerSpeed;
        if (pz + lateral > guard.z + 2.5 || pz + lateral < guard.z - 2.5) {
            strafeDir = pz > guard.z ? -1 : 1;
            lateral = strafeDir * attackerSpeed;
        }
        pz += lateral;
        double want = guard.x - keep;
        px += Math.max(-0.2, Math.min(0.2, want - px));
    }

    String describe() {
        return Protocols.name(protocol) + String.format(" rtt %.0f jitter %.0f seed %d depth %.2f: clicks %d, guard hits %d,"
                        + " copy hits %d, verdicts %s, failures %d, flags %d", rttMs, jitterMs, seed, depth, clicks,
                guardAttacks, cloneAttacks, Arrays.toString(verdicts), checks.failures(), checks.violations());
    }

    int proven() {
        int n = 0;
        for (LastHitVerdict v : LastHitVerdict.values()) {
            n += v.proven() ? verdicts[v.ordinal()] : 0;
        }
        return n;
    }
}
