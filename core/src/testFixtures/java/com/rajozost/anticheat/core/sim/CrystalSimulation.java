package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * A 1.9-1.21.11 player in an end crystal fight: it places crystals on obsidian around it and breaks them, by hand or with
 * a crystal aura. The client is {@code Minecraft.runTick} (decompiled 1.12.2 and 1.21.11): every frame it handles the
 * packets and the mouse events that came since the last one, then runs the ticks that are due; a tick picks once, sends
 * the slot, handles the attack clicks, the use clicks and the held buttons, and ends with the movement packet. The
 * server handles what arrived at the start of its tick and writes what it changed at the end.
 *
 * <p>{@link Hand} covers the ways people break crystals, {@link Config#aura} replaces the clicks (and, if
 * {@link Config#rotate}, the aim) by a module's.
 */
public final class CrystalSimulation {

    /** How the hand times its left click. */
    public enum Hand {
        /** Right and left in turn, each at a rhythm the hand tunes: longer after a click that came too early. */
        RHYTHM,
        /** Right and left in turn, each at the delay it saw the last times: the hand follows the ping. */
        TRACK,
        /** Both buttons as fast as they go, each at its own pace. */
        SPAM,
        /** The use button held down, the left one clicked fast. */
        HOLD,
        /** Places, waits until it sees the crystal, hits it. */
        REACT,
        /**
         * The use button held down, the left one clicked to a beat ({@link Config#cps}) that never drifts, off by
         * {@link Config#spread}: a drummer's.
         */
        BEAT
    }

    /** What a module does instead of the hand. */
    public enum Aura {
        NONE,
        /** Hits crystals (a triggerbot for crystals); the hand places. */
        BREAK,
        /** Places and hits. */
        FULL
    }

    public static final class Config {
        public long seed;
        public int protocol = Protocols.V1_21_11;
        /** ViaVersion runs on a proxy: idle packets on its clock ({@link IdlePacketTask}). */
        public boolean proxy;
        public int ticks = 6000;
        public double fps = 144D;
        /** Relative spread of a frame's length. */
        public double frameSpread = 0.1D;
        /** Frames per second that take 40-160 ms longer. */
        public double hitches = 0.02D;
        /** One way, in ms; {@link #jitter}: mean of the exponential extra delay of a packet. */
        public double oneWay = 25D;
        public double jitter = 1.5D;
        /** Share of packets that are lost and come 200-400 ms late, with all after them. */
        public double loss = 0.0005D;
        /** The line is this much slower (ms, one way) for {@link #swingSeconds} at a time, as often as it is not. */
        public double swing;
        public double swingSeconds = 2D;
        /** Mean of the frame an explosion costs the client, in ms. */
        public double explosionFrame = 6D;
        /** Mean of the server's exponential tick time, in ms, and the share of ticks that take 60-200 ms. */
        public double serverWork = 8D;
        public double serverSpikes = 0.002D;
        public Hand hand = Hand.RHYTHM;
        public double cps = 9D;
        /** Standard deviation of a click's time, in ms. */
        public double spread = 14D;
        public Aura aura = Aura.NONE;
        /** The module's delay after it sees a crystal, in ticks, drawn anew for each. */
        public int hitDelayMin;
        public int hitDelayMax;
        /** The same for placing after the crystal is gone; -1: it places again in the tick of the hit. */
        public int placeDelayMin;
        public int placeDelayMax;
        /** The module's own pace: least ticks from one of its hits to the next, and from one of its places to the next. */
        public int hitEvery;
        public int placeEvery;
        /** Share of the ticks in which a hand on its block leaves the mouse still. */
        public double still = 0.2D;
        /** The module turns the view to its target (silently, for the packet); else the hand aims. */
        public boolean rotate = true;
        /** It turns by whole steps of the mouse at this many degrees each, as a hand does; 0: exactly to its target. */
        public double mouseStep;
        /** The module clicks the middle of the block's top, wherever its look meets it. */
        public boolean middle;
        /**
         * The module turns the player's own view instead, at most this many degrees per tick in whole mouse steps, and
         * clicks what the crosshair is on; 0: it does not ({@link #rotate} must be off).
         */
        public double aimSpeed;
        /** Crystals in the off hand, a sword in the main one: a use sends the main hand's click, then the off hand's. */
        public boolean offhand;
        /** The module sends the off hand's click alone. */
        public boolean offhandOnly;
        /** The module hits the entity id it expects, this many ticks after it placed; {@code -1}: once it sees it. */
        public int predict = -1;
        /** The module clicks its block again every tick until it sees the crystal, as clients without a memory do. */
        public boolean repeat;
        /** A module that turns to its target ({@link #rotate}) misses the middle by this much, degrees (one sigma). */
        public double aimError;
        /** A module that turns to its target keeps that look for so many ticks after its last click. */
        public int hold;
        /** The module clicks once the packet with its turn is sent, not before it. */
        public boolean late;
        /** A hand fitted to a real player aims, frame by frame ({@link HumanHand}); null: a simple one, tick by tick. */
        public HumanHand.Skill human;
        /** Chance per tick that the hand flicks to another block, mostly the one it came from. */
        public double flicks;
        /** Spread of the spots a hand, or a module with {@link #aimSpeed}, aims at, in blocks (one sigma). */
        public double aimSpread = 0.2D;
        /** ViaVersion serves the client: it gives the items an attack range and a 1.21.11 client picks with it first. */
        public boolean viaItems;
        /** {@link Hand#RHYTHM}: how much longer it waits after a hit that came too early, ms (1 ms less after others). */
        public double earlyStep = 4D;
        /** Share of its placements after which the module swings once more in the next tick. */
        public double decoy;
        /**
         * The client hides a crystal as soon as it has hit it (the crystal optimizer mods): the clicks after that meet
         * what is behind it, in the same tick too.
         */
        public boolean optimizer;
    }

    private static final double TICK = 50D;
    private static final double MS = 1_000_000D;
    private static final double EYE = 1.62F;
    /** The obsidian the crystals stand on, in the floor at y 63. */
    private static final int[][] BASES = {{3, 0}, {-3, 0}, {0, 3}, {1, -3}};
    private static final int SWORD = 0;
    private static final int SLOTS = 3;

    private final Config cfg;
    private final HumanHand human;
    private final int[] humanCounts = new int[2];
    private double lastFrame;
    private final int protocol;
    private final Random r;
    private final ConnectionEvents server;
    private final ConnectionEvents in;
    private final PriorityQueue<Event> events = new PriorityQueue<>();
    private long order;
    private double now;
    private double upFree;
    private boolean slow;
    private double swingAt;
    private double explosions;
    private double downFree;

    // Server.
    private final ArrayDeque<Runnable> toServer = new ArrayDeque<>();
    private final Map<Integer, int[]> serverCrystals = new LinkedHashMap<>();
    private final List<Runnable> changes = new ArrayList<>();
    private int nextId = 100;
    private short transaction = -1;

    // Client.
    private final ArrayDeque<Runnable> inbox = new ArrayDeque<>();
    private final Map<Integer, Crystal> crystals = new LinkedHashMap<>();
    private final Vec3 look = new Vec3();
    private long clientTick;
    private double tickDue;
    private double x = 0.5D;
    private double z = 0.5D;
    private double along;
    private double speed;
    private double sentX = 0.5D;
    private double sentZ = 0.5D;
    private float yaw = -90F;
    private float pitch = 28F;
    private float headYaw = -90F;
    private float sentYaw = -90F;
    private float sentPitch = 28F;
    private int sinceMoved = 20;
    private int slot = 1;
    private int sentSlot = -1;
    private int rightClickDelay;
    private int missTime;
    private int[] digging;
    private int diggingSlot;
    private int sentKeys;
    private int hitCrystal;
    private boolean attackable;
    private int[] hitBlock;
    private double hitX;
    private double hitY;
    private double hitZ;
    private int predictions;

    // The hand.
    private int leftClicks;
    private int rightClicks;
    private double nextLeft = 500D;
    private double beat = 500D;
    private double nextRight = 400D;
    private double leftUp;
    private double rightUp;
    /** Time from the right click to the left one, and back. */
    private double toLeft;
    private double toRight;
    private double placedAt;
    private double hitAt;
    private boolean fighting = true;
    private int phase = 60;
    private int base;
    private int onBase;
    private double aimX;
    private double aimZ;
    private int strafe;
    private int strafeFor;

    // The module.
    private final List<Runnable> held = new ArrayList<>();
    private boolean holding;
    private long facedAt = Long.MIN_VALUE / 2L;
    private float facedYaw;
    private float facedPitch;
    private long predictAt = Long.MAX_VALUE;
    private long decoyAt = Long.MAX_VALUE;
    private int lastSeenId = 99;
    private final long[] placeAt = new long[BASES.length];
    private long moduleHit = Long.MIN_VALUE / 2L;
    private long modulePlaced = Long.MIN_VALUE / 2L;

    /** Hits on crystals, clicks that placed one, left clicks before the crystal was there. */
    public int hits;
    public int places;
    public int early;
    /** Hits within two ticks of the one that first showed the crystal. */
    public int fast;

    private static final class Crystal {
        private final int[] base;
        private final long seen;
        private final int delay;
        private boolean hit;

        Crystal(int[] base, long seen, int delay) {
            this.base = base;
            this.seen = seen;
            this.delay = delay;
        }
    }

    public CrystalSimulation(Config cfg, ConnectionEvents sink) {
        this.cfg = cfg;
        this.protocol = cfg.protocol;
        this.r = new Random(cfg.seed * 7919L + 17L);
        this.server = sink;
        this.in = cfg.proxy && !keyed() ? IdlePacketTask.before(sink, cfg.seed) : sink;
        this.human = cfg.human == null ? null : new HumanHand(cfg.human, new Random(cfg.seed * 31L + 17L));
        this.toLeft = 2D * cfg.oneWay + 60D;
        this.toRight = toLeft;
    }

    private boolean keyed() {
        return Protocols.playerInputPacketId(protocol) >= 0;
    }

    private long nanos() {
        return (long) ((now + 1000D) * MS);
    }

    private void at(double time, Runnable what) {
        events.add(new Event(time, order++, what));
    }

    private double late() {
        double extra = -cfg.jitter * Math.log(1D - r.nextDouble());
        if (cfg.swing > 0D) {
            for (; now >= swingAt; swingAt += cfg.swingSeconds * 1000D * (0.5D + r.nextDouble())) {
                slow = !slow;
            }
            extra += slow ? cfg.swing : 0D;
        }
        return r.nextDouble() < cfg.loss ? extra + 200D + r.nextInt(200) : extra;
    }

    private void up(Runnable what) {
        upFree = Math.max(upFree + 0.001D, now + cfg.oneWay + late());
        at(upFree, what);
    }

    /** Runs in the client's next frame after it arrives. */
    private void down(Runnable what) {
        downFree = Math.max(downFree + 0.001D, now + cfg.oneWay + late());
        at(downFree, () -> inbox.add(what));
    }

    public void run() {
        server.serverVersion(nanos(), Protocols.V1_21_11);
        in.clientVersion(nanos(), protocol);
        if (keyed()) {
            in.clientTickEnd(nanos());
            in.clientInput(nanos(), InputKeys.STATE);
        }
        server.serverJoinGame(nanos(), 1);
        server.serverTeleport(nanos(), 1, x, 64, z, 0D, 0D, 0D, yaw, pitch, 0);
        in.clientTeleportConfirm(nanos() + 1, 1);
        in.clientFlying(nanos() + 1, true, x, 64, z, true, yaw, pitch, false);
        now = 1D;
        newAim();
        double end = cfg.ticks * TICK;
        tickDue = 2D + r.nextDouble() * TICK;
        at(2D + r.nextDouble() * TICK, this::serverTick);
        at(tickDue, this::frame);
        while (!events.isEmpty() && events.peek().time < end) {
            Event e = events.poll();
            now = Math.max(now, e.time);
            e.what.run();
        }
    }

    // ---- server ----------------------------------------------------------------------------------------------------

    private void transaction() {
        short id = transaction;
        transaction = (short) (id == -30_000 ? -1 : id - 1);
        server.serverTransaction(nanos(), 0, id, false);
        down(() -> up(() -> in.clientTransaction(nanos(), 0, id, true)));
    }

    private double serverDue = -1D;

    private void serverTick() {
        serverDue = serverDue < 0D ? now : serverDue;
        transaction();
        while (!toServer.isEmpty()) {
            toServer.poll().run();
        }
        double work = -cfg.serverWork * Math.log(1D - r.nextDouble());
        work = r.nextDouble() < cfg.serverSpikes ? 60D + r.nextInt(140) : Math.min(work, 45D);
        double done = now + work;
        at(done, () -> {
            if (!changes.isEmpty()) {
                for (Runnable change : changes) {
                    change.run();
                }
                changes.clear();
                transaction(); // OutboundBridge: one more after a burst of entity packets
            }
        });
        serverDue = Math.max(serverDue + TICK, done);
        at(serverDue, this::serverTick);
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
                changes.add(() -> {
                    server.serverEntitySpawn(nanos(), id, ConnectionEvents.SPAWN_END_CRYSTAL, bx + 0.5D, 64D, bz + 0.5D);
                    down(() -> {
                        lastSeenId = id;
                        crystals.put(id, new Crystal(b, clientTick + 1,
                                cfg.hitDelayMin + r.nextInt(cfg.hitDelayMax - cfg.hitDelayMin + 1)));
                        if (cfg.hand == Hand.TRACK) {
                            toLeft += 0.6D * (now - placedAt + 10D - toLeft);
                        }
                    });
                });
            }
        }
    }

    private void serverHit(int id) {
        if (serverCrystals.remove(id) != null) {
            changes.add(() -> {
                server.serverDestroyEntities(nanos(), new int[]{id});
                down(() -> {
                    Crystal c = crystals.remove(id);
                    if (c != null) {
                        explosions += -cfg.explosionFrame * Math.log(1D - r.nextDouble());
                        if (cfg.hand == Hand.TRACK) {
                            toRight += 0.6D * (now - hitAt + 10D - toRight);
                        }
                        placeAt[baseIndex(c.base)] = clientTick + 1 + placeDelay();
                    }
                });
            });
        }
    }

    private int placeDelay() {
        int min = Math.max(0, cfg.placeDelayMin);
        return min + r.nextInt(Math.max(min, cfg.placeDelayMax) - min + 1);
    }

    private static int baseIndex(int[] b) {
        for (int i = 0; i < BASES.length; i++) {
            if (BASES[i] == b) {
                return i;
            }
        }
        throw new IllegalStateException();
    }

    // ---- client ----------------------------------------------------------------------------------------------------

    private void frame() {
        double length = 1000D / cfg.fps * Math.max(0.2D, 1D + cfg.frameSpread * r.nextGaussian());
        if (r.nextDouble() < cfg.hitches * length / 1000D) {
            length += 40D + r.nextInt(120);
        }
        while (!inbox.isEmpty()) {
            inbox.poll().run();
        }
        mouse();
        aimHuman();
        for (int ticks = 0; tickDue <= now && ticks < 10; ticks++) {
            tickDue += TICK;
            tick();
        }
        tickDue = Math.max(tickDue, now - TICK);
        // Drawing what this frame changed.
        at(now + length + explosions, this::frame);
        explosions = 0D;
    }

    private void send(Runnable packet) {
        if (holding) {
            held.add(packet);
            return;
        }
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
        int block = obsidian(b) ? 49 : 1;
        int number = start ? ++predictions : 0;
        send(() -> {
            if (start) {
                predicted(number);
            }
            in.clientDigging(nanos(), action);
            if (start) {
                in.digTarget(nanos(), b[0], 63, b[1], block, item, 0);
            }
        });
    }

    private void tick() {
        clientTick++;
        float tickYaw = Protocols.picksWithHeadYaw(protocol) ? headYaw : yaw;
        if (rightClickDelay > 0) {
            rightClickDelay--;
        }
        pick(tickYaw);
        syncSlot();
        if (missTime > 0) {
            missTime--;
        }
        float handYaw = yaw;
        float handPitch = pitch;
        keyBinds();
        if (clientTick != facedAt && clientTick - facedAt <= cfg.hold) {
            yaw = facedYaw;
            pitch = facedPitch;
        }
        move();
        if (cfg.aura != Aura.NONE && cfg.rotate) {
            yaw = handYaw;
            pitch = handPitch;
        }
        headYaw = yaw;
        aimHand();
    }

    /** {@code GameRenderer.pick}, as {@code CrystalPvpTest} describes it. */
    private void pick(float tickYaw) {
        hitCrystal = -1;
        hitBlock = null;
        attackable = true;
        if (cfg.viaItems && Protocols.picksWithItemRange(protocol)) {
            aim(headYaw);
            double block = look.y < 0D ? -EYE / look.y : Double.POSITIVE_INFINITY;
            double best = Math.min(block, 3D);
            double nearest = Double.POSITIVE_INFINITY;
            for (Map.Entry<Integer, Crystal> c : crystals.entrySet()) {
                double at = enters(c.getValue().base, 0D, best);
                if (at == Double.POSITIVE_INFINITY && (at = enters(c.getValue().base, 0.1F, best)) <= best) {
                    at = toCentre(c.getValue().base, at);
                }
                if (at < nearest) {
                    nearest = at;
                    hitCrystal = c.getKey();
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
        for (Map.Entry<Integer, Crystal> c : crystals.entrySet()) {
            double at = enters(c.getValue().base, 0D, best);
            if (at < best) {
                best = at;
                hitCrystal = c.getKey();
            }
        }
        if (hitCrystal >= 0 && best > 3D) {
            hitCrystal = -1;
        } else if (hitCrystal < 0 && block <= 4.5D) {
            hitBlock(block);
        }
    }

    private void aim(float yaw) {
        LookVector.variant(Protocols.lookFormula(protocol), 0, yaw, pitch, look);
    }

    private void hitBlock(double at) {
        hitX = x + look.x * at;
        hitY = 64D + EYE + look.y * at;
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

    /** Distance of the point where the line from the look at {@code at} to the crystal's centre enters its box. */
    private double toCentre(int[] base, double at) {
        double[] from = {x + look.x * at, 64D + EYE + look.y * at, z + look.z * at};
        double[] to = {base[0] + 0.5D - from[0], 65D - from[1], base[1] + 0.5D - from[2]};
        double[] t = {0D, 1D};
        clip(from[0], to[0], base[0] - 0.5D, base[0] + 1.5D, t);
        clip(from[1], to[1], 64D, 66D, t);
        clip(from[2], to[2], base[1] - 0.5D, base[1] + 1.5D, t);
        double dx = from[0] + to[0] * t[0] - x;
        double dy = from[1] + to[1] * t[0] - 64D - EYE;
        double dz = from[2] + to[2] * t[0] - z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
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
        int left = leftClicks;
        int right = rightClicks;
        leftClicks = 0;
        rightClicks = 0;
        boolean leftDown = leftUp > now;
        boolean rightDown = rightUp > now;
        if (cfg.aura == Aura.NONE && r.nextInt(cfg.hand == Hand.SPAM ? 40 : 200) == 0) {
            slot = r.nextInt(4) == 0 ? SWORD : 1 + r.nextInt(SLOTS - 1);
        } else if (cfg.aura != Aura.NONE || slot == SWORD && r.nextInt(10) == 0) {
            slot = 1;
        }
        if (slot == SWORD) {
            right = 0;
            rightDown = false;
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
        if (cfg.aura != Aura.NONE && fighting) {
            holding = cfg.late;
            aura();
            holding = false;
        }
    }

    private void startAttack() {
        if (missTime > 0) {
            return;
        }
        if (hitCrystal >= 0 && !attackable) {
            swing();
            return;
        } else if (hitCrystal >= 0) {
            attack(hitCrystal);
        } else if (hitBlock != null) {
            early++;
            toLeft += cfg.hand == Hand.TRACK ? 0D : cfg.earlyStep; // too early: the hand waits a little longer the next times
            startDig(hitBlock);
        } else {
            early++;
            missTime = 10;
        }
        swing();
    }

    private void attack(int id) {
        syncSlot();
        hits++;
        hitAt = now;
        Crystal hit = crystals.get(id);
        fast += hit != null && clientTick - hit.seen <= 2L ? 1 : 0;
        toLeft -= cfg.hand == Hand.TRACK ? 0D : 1D;
        if (cfg.optimizer && crystals.remove(id) != null) {
            pick(yaw);
        }
        send(() -> {
            in.clientAttack(nanos(), id);
            toServer.add(() -> serverHit(id));
        });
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
        } else if (digging != null) {
            dig(ConnectionEvents.DIG_ABORT, digging);
            digging = null;
        }
    }

    private void startUse() {
        if (digging != null) {
            return;
        }
        rightClickDelay = 4;
        if (hitCrystal >= 0) {
            int id = hitCrystal;
            toRight += cfg.hand == Hand.TRACK ? 0D : 4D;
            syncSlot();
            send(() -> in.clientInteractEntity(nanos(), id, true, 0.1F, 1F, 0.1F));
            send(() -> in.clientInteractEntity(nanos(), id, false, 0F, 0F, 0F));
        } else if (hitBlock != null) {
            if (place(hitBlock)) {
                placedAt = now;
                toRight -= cfg.hand == Hand.TRACK ? 0D : 1D;
                swing();
                return;
            }
            if (protocol >= Protocols.V1_16) {
                return; // InteractionResult.FAIL
            }
        }
        syncSlot();
        if (protocol >= Protocols.V1_17 && protocol < Protocols.V1_21) { // 1.21+: in the use itself on this server
            double px = x;
            double pz = z;
            float ry = yaw;
            float rp = pitch;
            send(() -> in.clientUseRotation(nanos(), px, 64, pz, ry, rp, true));
        }
        int number = ++predictions;
        send(() -> {
            predicted(number);
            in.traceItemUse(nanos(), ConnectionEvents.USE_NONE);
            in.clientBlockPlace(nanos(), ConnectionEvents.PLACE_FACE_USE_ITEM);
        });
    }

    private void predicted(int number) {
        if (protocol >= Protocols.V1_19) {
            in.clientBlockSequence(nanos(), number);
        }
    }

    /**
     * The click on the top of a block, where the look last aimed met it; true if the client's own check lets it place a
     * crystal there.
     */
    private boolean place(int[] b) {
        float px = (float) (hitX - b[0]);
        float py = (float) (hitY - 63D);
        float pz = (float) (hitZ - b[1]);
        int cx = (int) (px * 16.0F) & 0xFF;
        int cz = (int) (pz * 16.0F) & 0xFF;
        int number = ++predictions;
        boolean main = !cfg.offhandOnly;
        boolean off = cfg.offhand || cfg.offhandOnly;
        predictions += main && off ? 1 : 0;
        syncSlot();
        places++;
        send(() -> {
            if (main) {
                predicted(number);
                if (protocol >= Protocols.V1_11) {
                    in.clientClickPoint(nanos(), false, b[0], 63, b[1], 1, px, py, pz);
                }
                in.clientBlockPlace(nanos(), 1);
                in.placeTarget(nanos(), b[0], 63, b[1], cx, 16, cz);
            }
            if (off) {
                predicted(main ? number + 1 : number);
                if (protocol >= Protocols.V1_11) {
                    in.clientClickPoint(nanos(), true, b[0], 63, b[1], 1, px, py, pz);
                }
                in.clientOffhand(nanos(), ConnectionEvents.OFFHAND_USE_ON, 426, ConnectionEvents.USE_NONE, b[0], 63,
                        b[1], 1);
            }
            toServer.add(() -> serverPlace(b[0], b[1]));
        });
        return obsidian(b) && free(b);
    }

    private static boolean obsidian(int[] b) {
        for (int[] base : BASES) {
            if (same(base, b)) {
                return true;
            }
        }
        return false;
    }

    private boolean free(int[] b) {
        for (Crystal c : crystals.values()) {
            if (Math.abs(c.base[0] - b[0]) < 2 && Math.abs(c.base[1] - b[1]) < 2) {
                return false;
            }
        }
        return true;
    }

    private void move() {
        if (--strafeFor < 0) {
            strafe = r.nextInt(3) == 0 ? 0 : r.nextBoolean() ? 1 : -1;
            strafeFor = 3 + r.nextInt(12);
        }
        int keys = strafe == 0 ? 0 : strafe > 0 ? InputKeys.LEFT : InputKeys.RIGHT;
        if (keyed() && keys != sentKeys) {
            sentKeys = keys;
            send(() -> in.clientInput(nanos(), keys));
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
        if (hasPos || hasLook) {
            double px = x;
            double pz = z;
            float py = yaw;
            float pp = pitch;
            send(() -> in.clientFlying(nanos(), hasPos, px, 64, pz, hasLook, py, pp, true));
        }
        held.forEach(this::up);
        held.clear();
        if (keyed()) {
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

    // ---- the module ------------------------------------------------------------------------------------------------

    /** One hit and one placement per tick, after the hand's clicks. */
    private void aura() {
        if (clientTick >= decoyAt) {
            decoyAt = Long.MAX_VALUE;
            swing();
        }
        if (clientTick >= predictAt) {
            predictAt = Long.MAX_VALUE;
            if (!crystals.containsKey(lastSeenId + 1)) {
                attack(lastSeenId + 1);
                swing();
            }
        }
        for (Iterator<Map.Entry<Integer, Crystal>> i = crystals.entrySet().iterator(); i.hasNext(); ) {
            Map.Entry<Integer, Crystal> e = i.next();
            Crystal c = e.getValue();
            if (c.hit || clientTick < c.seen + c.delay || clientTick < moduleHit + cfg.hitEvery || !cfg.rotate && hitCrystal != e.getKey()) {
                continue;
            }
            c.hit = true;
            moduleHit = clientTick;
            face(c.base, 65D);
            attack(e.getKey());
            swing();
            int b = baseIndex(c.base);
            placeAt[b] = Long.MAX_VALUE;
            if (cfg.aura == Aura.FULL && cfg.placeDelayMin < 0) {
                modulePlace(b);
                return;
            }
            break;
        }
        if (cfg.aura != Aura.FULL || digging != null) {
            return;
        }
        int b = cfg.rotate ? fullest() : base;
        if (!cfg.rotate && (hitBlock == null || !same(hitBlock, BASES[b]))) {
            return;
        }
        if (placeAt[b] <= clientTick && free(BASES[b]) && clientTick >= modulePlaced + cfg.placeEvery) {
            modulePlace(b);
            // Not there after a second: again.
            placeAt[b] = clientTick + (cfg.repeat ? 1 : 20);
        }
    }

    /** The base whose turn came first. */
    private int fullest() {
        int first = base;
        for (int i = 0; i < BASES.length; i++) {
            if (placeAt[i] < placeAt[first] && free(BASES[i])) {
                first = i;
            }
        }
        return first;
    }

    private void modulePlace(int b) {
        modulePlaced = clientTick;
        face(BASES[b], 64D);
        if (cfg.rotate) {
            // It sends the point its own look meets.
            aim(yaw);
            hitBlock(-EYE / look.y);
        }
        if (cfg.middle) {
            hitX = BASES[b][0] + 0.5D;
            hitY = 64D;
            hitZ = BASES[b][1] + 0.5D;
        }
        place(BASES[b]);
        swing();
        predictAt = cfg.predict < 0 ? Long.MAX_VALUE : clientTick + cfg.predict;
        decoyAt = cfg.decoy > 0D && r.nextDouble() < cfg.decoy ? clientTick + 1 : Long.MAX_VALUE;
    }

    private void face(int[] b, double y) {
        if (!cfg.rotate) {
            return;
        }
        double dx = b[0] + 0.5D - x;
        double dz = b[1] + 0.5D - z;
        float toYaw = (float) -Math.toDegrees(Math.atan2(dx, dz));
        float toPitch = (float) Math.toDegrees(Math.atan2(64D + EYE - y, Math.sqrt(dx * dx + dz * dz)));
        if (cfg.aimError > 0D) {
            toYaw += (float) (cfg.aimError * r.nextGaussian());
            toPitch += (float) (cfg.aimError * r.nextGaussian());
        }
        if (cfg.mouseStep > 0D) {
            yaw += (float) (Math.rint((toYaw - yaw) / cfg.mouseStep) * cfg.mouseStep);
            pitch += (float) (Math.rint((toPitch - pitch) / cfg.mouseStep) * cfg.mouseStep);
        } else {
            yaw = toYaw;
            pitch = toPitch;
        }
        facedAt = clientTick;
        facedYaw = yaw;
        facedPitch = pitch;
    }

    // ---- the hand --------------------------------------------------------------------------------------------------

    /** The mouse events since the last frame. */
    private void mouse() {
        boolean leftHand = fighting && cfg.aura == Aura.NONE;
        boolean rightHand = fighting && cfg.aura != Aura.FULL;
        if (cfg.hand == Hand.REACT && leftHand) {
            // Seen for the first time in the last frame: the hand answers.
            for (Crystal c : crystals.values()) {
                if (!c.hit) {
                    c.hit = true;
                    nextLeft = now + Math.max(130D, 190D + 2D * cfg.spread * r.nextGaussian());
                    nextRight = nextLeft + 1000D / cfg.cps + cfg.spread * r.nextGaussian();
                }
            }
        }
        while (nextRight <= now) {
            boolean held = cfg.hand == Hand.HOLD || cfg.hand == Hand.BEAT;
            rightUp = nextRight + (held ? 400D + r.nextInt(3000) : 40D + r.nextDouble() * 60D);
            if (alternates()) {
                if (cfg.hand != Hand.REACT) {
                    nextLeft = nextRight + Math.max(20D, toLeft + cfg.spread * r.nextGaussian());
                    nextRight = nextLeft + Math.max(20D, toRight + cfg.spread * r.nextGaussian());
                } else {
                    nextRight += 700D;
                }
            } else {
                nextRight = held ? rightUp + 60D + r.nextInt(400) : nextRight + interval();
            }
            if (rightHand) {
                rightClicks++;
            } else {
                rightUp = 0D;
            }
        }
        while (nextLeft <= now) {
            leftUp = nextLeft + 40D + r.nextDouble() * 50D;
            beat += 1000D / cfg.cps;
            nextLeft = alternates() ? Double.POSITIVE_INFINITY : cfg.hand == Hand.BEAT
                    ? Math.max(nextLeft + 45D, beat + cfg.spread * r.nextGaussian()) : nextLeft + interval();
            if (leftHand) {
                leftClicks++;
            } else {
                leftUp = 0D;
            }
        }
    }

    private boolean alternates() {
        return cfg.hand == Hand.RHYTHM || cfg.hand == Hand.TRACK || cfg.hand == Hand.REACT;
    }

    private double interval() {
        return Math.max(45D, 1000D / cfg.cps + cfg.spread * r.nextGaussian());
    }

    private int lastBase;

    private void newAim() {
        aimX = BASES[base][0] + 0.5D + cfg.aimSpread * r.nextGaussian();
        aimZ = BASES[base][1] + 0.5D + cfg.aimSpread * r.nextGaussian();
    }

    /** The mouse between two ticks: a flick to another block over some ticks, a slow correction, or nothing. */
    private void aimHand() {
        if (--phase < 0) {
            fighting = !fighting;
            phase = fighting ? 200 + r.nextInt(400) : 10 + r.nextInt(60);
        }
        if (++onBase > 40 && r.nextInt(60) == 0) {
            onBase = 0;
            base = r.nextInt(BASES.length);
            newAim();
        } else if (cfg.flicks > 0D && r.nextDouble() < cfg.flicks) {
            int back = lastBase;
            lastBase = base;
            base = r.nextInt(3) > 0 ? back : r.nextInt(BASES.length);
            newAim();
        } else if (r.nextInt(15) == 0) {
            newAim();
        }
        if (human != null) {
            return;
        }
        double dx = aimX - x;
        double dz = aimZ - z;
        double wantYaw = -Math.toDegrees(Math.atan2(dx, dz));
        double wantPitch = Math.toDegrees(Math.atan2(EYE, Math.sqrt(dx * dx + dz * dz)));
        double turn = ((wantYaw - yaw) % 360D + 540D) % 360D - 180D;
        double tilt = wantPitch - pitch;
        double off = Math.abs(turn) + Math.abs(tilt);
        if (cfg.aimSpeed > 0D) {
            double mouse = 0.15D * 0.6D * 0.6D * 0.6D * 8D / 2D;
            double share = Math.min(1D, cfg.aimSpeed * (0.6D + 0.4D * r.nextDouble()) / Math.max(1.0E-6D, off));
            yaw += (float) (Math.round(turn * share / mouse) * mouse);
            pitch = Math.max(-90F, Math.min(90F, pitch + (float) (Math.round(tilt * share / mouse) * mouse)));
            return;
        }
        if (off < 4D && r.nextDouble() < cfg.still) {
            return; // on the block: the hand rests
        }
        double part = off < 4D ? 0.3D : 0.35D + 0.4D * r.nextDouble();
        double shake = 0.7D + 0.1D * off;
        double step = 0.15D * 0.6D * 0.6D * 0.6D * 8D / 2D;
        long countsX = Math.round((turn * part + shake * r.nextGaussian()) / step);
        long countsY = Math.round((tilt * part + shake * r.nextGaussian()) / step);
        yaw += (float) (countsX * step);
        pitch = Math.max(-90F, Math.min(90F, pitch + (float) (countsY * step)));
    }

    /** One frame of the fitted hand. */
    private void aimHuman() {
        double dt = now - lastFrame;
        lastFrame = now;
        if (human == null || dt <= 0D) {
            return;
        }
        double dx = aimX - x;
        double dz = aimZ - z;
        double wantYaw = -Math.toDegrees(Math.atan2(dx, dz));
        wantYaw += 360D * Math.round((yaw - wantYaw) / 360D);
        double wantPitch = Math.toDegrees(Math.atan2(EYE, Math.sqrt(dx * dx + dz * dz)));
        double step = cfg.human.stepDeg();
        human.frame(now, dt, wantYaw, wantPitch, yaw, pitch, step, humanCounts);
        yaw += (float) (humanCounts[0] * step);
        pitch = Math.max(-90F, Math.min(90F, pitch - (float) (humanCounts[1] * step)));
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
