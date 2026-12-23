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
    /** Ticks since the last packet with a position. */
    private int sinceMoved;
    private int slot;
    private int sentSlot = -1;
    /** The slot key pressed since the last tick, or -1; the use clicks since then. */
    private int key = -1;
    private int clicks;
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
        if (cfg.macroCps > 0D) {
            for (; handAt <= now; handAt += Math.max(30D, 1000D / cfg.macroCps + cfg.macroSpread * r.nextGaussian())) {
                clicks++;
            }
        } else if (cfg.delayMin < 0 && cfg.delays == null) {
            hand();
        }
        for (int ticks = 0; tickDue <= now && ticks < 10; ticks++) {
            tickDue += TICK;
            tick();
        }
        tickDue = Math.max(tickDue, now - TICK);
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
            if (step % 2 == 0) {
                key = step / 2;
            } else {
                clicks++;
            }
            step++;
            double wait = cfg.lead < 0D ? cfg.gap : step % 2 == 0 ? cfg.gap - cfg.lead : cfg.lead;
            double spread = cfg.lead < 0D ? cfg.spread : step % 2 == 0 ? cfg.spread : cfg.spread / 3D;
            handAt += Math.max(cfg.lead < 0D ? 8D : 1D, wait + spread * r.nextGaussian());
        }
    }

    private void tick() {
        tick++;
        syncSlot();
        if (cfg.macroCps > 0D) {
            slot = anchor < 3 ? anchor : 0;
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
                    slot = 3;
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
                use();
                moduleAt = tick + delay(clicked);
                if (cfg.swapBack >= 0) {
                    slot = cfg.swapBack;
                    syncSlot();
                }
            }
        }
        // The mouse seldom rests; the player stands still.
        yaw += (float) ((r.nextInt(5) - 2) * 0.0324D);
        boolean hasPos = ++sinceMoved >= 20;
        boolean hasLook = yaw != sentYaw;
        if (hasPos || hasLook || keyed()) {
            // 1.9-1.21.1 send nothing in an idle tick, 1.21.2+ only the tick's end (a status packet on this contract).
            float py = yaw;
            up(() -> {
                sink.clientFlying(nanos(), hasPos, 0.5D, 64D, 0.5D, hasLook, py, pitch, true);
                if (keyed()) {
                    sink.clientTickEnd(nanos());
                }
            });
        }
        sinceMoved = hasPos ? 0 : sinceMoved;
        sentYaw = yaw;
    }

    private int delay(int step) {
        int min = cfg.delays == null ? cfg.delayMin : cfg.delays[step][0];
        int max = cfg.delays == null ? cfg.delayMax : cfg.delays[step][1];
        return min + r.nextInt(max - min + 1);
    }

    private void syncSlot() {
        if (slot != sentSlot) {
            int s = sentSlot = slot;
            up(() -> sink.clientHeldItemChange(nanos(), s));
        }
    }

    /** {@code startUseItem} with the crosshair on the floor block (3, 63, 0), or on the anchor above it. */
    private void use() {
        int item = ITEMS[slot];
        boolean onAnchor = anchor != 0;
        if (anchor == 0 && slot != 0 || anchor == 3) {
            return; // glowstone is a block too, but this hand waits for its anchor
        }
        syncSlot();
        int y = onAnchor ? 64 : 63;
        int face = onAnchor ? 4 : 1;
        up(() -> {
            sink.traceUsedItem(nanos(), item, 0);
            sink.clientBlockPlace(nanos(), face);
            sink.placeTarget(nanos(), 3, y, 0, face == 1 ? 8 : 0, face == 1 ? 16 : 8, 8);
            sink.clientSwing(nanos());
        });
        if (anchor == 0) {
            anchor = 1;
        } else if (slot == 1) {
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
