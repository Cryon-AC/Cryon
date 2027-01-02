package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.anchoraura.AnchorAuraChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.autotool.AutoToolChecks;
import com.rajozost.anticheat.core.check.autototem.AutoTotemChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.crystalaura.CrystalAuraChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.refill.ModernRefillChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.scaffold.SilentClickChecks;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.sim.IdlePacketTask;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A legit 1.9-1.21.11 player in a crystal fight against every check that judges its clicks at once: it clicks both
 * buttons as fast as a hand does, whatever is under the crosshair, places crystals on four blocks around it, hits them,
 * flicks between the blocks, changes slots and clicks in its inventory, with ping, jitter and lost packets, half the
 * time behind a proxy whose ViaVersion writes idle packets ({@link IdlePacketTask}), and half the time with a mod that
 * takes a crystal away at the hit. The client is {@code Minecraft.tick} (decompiled 1.12.2 and 1.21.11): one pick per
 * tick, then the hotbar keys, the attack clicks, the use clicks, the held button and the movement packet. Nothing may
 * flag.
 */
class CrystalPvpTest {

    private static final double TICK = 50D;
    private static final double MS = 1_000_000D;
    private static final double EYE = 1.62F;
    private static final int[] VERSIONS = {Protocols.V1_9, Protocols.V1_12, Protocols.V1_16_2, Protocols.V1_20,
            Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_11};
    /** The obsidian the crystals stand on, in the floor at y 63. */
    private static final int[][] BASES = {{3, 0}, {-3, 0}, {0, 3}, {1, -3}};
    /** Checks that count what a hand does by chance now and then: only a confirmed flag is one. */
    private static final Set<CheckType> CHANCE = EnumSet.of(CheckType.SCAFFOLD_D, CheckType.SCAFFOLD_I);
    /** Hotbar: a sword, two stacks of crystals, food. */
    private static final int SWORD = 0;
    private static final int SLOTS = 3;

    @Test
    void nothingFlags() {
        Map<String, Integer> flags = new TreeMap<>();
        Fight sum = null;
        for (int version : VERSIONS) {
            for (int seed = 0; seed < 8; seed++) {
                Fight f = new Fight(version, seed);
                f.run(3 * 60 * 20);
                for (Violation v : f.raised) {
                    if (!v.confirmed && (CHANCE.contains(v.check) || v.check == CheckType.INTERACT_D
                            && v.detail.contains("came back to the exact look"))) {
                        continue;
                    }
                    flags.merge(v.check + (v.confirmed ? " confirmed" : "") + ", protocol " + version + ", seed " + seed
                            + (f.proxy ? ", proxy: " : ": ") + v.detail, 1, Integer::sum);
                }
                if (sum != null) {
                    f.add(sum);
                }
                sum = f;
            }
        }
        assertEquals(new TreeMap<String, Integer>(), flags);
        // The fight has everything in it.
        assertTrue(sum.hits > 3_000, "hits " + sum.hits);
        assertTrue(sum.places > 3_000, "places " + sum.places);
        assertTrue(sum.interacts > 2_000, "clicks on a crystal " + sum.interacts);
        assertTrue(sum.bothButtons > 1_000, "ticks with both buttons " + sum.bothButtons);
        assertTrue(sum.slotTicks > 500, "ticks with a slot key and a click " + sum.slotTicks);
        assertTrue(sum.windowClicks > 300, "clicks in the inventory " + sum.windowClicks);
        assertTrue(sum.judged.get("InteractB") > 100, sum.judged.toString());
        assertTrue(sum.judged.get("TriggerBotA crystals") > 30, sum.judged.toString());
    }

    /** One connection. Events run in time order; every {@code ctx} call is one the network thread would make. */
    private static final class Fight {
        private final int protocol;
        private final Random r;
        /** ViaVersion runs on a proxy and writes its idle packets; else on the server, where none comes. */
        private final boolean proxy;
        /** A "crystal optimizer" mod: a crystal is gone from the client's world as soon as it is hit. */
        private final boolean optimizer;
        private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        private final ConnectionEvents in;
        private final List<Violation> raised = new ArrayList<>();
        private final KillAuraChecks killAura = new KillAuraChecks(CheckConfig::defaults, raised::add);
        private final InteractChecks interact = new InteractChecks(CheckConfig::defaults, raised::add);
        private final PriorityQueue<Event> events = new PriorityQueue<>();
        private long order;
        private double now;

        // Network.
        private final double oneWay;
        private final double jitter;
        private double upFree;
        private double downFree;

        // Server.
        private final List<Runnable> toServer = new ArrayList<>();
        private final Map<Integer, int[]> serverCrystals = new LinkedHashMap<>();
        private int nextId = 100;
        private short transaction = -1;

        // Client.
        private final ArrayDeque<Runnable> inbox = new ArrayDeque<>();
        private final Map<Integer, int[]> crystals = new LinkedHashMap<>();
        private final Vec3 look = new Vec3();
        private double x = 0.5D;
        private double z = 0.5D;
        private double along;
        private double speed;
        private double sentX = 0.5D;
        private double sentZ = 0.5D;
        private float yaw = -90F;
        private float pitch = 28F;
        private float tickYaw = -90F;
        /** The yaw of the previous tick. */
        private float headYaw = -90F;
        private float sentYaw = -90F;
        private float sentPitch = 28F;
        private int sinceMoved = 20; // the first tick after the join sends its position
        private int slot = 1;
        private int sentSlot = 0;
        private int rightClickDelay;
        private int missTime;
        private int[] digging;
        private int diggingSlot;
        private int openFor = -1;
        /** The screen closes after this tick: its keys are still up. */
        private boolean closing;
        private int keys;
        private int sentKeys;
        private int hitCrystal;
        private boolean attackable;
        /** Where the look meets {@link #hitCrystal}, from the middle of its feet. */
        private final double[] hitPoint = new double[3];
        private int[] hitBlock;
        private double hitX;
        private double hitZ;

        // The hand.
        private final double cps;
        private final double spread;
        private double nextLeft = 500D;
        private double nextRight = 400D;
        private double leftUp;
        private double rightUp;
        private boolean clicking = true;
        private int phase = 60;
        private int base;
        private int onBase;
        private double aimX;
        private double aimZ;
        private int strafe;
        private int strafeFor;

        private int hits;
        private int places;
        private int interacts;
        private int bothButtons;
        private int slotTicks;
        private int windowClicks;
        private final Map<String, Long> judged = new TreeMap<>();

        Fight(int protocol, int seed) {
            this.protocol = protocol;
            this.r = new Random(protocol * 1000L + seed);
            this.proxy = seed % 2 == 0;
            this.optimizer = (seed & 2) != 0;
            this.in = proxy && Protocols.playerInputPacketId(protocol) < 0 ? IdlePacketTask.before(ctx, seed) : ctx;
            this.oneWay = 5D + r.nextInt(80);
            this.jitter = r.nextInt(3) * 4D;
            this.cps = 6D + r.nextDouble() * 7D;
            this.spread = 8D + r.nextDouble() * 18D;
        }

        void add(Fight o) {
            hits += o.hits;
            places += o.places;
            interacts += o.interacts;
            bothButtons += o.bothButtons;
            slotTicks += o.slotTicks;
            windowClicks += o.windowClicks;
            o.judged.forEach((k, v) -> judged.merge(k, v, Long::sum));
        }

        private long nanos() {
            return (long) ((now + 1000D) * MS);
        }

        private void at(double time, Runnable what) {
            events.add(new Event(time, order++, what));
        }

        private void up(Runnable what) {
            double late = r.nextInt(2000) == 0 ? 200D + r.nextInt(200) : jitter * r.nextDouble() * r.nextDouble();
            upFree = Math.max(upFree + 0.001D, now + oneWay + late);
            at(upFree, what);
        }

        private void down(Runnable what) {
            double late = r.nextInt(2000) == 0 ? 200D + r.nextInt(200) : jitter * r.nextDouble() * r.nextDouble();
            // Handled in the client's next frame.
            downFree = Math.max(downFree + 0.001D, now + oneWay + late + r.nextDouble() * 7D);
            at(downFree, what);
        }

        void run(int ticks) {
            in.clientVersion(nanos(), protocol);
            boolean keyed = Protocols.playerInputPacketId(protocol) >= 0;
            if (keyed) {
                in.clientTickEnd(nanos());
                in.clientInput(nanos(), InputKeys.STATE);
            }
            CombatChecks combat = new CombatChecks(CheckConfig::defaults, raised::add);
            ctx.addListeners(combat);
            for (Object check : new Object[]{killAura, new FastBreakChecks(CheckConfig::defaults, raised::add),
                    new AutoClickerChecks(CheckConfig::defaults, raised::add),
                    new AutoToolChecks(CheckConfig::defaults, raised::add),
                    new FastPlaceChecks(CheckConfig::defaults, raised::add),
                    new ScaffoldChecks(CheckConfig::defaults, raised::add), interact,
                    new NukerChecks(CheckConfig::defaults, raised::add),
                    new BadPacketsChecks(CheckConfig::defaults, raised::add),
                    new CrystalAuraChecks(CheckConfig::defaults, raised::add),
                    new AnchorAuraChecks(CheckConfig::defaults, raised::add),
                    new AutoTotemChecks(CheckConfig::defaults, raised::add),
                    new SilentClickChecks(CheckConfig::defaults, raised::add),
                    new PacketOrderChecks(CheckConfig::defaults, raised::add)}) {
                ctx.addListeners(check);
            }
            if (keyed) {
                ctx.addListeners(new ModernRefillChecks(CheckConfig::defaults, raised::add));
                ctx.addListeners(new InventoryWalkChecks(CheckConfig::defaults, raised::add));
            }
            ctx.serverJoinGame(nanos(), 1);
            ctx.serverPlayerPosLook(nanos(), x, 64, z, yaw, pitch, 0);
            in.clientFlying(nanos() + 1, true, x, 64, z, true, yaw, pitch, false);
            now = 1D;
            newAim();
            double serverPhase = 2D + r.nextDouble() * TICK;
            double clientPhase = 2D + r.nextDouble() * TICK;
            for (int i = 0; i < ticks; i++) {
                at(serverPhase + i * TICK, this::serverTick);
                at(clientPhase + i * TICK + r.nextDouble() * 6D, this::clientTick);
            }
            double end = ticks * TICK;
            while (!events.isEmpty() && events.peek().time < end) {
                Event e = events.poll();
                now = Math.max(now, e.time);
                e.what.run();
            }
            judged.put("InteractB", interact.playerJudged());
            judged.put("TriggerBotA crystals", killAura.crystalsJudged());
        }

        // ---- server ------------------------------------------------------------------------------------------------

        private void transaction() {
            short id = transaction;
            transaction = (short) (id == -30_000 ? -1 : id - 1);
            ctx.serverTransaction(nanos(), 0, id, false);
            down(() -> up(() -> in.clientTransaction(nanos(), 0, id, true)));
        }

        private void serverTick() {
            transaction();
            int written = nextId + serverCrystals.size();
            for (Runnable packet : toServer) {
                packet.run();
            }
            toServer.clear();
            if (written != nextId + serverCrystals.size()) {
                transaction(); // OutboundBridge: one more after a burst of entity packets
            }
        }

        private void serverPlace(int bx, int bz) {
            for (int[] c : serverCrystals.values()) {
                if (Math.abs(c[0] - bx) < 2 && Math.abs(c[1] - bz) < 2) {
                    return;
                }
            }
            for (int[] b : BASES) {
                if (b[0] == bx && b[1] == bz) {
                    int id = nextId++;
                    serverCrystals.put(id, b);
                    ctx.serverSpawnObject(nanos(), id, ConnectionEvents.OBJECT_ENDER_CRYSTAL, bx * 32 + 16, 64 * 32,
                            bz * 32 + 16, 0, 0, 0);
                    down(() -> crystals.put(id, b));
                }
            }
        }

        private void serverHit(int id) {
            if (serverCrystals.remove(id) != null) {
                ctx.serverDestroyEntities(nanos(), new int[]{id});
                down(() -> crystals.remove(id));
            }
        }

        // ---- client ------------------------------------------------------------------------------------------------

        private void send(Runnable packet) {
            up(packet);
        }

        private void syncSlot() {
            if (slot != sentSlot) {
                int s = sentSlot = slot;
                send(() -> in.clientHeldItemChange(nanos(), s));
            }
        }

        private void swing() {
            send(() -> in.clientSwing(nanos()));
        }

        private void dig(int action, int[] b) {
            boolean start = action == ConnectionEvents.DIG_START;
            int item = slot == SWORD ? 276 : 0;
            int block = 1;
            for (int[] base : BASES) {
                block = base[0] == b[0] && base[1] == b[1] ? 49 : block;
            }
            int id = block;
            send(() -> {
                in.clientDigging(nanos(), action);
                if (start) {
                    in.digTarget(nanos(), b[0], 63, b[1], id, item, 0);
                }
            });
        }

        private void clientTick() {
            tickYaw = Protocols.picksWithHeadYaw(protocol) ? headYaw : yaw;
            if (rightClickDelay > 0) {
                rightClickDelay--;
            }
            pick();
            syncSlot(); // gameMode.tick()
            if (openFor >= 0) {
                missTime = 10_000;
                screen();
            } else {
                if (missTime > 0) {
                    missTime--;
                }
                keyBinds();
            }
            move();
            headYaw = yaw;
            hand();
        }

        /**
         * {@code GameRenderer.pick}: the nearest crystal or block on the look, a crystal only within 3 blocks. A
         * 1.21.11 client first picks with its item's {@code attack_range} (ViaVersion's 0.1F margin), along the yaw of
         * its previous tick.
         */
        private void pick() {
            hitCrystal = -1;
            hitBlock = null;
            attackable = true;
            if (protocol >= Protocols.V1_21_11) {
                aim(headYaw);
                double block = look.y < 0D ? -EYE / look.y : Double.POSITIVE_INFINITY;
                double best = Math.min(block, 3D);
                double nearest = Double.POSITIVE_INFINITY;
                for (Map.Entry<Integer, int[]> c : crystals.entrySet()) {
                    double at = enters(c.getValue(), 0D, best);
                    double[] point = point(at);
                    if (at == Double.POSITIVE_INFINITY && (at = enters(c.getValue(), 0.1F, best)) <= best) {
                        point = toCentre(c.getValue(), at);
                        at = Math.sqrt(sq(point[0] - x) + sq(point[1] - 64D - EYE) + sq(point[2] - z));
                    }
                    if (at < nearest) {
                        nearest = at;
                        hit(c, point);
                    }
                }
                if (hitCrystal >= 0) {
                    attackable = nearest <= 3.1F;
                    return;
                }
                if (block <= 3D) {
                    hitBlock(block);
                    return;
                }
            }
            aim(tickYaw);
            double block = look.y < 0D ? -EYE / look.y : Double.POSITIVE_INFINITY;
            double best = Math.min(block, 4.5D);
            for (Map.Entry<Integer, int[]> c : crystals.entrySet()) {
                double at = enters(c.getValue(), 0D, best);
                if (at < best) {
                    best = at;
                    hit(c, point(at));
                }
            }
            if (hitCrystal >= 0 && best > 3D) {
                hitCrystal = -1;
            } else if (hitCrystal < 0 && block <= 4.5D) {
                hitBlock(block);
            }
        }

        private double[] point(double at) {
            return new double[]{x + look.x * at, 64D + EYE + look.y * at, z + look.z * at};
        }

        private void hit(Map.Entry<Integer, int[]> crystal, double[] point) {
            hitCrystal = crystal.getKey();
            hitPoint[0] = point[0] - crystal.getValue()[0] - 0.5D;
            hitPoint[1] = point[1] - 64D;
            hitPoint[2] = point[2] - crystal.getValue()[1] - 0.5D;
        }

        private static double sq(double v) {
            return v * v;
        }

        private void aim(float yaw) {
            LookVector.variant(Protocols.lookFormula(protocol), 0, yaw, pitch, look);
        }

        private void hitBlock(double at) {
            hitX = x + look.x * at;
            hitZ = z + look.z * at;
            hitBlock = new int[]{(int) Math.floor(hitX), (int) Math.floor(hitZ)};
        }

        /** Where the look enters the box of the crystal on {@code base} (0 inside it), infinite beyond {@code max}. */
        private double enters(int[] base, double margin, double max) {
            double[] t = {0D, max};
            clip(x, look.x, base[0] - 0.5D - margin, base[0] + 1.5D + margin, t);
            clip(64D + EYE, look.y, 64D - margin, 66D + margin, t);
            clip(z, look.z, base[1] - 0.5D - margin, base[1] + 1.5D + margin, t);
            return t[0] < t[1] ? t[0] : Double.POSITIVE_INFINITY;
        }

        /** The point where the line from the look at {@code at} to the crystal's centre enters its box. */
        private double[] toCentre(int[] base, double at) {
            double[] from = point(at);
            double[] to = {base[0] + 0.5D - from[0], 65D - from[1], base[1] + 0.5D - from[2]};
            double[] t = {0D, 1D};
            clip(from[0], to[0], base[0] - 0.5D, base[0] + 1.5D, t);
            clip(from[1], to[1], 64D, 66D, t);
            clip(from[2], to[2], base[1] - 0.5D, base[1] + 1.5D, t);
            return new double[]{from[0] + to[0] * t[0], from[1] + to[1] * t[0], from[2] + to[2] * t[0]};
        }

        private static void clip(double from, double dir, double min, double max, double[] t) {
            if (Math.abs(dir) < 1.0E-9D) {
                if (from < min || from > max) {
                    t[0] = Double.POSITIVE_INFINITY;
                }
                return;
            }
            double a = (min - from) / dir;
            double b = (max - from) / dir;
            t[0] = Math.max(t[0], Math.min(a, b));
            t[1] = Math.min(t[1], Math.max(a, b));
        }

        private void keyBinds() {
            int left = 0;
            int right = 0;
            for (; nextLeft <= now; left++) {
                leftUp = nextLeft + 40D + r.nextDouble() * 60D;
                nextLeft += interval();
            }
            for (; nextRight <= now; right++) {
                rightUp = nextRight + 40D + r.nextDouble() * 60D;
                nextRight += interval();
            }
            boolean leftDown = leftUp > now;
            boolean rightDown = rightUp > now;
            if (!clicking) {
                left = right = 0;
                leftDown = rightDown = false;
            }
            int before = slot;
            if (r.nextInt(25) == 0) {
                slot = r.nextInt(4) == 0 ? SWORD : 1 + r.nextInt(SLOTS - 1);
            }
            if (slot == SWORD) {
                right = 0;
                rightDown = false;
            }
            if (before != slot && left + right > 0) {
                slotTicks++;
            }
            if (left > 0 && right > 0) {
                bothButtons++;
            }
            if (r.nextInt(600) == 0) {
                // The inventory key comes before the clicks: setScreen releases every key and drops their clicks.
                openFor = 5 + r.nextInt(20);
                stopDig();
                return;
            }
            for (; left > 0; left--) {
                startAttack();
            }
            for (; right > 0; right--) {
                startUse();
            }
            if (rightDown && rightClickDelay == 0) {
                startUse();
            }
            continueAttack(leftDown);
        }

        private void startAttack() {
            if (missTime > 0) {
                return;
            }
            if (hitCrystal >= 0 && !attackable) {
                swing(); // startAttack: farther than the item reaches
                return;
            } else if (hitCrystal >= 0) {
                int id = hitCrystal;
                syncSlot();
                hits++;
                if (optimizer) {
                    crystals.remove(id);
                }
                send(() -> {
                    in.clientAttack(nanos(), id);
                    toServer.add(() -> serverHit(id));
                });
            } else if (hitBlock != null) {
                startDig(hitBlock);
            } else {
                missTime = 10;
            }
            swing();
        }

        private void startDig(int[] b) {
            if (digging != null && same(digging, b) && diggingSlot == slot) {
                return;
            }
            if (digging != null) {
                dig(ConnectionEvents.DIG_ABORT, digging);
            }
            syncSlot();
            dig(ConnectionEvents.DIG_START, b);
            digging = b;
            diggingSlot = slot;
        }

        private static boolean same(int[] a, int[] b) {
            return a[0] == b[0] && a[1] == b[1];
        }

        private void stopDig() {
            if (digging != null) {
                dig(ConnectionEvents.DIG_ABORT, digging);
                digging = null;
            }
        }

        private void continueAttack(boolean down) {
            if (!down) {
                missTime = 0;
            }
            if (missTime > 0) {
                return;
            }
            if (down && hitBlock != null) {
                syncSlot();
                startDig(hitBlock);
                swing();
            } else {
                stopDig();
            }
        }

        private void startUse() {
            if (digging != null) {
                return;
            }
            rightClickDelay = 4;
            if (hitCrystal >= 0) {
                int id = hitCrystal;
                float px = (float) hitPoint[0];
                float py = (float) hitPoint[1];
                float pz = (float) hitPoint[2];
                interacts++;
                syncSlot();
                send(() -> in.clientInteractEntity(nanos(), id, true, px, py, pz));
                send(() -> in.clientInteractEntity(nanos(), id, false, 0F, 0F, 0F));
            } else if (hitBlock != null) {
                int[] b = hitBlock;
                int cx = (int) ((float) (hitX - b[0]) * 16.0F) & 0xFF;
                int cz = (int) ((float) (hitZ - b[1]) * 16.0F) & 0xFF;
                syncSlot();
                places++;
                send(() -> {
                    in.clientBlockPlace(nanos(), 1);
                    in.placeTarget(nanos(), b[0], 63, b[1], cx, 16, cz);
                    toServer.add(() -> serverPlace(b[0], b[1]));
                });
                if (canPlace(b)) {
                    swing();
                    return;
                }
                if (protocol >= Protocols.V1_16) {
                    return; // InteractionResult.FAIL
                }
            }
            syncSlot();
            if (protocol >= Protocols.V1_17) {
                double px = x;
                double pz = z;
                float ry = yaw;
                float rp = pitch;
                send(() -> in.clientUseRotation(nanos(), px, 64, pz, ry, rp, true));
            }
            send(() -> {
                in.traceItemUse(nanos(), ConnectionEvents.USE_NONE);
                in.clientBlockPlace(nanos(), ConnectionEvents.PLACE_FACE_USE_ITEM);
            });
        }

        private boolean canPlace(int[] b) {
            boolean obsidian = false;
            for (int[] base : BASES) {
                obsidian |= same(base, b);
            }
            for (int[] c : crystals.values()) {
                obsidian &= Math.abs(c[0] - b[0]) >= 2 || Math.abs(c[1] - b[1]) >= 2;
            }
            return obsidian;
        }

        private void screen() {
            openFor--;
            if (openFor >= 0 && r.nextInt(3) == 0) {
                windowClicks++;
                int s = 9 + r.nextInt(36);
                boolean shift = r.nextBoolean();
                double when = now + r.nextDouble() * 40D;
                at(when, () -> send(() -> in.clientWindowClick(nanos(), 0, s, 0, shift ? 1 : 0)));
            } else if (openFor < 0) {
                closing = true;
                at(now + 42D, () -> send(() -> in.clientCloseWindow(nanos(), 0)));
                nextLeft = Math.max(nextLeft, now + 200D);
                nextRight = Math.max(nextRight, now + 150D);
            }
        }

        private void move() {
            boolean open = openFor >= 0 || closing;
            closing = false;
            if (--strafeFor < 0) {
                strafe = r.nextInt(3) == 0 ? 0 : r.nextBoolean() ? 1 : -1;
                strafeFor = 3 + r.nextInt(12);
            }
            keys = open || strafe == 0 ? 0 : strafe > 0 ? InputKeys.LEFT : InputKeys.RIGHT;
            if (Protocols.playerInputPacketId(protocol) >= 0 && keys != sentKeys) {
                int k = sentKeys = keys;
                send(() -> in.clientInput(nanos(), k));
            }
            // LivingEntity.travel on plain ground, along the fixed line x = -2 z between two walls.
            if (keys != 0) {
                speed += strafe * 0.1D * 0.98D;
            }
            double to = Math.max(-0.4D, Math.min(0.4D, along + speed));
            speed = to == along + speed ? speed * 0.6F * 0.91F : 0D;
            speed = Math.abs(speed) < 0.003D ? 0D : speed;
            along = to;
            x = 0.5D + along * 0.8944D;
            z = 0.5D - along * 0.4472D;
            double dx = x - sentX;
            double dz = z - sentZ;
            sinceMoved++;
            boolean hasPos = dx * dx + dz * dz > Protocols.movementThresholdSquared(protocol) || sinceMoved >= 20;
            boolean hasLook = yaw != sentYaw || pitch != sentPitch;
            boolean keyed = Protocols.playerInputPacketId(protocol) >= 0;
            if (hasPos || hasLook) {
                double px = x;
                double pz = z;
                float py = yaw;
                float pp = pitch;
                send(() -> {
                    in.clientFlying(nanos(), hasPos, px, 64, pz, hasLook, py, pp, true);
                });
            }
            if (keyed) {
                boolean idle = !hasPos && !hasLook;
                send(() -> {
                    if (idle) {
                        in.clientFlying(nanos(), false, 0, 0, 0, false, 0F, 0F, true);
                    }
                    in.clientTickEnd(nanos());
                });
            }
            if (hasPos) {
                sentX = x;
                sentZ = z;
                sinceMoved = 0;
            }
            if (hasLook) {
                sentYaw = yaw;
                sentPitch = pitch;
            }
        }

        // ---- the hand ----------------------------------------------------------------------------------------------

        /** A finger slips now and then; a hand whose clicks never do is a clicker's (AutoClickerE and H). */
        private double interval() {
            double slip = r.nextInt(25) == 0 ? 1.4D + r.nextDouble() : 1D;
            return Math.max(45D, 1000D / cps * slip + spread * r.nextGaussian());
        }

        private void newAim() {
            aimX = BASES[base][0] + 0.5D + 0.25D * r.nextGaussian();
            aimZ = BASES[base][1] + 0.5D + 0.25D * r.nextGaussian();
        }

        /** The mouse between two ticks: a flick to another block over some ticks, a slow correction, or nothing. */
        private void hand() {
            if (--phase < 0) {
                clicking = !clicking;
                phase = clicking ? 60 + r.nextInt(200) : 10 + r.nextInt(60);
            }
            if (openFor >= 0) {
                return; // the mouse moves the cursor
            }
            if (++onBase > 12 && r.nextInt(30) == 0) {
                onBase = 0;
                base = r.nextInt(BASES.length);
                newAim();
            } else if (r.nextInt(15) == 0) {
                newAim();
            }
            double dx = aimX - x;
            double dz = aimZ - z;
            double wantYaw = -Math.toDegrees(Math.atan2(dx, dz));
            double wantPitch = Math.toDegrees(Math.atan2(EYE, Math.sqrt(dx * dx + dz * dz)));
            double turn = ((wantYaw - yaw) % 360D + 540D) % 360D - 180D;
            double tilt = wantPitch - pitch;
            double off = Math.abs(turn) + Math.abs(tilt);
            if (off < 6D && r.nextInt(4) != 0) {
                return; // on the block: the hand rests
            }
            double part = off < 6D ? 0.3D : 0.35D + 0.4D * r.nextDouble();
            double shake = 0.7D + 0.1D * off;
            double step = 0.15D * 0.6D * 0.6D * 0.6D * 8D / 2D;
            long countsX = Math.round((turn * part + shake * r.nextGaussian()) / step);
            long countsY = Math.round((tilt * part + shake * r.nextGaussian()) / step);
            yaw += (float) (countsX * step);
            pitch = Math.max(-90F, Math.min(90F, pitch + (float) (countsY * step)));
        }
    }

    private static final class Event implements Comparable<Event> {
        private final double time;
        private final long order;
        private final Runnable what;

        Event(double time, long order, Runnable what) {
            this.time = time;
            this.order = order;
            this.what = what;
        }

        @Override
        public int compareTo(Event o) {
            int c = Double.compare(time, o.time);
            return c != 0 ? c : Long.compare(order, o.order);
        }
    }
}
