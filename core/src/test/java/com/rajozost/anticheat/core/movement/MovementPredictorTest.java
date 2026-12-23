package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import org.junit.jupiter.api.Test;

/**
 * A simulated 1.8.9 client (PlayerPhysics with random keys, look, sprint, sneak, item use, hits, velocity and Fast
 * Math) sends its positions as the client does, omitting moves under 0.03; the predictor must explain every judged
 * tick, and must see speed, fly and step cheats, and ground spoofs (GroundSpoof) on positions it explains.
 */
class MovementPredictorTest {

    /** A walled arena with random obstacles: slabs, stairs, fences, cobweb, ice, soul sand, water, snow. */
    static final class Arena implements BlockStates {
        static final int SIZE = 24;
        final int[] cells = new int[SIZE * SIZE * 8];

        Arena(long seed) {
            Random r = new Random(seed);
            for (int x = 0; x < SIZE; x++) {
                for (int z = 0; z < SIZE; z++) {
                    boolean wall = x == 0 || z == 0 || x == SIZE - 1 || z == SIZE - 1;
                    set(x, 0, z, 1 << 4);
                    if (wall) {
                        for (int y = 1; y < 8; y++) {
                            set(x, y, z, 1 << 4);
                        }
                        continue;
                    }
                    if (x >= 10 && x <= 13 && z >= 10 && z <= 13) {
                        continue; // a clear spot to start on
                    }
                    double p = r.nextDouble();
                    if (p < 0.04) {
                        set(x, 1, z, 1 << 4);
                        if (r.nextBoolean()) {
                            set(x, 2, z, 1 << 4);
                        }
                    } else if (p < 0.08) {
                        set(x, 1, z, 44 << 4 | (r.nextInt(4) == 0 ? 8 : 0));
                    } else if (p < 0.10) {
                        set(x, 1, z, 53 << 4 | r.nextInt(8));
                    } else if (p < 0.11) {
                        set(x, 1, z, 85 << 4);
                    } else if (p < 0.115) {
                        set(x, 1, z, 30 << 4);
                    } else if (p < 0.13) {
                        set(x, 0, z, 79 << 4);
                    } else if (p < 0.14) {
                        set(x, 0, z, 88 << 4);
                    } else if (p < 0.15) {
                        set(x, 0, z, 9 << 4);
                    } else if (p < 0.16) {
                        set(x, 1, z, 78 << 4 | r.nextInt(3));
                    } else if (p < 0.17) {
                        set(x, 3, z, 1 << 4); // a low ceiling
                    }
                }
            }
        }

        void set(int x, int y, int z, int s) {
            cells[(y * SIZE + z) * SIZE + x] = s;
        }

        @Override
        public int state(int x, int y, int z) {
            if (x < 0 || z < 0 || x >= SIZE || z >= SIZE || y < 0) {
                return 1 << 4;
            }
            if (y >= 8) {
                return 0;
            }
            return cells[(y * SIZE + z) * SIZE + x];
        }
    }

    enum Cheat {
        NONE, SPEED, FLY, STEP, STRAFE,
        /** Bhop: hops all the time and gains 8 % horizontal speed in every air tick. */
        BHOP,
        /** LowHop: hops all the time with 70 % of the jump's height. */
        LOWHOP,
        /** NoFall spoof: on-ground in every falling tick. */
        NOFALL,
        /** NoFall that reports on-ground once per fall (resets the server's fall distance). */
        NOFALL_ONCE,
        /** NoGround: never on the ground. */
        NOGROUND,
        /** Criticals NoGround: in the air only in the ticks with an attack. */
        CRIT_GROUND,
        /** Anti-knockback that drops the velocity packet. */
        KB_IGNORE,
        /** Anti-knockback that keeps 50 % horizontal, 100 % vertical. */
        KB_SCALE,
        /** Anti-knockback that keeps 80 % horizontal, 0 % vertical. */
        KB_FLAT,
        /** Keeps the knockback's first ticks, then cuts the horizontal motion in the air (Vape Ticks). */
        KB_LATE,
        /** Legit, but every knockback is an explosion (S27, added to the motion: TNT, fireballs). */
        EXPLOSION,
        /** Anti-knockback that drops explosion packets. */
        EXPLO_IGNORE,
        /** Anti-knockback that keeps 50 % of an explosion's horizontal push, 100 % vertical. */
        EXPLO_HALF,
        /** OmniSprint: sprints whatever keys are down (sideways and backwards too), reported sprinting. */
        OMNI_SPRINT,
        /** Keeps sprinting into walls (1.8.9 stops the sprint after any move a wall clipped). */
        WALL_SPRINT,
        /**
         * Silent aura with Movement fix: sends an aura yaw (snaps and sweeps) and turns the keys so the world
         * direction follows the camera (the random yaw), rounded to the nearest of the 8 key directions.
         */
        MOVE_FIX,
        /** 1 % more on the ground. */
        SPEED_TINY,
        /** 1 % more in every air tick (motion too). */
        SPEED_AIR_TINY,
        /** Falls 0.005 slower per tick. */
        GLIDE_TINY,
        /** Jumps 0.01 higher. */
        HIGHJUMP_TINY,
        /** 10 % speed, the position left out of every second packet even when it moved. */
        OMIT_SPEED,
        /** 10 % speed, the position sent only every third packet. */
        OMIT_ALL_SPEED,
        /** Hangs in the air while falling (2 of 3 ticks) and sends no position then. */
        HOVER_OMIT,
        /** Reports sneaking but moves at full speed (keeps the hidden nametag). */
        SNEAK_NOSLOW,
        /** Moves through cobwebs as through air. */
        NOWEB,
        /** Takes 130 % of the knockback (velocity boost). */
        KB_BOOST,
        /** Falls 0.02 faster per tick (FastFall). */
        FAST_FALL,
        /** Turns its ground move to any of the four sides (ground Strafe). */
        GROUND_STRAFE,
        /** Sprint's air acceleration (+0.006) without sprinting. */
        AIR_ACCEL,
        /** Legit, with the inventory opened now and then (no keys, no jump while it is open). */
        INV_LEGIT,
        /** InvMove: keeps walking and jumping with the inventory open. */
        INV_MOVE
    }

    static final class Outcome {
        long judged;
        long strict;
        long sims;
        double maxStrict;
        long failed;
        long exposed;
        long exposedFailed;
        long exposedJudged;
        /** InventoryWalkC: ticks with a screen open the whole tick, and those the predictor found keys in. */
        long screenTicks;
        long invWalk;
        long exposedStrict;
        double maxLegit;
        long claimedGround;
        long claimedAir;
        long spoofed;
        long knockbacks;
        /** Ticks the predictor traced to a share of the knockback. */
        long knockbackFound;
        /** OmniSprint: sprinting ticks no forward input explains. */
        long omniSprint;
        /** Strict ticks that sprinted without the forward key (what OmniSprint adds). */
        long sideSprint;
        /** Sprint at a wall: sprinting ticks right after a wall the predictor proved. */
        long wallSprint;
        /** Sprinting ticks right after a move a wall clipped (what WALL_SPRINT adds). */
        long afterWall;
        /** KillAuraH failures, and its longest run of compensating key changes. */
        long moveFix;
        /** PredictionA misses by {@link MovementPredictor#missKind}. */
        final java.util.Map<String, Integer> kinds = new java.util.TreeMap<>();
        int moveFixStreak;
        int moveFixWindow;
        double moveFixRatio;
        double minShare = 1.0D;
        double maxShare = -1.0D;
    }

    static Outcome run(long seed, int ticks, Cheat cheat) {
        Random r = new Random(seed);
        Arena w = new Arena(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.trig = (int) Math.floorMod(seed, 3L);
        client.x = 12.0;
        client.y = 1.0;
        client.z = 12.0;
        client.onGround = true;
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        double sentX = Double.NaN;
        double sentY = 0;
        double sentZ = 0;
        int sinceSent = 0;
        int forward = 0;
        int strafe = 0;
        boolean jump = false;
        boolean item = false;
        boolean prevItem = false;
        float yaw = 0;
        boolean sneak = false;
        double vx = 0;
        double vy = 0;
        double vz = 0;
        int velocityState = 0; // 0 none, 1 sent (maybe), 2 applied
        int velocityDelay = 0;
        boolean forceNext = false;
        boolean explosions = cheat == Cheat.EXPLOSION || cheat == Cheat.EXPLO_IGNORE || cheat == Cheat.EXPLO_HALF;
        int lateCut = -1;
        int kbAge = -1;
        Random wr = new Random(seed * 31 + 7);
        int screenLeft = 0;
        boolean screenBefore = false;
        boolean spoofedThisFall = false;
        Outcome out = new Outcome();
        MoveFixTracker moveFix = new MoveFixTracker();
        float auraOffset = 0;
        float camera = 0;
        for (int i = 0; i < ticks; i++) {
            if (r.nextInt(8) == 0) {
                forward = r.nextInt(3) - 1;
                strafe = r.nextInt(3) - 1;
            }
            if (r.nextInt(10) == 0) {
                jump = r.nextInt(3) == 0;
            }
            if (r.nextInt(30) == 0) {
                sneak = !sneak;
            }
            if (r.nextInt(25) == 0) {
                item = !item;
            }
            boolean windows = cheat == Cheat.INV_LEGIT || cheat == Cheat.INV_MOVE;
            if (windows) {
                if (screenLeft > 0) {
                    screenLeft--;
                } else if (wr.nextInt(80) == 0) {
                    screenLeft = 10 + wr.nextInt(40);
                }
            }
            boolean screenNow = screenLeft > 0;
            boolean screenSure = screenNow && screenBefore;
            screenBefore = screenNow;
            if (screenNow && cheat != Cheat.INV_MOVE) {
                // displayGuiScreen releases every key.
                forward = 0;
                strafe = 0;
                jump = false;
                sneak = false;
                item = false;
            }
            float turnNow = (float) (r.nextGaussian() * 15.0);
            yaw += turnNow;
            // With an aura aiming, the player's own camera turns far less.
            camera += turnNow * 0.2F;
            // EntityPlayerSP.onLivingUpdate: the sprint stops when the last move hit a wall.
            boolean wall = client.collidedHorizontally;
            boolean sprint = cheat == Cheat.OMNI_SPRINT ? (forward != 0 || strafe != 0) && !sneak && !item
                    : forward > 0 && !sneak && !item && r.nextInt(20) != 0 && (!wall || cheat == Cheat.WALL_SPRINT);
            if (sprint && wall) {
                out.afterWall++;
            }
            int attacks = r.nextInt(25) == 0 ? 1 : 0;
            t.unknown = false;
            t.reset = false;
            t.noJudge = false;
            t.velocity = 0;
            t.velocityAdds = false;
            // Knockback: sent, then applied by the client one to three ticks later.
            if (velocityState == 0 && r.nextInt(60) == 0) {
                velocityState = 1;
                vx = r.nextGaussian() * 0.4;
                vy = 0.36;
                vz = r.nextGaussian() * 0.4;
                velocityDelay = 1 + r.nextInt(3);
            }
            boolean applyNow = false;
            if (velocityState == 1) {
                velocityDelay--;
                if (velocityDelay <= 0) {
                    applyNow = true;
                    velocityState = 0;
                }
                // The server cannot tell the exact tick: either before this tick or forced once acked past it.
                t.velocity = velocityDelay < 0 ? 2 : 1;
                t.velocityAdds = explosions;
                t.velX = vx;
                t.velY = vy;
                t.velZ = vz;
            }
            if (forceNext) {
                // The transaction after the dropped packet came back: certainly applied, for the server.
                forceNext = false;
                t.velocity = 2;
                t.velocityAdds = explosions;
                t.velX = vx;
                t.velY = vy;
                t.velZ = vz;
            }
            if (applyNow) {
                out.knockbacks++;
                double h = cheat == Cheat.KB_SCALE || cheat == Cheat.EXPLO_HALF ? 0.5 : cheat == Cheat.KB_FLAT ? 0.8
                        : cheat == Cheat.KB_BOOST ? 1.3 : 1.0;
                double v = cheat == Cheat.KB_FLAT ? 0.0 : 1.0;
                if (cheat == Cheat.KB_IGNORE || cheat == Cheat.EXPLO_IGNORE) {
                    forceNext = true;
                } else if (explosions) {
                    // NetHandlerPlayClient.handleExplosion adds the push to the motion.
                    client.motionX += vx * h;
                    client.motionY += vy * v;
                    client.motionZ += vz * h;
                } else {
                    client.motionX = vx * h;
                    client.motionY = vy * v;
                    client.motionZ = vz * h;
                }
                t.velocity = 1;
                t.velocityAdds = explosions;
                lateCut = cheat == Cheat.KB_LATE ? 3 : -1;
            } else if (lateCut > 0 && --lateCut == 0) {
                if (!client.onGround) {
                    client.motionX *= 0.3;
                    client.motionZ *= 0.3;
                }
                lateCut = -1;
            }
            if (attacks > 0 && client.sprinting) {
                client.motionX *= 0.6;
                client.motionZ *= 0.6;
            }
            float sentYaw = yaw;
            int keyForward = forward;
            int keyStrafe = strafe;
            if (cheat == Cheat.MOVE_FIX) {
                // The aura: a sweep most ticks, a snap to another target now and then.
                auraOffset += r.nextInt(12) == 0 ? (float) (r.nextGaussian() * 120.0) : (float) (r.nextGaussian() * 8.0);
                sentYaw = camera + auraOffset;
                if (forward != 0 || strafe != 0) {
                    double world = camera + MoveFixTracker.keyAngle(forward, strafe);
                    double best = Double.MAX_VALUE;
                    for (int f = -1; f <= 1; f++) {
                        for (int s2 = -1; s2 <= 1; s2++) {
                            if (f == 0 && s2 == 0) {
                                continue;
                            }
                            double d = Math.abs(MoveFixTracker.wrap(sentYaw + MoveFixTracker.keyAngle(f, s2) - world));
                            if (d < best) {
                                best = d;
                                keyForward = f;
                                keyStrafe = s2;
                            }
                        }
                    }
                }
            }
            client.yaw = sentYaw;
            client.airSprinting = client.sprinting;
            client.sprinting = sprint;
            client.sneaking = sneak;
            client.moveSpeed = sprint ? (float) (0.1D * 1.3D) : 0.1F;
            client.jumpTicks = 0;
            double bx = client.x;
            double by = client.y;
            double bz = client.z;
            boolean wasGround = client.onGround;
            if (cheat == Cheat.BHOP || cheat == Cheat.LOWHOP) {
                jump = forward != 0 || strafe != 0;
            }
            boolean clientSneak = sneak;
            if (cheat == Cheat.SNEAK_NOSLOW) {
                client.sneaking = false;
            }
            BlockStates cw = w;
            if (cheat == Cheat.NOWEB) {
                cw = (x, y, z) -> {
                    int s0 = w.state(x, y, z);
                    return s0 >>> 4 == 30 ? 0 : s0;
                };
            }
            client.tick(cw, keyForward, keyStrafe, jump, item);
            client.sneaking = clientSneak;
            if (client.uncertain) {
                t.noJudge = true;
            }
            switch (cheat) {
                case SPEED:
                    if (client.onGround) {
                        client.x = bx + (client.x - bx) * 1.15;
                        client.z = bz + (client.z - bz) * 1.15;
                    }
                    break;
                case FLY:
                    if (!client.onGround && client.motionY < 0) {
                        client.motionY = 0.0;
                    }
                    break;
                case STEP:
                    if (client.collidedHorizontally && client.onGround && w.state(PlayerPhysics.floor(client.x),
                            PlayerPhysics.floor(client.y) + 2, PlayerPhysics.floor(client.z)) == 0) {
                        client.y += 1.0;
                    }
                    break;
                case BHOP:
                    if (!client.onGround && !wasGround) {
                        client.x = bx + (client.x - bx) * 1.08;
                        client.z = bz + (client.z - bz) * 1.08;
                        client.motionX *= 1.08;
                        client.motionZ *= 1.08;
                    }
                    break;
                case LOWHOP:
                    if (wasGround && !client.onGround && client.motionY > 0) {
                        client.y = by + (client.y - by) * 0.7;
                        client.motionY *= 0.7;
                    }
                    break;
                case STRAFE:
                    if (!client.onGround) {
                        double h = Math.hypot(client.motionX, client.motionZ);
                        double a = Math.toRadians(yaw + 90 + r.nextInt(4) * 90);
                        client.motionX = Math.cos(a) * h;
                        client.motionZ = Math.sin(a) * h;
                    }
                    break;
                case SPEED_TINY:
                    if (client.onGround) {
                        client.x = bx + (client.x - bx) * 1.01;
                        client.z = bz + (client.z - bz) * 1.01;
                    }
                    break;
                case SPEED_AIR_TINY:
                    if (!client.onGround && !wasGround) {
                        client.x = bx + (client.x - bx) * 1.01;
                        client.z = bz + (client.z - bz) * 1.01;
                        client.motionX *= 1.01;
                        client.motionZ *= 1.01;
                    }
                    break;
                case OMIT_SPEED:
                case OMIT_ALL_SPEED:
                    client.x = bx + (client.x - bx) * 1.1;
                    client.z = bz + (client.z - bz) * 1.1;
                    break;
                case GLIDE_TINY:
                    if (!client.onGround && client.motionY < 0) {
                        client.y += 0.005;
                        client.motionY += 0.005;
                    }
                    break;
                case FAST_FALL:
                    if (!client.onGround && client.motionY < 0 && !client.collidedHorizontally) {
                        client.y -= 0.02;
                        client.motionY -= 0.02;
                    }
                    break;
                case HIGHJUMP_TINY:
                    if (wasGround && !client.onGround && client.motionY > 0.3) {
                        client.y += 0.01;
                        client.motionY += 0.01;
                    }
                    break;
                case HOVER_OMIT:
                    if (!client.onGround && client.motionY < 0 && r.nextInt(3) != 0) {
                        client.x = bx;
                        client.y = by;
                        client.z = bz;
                        client.motionY = 0;
                    }
                    break;
                case KB_BOOST:
                    break;
                case GROUND_STRAFE:
                    if (client.onGround && wasGround) {
                        double h = Math.hypot(client.x - bx, client.z - bz);
                        double a = Math.toRadians(yaw + 90 + r.nextInt(4) * 90);
                        client.x = bx + Math.cos(a) * h;
                        client.z = bz + Math.sin(a) * h;
                    }
                    break;
                case AIR_ACCEL:
                    if (!client.onGround && !wasGround && !client.sprinting && (forward != 0 || strafe != 0)) {
                        double a = Math.toRadians(yaw);
                        client.x += -Math.sin(a) * 0.006 * forward;
                        client.z += Math.cos(a) * 0.006 * forward;
                    }
                    break;
                default:
                    break;
            }
            // EntityPlayerSP.onUpdateWalkingPlayer: position only after a move over 0.03 or every 20 ticks.
            sinceSent++;
            double dx = client.x - sentX;
            double dy = client.y - sentY;
            double dz = client.z - sentZ;
            boolean exact = Double.isNaN(sentX) || dx * dx + dy * dy + dz * dz > 9.0E-4D || sinceSent >= 20;
            if (cheat == Cheat.OMIT_SPEED && i % 2 == 0 && !Double.isNaN(sentX) && sinceSent < 19) {
                exact = false;
            }
            if (cheat == Cheat.OMIT_ALL_SPEED && i % 3 != 0 && !Double.isNaN(sentX) && sinceSent < 19) {
                exact = false;
            }
            if (cheat == Cheat.HOVER_OMIT && !client.onGround && dx * dx + dy * dy + dz * dz < 0.01 && sinceSent < 19) {
                exact = false;
            }
            if (exact) {
                sentX = client.x;
                sentY = client.y;
                sentZ = client.z;
                sinceSent = 0;
            }
            t.exact = exact;
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = sentYaw;
            boolean reported = client.onGround;
            if (client.onGround) {
                spoofedThisFall = false;
            }
            switch (cheat) {
                case NOFALL:
                    reported = client.onGround || client.motionY < 0.0;
                    break;
                case NOFALL_ONCE:
                    if (!client.onGround && client.motionY < -0.2 && !spoofedThisFall) {
                        spoofedThisFall = true;
                        reported = true;
                    }
                    break;
                case NOGROUND:
                    reported = false;
                    break;
                case CRIT_GROUND:
                    reported = client.onGround && attacks == 0;
                    break;
                default:
                    break;
            }
            t.onGround = reported;
            if (reported != client.onGround) {
                out.spoofed++;
            }
            t.sprinting = sprint;
            t.sneaking = sneak;
            t.itemUse = item != prevItem ? 2 : item ? 1 : 0;
            t.windowSure = screenSure;
            prevItem = item;
            t.attacks = attacks;
            predictor.tick(w, t);
            if (screenSure) {
                out.screenTicks++;
                if (predictor.broken() == InputRule.WINDOW) {
                    out.invWalk++;
                    if (cheat == Cheat.INV_LEGIT) {
                        System.out.println("legit inventory walk: seed " + seed + " tick " + i + " off "
                                + predictor.brokenBy());
                    }
                }
            }
            // The ticks a cheat that acts only now and then changes: in a web, the knockback's first ticks.
            boolean exposedNow = cheat == Cheat.NOWEB ? client.webAt(w) == 1
                    : cheat == Cheat.KB_BOOST && applyNow;
            if (applyNow) {
                kbAge = 0;
            } else if (kbAge >= 0) {
                kbAge++;
            }
            if (exposedNow) {
                out.exposed++;
                if (predictor.judged()) {
                    out.exposedJudged++;
                    if (predictor.strict()) {
                        out.exposedStrict++;
                    }
                }
                if (predictor.judged() && predictor.offset() > predictor.tolerance()) {
                    out.exposedFailed++;
                }
            }
            if (moveFix.tick(t.yaw, predictor.certainKeys(), predictor.forward(), predictor.strafe())
                    == MoveFixTracker.FAIL) {
                out.moveFix++;
            }
            out.moveFixStreak = moveFix.maxWindow();
            out.moveFixWindow = moveFix.maxWindow();
            out.moveFixRatio = moveFix.changes() == 0 ? 0 : (double) moveFix.fits() / moveFix.changes();
            if (predictor.broken() == InputRule.WALL) {
                out.wallSprint++;
                if (cheat == Cheat.NONE) {
                    System.out.println("legit wall sprint: seed " + seed + " tick " + i);
                }
            }
            if (predictor.broken() == InputRule.FORWARD) {
                out.omniSprint++;
                if (cheat == Cheat.NONE) {
                    System.out.println("legit omni sprint: seed " + seed + " tick " + i);
                }
            }
            if (sprint && forward <= 0 && predictor.judged() && predictor.strict()) {
                out.sideSprint++;
            }
            if (predictor.knockbackFound()) {
                out.knockbackFound++;
                double share = Math.min(predictor.knockbackH(), predictor.knockbackV());
                out.minShare = Math.min(out.minShare, share);
                out.maxShare = Math.max(out.maxShare, share);
                if (cheat == Cheat.NONE) {
                    System.out.println("legit knockback share: seed " + seed + " tick " + i);
                }
            }
            if (predictor.judged()) {
                out.judged++;
                if (predictor.offset() > predictor.tolerance()) {
                    out.failed++;
                    if (t.exact) {
                        out.kinds.merge(predictor.missKind(t), 1, Integer::sum);
                    }
                    if (cheat == Cheat.NONE) {
                        System.out.println("legit tick failed: seed " + seed + " tick " + i + " offset "
                                + predictor.offset() + " tolerance " + predictor.tolerance());
                    }
                } else {
                    out.maxLegit = Math.max(out.maxLegit, predictor.offset());
                }
                int verdict = PredictionChecks.groundSpoof(predictor, t, 0.0D);
                if (verdict == PredictionChecks.GROUND_CLAIMED) {
                    out.claimedGround++;
                } else if (verdict == PredictionChecks.AIR_CLAIMED) {
                    out.claimedAir++;
                }
                if (verdict != PredictionChecks.GROUND_OK && cheat == Cheat.NONE) {
                    System.out.println("legit ground spoof: seed " + seed + " tick " + i);
                }
                if (predictor.strict()) {
                    out.strict++;
                    if (predictor.offset() <= predictor.tolerance()) {
                        out.maxStrict = Math.max(out.maxStrict, predictor.offset());
                    }
                }
            }
            out.sims = predictor.simulations();
        }
        return out;
    }

    /** Explosions (S27) add to the motion: a legit client taking every push in full is never judged a share. */
    @Test
    void legitExplosionsAreNeverAShare() {
        long knockbacks = 0;
        for (long seed = 1; seed <= 20; seed++) {
            Outcome o = run(seed, 3000, Cheat.EXPLOSION);
            assertEquals(0, o.failed, "seed " + seed);
            assertEquals(0, o.knockbackFound, "explosion seed " + seed);
            knockbacks += o.knockbacks;
        }
        assertTrue(knockbacks > 500, "explosions " + knockbacks);
    }

    @Test
    void legitClientIsAlwaysExplained() {
        long judged = 0;
        long strict = 0;
        long sims = 0;
        double max = 0;
        double maxStrict = 0;
        int longestFix = 0;
        for (long seed = 1; seed <= 40; seed++) {
            Outcome o = run(seed, 3000, Cheat.NONE);
            assertEquals(0, o.failed, "seed " + seed);
            assertEquals(0, o.knockbackFound, "knockback seed " + seed);
            assertEquals(0, o.claimedGround + o.claimedAir, "ground seed " + seed);
            assertEquals(0, o.omniSprint, "omni sprint seed " + seed);
            assertEquals(0, o.wallSprint, "wall sprint seed " + seed);
            assertEquals(0, o.moveFix, "KillAuraH seed " + seed);
            longestFix = Math.max(longestFix, o.moveFixStreak);
            judged += o.judged;
            strict += o.strict;
            sims += o.sims;
            max = Math.max(max, o.maxLegit);
            maxStrict = Math.max(maxStrict, o.maxStrict);
        }
        System.out.println("legit KillAuraH most fitting of 16 " + longestFix + "; legit judged " + judged + " strict " + strict + " max offset " + max + " max strict "
                + maxStrict + " simulations/tick " + sims / (40.0 * 3000));
        assertTrue(judged > 40 * 3000 / 3, "judged " + judged);
    }

    /**
     * GroundSpoof: the position is legit, only the on-ground is not. PredictionA cannot see NoFall (the position is the
     * fall's); the on-ground the prediction proves can. The legit client never differs ({@link
     * #legitClientIsAlwaysExplained}).
     */
    @Test
    void groundSpoofIsSeen() {
        for (Cheat c : new Cheat[] {Cheat.NOFALL, Cheat.NOFALL_ONCE, Cheat.NOGROUND, Cheat.CRIT_GROUND}) {
            long ground = 0;
            long air = 0;
            long failed = 0;
            long spoofed = 0;
            for (long seed = 1; seed <= 10; seed++) {
                Outcome o = run(seed, 3000, c);
                ground += o.claimedGround;
                air += o.claimedAir;
                failed += o.failed;
                spoofed += o.spoofed;
            }
            System.out.println(c + ": " + spoofed + " ticks spoofed, GroundSpoofA " + ground + ", GroundSpoofB " + air
                    + ", PredictionA " + failed);
            boolean claimsGround = c == Cheat.NOFALL || c == Cheat.NOFALL_ONCE;
            assertTrue((claimsGround ? ground : air) > spoofed / 5, c.toString());
            assertEquals(0, claimsGround ? air : ground, c.toString());
        }
    }

    @Test
    void cheatsAreSeen() {
        for (Cheat c : new Cheat[] {Cheat.SPEED, Cheat.FLY, Cheat.STEP, Cheat.STRAFE, Cheat.BHOP, Cheat.LOWHOP}) {
            long failed = 0;
            long judged = 0;
            for (long seed = 1; seed <= 10; seed++) {
                Outcome o = run(seed, 3000, c);
                failed += o.failed;
                judged += o.judged;
            }
            System.out.println(c + " failed " + failed + " of " + judged);
            assertTrue(failed > 20, c + " failed " + failed);
        }
    }
    /**
     * Closet modes made to stay under a prediction anticheat's tolerance (1 % speed, a tiny glide or jump boost,
     * positions left out to hide speed, hover, sneak without the slowdown, NoWeb, a boosted knockback, fast fall,
     * ground strafe, sprint air acceleration without sprinting): PredictionA fails each of them. NoWeb and the boosted
     * knockback only act in a few ticks (webs, knockback), the rest in most.
     */
    @Test
    void closetBypassesAreSeen() {
        for (Cheat c : new Cheat[] {Cheat.SPEED_TINY, Cheat.SPEED_AIR_TINY, Cheat.GLIDE_TINY, Cheat.HIGHJUMP_TINY,
            Cheat.OMIT_SPEED, Cheat.OMIT_ALL_SPEED, Cheat.HOVER_OMIT, Cheat.SNEAK_NOSLOW, Cheat.NOWEB,
            Cheat.KB_BOOST, Cheat.FAST_FALL, Cheat.GROUND_STRAFE, Cheat.AIR_ACCEL}) {
            long failed = 0;
            long judged = 0;
            long exposed = 0;
            long exposedFailed = 0;
            for (long seed = 1; seed <= 10; seed++) {
                Outcome o = run(seed, 3000, c);
                failed += o.failed;
                judged += o.judged;
                exposed += o.exposedJudged;
                exposedFailed += o.exposedFailed;
            }
            System.out.println("closet " + c + ": PredictionA failed " + failed + " of " + judged + " judged ticks"
                    + (exposed > 0 ? " (" + exposedFailed + " of " + exposed + " judged ticks where it acts)" : ""));
            assertTrue(failed > (c == Cheat.NOWEB ? 30 : 200), c + " failed " + failed);
        }
    }

    /**
     * InputRule.WINDOW: with a screen open the legit client coasts (knockback, ice, water, falls) and is never taken
     * for walking; InvMove that keeps its keys is.
     */
    @Test
    void inventoryWalkIsSeen() {
        long legitScreen = 0;
        long cheatScreen = 0;
        long cheatSeen = 0;
        for (long seed = 1; seed <= 20; seed++) {
            Outcome legit = run(seed, 3000, Cheat.INV_LEGIT);
            assertEquals(0, legit.invWalk, "seed " + seed);
            assertEquals(0, legit.failed, "seed " + seed);
            legitScreen += legit.screenTicks;
            Outcome cheat = run(seed, 3000, Cheat.INV_MOVE);
            cheatScreen += cheat.screenTicks;
            cheatSeen += cheat.invWalk;
        }
        System.out.println("InventoryWalk: legit 0 of " + legitScreen + " screen ticks, InvMove " + cheatSeen + " of "
                + cheatScreen);
        assertTrue(legitScreen > 5000, "legit screen ticks " + legitScreen);
        assertTrue(cheatSeen > cheatScreen / 3, "InvMove " + cheatSeen + " of " + cheatScreen);
    }

    /** InputRule.FORWARD: OmniSprint's sideways and backwards sprint ticks fail; the legit client never does. */
    @Test
    void omniSprintIsSeen() {
        long seen = 0;
        long side = 0;
        long failed = 0;
        for (long seed = 1; seed <= 10; seed++) {
            Outcome o = run(seed, 3000, Cheat.OMNI_SPRINT);
            seen += o.omniSprint;
            side += o.sideSprint;
            failed += o.failed;
        }
        System.out.println("OmniSprint: " + seen + " of " + side + " strict sideways/backwards sprint ticks, "
                + "PredictionA " + failed);
        assertTrue(seen > side / 2, "OmniSprint " + seen + " of " + side);
    }

    /** PredictionA's alert names what the miss looks like: each movement cheat mostly gets its own name. */
    @Test
    void missesAreNamed() {
        Object[][] expect = {{Cheat.SPEED, "Speed"}, {Cheat.FLY, "Fly"}, {Cheat.STEP, "Step"}, {Cheat.BHOP, "Bhop"},
            {Cheat.LOWHOP, "LowHop"}};
        for (Object[] e : expect) {
            java.util.Map<String, Integer> kinds = new java.util.TreeMap<>();
            for (long seed = 1; seed <= 10; seed++) {
                run(seed, 3000, (Cheat) e[0]).kinds.forEach((k, v) -> kinds.merge(k, v, Integer::sum));
            }
            System.out.println("KINDS " + e[0] + " " + kinds);
            String top = kinds.entrySet().stream().max(java.util.Map.Entry.comparingByValue()).get().getKey();
            assertEquals(e[1], top, e[0] + " " + kinds);
        }
    }

    /** KillAuraH: Movement fix turns the keys against every turn of the aura's yaw. */
    @Test
    void moveFixIsSeen() {
        long failed = 0;
        int longest = 0;
        for (long seed = 1; seed <= 10; seed++) {
            Outcome o = run(seed, 3000, Cheat.MOVE_FIX);
            failed += o.moveFix;
            longest = Math.max(longest, o.moveFixStreak);
            assertEquals(0, o.failed, "PredictionA must explain MoveFix's moves, seed " + seed);
        }
        System.out.println("MoveFix: KillAuraH " + failed + " failures, most fitting of 16 " + longest);
        assertTrue(failed > 20, "KillAuraH " + failed);
    }

    /** InputRule.WALL: a client that keeps sprinting into walls fails; the legit client (which stops) never does. */
    @Test
    void wallSprintIsSeen() {
        long seen = 0;
        long after = 0;
        for (long seed = 1; seed <= 10; seed++) {
            Outcome o = run(seed, 3000, Cheat.WALL_SPRINT);
            seen += o.wallSprint;
            after += o.afterWall;
        }
        System.out.println("WallSprint: " + seen + " of " + after + " sprinting ticks after a wall hit");
        assertTrue(seen > after / 4, "WallSprint " + seen + " of " + after);
    }

    /**
     * SafeWalk: the client stops at block edges as if sneaking, at full walking speed, while it reports (and the
     * server's C0B state says) it is not sneaking. Sneaking multiplies the input by 0.3, so the cheat is modelled as a
     * sneaking client with the walk speed over 0.3. Every walk to an edge must leave PredictionA failures; the same
     * walk with real sneak (reported) must pass.
     */
    @Test
    void safeWalkIsSeen() {
        long[] cheat = walkToEdges(true);
        long[] legit = walkToEdges(false);
        System.out.println("SafeWalk failed " + cheat[0] + " of " + cheat[1] + " judged ticks over " + cheat[2]
                + " edge walks; legit sneak failed " + legit[0] + " of " + legit[1]);
        assertEquals(0, legit[0], "a sneaking player at an edge failed");
        assertTrue(cheat[0] >= cheat[2], "SafeWalk failed " + cheat[0] + " times over " + cheat[2] + " edge walks");
    }

    /** Failures, judged ticks and edge walks of a player walking from the middle of a 5x5 pillar to its edges. */
    private static long[] walkToEdges(boolean safeWalk) {
        PlayerPhysicsTest.World w = new PlayerPhysicsTest.World();
        for (int x = -20; x <= 20; x++) {
            for (int z = -20; z <= 20; z++) {
                if (Math.abs(x) > 2 || Math.abs(z) > 2) {
                    w.put(x, 63, z, 0, 0);
                }
            }
        }
        long failed = 0;
        long judged = 0;
        long walks = 0;
        Random r = new Random(7);
        for (int walk = 0; walk < 40; walk++) {
            PlayerPhysics client = PlayerPhysicsTest.standing(0.5, 64, 0.5);
            client.sneaking = true;
            client.moveSpeed = safeWalk ? 0.1F / 0.3F : 0.1F;
            MovementPredictor predictor = new MovementPredictor();
            MovementPredictor.Tick t = new MovementPredictor.Tick();
            float yaw = r.nextFloat() * 360F;
            boolean reachedEdge = false;
            for (int i = 0; i < 80; i++) {
                double before = client.x * 31 + client.z;
                client.yaw = yaw;
                client.tick(w, 1, 0, false, false);
                if (i > 5 && client.x * 31 + client.z == before) {
                    reachedEdge = true;
                }
                t.unknown = false;
                t.reset = false;
                t.noJudge = client.uncertain;
                t.exact = true;
                t.x = client.x;
                t.y = client.y;
                t.z = client.z;
                t.yaw = yaw;
                t.onGround = client.onGround;
                t.sprinting = false;
                t.sneaking = !safeWalk;
                t.itemUse = 0;
                t.attacks = 0;
                predictor.tick(w, t);
                if (predictor.judged()) {
                    judged++;
                    if (predictor.offset() > predictor.tolerance()) {
                        failed++;
                    }
                }
                yaw += (float) (r.nextGaussian() * 2.0);
            }
            if (reachedEdge) {
                walks++;
            }
        }
        return new long[] {failed, judged, walks};
    }

    /**
     * Sneaking at an edge with no motion left, a key that walks off it is held back to where no key at all ends, with
     * another motion: with a jump the next tick is in the air and shows it. Before 2026-12-22 the search stopped at the
     * first input that ended there (no keys) and the legit tick after it failed (0.0014 blocks, both 1.8 and 1.12.2).
     */
    @Test
    void heldBackAtAnEdgeIsATie() {
        PlayerPhysicsTest.World w = new PlayerPhysicsTest.World();
        for (int x = -20; x <= 20; x++) {
            for (int z = -20; z <= 20; z++) {
                if (Math.abs(x) > 2 || Math.abs(z) > 2) {
                    w.put(x, 63, z, 0, 0);
                }
            }
        }
        long failed = 0;
        long judged = 0;
        long held = 0;
        Random r = new Random(3);
        for (int walk = 0; walk < 200; walk++) {
            PlayerPhysics client = PlayerPhysicsTest.standing(0.5, 64, 0.5);
            client.sneaking = true;
            MovementPredictor predictor = new MovementPredictor();
            MovementPredictor.Tick t = new MovementPredictor.Tick();
            float yaw = walk < 100 ? r.nextInt(8) * 45.0F : r.nextFloat() * 360.0F;
            // Walk to the edge, stand until the motion is gone, hop straight up and land (the prediction settles in the
            // air), then press towards the edge (held back; a jump on even walks) and walk away from it.
            int phase = 0;
            int still = 0;
            for (int i = 0; i < 120; i++) {
                double before = client.x * 31 + client.z;
                client.yaw = yaw;
                int forward = 0;
                int strafe = 0;
                boolean jump = false;
                if (phase == 0) {
                    forward = 1;
                } else if (phase == 1 && ++still > 15) {
                    jump = true;
                    phase = 2;
                } else if (phase == 3) {
                    forward = 1;
                    jump = walk % 2 == 0;
                    phase = 4;
                } else if (phase == 4) {
                    forward = walk % 4 < 2 ? -1 : 0;
                    strafe = walk % 4 == 3 ? 1 : 0;
                }
                client.tick(w, forward, strafe, jump, false);
                if (phase == 0 && i > 5 && client.x * 31 + client.z == before) {
                    phase = 1;
                } else if (phase == 2 && client.onGround) {
                    phase = 3;
                } else if (phase == 4 && client.edged && forward == 1) {
                    held++;
                }
                t.unknown = false;
                t.reset = false;
                t.noJudge = client.uncertain;
                t.exact = true;
                t.x = client.x;
                t.y = client.y;
                t.z = client.z;
                t.yaw = yaw;
                t.onGround = client.onGround;
                t.sprinting = false;
                t.sneaking = true;
                t.itemUse = 0;
                t.attacks = 0;
                predictor.tick(w, t);
                if (predictor.judged()) {
                    judged++;
                    if (predictor.offset() > predictor.tolerance()) {
                        failed++;
                    }
                }
            }
        }
        System.out.println("held back at an edge: " + held + " walks, failed " + failed + " of " + judged);
        assertTrue(held >= 100, "held back " + held);
        assertEquals(0, failed, "a sneaking player held back at an edge failed");
    }

    /**
     * An anti-knockback's ticks fail PredictionA, and the same inputs with a share of the knockback explain
     * them (walls and water included, as the arena has both).
     */
    @Test
    void knockbackShareIsFound() {
        StringBuilder results = new StringBuilder();
        boolean ok = true;
        for (Cheat c : new Cheat[] {Cheat.KB_IGNORE, Cheat.KB_SCALE, Cheat.KB_FLAT, Cheat.KB_LATE, Cheat.EXPLO_IGNORE,
                Cheat.EXPLO_HALF}) {
            long knockbacks = 0;
            long found = 0;
            double min = 1.0;
            double max = -1.0;
            for (long seed = 1; seed <= 10; seed++) {
                Outcome o = run(seed, 3000, c);
                knockbacks += o.knockbacks;
                found += o.knockbackFound;
                min = Math.min(min, o.minShare);
                max = Math.max(max, o.maxShare);
            }
            System.out.println(c + ": " + knockbacks + " knockbacks, VelocityD found " + found + ", share " + min
                    + " .. " + max);
            results.append(String.format("%s %d/%d share %.3f..%.3f; ", c, found, knockbacks, min, max));
            ok &= found > knockbacks / 3 && max < 0.9;
        }
        assertTrue(ok, results.toString());
    }

    /**
     * Two inputs that end in the same place and leave different states (keys against a wall at the water's
     * surface, which lift the player out, or none): the next tick starts from each of them and is judged as strictly
     * as any (before 2026-12-20 the motion was learned again over three ticks, at 0.01 + the difference, or not judged
     * when the on-ground differed). A cheat that lifts itself 0.006 in exactly those ticks fails in each.
     */
    @Test
    void ticksAfterATieAreJudged() {
        BlockStates pool = (x, y, z) -> y < 1 || y < 6 && (Math.abs(x) > 2 || Math.abs(z) > 2) ? 1 << 4
                : y < 3 ? 9 << 4 : 0;
        for (boolean cheat : new boolean[] {false, true}) {
            long exposed = 0;
            long judged = 0;
            long failed = 0;
            long others = 0;
            for (long seed = 1; seed <= 12; seed++) {
                Random random = new Random(seed);
                PlayerPhysics client = PlayerPhysicsTest.standing(0.5, 1, 0.5);
                client.trig = (int) (seed % 3);
                client.moveSpeed = 0.1F;
                MovementPredictor predictor = new MovementPredictor();
                MovementPredictor.Tick t = new MovementPredictor.Tick();
                t.exact = true;
                t.depthStrider = 0;
                t.walkSpeed = 0.1F;
                t.sprintSpeed = 0.13F;
                int forward = 0;
                int strafe = 0;
                for (int i = 0; i < 400; i++) {
                    if (i % 80 == 0) {
                        client.yaw = 90.0F * random.nextInt(4);
                    }
                    if (random.nextInt(4) == 0) {
                        forward = random.nextInt(4) == 0 ? 0 : 1;
                    }
                    boolean afterTie = predictor.keptStarts() > 0;
                    client.tick(pool, forward, strafe, random.nextInt(4) != 0, false);
                    if (cheat && afterTie) {
                        client.y += 0.006D;
                    }
                    t.yaw = client.yaw;
                    t.x = client.x;
                    t.y = client.y;
                    t.z = client.z;
                    t.onGround = client.onGround;
                    predictor.tick(pool, t);
                    boolean fails = predictor.judged() && predictor.offset() > predictor.tolerance();
                    if (afterTie) {
                        exposed++;
                        judged += predictor.judged() ? 1 : 0;
                        failed += fails ? 1 : 0;
                    } else if (!cheat && fails) {
                        others++;
                    }
                }
            }
            String text = "after a tie: " + exposed + " ticks, judged " + judged + ", failed " + failed;
            System.out.println(text);
            assertTrue(exposed >= 100, text);
            assertEquals(exposed, judged, text);
            assertEquals(0L, others, text);
            assertEquals(cheat ? exposed : 0L, failed, text);
        }
    }

    /**
     * A piston pushes the player between its ticks (TileEntityPiston moves it, its motion stays): the pushed ticks
     * touch the piston's cells, which the server marks unknown, and are not judged. The ticks after must not be judged
     * from the motion the correction learned from the push.
     */
    @Test
    void pistonPushIsNotJudged() {
        long failed = 0;
        long judged = 0;
        for (int run = 0; run < 16; run++) {
            PlayerPhysicsTest.World base = new PlayerPhysicsTest.World();
            boolean[] marked = {false};
            // A pushed block's cells: where it was and where it goes, not the cell it pushes the player into.
            int reach = 1;
            BlockStates w = (x, y, z) -> marked[0] && z == 0 && y >= 64 && y <= 65 && x >= 0 && x <= reach
                    ? BlockStates.UNKNOWN : base.state(x, y, z);
            PlayerPhysics client = PlayerPhysicsTest.standing(1.5, 64, 0.5);
            MovementPredictor predictor = new MovementPredictor();
            MovementPredictor.Tick t = new MovementPredictor.Tick();
            int pushAt = 8 + run % 4;
            int forward = run % 2;
            for (int i = 0; i < 80; i++) {
                if (i == pushAt) {
                    marked[0] = true;
                }
                if (i == pushAt || i == pushAt + 1) {
                    // Half a block per tick (the piston's progress), east, without touching the motion.
                    client.x += 0.5;
                }
                if (i == pushAt + 4) {
                    marked[0] = false;
                }
                float yaw = run < 8 ? 0F : -90F + run;
                client.yaw = yaw;
                client.moveSpeed = 0.1F;
                client.tick(w, i > pushAt - 3 ? forward : 0, 0, false, false);
                t.unknown = false;
                t.reset = false;
                t.noJudge = client.uncertain;
                t.exact = true;
                t.x = client.x;
                t.y = client.y;
                t.z = client.z;
                t.yaw = yaw;
                t.onGround = client.onGround;
                t.sprinting = false;
                t.sneaking = false;
                t.itemUse = 0;
                t.attacks = 0;
                t.velocity = 0;
                predictor.tick(w, t);
                if (predictor.judged()) {
                    judged++;
                    if (predictor.offset() > predictor.tolerance()) {
                        failed++;
                        System.out.println("piston run " + run + " tick " + i + " off " + predictor.offset());
                    }
                }
            }
        }
        System.out.println("piston: judged " + judged + ", failed " + failed);
        assertEquals(0, failed, "a piston push failed");
        assertTrue(judged > 16 * 30, "judged " + judged);
    }

    /**
     * The client walks into a wall the server marks unknown (it resent the block after a click on it): the input
     * that hit the wall touched an unknown cell, while another input that stopped short of it did not. That closer,
     * certain miss is no proof (replay #9 on mc-test, 2026-11-29: a sprint into a log the player was building on).
     */
    @Test
    void wallNotKnownIsNoProof() {
        long failed = 0;
        long judged = 0;
        for (int run = 0; run < 24; run++) {
            PlayerPhysicsTest.World base = new PlayerPhysicsTest.World();
            int wall = 3 + run % 4;
            for (int z = -3; z <= 3; z++) {
                base.put(wall, 64, z, 17, 2).put(wall, 65, z, 17, 2);
            }
            BlockStates w = (x, y, z) -> x == wall && (y == 64 || y == 65) ? BlockStates.UNKNOWN
                    : base.state(x, y, z);
            PlayerPhysics client = PlayerPhysicsTest.standing(0.5, 64, 0.5);
            MovementPredictor predictor = new MovementPredictor();
            MovementPredictor.Tick t = new MovementPredictor.Tick();
            boolean sprint = run % 8 >= 4;
            float yaw = -90F + (run / 8) * 7F;
            for (int i = 0; i < 40; i++) {
                client.yaw = yaw;
                client.sprinting = sprint;
                client.moveSpeed = sprint ? (float) (0.1D * 1.3D) : 0.1F;
                client.tick(base, i >= 2 ? 1 : 0, 0, false, false);
                t.unknown = false;
                t.reset = false;
                t.noJudge = false;
                t.exact = true;
                t.x = client.x;
                t.y = client.y;
                t.z = client.z;
                t.yaw = yaw;
                t.onGround = client.onGround;
                t.sprinting = sprint;
                t.sneaking = false;
                t.itemUse = 0;
                t.attacks = 0;
                t.velocity = 0;
                t.walkSpeed = 0.1F;
                t.sprintSpeed = (float) (0.1D * 1.3D);
                predictor.tick(w, t);
                if (predictor.judged()) {
                    judged++;
                    if (predictor.offset() > predictor.tolerance()) {
                        failed++;
                        System.out.println("wall run " + run + " tick " + i + " off " + predictor.offset());
                    }
                }
            }
        }
        System.out.println("unknown wall: judged " + judged + ", failed " + failed);
        assertEquals(0, failed, "a miss next to an unknown wall failed");
        assertTrue(judged > 24 * 8, "judged " + judged);
    }

    /**
     * A server setback halfway back along a move (to the last accepted position, or a predicted one): the client stands
     * at the target with no motion, and its first tick after can end within 0.03 of the position it reported before the
     * setback, which it then leaves out. Its answer ({@code C06}) does not move {@code lastReportedPos}, so the left-out
     * position is near the one before the setback, not near the target (a live PredictionA Speed 0.237, 2026-12-20).
     */
    @Test
    void positionLeftOutAfterASetbackIsNearTheOneBeforeIt() {
        long[] right = setbackRuns(true);
        long[] wrong = setbackRuns(false);
        System.out.println("setbacks: " + right[2] + " left out, judged " + right[0] + ", failed " + right[1]
                + ", followed astray " + right[3] + " (from the target: astray " + wrong[3] + ")");
        assertEquals(0, right[1], "a tick after a setback failed");
        assertTrue(right[2] > 50, "left out after a setback " + right[2]);
        assertEquals(0, right[3], "a left-out tick followed away from the client");
        assertTrue(wrong[3] > right[2] / 4, "the target as the reference: astray " + wrong[3]);
    }

    /**
     * Judged ticks, failures, positions left out right after a setback, and those of them the prediction followed to
     * farther than two omission radii from the client.
     */
    private static long[] setbackRuns(boolean vanillaReference) {
        long judged = 0;
        long failed = 0;
        long leftOut = 0;
        long astray = 0;
        PlayerPhysicsTest.World w = new PlayerPhysicsTest.World();
        for (int run = 0; run < 64; run++) {
            Random r = new Random(run);
            PlayerPhysics client = PlayerPhysicsTest.standing(0.5, 64, 0.5);
            MovementPredictor predictor = new MovementPredictor();
            MovementPredictor.Tick t = new MovementPredictor.Tick();
            boolean sprint = run % 2 == 0;
            float yaw = -90F + (float) (r.nextGaussian() * 20.0);
            double sentX = Double.NaN;
            double sentY = 0;
            double sentZ = 0;
            double acceptedX = client.x;
            double acceptedZ = client.z;
            int sinceSent = 0;
            int setbackIn = 6 + r.nextInt(10);
            boolean answered = false;
            double targetX = 0;
            double targetZ = 0;
            double beforeX = 0;
            double beforeY = 0;
            double beforeZ = 0;
            for (int i = 0; i < 200; i++) {
                yaw += (float) (r.nextGaussian() * 4.0);
                int forward = r.nextInt(12) == 0 ? 0 : 1;
                boolean sprinting = sprint && forward == 1;
                client.yaw = yaw;
                // EntityPlayer.onLivingUpdate sets jumpMovementFactor after the move, from this tick's sprint.
                client.airSprinting = client.sprinting;
                client.sprinting = sprinting;
                client.moveSpeed = sprinting ? (float) (0.1D * 1.3D) : 0.1F;
                client.tick(w, forward, 0, false, false);
                sinceSent++;
                double dx = client.x - sentX;
                double dy = client.y - sentY;
                double dz = client.z - sentZ;
                boolean exact = Double.isNaN(sentX) || dx * dx + dy * dy + dz * dz > 9.0E-4D || sinceSent >= 20;
                if (exact) {
                    sentX = client.x;
                    sentY = client.y;
                    sentZ = client.z;
                    sinceSent = 0;
                }
                t.unknown = false;
                t.reset = answered;
                if (answered) {
                    t.resetKeeps = 0;
                    t.setbackGround = 0;
                    t.resetX = targetX;
                    t.resetY = 64.0D;
                    t.resetZ = targetZ;
                    t.resetSentX = vanillaReference ? beforeX : targetX;
                    t.resetSentY = vanillaReference ? beforeY : 64.0D;
                    t.resetSentZ = vanillaReference ? beforeZ : targetZ;
                    answered = false;
                }
                t.exact = exact;
                t.x = client.x;
                t.y = client.y;
                t.z = client.z;
                t.yaw = yaw;
                t.onGround = client.onGround;
                t.sprinting = sprinting;
                t.sneaking = false;
                t.itemUse = 0;
                t.attacks = 0;
                t.velocity = 0;
                t.walkSpeed = 0.1F;
                t.sprintSpeed = (float) (0.1D * 1.3D);
                predictor.tick(w, t);
                if (predictor.judged()) {
                    judged++;
                    if (predictor.offset() > predictor.tolerance()) {
                        failed++;
                    }
                }
                if (t.reset && !exact) {
                    leftOut++;
                    double ex = predictor.predictedX() - client.x;
                    double ez = predictor.predictedZ() - client.z;
                    if (Math.sqrt(ex * ex + ez * ez) > 0.06D + 1.0E-9D) {
                        astray++;
                    }
                }
                if (!exact) {
                    continue;
                }
                if (--setbackIn > 0) {
                    acceptedX = client.x;
                    acceptedZ = client.z;
                    continue;
                }
                // The server refuses this move: back halfway (S08, absolute), answered before the next tick.
                setbackIn = 6 + r.nextInt(10);
                targetX = (acceptedX + client.x) * 0.5D;
                targetZ = (acceptedZ + client.z) * 0.5D;
                beforeX = client.x;
                beforeY = client.y;
                beforeZ = client.z;
                client.x = targetX;
                client.z = targetZ;
                client.motionX = 0.0D;
                client.motionY = 0.0D;
                client.motionZ = 0.0D;
                client.placed();
                acceptedX = targetX;
                acceptedZ = targetZ;
                answered = true;
            }
        }
        return new long[] {judged, failed, leftOut, astray};
    }
}
