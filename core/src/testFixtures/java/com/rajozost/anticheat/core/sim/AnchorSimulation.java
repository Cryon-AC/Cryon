package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * A 1.16-1.21.11 player on a modern server who fights with respawn anchors: slot key, place, slot key, charge with
 * glowstone, slot key, set off, by hand or with an anchor aura. The client runs in frames ({@code Minecraft.runTick}):
 * the keys and clicks since the last frame wait for the next tick, which reads the slot keys first and then the clicks,
 * all with the slot of the last key. Placing and charging are predicted by the client; the block is back to air when
 * the server's explosion arrives.
 */
public final class AnchorSimulation {

    public static final class Config {
        public long seed;
        public int protocol = Protocols.V1_21_11;
        public int ticks = 6000;
        public double fps = 144D;
        public double frameSpread = 0.1D;
        /** Frames per second that take 40-160 ms longer. */
        public double hitches = 0.05D;
        public double oneWay = 25D;
        public double jitter = 1.5D;
        /** Mean time between a hand's key and its click, and between its click and the next key, and their spread, ms. */
        public double gap = 60D;
        public double spread = 14D;
        /**
         * Both hands at once: the keys roll under a burst of clicks, each this long before its click, ms; {@link #gap}
         * is then from one click to the next. {@code -1}: key and click in turn.
         */
        public double lead = -1D;
        /** Pause between two anchors, ms: at least, and at random up to as much more; 0: 60-260. */
        public double pause;
        /** A module does the clicks: ticks from one to the next, drawn anew for each; {@code -1}: a hand. */
        public int delayMin = -1;
        public int delayMax = -1;
        /**
         * The module's own delays, least and most ticks: placed to charged, charged to set off, set off to the next one;
         * instead of {@link #delayMin} and {@link #delayMax} for all three.
         */
        public int[][] delays;
        /** The module goes back to this slot after each click, in the same tick; {@code -1}: it stays. */
        public int swapBack = -1;
        /** It shields itself with a block between charging and setting off (a click on another block). */
        public boolean safe;
        /** The hand clicks at this rate and the slot follows by itself in the tick after each use; 0: no such macro. */
        public double macroCps;
        public double macroSpread = 12D;
        /** Hotbar slots of the anchor, the glowstone and the item that sets it off. */
        public int[] layout = {0, 1, 2};
        /** The module takes the next item in the tick after its click and waits its delay with it in hand. */
        public boolean ready;
        /** The hand turns the wheel instead of pressing keys: this long after each click, ms; 0: keys. */
        public double wheel;
        /** ... and this long from one slot to the next. */
        public double notch = 12D;
        /** A hand fitted to a real player aims at the block, frame by frame ({@link HumanHand}); null: it is still. */
        public HumanHand.Skill human;
        /**
         * The module turns to the middle of the block for each click and hands the camera, which looks about, back after
         * it: past it by so many degrees (one sigma); {@code -1}: it does not turn.
         */
        public double turns = -1D;
        /** ... and keeps the look for so many ticks after its last click. */
        public int hold;
        /** The player steps back and forth: a position every tick, also from a client that leaves out idle ticks. */
        public boolean steps;
    }

    private static final double TICK = 50D;
    private static final double MS = 1_000_000D;
    private static final int[] ITEMS = {ConnectionEvents.ITEM_RESPAWN_ANCHOR, ConnectionEvents.ITEM_GLOWSTONE, 276};

    private final Config cfg;
    private final Random r;
    private final ConnectionEvents sink;
    private final PriorityQueue<Event> events = new PriorityQueue<>();
    private long order;
    private double now;
    private double upFree;
    private double downFree;
    private short transaction = -1;

    private final ArrayDeque<Runnable> inbox = new ArrayDeque<>();
    private double tickDue;
    private long tick;
    private float yaw = -90F;
    private float pitch = 35F;
    private float sentYaw = yaw;
    private float sentPitch = pitch;
    private HumanHand human;
    private final int[] counts = new int[2];
    private double lastFrame;
    /** The point the hand aims at. */
    private double aimX = 3.5D;
    private double aimY = 64.2D;
    private double aimZ = 0.5D;
    /** The module's last turn. */
    private long turnedAt = Long.MIN_VALUE / 2L;
    private float turnedYaw;
    private float turnedPitch;
    /** Ticks since the last packet with a position. */
    private int sinceMoved;
    /** The item in hand, an index of {@link #ITEMS}; {@link #between}: the wheel stands on another slot, else -1. */
    private int slot;
    private int between = -1;
    private int sentSlot = -1;
    /** The slot key pressed since the last tick, or -1; the use clicks since then. */
    private int key = -1;
    private int clicks;
    /** Slots left for the wheel to turn, and when the next one is due. */
    private int notches;
    private double notchAt;
    /** The anchor: 0 none, 1 placed, 2 charged, 3 set off and waiting for the server. */
    private int anchor;
    private int step;
    private boolean shielded;
    private double handAt = 500D;
    private long moduleAt = 20L;

    /** Anchors set off. */
    public int explosions;

    public AnchorSimulation(Config cfg, ConnectionEvents sink) {
        this.cfg = cfg;
        this.sink = sink;
        this.r = new Random(cfg.seed * 6151L + 5L);
        human = cfg.human == null ? null : new HumanHand(cfg.human, new Random(cfg.seed * 31L + 7L));
    }

    private boolean keyed() {
        return Protocols.playerInputPacketId(cfg.protocol) >= 0;
    }

    private long nanos() {
        return (long) ((now + 1000D) * MS);
    }

    private void at(double time, Runnable what) {
        events.add(new Event(time, order++, what));
    }

    private double late() {
        return cfg.oneWay - cfg.jitter * Math.log(1D - r.nextDouble());
    }

    private void up(Runnable what) {
        upFree = Math.max(upFree + 0.001D, now + late());
        at(upFree, what);
    }

    private void down(Runnable what) {
        downFree = Math.max(downFree + 0.001D, now + late());
        at(downFree, () -> inbox.add(what));
    }

    public void run() {
        sink.serverVersion(nanos(), Protocols.V1_21_11);
        sink.clientVersion(nanos(), cfg.protocol);
        if (keyed()) {
            sink.clientTickEnd(nanos());
            sink.clientInput(nanos(), InputKeys.STATE);
        }
        sink.serverJoinGame(nanos(), 1);
        sink.serverTeleport(nanos(), 1, 0.5D, 64D, 0.5D, 0D, 0D, 0D, yaw, pitch, 0);
        sink.clientTeleportConfirm(nanos() + 1, 1);
        sink.clientFlying(nanos() + 1, true, 0.5D, 64D, 0.5D, true, yaw, pitch, false);
        now = 1D;
        tickDue = 2D + r.nextDouble() * TICK;
        at(2D + r.nextDouble() * TICK, this::serverTick);
        at(tickDue, this::frame);
        double end = cfg.ticks * TICK;
        while (!events.isEmpty() && events.peek().time < end) {
            Event e = events.poll();
            now = Math.max(now, e.time);
            e.what.run();
        }
    }

    private void serverTick() {
        at(now + TICK, this::serverTick);
        short id = transaction;
        transaction = (short) (id == -30_000 ? -1 : id - 1);
        sink.serverTransaction(nanos(), 0, id, false);
        down(() -> up(() -> sink.clientTransaction(nanos(), 0, id, true)));
    }

    private void frame() {
        double length = 1000D / cfg.fps * Math.max(0.2D, 1D + cfg.frameSpread * r.nextGaussian());
        if (r.nextDouble() < cfg.hitches * length / 1000D) {
            length += 40D + r.nextInt(120);
        }
        at(now + length, this::frame);
        while (!inbox.isEmpty()) {
            inbox.poll().run();
        }
        if (human != null) {
            aim();
        }
        if (cfg.macroCps > 0D) {
            for (; handAt <= now; handAt += Math.max(30D, 1000D / cfg.macroCps + cfg.macroSpread * r.nextGaussian())) {
                clicks++;
            }
        } else if (cfg.delayMin < 0 && cfg.delays == null) {
            hand();
            for (; notches != 0 && notchAt <= now; notchAt += cfg.notch) {
                int at = between >= 0 ? between : cfg.layout[slot];
                between = Math.floorMod(at + Integer.signum(notches), 9);
                notches -= Integer.signum(notches);
                for (int i = 0; i < cfg.layout.length; i++) {
                    if (cfg.layout[i] == between && notches == 0) {
                        slot = i;
                        between = -1;
                        break;
                    }
                }
            }
        }
        for (int ticks = 0; tickDue <= now && ticks < 10; ticks++) {
            tickDue += TICK;
            tick();
        }
        tickDue = Math.max(tickDue, now - TICK);
    }

    /** One frame of the hand that aims. */
    private void aim() {
        double dt = now - lastFrame;
        lastFrame = now;
        if (r.nextDouble() < dt / 700D) {
            aimX = 3.5D + 0.25D * r.nextGaussian();
            aimY = 64.2D + 0.25D * r.nextGaussian();
            aimZ = 0.5D + 0.25D * r.nextGaussian();
        }
        double step = cfg.human.stepDeg();
        human.frame(now, dt, yawTo(aimX, aimZ), pitchTo(aimX, aimY, aimZ), yaw, pitch, step, counts);
        yaw += (float) (counts[0] * step);
        pitch = Math.max(-90F, Math.min(90F, pitch - (float) (counts[1] * step)));
    }

    private static double yawTo(double x, double z) {
        return Math.toDegrees(Math.atan2(z - 0.5D, x - 0.5D)) - 90D;
    }

    private static double pitchTo(double x, double y, double z) {
        return -Math.toDegrees(Math.atan2(y - 64D - (double) 1.62F, Math.hypot(x - 0.5D, z - 0.5D)));
    }

    /** Key and click in turn; the next anchor once the last one is gone and the hand has seen it. */
    private void hand() {
        while (handAt <= now) {
            if (step == 6) {
                if (anchor != 0) {
                    // Not charged, or not set off: once more with the last two keys.
                    if (anchor == 3) {
                        return;
                    }
                    step = anchor == 1 ? 2 : 4;
                } else {
                    step = 0;
                }
                handAt = now + (cfg.pause > 0D ? cfg.pause * (1D + r.nextDouble()) : 60D + r.nextInt(200));
                continue;
            }
            if (step % 2 == 1) {
                clicks++;
                if (cfg.wheel > 0D) {
                    turn((step / 2 + 1) % 3, handAt + Math.max(1D, cfg.wheel + cfg.spread * r.nextGaussian()));
                }
            } else if (cfg.wheel <= 0D) {
                key = step / 2;
            } else if (notches == 0) {
                turn(step / 2, handAt);
            }
            step++;
            double wait = cfg.lead < 0D ? cfg.gap : step % 2 == 0 ? cfg.gap - cfg.lead : cfg.lead;
            double spread = cfg.lead < 0D ? cfg.spread : step % 2 == 0 ? cfg.spread : cfg.spread / 3D;
            handAt += Math.max(cfg.lead < 0D ? 8D : 1D, wait + spread * r.nextGaussian());
        }
    }

    /** The wheel turns to an item, one slot at a time. */
    private void turn(int item, double when) {
        int by = Math.floorMod(cfg.layout[item] - (between >= 0 ? between : cfg.layout[slot]), 9);
        notches = by > 4 ? by - 9 : by;
        notchAt = when;
    }

    private void tick() {
        tick++;
        if (anchor < 3 && (cfg.macroCps > 0D || cfg.ready)) {
            slot = anchor; // from the start of a client tick, before the client looks at the slot
        }
        syncSlot();
        if (cfg.macroCps > 0D) {
            for (; clicks > 0; clicks--) {
                use();
            }
        } else if (cfg.delayMin < 0 && cfg.delays == null) {
            if (key >= 0) {
                slot = key;
                key = -1;
            }
            for (; clicks > 0; clicks--) {
                use();
            }
        } else {
            while (anchor < 3 && tick >= moduleAt) {
                if (cfg.safe && anchor == 2 && !shielded) {
                    shielded = true;
                    between = 8;
                    syncSlot();
                    up(() -> {
                        sink.traceUsedItem(nanos(), 1, 0);
                        sink.clientBlockPlace(nanos(), 1);
                        sink.placeTarget(nanos(), 2, 63, 0, 8, 16, 8);
                        sink.clientSwing(nanos());
                    });
                    moduleAt = tick + delay(1);
                    continue;
                }
                shielded = false;
                int clicked = anchor;
                slot = anchor;
                between = -1;
                use();
                moduleAt = tick + delay(clicked);
                if (cfg.swapBack >= 0) {
                    between = cfg.swapBack;
                    syncSlot();
                }
            }
        }
        // The mouse seldom rests; the player stands still.
        if (human == null) {
            yaw += (float) ((r.nextInt(5) - 2) * 0.0324D);
        }
        if (cfg.turns >= 0D) {
            yaw = (float) (Math.round((40D * Math.sin(tick / 30D)) / 0.15D) * 0.15D);
            pitch = 5F;
        }
        boolean turned = tick - turnedAt <= cfg.hold;
        float py = turned ? turnedYaw : yaw;
        float pp = turned ? turnedPitch : pitch;
        boolean hasPos = ++sinceMoved >= 20 || cfg.steps;
        double x = 0.5D + (cfg.steps ? 0.2D * Math.sin(tick / 3D) : 0D);
        boolean hasLook = py != sentYaw || pp != sentPitch;
        if (hasPos || hasLook || keyed()) {
            // 1.9-1.21.1 send nothing in an idle tick, 1.21.2+ only the tick's end (a status packet on this contract).
            up(() -> {
                sink.clientFlying(nanos(), hasPos, x, 64D, 0.5D, hasLook, py, pp, true);
                if (keyed()) {
                    sink.clientTickEnd(nanos());
                }
            });
        }
        sinceMoved = hasPos ? 0 : sinceMoved;
        sentYaw = py;
        sentPitch = pp;
    }

    private int delay(int step) {
        int min = cfg.delays == null ? cfg.delayMin : cfg.delays[step][0];
        int max = cfg.delays == null ? cfg.delayMax : cfg.delays[step][1];
        return min + r.nextInt(max - min + 1);
    }

    private void syncSlot() {
        int s = between >= 0 ? between : cfg.layout[slot];
        if (s != sentSlot) {
            sentSlot = s;
            up(() -> sink.clientHeldItemChange(nanos(), s));
        }
    }

    /** {@code startUseItem} with the crosshair on the floor block (3, 63, 0), or on the anchor above it. */
    private void use() {
        int item = between >= 0 ? 276 : ITEMS[slot];
        boolean onAnchor = anchor != 0;
        if (anchor == 0 && (slot == 2 || between >= 0) || anchor == 3) {
            return; // not a block
        }
        syncSlot();
        int y = onAnchor ? 64 : 63;
        int face = onAnchor ? 4 : 1;
        if (cfg.turns >= 0D) {
            turnedAt = tick;
            turnedYaw = (float) (yawTo(3.5D, 0.5D) + cfg.turns * r.nextGaussian());
            turnedPitch = (float) (pitchTo(3.5D, onAnchor ? 64.5D : 64D, 0.5D) + cfg.turns * r.nextGaussian());
        }
        up(() -> {
            sink.traceUsedItem(nanos(), item, 0);
            sink.clientBlockPlace(nanos(), face);
            sink.placeTarget(nanos(), 3, y, 0, face == 1 ? 8 : 0, face == 1 ? 16 : 8, 8);
            sink.clientSwing(nanos());
        });
        if (anchor == 0) {
            anchor = slot == 0 ? 1 : 0; // glowstone in the anchor's place, broken again at once
        } else if (slot == 1 && between < 0) {
            anchor = 2;
        } else if (anchor == 2) {
            anchor = 3;
            explosions++;
            // The server's tick after the click arrives.
            at(now + late() + r.nextDouble() * TICK, () -> down(() -> {
                anchor = 0;
                moduleAt = Math.max(moduleAt, tick + 1 + (cfg.delays == null ? 0 : delay(2)));
            }));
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
