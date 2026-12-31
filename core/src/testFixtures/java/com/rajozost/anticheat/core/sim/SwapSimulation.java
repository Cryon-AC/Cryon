package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * A 1.9-26.4 player on a modern server who takes a weapon out for one hit and puts it away again (mace, breach swap,
 * stun slam), or an item for one right click ({@link Config#uses}), by hand or with a macro. The client runs in frames ({@code Minecraft.runTick}): the keys and clicks since
 * the last frame wait for the next tick, which sends the slot, reads the slot keys from the first slot to the last and
 * then the clicks; the wheel turns the slot at once ({@code MouseHandler.onScroll}), up to 1.12.2 in the tick before
 * the slot keys ({@link Protocols#wheelInTick}).
 */
public final class SwapSimulation {

    public static final class Config {
        public long seed;
        public int protocol = Protocols.V1_21_11;
        public int ticks = 12_000;
        public double fps = 144D;
        public double frameSpread = 0.1D;
        /** Frames per second that take 40-160 ms longer. */
        public double hitches = 0.05D;
        public double oneWay = 25D;
        public double jitter = 1.5D;
        /** Slots of the sword and the weapon; {@link #first}: of one that hits before the weapon (stun slam), or -1. */
        public int sword;
        public int weapon = 1;
        public int first = -1;
        /** When it plans its first attack, ms. */
        public double firstAttack = 500D;
        /** Time between two attacks with the weapon, ms: at least, and on average half as much more. */
        public double pause = 350D;
        /** The weapon is an item to use (a rocket, a wind charge, a pearl): its clicks are right clicks, and none misses. */
        public boolean uses;
        /** ... at the ground: each one asks the block first. */
        public boolean onBlocks;
        /** The weapon is a spear: its clicks are stabs, whatever they aim at, with a swing or (26.4) without. */
        public boolean spear;
        public boolean stabSwings = true;
        /** Share of attacks before which the sword hits once as well. */
        public double swordHits = 0.4D;
        /** From the weapon's key to its click and from the click to the sword's key, and their spreads, ms. */
        public double lead = 30D;
        public double leadSpread = 8D;
        public double back = 90D;
        public double backSpread = 10D;
        /** Turns the wheel to the weapon or back instead of pressing a key: ms from one slot to the next; 0: keys. */
        public double wheelTo;
        public double wheelBack;
        /** The weapon's slot is on the attack button too (1.21.9+): every click takes it. */
        public boolean onAttackButton;
        /** The sword's key is held down and repeats this often, ms; 0: pressed. */
        public double heldKey;
        /**
         * A macro: ticks from a hit to the next slot change the server sees, drawn anew each time (0: at the end of the
         * hit's own tick); {@code -1}: a hand.
         */
        public int macroMin = -1;
        public int macroMax = -1;
        /** The macro runs when a tick has just ended, not within one: a key of its own starts it. */
        public boolean afterTick;
        /** Share of clicks that miss. */
        public double misses = 0.15D;
        /** Stands still: up to 1.21.1 it sends nothing in a tick without a turn. Else it strafes, a position every tick. */
        public boolean still;
        /** The server's plugin sets the sword's slot after every hit with the weapon. */
        public boolean serverSlot;
        /**
         * MaceKill: a fall made up right before each hit with the weapon, as so many status packets (the server allows a
         * longer move for each), a position {@link #FALL} up and the old one again; {@code -1}: none.
         */
        public int fakeFall = -1;
        /** The module ends a tick after each packet of the made-up fall, as if it had been one (1.21.2+). */
        public boolean fakeTickEnds;
    }

    private static final double FALL = 22D;

    private static final double TICK = 50D;
    private static final double MS = 1_000_000D;
    private static final int TARGET = 7;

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
    /** What the hand does, by time: taken in by the frame after it. */
    private final PriorityQueue<Event> hand = new PriorityQueue<>();
    private double tickDue;
    private long tick;
    private float yaw = -90F;
    private float sentYaw = yaw;
    private int sinceMoved;
    private int slot;
    private int sentSlot = -1;
    private final int[] keys = new int[9];
    private int clicks;
    /** Right clicks since the last tick ({@link Config#uses}). */
    private int useClicks;
    private long hitTick;
    /** Slots the wheel turned since the last tick (up to 1.12.2). */
    private int turned;
    /** The macro waits for the next click that hits; the tick of its next step, or -1, and how many are left. */
    private boolean macroHit;
    private long macroAt = -1L;
    private int macroSteps;

    /** Hits with the weapon. */
    public int weaponHits;

    public SwapSimulation(Config cfg, ConnectionEvents sink) {
        this.cfg = cfg;
        this.sink = sink;
        this.r = new Random(cfg.seed * 6997L + 11L);
        this.slot = cfg.sword;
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

    private void hand(double time, Runnable what) {
        hand.add(new Event(time, order++, what));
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
        sink.serverTeleport(nanos(), 1, 0.5D, 64D, 0.5D, 0D, 0D, 0D, yaw, 0F, 0);
        sink.clientTeleportConfirm(nanos() + 1, 1);
        sink.clientFlying(nanos() + 1, true, 0.5D, 64D, 0.5D, true, yaw, 0F, false);
        now = 1D;
        tickDue = 2D + r.nextDouble() * TICK;
        at(2D + r.nextDouble() * TICK, this::serverTick);
        at(tickDue, this::frame);
        hand(cfg.firstAttack, this::attack);
        if (cfg.heldKey > 0D) {
            hand(400D, this::keyRepeats);
        }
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
        while (!hand.isEmpty() && hand.peek().time <= now) {
            hand.poll().what.run();
        }
        for (int ticks = 0; tickDue <= now && ticks < 10; ticks++) {
            tickDue += TICK;
            tick();
        }
        tickDue = Math.max(tickDue, now - TICK);
    }

    // ---- hand ------------------------------------------------------------------------------------------------------

    /** Plans one attack: perhaps a hit with the sword, then the weapon out, its click, and the sword again. */
    private void attack() {
        double t = hand.isEmpty() ? now : Math.min(now, hand.peek().time);
        if (r.nextDouble() < cfg.swordHits && !cfg.onAttackButton) {
            hand(t, () -> clicks++);
            t += 180D + r.nextInt(200);
        }
        double click = t + 200D;
        int from = cfg.sword;
        if (cfg.macroMin < 0) {
            if (cfg.first >= 0) {
                take(from, cfg.first, click - off(cfg.lead, cfg.leadSpread), 0D);
                hand(click, () -> clicks++);
                from = cfg.first;
                click += off(cfg.back, cfg.backSpread) + off(cfg.lead, cfg.leadSpread);
            }
            if (!cfg.onAttackButton) {
                take(from, cfg.weapon, click - off(cfg.lead, cfg.leadSpread), cfg.wheelTo);
            }
            if (cfg.heldKey <= 0D) {
                take(cfg.weapon, cfg.sword, click + off(cfg.back, cfg.backSpread), cfg.wheelBack);
            }
            hand(click, this::press);
        } else {
            hand(click, () -> {
                if (!cfg.afterTick) {
                    press();
                }
                macroHit = true;
            });
        }
        hand(click + cfg.pause * (1D - 0.5D * Math.log(1D - r.nextDouble())), this::attack);
        if (cfg.macroMin < 0 && cfg.heldKey <= 0D) {
            // Still the weapon in hand: the hand sees it and presses again.
            hand(click + cfg.back + 60D + r.nextInt(150), () -> keys[cfg.sword] += slot == cfg.sword ? 0 : 1);
        }
    }

    /** The button the weapon is for. */
    private void press() {
        if (cfg.uses) {
            useClicks++;
        } else {
            clicks++;
        }
    }

    private double off(double mean, double spread) {
        return mean + spread * r.nextGaussian();
    }

    /** A slot's key, or the wheel, {@code notch} ms a slot. */
    private void take(int from, int to, double when, double notch) {
        if (notch <= 0D) {
            hand(when, () -> keys[to]++);
            return;
        }
        int by = Math.floorMod(to - from, 9);
        by = by > 4 ? by - 9 : by;
        for (int i = 0; i < Math.abs(by); i++) {
            int step = Integer.signum(by);
            hand(when + i * notch, () -> {
                if (Protocols.wheelInTick(cfg.protocol)) {
                    turned += step;
                } else {
                    slot = Math.floorMod(slot + step, 9);
                }
            });
        }
    }

    private void keyRepeats() {
        keys[cfg.sword]++;
        hand(now + cfg.heldKey, this::keyRepeats);
    }

    // ---- client ----------------------------------------------------------------------------------------------------

    private void tick() {
        tick++;
        if (tick == macroAt && !cfg.afterTick) {
            macroStep();
        }
        syncSlot();
        slot = Math.floorMod(slot + turned, 9);
        turned = 0;
        for (int i = 0; i < keys.length; i++) {
            boolean both = i == cfg.weapon && cfg.onAttackButton && (cfg.uses ? useClicks : clicks) > 0;
            if (keys[i] > 0 || both) {
                slot = i;
                keys[i] = 0;
            }
        }
        for (; clicks > 0; clicks--) {
            click(r.nextDouble() >= cfg.misses);
        }
        for (; useClicks > 0; useClicks--) {
            if (macroHit) {
                macroHit = false;
                macroSteps = 1;
                macroStep();
            } else {
                use();
            }
        }
        yaw += (float) ((r.nextInt(5) - 2) * 0.0324D);
        boolean hasPos = ++sinceMoved >= 20 || !cfg.still;
        boolean hasLook = yaw != sentYaw;
        if (hasPos || hasLook || keyed()) {
            float py = yaw;
            double z = z(tick);
            up(() -> {
                sink.clientFlying(nanos(), hasPos, 0.5D, 64D, z, hasLook, py, 0F, true);
                tickDone();
            });
        }
        sinceMoved = hasPos ? 0 : sinceMoved;
        sentYaw = yaw;
        if (cfg.afterTick) {
            afterTick();
        }
    }

    private void afterTick() {
        if (macroHit) {
            macroHit = false;
            macroSteps = cfg.first >= 0 && !cfg.uses ? 2 : 1;
            macroStep();
        } else if (tick == macroAt) {
            macroStep();
        }
    }

    private double z(long tick) {
        return cfg.still ? 0.5D : 0.5D + 0.2D * Math.abs(tick % 40L - 20L);
    }

    private void tickDone() {
        if (keyed()) {
            sink.clientTickDone(nanos());
        }
    }

    /** {@link Config#fakeFall}: all in one tick, between the slot and the attack. */
    private void fall() {
        double z = z(tick - 1L);
        for (int i = 0; i < cfg.fakeFall + 2; i++) {
            boolean hasPos = i >= cfg.fakeFall;
            double y = i == cfg.fakeFall ? 64D + FALL : 64D;
            up(() -> {
                sink.clientFlying(nanos(), hasPos, 0.5D, y, z, false, 0F, 0F, false);
                if (cfg.fakeTickEnds) {
                    tickDone();
                }
            });
        }
    }

    private void syncSlot() {
        int s = slot;
        if (s != sentSlot) {
            sentSlot = s;
            up(() -> sink.clientHeldItemChange(nanos(), s));
        }
    }

    /** The slot of the macro's next step: the weapon for its hit, or the sword again. */
    private void macroStep() {
        macroAt = -1L;
        if (macroSteps-- == 0) {
            slot = cfg.sword; // set at the end of the tick before
            return;
        }
        slot = macroSteps == 0 ? cfg.weapon : cfg.first;
        if (cfg.uses) {
            use();
        } else {
            click(true);
        }
        int delay = cfg.macroMin + r.nextInt(cfg.macroMax - cfg.macroMin + 1);
        if (delay == 0) {
            macroStep();
            syncSlot();
        } else {
            macroAt = tick + delay;
        }
    }

    /** {@code MultiPlayerGameMode.useItem}: the slot, and the use with its rotation. */
    private void use() {
        syncSlot();
        weaponHits += slot == cfg.weapon ? 1 : 0;
        float w = yaw;
        double z = z(tick - 1L);
        boolean block = cfg.onBlocks && hitTick != tick; // one crosshair pick a tick
        up(() -> {
            if (block) {
                sink.clientBlockPlace(nanos(), 1);
            }
            if (cfg.protocol >= Protocols.V1_17) {
                sink.clientUseRotation(nanos(), 0.5D, 64D, z, w, 0F, true);
            }
            sink.clientBlockPlace(nanos(), ConnectionEvents.PLACE_FACE_USE_ITEM);
        });
    }

    /** {@code startAttack}: only a hit syncs the slot, a miss just swings. */
    private void click(boolean hit) {
        if (macroHit && hit && !cfg.uses && !cfg.afterTick) {
            macroHit = false;
            macroSteps = cfg.first >= 0 ? 2 : 1;
            macroStep();
            return;
        }
        macroHit &= cfg.uses || cfg.afterTick;
        boolean stab = cfg.spear && slot == cfg.weapon;
        if (stab) {
            syncSlot();
        }
        if (hit) {
            hitTick = tick;
            syncSlot();
            weaponHits += slot == cfg.weapon ? 1 : 0;
            if (cfg.fakeFall >= 0 && slot == cfg.weapon) {
                fall();
            }
            if (cfg.serverSlot && slot == cfg.weapon) {
                at(now + late(), () -> {
                    sink.serverHeldItemChange(nanos(), cfg.sword);
                    down(() -> slot = cfg.sword);
                });
            }
        }
        up(() -> {
            if (stab) {
                sink.clientHiddenAttack(nanos(), ConnectionEvents.STAB);
            } else if (hit) {
                sink.clientAttack(nanos(), TARGET);
            }
            if (!stab || cfg.stabSwings) {
                sink.clientSwing(nanos());
            }
        });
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
