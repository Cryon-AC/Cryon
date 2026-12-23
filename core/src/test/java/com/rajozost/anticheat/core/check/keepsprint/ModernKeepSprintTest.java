package com.rajozost.anticheat.core.check.keepsprint;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.autotool.AutoToolChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.VanillaMath;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KeepSprintA/B against a simulated 1.9+ client (through ViaVersion) that chases and hits a player while sprinting:
 * the attack charge of the decompiled client (ticker, ViaVersion's attack speed once the own {@code S20} is processed,
 * resets on attacks, misses and item switches; two clicks in one tick), {@code C02} before {@code C0A}, sword
 * durability {@code S2F}s from the server after hits, the server's echo of the sprint flag, late from a busy one, and
 * the release's motion cutoff. Only charged sprint hits slow a
 * vanilla client; legitimate clients must never fail, clients that keep their speed must be confirmed.
 */
class ModernKeepSprintTest {

    private static final long MS = 1_000_000L;
    private static final double GROUND = 64.0D;
    private static final int TARGET = 42;
    private static final int SWORD = 267;
    private static final int AXE = 275;
    private static final int[] HOTBAR = {SWORD, SWORD, AXE, -1, -1, -1, -1, -1, -1};
    private static final MotionView PLAIN = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }
    };
    /** Every fourth block along z is soul sand; clear, since the player only walks along its edge or hops over it. */
    private static final MotionView SOUL_SAND = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }

        @Override
        public boolean soulSandUnder(double x, double y, double z, long acked) {
            return Math.floor(y - 0.5000001D) < GROUND && (soulSand(z - 0.33D) || soulSand(z + 0.33D));
        }
    };

    private static boolean soulSand(double z) {
        return Math.floorMod((long) Math.floor(z), 4L) == 0;
    }

    static final class Result {
        int hits;
        int chargedSprintHits;
        int unchargedSprintHits;
        int idleTicks;
        long judged;
        long failed;
        int confirmed;
        /** AutoToolB. */
        long swapFailed;
        int swapConfirmed;
        long lowFailed;
        /** Attacks seen as {@code FULL}, {@code LOW} and {@code UNKNOWN}. */
        final int[] charges = new int[3];
        int lowConfirmed;
        final List<String> details = new ArrayList<>();
    }

    private static final class Event implements Comparable<Event> {
        final long nanos;
        final long order;
        final Runnable action;

        Event(long nanos, long order, Runnable action) {
            this.nanos = nanos;
            this.order = order;
            this.action = action;
        }

        @Override
        public int compareTo(Event o) {
            return nanos != o.nanos ? Long.compare(nanos, o.nanos) : Long.compare(order, o.order);
        }
    }

    private static int key(int item) {
        return item < 0 ? ConnectionEvents.ITEM_EMPTY : item << 16;
    }

    /**
     * @param viaSpeed attack speed ViaVersion gives the client (0: none, the client keeps 4)
     * @param chance   share of charged sprint hits on which the client keeps its motion (0 = vanilla)
     * @param kept     factor the client keeps on such a hit (vanilla 0.6)
     */
    static Result simulate(int protocol, float viaSpeed, long seed, int seconds, double chance, double kept,
                           boolean holdsSprintKey, int downMs, int jitterMs) {
        return simulate(protocol, viaSpeed, seed, seconds, chance, kept, holdsSprintKey, downMs, jitterMs, PLAIN,
                Spoof.NONE);
    }

    static Result simulate(int protocol, float viaSpeed, long seed, int seconds, double chance, double kept,
                           boolean holdsSprintKey, int downMs, int jitterMs, MotionView view) {
        return simulate(protocol, viaSpeed, seed, seconds, chance, kept, holdsSprintKey, downMs, jitterMs, view,
                Spoof.NONE);
    }

    private static Result simulate(int protocol, float viaSpeed, long seed, int seconds, double chance, double kept,
                                   boolean holdsSprintKey, int downMs, int jitterMs, Spoof spoof) {
        return simulate(protocol, viaSpeed, seed, seconds, chance, kept, holdsSprintKey, downMs, jitterMs, PLAIN,
                spoof);
    }

    /** What a cheat adds to its hits so that their charge reads as unknown. */
    enum Spoof {
        NONE,
        /** An arm swing before the attack, as if a miss had reset the charge. */
        SWING_FIRST,
        /** An aborted dig before the attack. */
        ABORT_FIRST,
        /** Uses the axe in hand on a block every tick, as if it were placed. */
        AXE_USE,
        /** What the hit's tick sends arrives 40 ms late, as if a tick without a packet came before it. */
        LATE,
        /** Both a swing first and late. */
        SWING_FIRST_LATE,
        /** Another slot right before every hit. */
        SWITCH
    }

    private static Result simulate(int protocol, float viaSpeed, long seed, int seconds, double chance, double kept,
                                   boolean holdsSprintKey, int downMs, int jitterMs, MotionView view, Spoof spoof) {
        Random rnd = new Random(seed);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        Result r = new Result();
        KeepSprintChecks checks = new KeepSprintChecks(CheckConfig::defaults, v -> {
            r.failed++;
            if (r.details.size() < 5) {
                r.details.add(v.toString());
            }
        });
        ctx.addTickListener(checks);
        ctx.addAttackListener(checks);
        ctx.addMotionListener(checks);
        ctx.addFlagListener(checks);
        ctx.addTickListener((p, n) -> checks.drain(view));
        AutoToolChecks autoTool = new AutoToolChecks(CheckConfig::defaults, v -> { });
        ctx.addFlagListener(autoTool);
        ctx.addDigListener(autoTool);
        ctx.addPlaceListener(autoTool);
        ctx.addTickListener(autoTool);
        ctx.addAttackListener((p, a) -> r.charges[a.charge]++);

        long[] now = {0};
        PriorityQueue<Event> wire = new PriorityQueue<>();
        long[] order = {0};
        List<long[]> downlink = new ArrayList<>();
        long lastDown = 0;
        long lastUp = 0;
        short txId = -1;
        int[] serverHeld = {0};

        // Session: the version and ViaVersion's speed before any packet.
        ctx.clientVersion(now[0], protocol);
        if (Protocols.sendsTickEnd(protocol)) {
            ctx.clientTickEnd(now[0]);
        }
        if (viaSpeed > 0.0F) {
            ctx.serverViaAttackSpeed(now[0], viaSpeed);
        }
        wire.add(new Event(0, order[0]++, () -> {
            ctx.serverJoinGame(now[0], 7);
            ctx.serverHeldItemChange(now[0], 0);
            for (int h = 0; h < 9; h++) {
                ctx.serverSlotItem(now[0], 0, 36 + h, key(HOTBAR[h]));
            }
            ctx.serverWindowItems(now[0], 0);
            // The own S20 (movement speed), into which ViaVersion writes the attack speed.
            ctx.serverMovementSpeed(now[0], 0.1D, new long[0], new long[0], new double[0], new int[0]);
            ctx.serverSelfFlags(now[0], -1);
            ctx.serverSpawnPlayer(now[0], TARGET, 3200, (int) (GROUND * 32), 3200);
        }));
        long end = seconds * 1000L * MS;
        long serverTick = MS;
        // {arrival, kind}: 0 start, 1 stop, 2 attack.
        ArrayDeque<long[]> uplink = new ArrayDeque<>();
        long hurtUntil = 0;
        boolean serverSprints = false;
        boolean echoed = false;
        int echoWait = 0;
        Random busy = new Random(seed * 31);

        boolean modernCutoff = Protocols.horizontalCutoffByLength(protocol);
        double cutoff = Protocols.motionCutoff(protocol);
        double x = 0;
        double y = GROUND;
        double z = 0;
        double mx = 0;
        double my = 0;
        double mz = 0;
        boolean onGround = true;
        double lastX = x;
        double lastY = y;
        double lastZ = z;
        int sinceSent = 0;
        boolean sentGround = true;
        float yaw = 0;
        int next = 0;
        boolean sprinting = false;
        boolean serverSprint = false;
        int tapCooldown = 0;
        int backTicks = 0;
        // The client's attack charge.
        float speed = 4.0F;
        int ticker = 0;
        int selected = 0;
        int lastItem = -1;
        boolean pendingSlot = false;
        int noClicks = 0;
        int[] silent = {0};
        for (long ct = 17 * MS; ct < end; ct += 50 * MS) {
            for (; serverTick < ct; serverTick += 50 * MS) {
                // The tick's transaction, the packets that arrived, then the echo of a changed sprint: from a busy
                // server some transactions after the packet that changed it.
                long sent = serverTick;
                long arrive = Math.max(lastDown, sent + (downMs + rnd.nextInt(jitterMs + 1)) * MS);
                lastDown = arrive;
                short id = txId--;
                wire.add(new Event(sent, order[0]++, () -> ctx.serverTransaction(sent, 0, id, false)));
                downlink.add(new long[]{arrive, id});
                while (!uplink.isEmpty() && uplink.peek()[0] <= sent) {
                    long kind = uplink.poll()[1];
                    if (kind < 2) {
                        serverSprints = kind == 0;
                    } else if (sent >= hurtUntil) {
                        hurtUntil = sent + 500 * MS;
                        serverSprints = false;
                    }
                }
                if (serverSprints == echoed) {
                    echoWait = busy.nextInt(3) == 0 ? busy.nextInt(6) : 0;
                } else if (echoWait-- <= 0) {
                    echoed = serverSprints;
                    int flags = serverSprints ? 8 : 0;
                    wire.add(new Event(sent, order[0]++, () -> ctx.serverSelfFlags(sent, flags)));
                    downlink.add(new long[]{arrive, 0, flags});
                }
            }
            List<Runnable> out = new ArrayList<>();
            List<long[]> sentUp = new ArrayList<>();
            while (next < downlink.size() && downlink.get(next)[0] <= ct) {
                // The own S20 came before the first transaction: processed just before that answer at the latest.
                if (next == 0 && viaSpeed > 0.0F) {
                    speed = viaSpeed;
                }
                long[] packet = downlink.get(next++);
                if (packet[1] == 0) {
                    sprinting = packet[2] != 0;
                    continue;
                }
                short id = (short) packet[1];
                out.add(() -> ctx.clientTransaction(now[0], 0, id, true));
            }
            // gameMode.tick: a slot chosen in the previous tick's keys is sent now.
            if (pendingSlot) {
                int s = selected;
                out.add(() -> {
                    ctx.clientHeldItemChange(now[0], s);
                    serverHeld[0] = s;
                });
                pendingSlot = false;
            }
            // handleKeybinds: hotbar keys, then the attack clicks.
            boolean late = false;
            if (spoof == Spoof.AXE_USE) {
                pendingSlot |= selected != 2;
                selected = 2;
            } else if (spoof == Spoof.NONE && rnd.nextInt(12) == 0) {
                int slot = rnd.nextInt(4);
                if (slot != selected) {
                    selected = slot;
                    pendingSlot = true;
                }
            }
            boolean turned = rnd.nextInt(3) != 0;
            if (turned) {
                yaw += (float) (rnd.nextGaussian() * 15);
            }
            int forward = rnd.nextInt(10) == 0 ? 0 : 1;
            int strafe = rnd.nextInt(3) - 1;
            if (noClicks > 0) {
                noClicks--;
            } else if (rnd.nextInt(25) == 0) {
                // A miss: the swing resets the ticker; the button is released after a few ticks.
                out.add(() -> ctx.clientSwing(now[0]));
                ticker = 0;
                noClicks = 1 + rnd.nextInt(8);
            } else if (rnd.nextInt(3) == 0) {
                int clicks = rnd.nextInt(6) == 0 ? 2 : 1;
                late = spoof == Spoof.LATE || spoof == Spoof.SWING_FIRST_LATE;
                for (int c = 0; c < clicks; c++) {
                    if (spoof == Spoof.SWITCH) {
                        // For the server alone: the client's own ticker sees no other item.
                        silent[0] = 2 - silent[0];
                        int other = silent[0];
                        out.add(() -> {
                            ctx.clientHeldItemChange(now[0], other);
                            serverHeld[0] = other;
                        });
                    }
                    if (spoof == Spoof.SWING_FIRST || spoof == Spoof.SWING_FIRST_LATE) {
                        out.add(() -> ctx.clientSwing(now[0]));
                    } else if (spoof == Spoof.ABORT_FIRST) {
                        out.add(() -> ctx.clientDigging(now[0], ConnectionEvents.DIG_ABORT));
                    }
                    if (pendingSlot) {
                        int s = selected;
                        out.add(() -> {
                            ctx.clientHeldItemChange(now[0], s);
                            serverHeld[0] = s;
                        });
                        pendingSlot = false;
                    }
                    float delay = 20.0F / speed;
                    boolean charged = Math.min(1.0F, (ticker + 0.5F) / delay) > 0.9F;
                    out.add(() -> {
                        ctx.clientAttack(now[0], TARGET);
                        // The 1.8 server damages the sword and sends its slot (same item, new durability).
                        int item = HOTBAR[serverHeld[0]];
                        if (item >= 0) {
                            ctx.serverSlotItem(now[0], 0, 36 + serverHeld[0], key(item));
                            ctx.serverSetSlot(now[0], 0, 36 + serverHeld[0]);
                        }
                    });
                    out.add(() -> ctx.clientSwing(now[0]));
                    sentUp.add(new long[]{0, 2});
                    if (rnd.nextInt(4) == 0) {
                        backTicks = 1 + rnd.nextInt(3);
                    }
                    ticker = 0;
                    r.hits++;
                    if (sprinting) {
                        if (charged) {
                            r.chargedSprintHits++;
                            double factor = rnd.nextDouble() < chance ? kept : 0.6D;
                            mx *= factor;
                            mz *= factor;
                            if (factor <= 0.6D) {
                                sprinting = false;
                                tapCooldown = holdsSprintKey ? 0 : 2 + rnd.nextInt(3);
                            }
                        } else {
                            r.unchargedSprintHits++;
                        }
                    }
                }
            }
            if (backTicks > 0) {
                // An S-tap from the hit's tick on.
                backTicks--;
                forward = -1;
                strafe = 0;
            }
            // aiStep: the cutoff, sprint, jump, move.
            if (tapCooldown > 0) {
                tapCooldown--;
            }
            if (forward == 1 && !sprinting && tapCooldown == 0) {
                sprinting = true;
            } else if (forward != 1) {
                sprinting = false;
            }
            if (modernCutoff) {
                if (mx * mx + mz * mz < cutoff * cutoff) {
                    mx = 0;
                    mz = 0;
                }
            } else {
                if (Math.abs(mx) < cutoff) {
                    mx = 0;
                }
                if (Math.abs(mz) < cutoff) {
                    mz = 0;
                }
            }
            float f = yaw * (float) Math.PI / 180.0F;
            double sin = VanillaMath.sin(f);
            double cos = VanillaMath.cos(f);
            if (onGround && rnd.nextInt(6) == 0) {
                my = 0.42F;
                if (sprinting) {
                    mx -= sin * 0.2F;
                    mz += cos * 0.2F;
                }
            }
            double accel = onGround ? (sprinting ? 0.13D : 0.1D) : (sprinting ? 0.026D : 0.02D);
            double s = strafe * 0.98D;
            double fw = forward * 0.98D;
            double len = Math.sqrt(s * s + fw * fw);
            if (len >= 1.0E-4D) {
                len = Math.max(1.0D, len);
                s *= accel / len;
                fw *= accel / len;
                mx += s * cos - fw * sin;
                mz += fw * cos + s * sin;
            }
            double friction = onGround ? 0.6D * 0.91D : 0.91D;
            x += mx;
            z += mz;
            y += my;
            if (y <= GROUND) {
                y = GROUND;
                my = 0;
                onGround = true;
            } else {
                onGround = false;
            }
            if (view == SOUL_SAND && y - 0.5000001D < GROUND && soulSand(z) && z - Math.floor(z) < 0.3D) {
                // Entity.move (1.15+): the block at floor(y - 0.5000001) slows what the next tick carries, here while
                // the stone beside the soul sand still holds the player, and in the first tick of a hop.
                mx *= 0.4F;
                mz *= 0.4F;
            }
            mx *= friction;
            mz *= friction;
            my = (my - 0.08D) * 0.98D;
            // Player.tick after the move: the ticker counts, a new item resets it.
            ticker++;
            if (HOTBAR[selected] != lastItem) {
                ticker = 0;
                lastItem = HOTBAR[selected];
            }
            // sendPosition: sprint changes, then the movement packet.
            if (sprinting != serverSprint) {
                serverSprint = sprinting;
                int action = sprinting ? PlayerContext.ACTION_START_SPRINTING : PlayerContext.ACTION_STOP_SPRINTING;
                out.add(() -> ctx.clientEntityAction(now[0], action));
                sentUp.add(new long[]{0, sprinting ? 0 : 1});
            }
            boolean moved = (x - lastX) * (x - lastX) + (y - lastY) * (y - lastY) + (z - lastZ) * (z - lastZ)
                    > Protocols.movementThresholdSquared(protocol)
                    || ++sinceSent >= 20;
            if (moved) {
                lastX = x;
                lastY = y;
                lastZ = z;
                sinceSent = 0;
            }
            double fx = x;
            double fy = y;
            double fz = z;
            float fyaw = yaw;
            boolean g = onGround;
            // A tick without a move, a turn or a landing sends nothing; from 1.21.2 its end is sent (1.21.4+: all of them).
            if (moved || turned || g != sentGround) {
                out.add(() -> ctx.clientFlying(now[0], moved, fx, fy, fz, turned, fyaw, 0, g));
                sentGround = g;
            } else {
                r.idleTicks++;
            }
            if (Protocols.sendsTickEnd(protocol)) {
                out.add(() -> ctx.clientTickEnd(now[0]));
            }
            if (spoof == Spoof.AXE_USE) {
                out.add(out.size() - 1, () -> ctx.clientBlockPlace(now[0], 1));
            }
            long arrive = Math.max(lastUp, ct + (downMs + (late ? 40 : 0) + rnd.nextInt(jitterMs + 1)) * MS);
            lastUp = arrive;
            for (long[] packet : sentUp) {
                packet[0] = arrive;
                uplink.add(packet);
            }
            for (Runnable action : out) {
                wire.add(new Event(arrive, order[0]++, action));
            }
        }
        while (!wire.isEmpty()) {
            Event e = wire.poll();
            now[0] = e.nanos;
            e.action.run();
        }
        checks.drain(view);
        r.judged = checks.judged();
        r.confirmed = checks.violations();
        r.swapFailed = autoTool.failures(CheckType.AUTOTOOL_B);
        r.swapConfirmed = autoTool.violations(CheckType.AUTOTOOL_B);
        r.lowFailed = checks.failures(CheckType.KEEPSPRINT_B);
        r.lowConfirmed = checks.violations(CheckType.KEEPSPRINT_B);
        return r;
    }

    private static final int[] PROTOCOLS = {Protocols.V1_9, Protocols.V1_16_2, Protocols.V1_21, Protocols.V1_21_5,
            Protocols.V1_21_11};

    @Test
    void legitimateClientsNeverFail() {
        int[][] networks = {{10, 0}, {40, 30}, {100, 120}, {150, 250}};
        for (int protocol : PROTOCOLS) {
            for (float via : new float[]{20.0F, 15.9F, 0.0F}) {
                long[] sums = new long[4];
                for (int[] n : networks) {
                    for (long seed = 1; seed <= 6; seed++) {
                        for (boolean key : new boolean[]{true, false}) {
                            Result r = simulate(protocol, via, seed, 60, 0.0D, 0.6D, key, n[0], n[1]);
                            String what = "protocol " + protocol + " via " + via + " net " + n[0] + "+" + n[1]
                                    + " seed " + seed + " key " + key;
                            assertTrue(r.unchargedSprintHits > 0, what + ": no uncharged sprint hit");
                            assertTrue(r.judged > (via > 0.0F ? 20 : 3), what + ": too few hits judged: " + r.judged);
                            assertEquals(0, r.failed, what + ": " + r.details);
                            assertEquals(0, r.swapFailed, what + ": AutoToolB");
                            sums[0] += r.judged;
                            sums[1] += r.chargedSprintHits;
                            sums[2] += r.unchargedSprintHits;
                            sums[3] += r.idleTicks;
                        }
                    }
                }
                System.out.printf("protocol %d speed %.1f legit: %d judged, %d charged and %d uncharged sprint hits,"
                        + " %d ticks sent nothing%n", protocol, via, sums[0], sums[1], sums[2], sums[3]);
                assertTrue(sums[3] > 100 || Protocols.movementThreshold(protocol) < 0.03D,
                        "protocol " + protocol + ": too few ticks without a packet: " + sums[3]);
            }
        }
    }

    @Test
    void soulSandBelowTheFeetIsNoStrongerSlowdown() {
        for (int protocol : new int[]{578, Protocols.V1_16_2, Protocols.V1_21, Protocols.V1_21_11}) {
            for (long seed = 1; seed <= 6; seed++) {
                Result r = simulate(protocol, 20.0F, seed, 60, 0.0D, 0.6D, true, 40, 30, SOUL_SAND);
                assertTrue(r.judged > 20, "protocol " + protocol + ": too few hits judged: " + r.judged);
                assertEquals(0, r.failed, "protocol " + protocol + " seed " + seed + ": " + r.details);
            }
            Result cheat = simulate(protocol, 20.0F, 3, 60, 1.0D, 1.0D, true, 40, 30, SOUL_SAND);
            assertTrue(cheat.confirmed > 0, "protocol " + protocol + ": KeepSprint not confirmed beside soul sand");
        }
    }

    @Test
    void keepSprintIsConfirmed() {
        double[][] cheats = {{1.0D, 1.0D}, {1.0D, 0.8D}, {0.5D, 1.0D}};
        for (int protocol : PROTOCOLS) {
            for (double[] c : cheats) {
                for (boolean key : new boolean[]{true, false}) {
                    Result r = simulate(protocol, 20.0F, 3, 60, c[0], c[1], key, 40, 30);
                    System.out.printf("protocol %d chance %.0f%% kept x%.2f key %s: %d charged sprint hits, %d judged,"
                                    + " %d failed, %d confirmed; charge %d full %d low %d unknown%n", protocol, c[0] * 100,
                            c[1], key, r.chargedSprintHits, r.judged, r.failed, r.confirmed, r.charges[0],
                            r.charges[1], r.charges[2]);
                    assertTrue(r.confirmed > 0, "protocol " + protocol + " chance " + c[0] + " kept " + c[1]
                            + " key " + key + " not confirmed: " + r.judged + " judged, " + r.failed + " failed");
                }
            }
            Result slow = simulate(protocol, 0.0F, 3, 120, 1.0D, 1.0D, true, 40, 30);
            System.out.printf("protocol %d speed 4 chance 100%% kept x1.00: %d charged sprint hits, %d judged, %d failed,"
                    + " %d confirmed%n", protocol, slow.chargedSprintHits, slow.judged, slow.failed, slow.confirmed);
            assertTrue(slow.confirmed > 0, "protocol " + protocol + " without ViaVersion's speed not confirmed: "
                    + slow.judged + " judged");
        }
    }

    /**
     * A KeepSprint that adds a packet or a delay to every hit. {@code KeepSprintA} still judges the hit, or, for another
     * slot at every hit, {@code AutoToolB} fails the switches.
     */
    @Test
    void spoofedChargesAreConfirmed() {
        for (int protocol : PROTOCOLS) {
            for (Spoof spoof : Spoof.values()) {
                Result r = simulate(protocol, 20.0F, 3, 60, 1.0D, 1.0D, true, 40, 10, spoof);
                System.out.printf("protocol %d %s: %d judged, %d confirmed, %d by the switches; charge %d full %d low %d"
                                + " unknown%n", protocol, spoof, r.judged, r.confirmed, r.swapConfirmed, r.charges[0],
                        r.charges[1], r.charges[2]);
                int confirmed = spoof == Spoof.SWITCH ? r.swapConfirmed : r.confirmed;
                assertTrue(confirmed > 5, "protocol " + protocol + " " + spoof + ": " + confirmed + " confirmed");
            }
        }
    }

    @Test
    void strongerSlowdownIsConfirmedByB() {
        for (int protocol : PROTOCOLS) {
            Result r = simulate(protocol, 20.0F, 3, 60, 1.0D, 0.0D, true, 40, 30);
            assertEquals(0, r.confirmed, "KeepSprintA confirmed a stronger slowdown: " + r.details);
            assertTrue(r.lowConfirmed > 0, "protocol " + protocol + ": KeepSprintB did not confirm");
        }
    }
}
