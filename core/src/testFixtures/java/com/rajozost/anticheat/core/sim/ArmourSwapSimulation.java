package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.Random;

/**
 * A player on a modern server who changes between chestplate and elytra now and then, standing, running or in flight: by
 * hand from the hotbar or in the open inventory, or with a module that clicks in window 0 or uses the item from the hotbar.
 * The client ticks 20 times a second; clicks on a screen are sent between two ticks, when the mouse gets there.
 */
public final class ArmourSwapSimulation {

    /** What the player does meanwhile. */
    public enum Move {
        /** Nothing at all. */
        STILL,
        /** Stands and looks around. */
        STAND,
        RUN,
        /** Falls or glides, looking around; every elytra put on is opened at once. */
        GLIDE
    }

    public enum Way {
        /** Slot key, right click, slot key. */
        HAND_HOTBAR,
        /** Inventory key, number key on the armour slot (the item is in the hotbar), inventory key. */
        HAND_KEY,
        /** Inventory key, picks the item up, puts it on, puts the old one down, inventory key. */
        HAND_CLICKS,
        /** Three clicks at one moment, without a screen. */
        CLICKS,
        /** One swap click on the armour slot. */
        SWAP,
        /** Takes it into the hotbar first and back after: three swap clicks at one moment. */
        SWAPS,
        /** Three clicks, one a tick. */
        CLICKS_APART,
        /** Slot, use, slot in one tick. */
        HOTBAR,
        /** ... one a tick. */
        HOTBAR_APART,
        /** Three clicks at one moment, once the player has opened the inventory. */
        SCREEN_CLICKS,
        /** ... three swap clicks. */
        SCREEN_SWAPS
    }

    public static final class Config {
        public long seed;
        public int protocol = Protocols.V1_21_11;
        public int ticks = 12_000;
        public double oneWay = 25D;
        public double jitter = 1.5D;
        public Move move = Move.RUN;
        public Way way = Way.HAND_HOTBAR;
        /** Ticks from one change to the next. */
        public int pauseMin = 60;
        public int pauseMax = 300;
        /** The client looks at its mouse and keyboard once a frame. */
        public double fps = 144D;
        /** Frames per second that take 40-160 ms longer. */
        public double hitches = 0.05D;
        /** The module closes the window after its clicks. */
        public boolean closes;
        /** The module acts at the end of a tick, behind its packets; else at its start. */
        public boolean end = true;
        /** A hand: ms from one key to the next, a click's spread, and ms a bit of the mouse's way (Fitts). */
        public double tap = 90D;
        public double spread = 25D;
        public double perBit = 70D;
    }

    private static final double TICK = 50D;
    private static final double MS = 1_000_000D;
    private static final int CHEST = 6;
    private static final int MODE_PICKUP = 0;
    private static final int MODE_SWAP = 2;
    private static final int ELYTRA = 443;
    private static final double STEP = 0.13D;
    private static final double FRICTION = 0.546D;

    private final Config cfg;
    private final Random r;
    private final ConnectionEvents sink;
    private final SimEvents events = new SimEvents();
    private double now;
    private double upFree;
    private double downFree;
    private short transaction = -1;
    private final ArrayDeque<Runnable> inbox = new ArrayDeque<>();
    /** Keys pressed since the last tick: the slots of the sword and of the other piece, and the use key. */
    private boolean toWeapon;
    private boolean toPiece;
    private boolean uses;
    private int held;
    private long tick;
    private int untilSwap = 40;
    /** What the hand does, until the next frame sees it. */
    private final SimEvents mouse = new SimEvents();
    private double tickDue;
    private int apart;
    private boolean open;
    private float yaw = -90F;
    private float sentYaw = yaw;
    private float pitch;
    /** A hand on a mouse moves it up and down as well. Apart from {@link #r}, which decides all the rest. */
    private final Random upAndDown = new Random(5L);
    private double x = 0.5D;
    private double y = 200D;
    private double speed;
    private int sentKeys;
    private int sinceMoved;
    private boolean elytra;
    private boolean glides;

    /** Changes made. */
    public int swaps;

    public ArmourSwapSimulation(Config cfg, ConnectionEvents sink) {
        this.cfg = cfg;
        this.sink = sink;
        this.r = new Random(cfg.seed * 7927L + 17L);
    }

    private boolean keyed() {
        return Protocols.playerInputPacketId(cfg.protocol) >= 0;
    }

    private long nanos() {
        return (long) ((now + 1000D) * MS);
    }

    private double late() {
        return cfg.oneWay - cfg.jitter * Math.log(1D - r.nextDouble());
    }

    private void up(Runnable what) {
        upFree = Math.max(upFree + 0.001D, now + late());
        events.at(upFree, what);
    }

    public void run() {
        sink.serverVersion(nanos(), Protocols.V1_21_11);
        sink.clientVersion(nanos(), cfg.protocol);
        if (keyed()) {
            sink.clientTickEnd(nanos());
            sink.clientInput(nanos(), InputKeys.STATE);
        }
        sink.serverJoinGame(nanos(), 1);
        sink.serverTeleport(nanos(), 1, x, y, 0.5D, 0D, 0D, 0D, yaw, 0F, 0);
        sink.clientTeleportConfirm(nanos() + 1, 1);
        sink.clientFlying(nanos() + 1, true, x, y, 0.5D, true, yaw, 0F, false);
        now = 1D;
        events.at(2D + r.nextDouble() * TICK, this::serverTick);
        tickDue = 2D + r.nextDouble() * TICK;
        events.at(tickDue, this::frame);
        while (events.before(cfg.ticks * TICK)) {
            now = Math.max(now, events.time());
            events.next().run();
        }
    }

    private void serverTick() {
        events.at(now + TICK, this::serverTick);
        short id = transaction;
        transaction = (short) (id == -30_000 ? -1 : id - 1);
        sink.serverTransaction(nanos(), 0, id, false);
        downFree = Math.max(downFree + 0.001D, now + late());
        events.at(downFree, () -> inbox.add(() -> up(() -> sink.clientTransaction(nanos(), 0, id, true))));
    }

    // ---- the client ------------------------------------------------------------------------------------------------

    /** The mouse first, then the server's packets, then the ticks that are due. */
    private void frame() {
        while (mouse.before(now)) {
            mouse.next().run();
        }
        while (!inbox.isEmpty()) {
            inbox.poll().run();
        }
        for (; tickDue <= now; tickDue += TICK) {
            clientTick();
        }
        double length = 1000D / cfg.fps;
        if (r.nextDouble() < cfg.hitches * length / 1000D) {
            length += 40D + r.nextInt(120);
        }
        events.at(now + length, this::frame);
    }

    private void clientTick() {
        tick++;
        boolean hand = cfg.way.name().startsWith("HAND") || cfg.way.name().startsWith("SCREEN");
        boolean swap = --untilSwap <= 0 && !open;
        if (swap) {
            untilSwap = cfg.pauseMin + r.nextInt(cfg.pauseMax - cfg.pauseMin + 1);
            if (hand) {
                hand();
            } else if (cfg.way == Way.CLICKS_APART || cfg.way == Way.HOTBAR_APART) {
                apart = 3;
            }
        }
        boolean acts = !hand && (swap || apart > 0);
        if (acts && !cfg.end) {
            module();
        }
        keys();
        glide();
        moves();
        if (acts && cfg.end) {
            module();
        }
    }

    /** A tick reads the slot keys first, the first slot's before the second's, and then the use key. */
    private void keys() {
        if (toWeapon || toPiece) {
            slot(toPiece ? 1 : 0);
        }
        if (uses && held == 1) {
            use();
        }
        toWeapon = false;
        toPiece = false;
        uses = false;
    }

    private void moves() {
        boolean free = !open;
        if (free && cfg.move != Move.STILL && r.nextDouble() < 0.95D) {
            yaw += (float) ((1 + r.nextInt(40)) * 0.0324D * (r.nextBoolean() ? 1D : -1D));
            pitch += (float) ((upAndDown.nextInt(21) - 10) * 0.0324D);
        }
        int down = !free || cfg.move != Move.RUN && cfg.move != Move.GLIDE ? 0
                : InputKeys.FORWARD | (tick / 13 % 3 == 0 ? InputKeys.LEFT : 0);
        if (cfg.move == Move.GLIDE) {
            x += 0.9D;
            y -= tick % 200 < 100 ? 0.05D : -0.05D;
        } else {
            x += speed += down != 0 ? tick / 200 % 2 == 0 ? STEP : -STEP : 0D;
            speed = Math.abs(speed) < 0.003D ? 0D : speed * FRICTION;
        }
        boolean hasPos = ++sinceMoved >= 20 || cfg.move == Move.GLIDE || Math.abs(speed) > 0D;
        boolean hasLook = yaw != sentYaw;
        if (!hasPos && !hasLook && !keyed()) {
            return;
        }
        boolean newKeys = keyed() && down != sentKeys;
        sentKeys = down;
        sentYaw = yaw;
        sinceMoved = hasPos ? 0 : sinceMoved;
        double px = x;
        double py = y;
        float look = yaw;
        float lookDown = pitch;
        up(() -> {
            if (newKeys) {
                sink.clientInput(nanos(), down);
            }
            sink.clientFlying(nanos(), hasPos, px, py, 0.5D, hasLook, look, lookDown, cfg.move != Move.GLIDE);
            if (keyed()) {
                sink.clientTickEnd(nanos());
            }
        });
    }

    private void changed() {
        swaps++;
        elytra = !elytra;
        glides = elytra && cfg.move == Move.GLIDE;
    }

    /** The jump key opens it, which a screen lets go of. */
    private void glide() {
        if (glides && !open) {
            glides = false;
            up(() -> sink.clientEntityAction(nanos(), ConnectionEvents.ACTION_START_GLIDING));
        }
    }

    /** A click of the hand, which the client sees in the frame after it. */
    private void at(double time, Runnable what) {
        mouse.at(time, what);
    }

    // ---- a hand ----------------------------------------------------------------------------------------------------

    private double tap() {
        return Math.max(15D, cfg.tap + cfg.spread * r.nextGaussian());
    }

    private void hand() {
        double key = now + TICK * r.nextDouble();
        if (cfg.way == Way.HAND_HOTBAR) {
            // The way back a tick later: a slot key in the click's own tick would click with the sword.
            mouse.at(key, () -> toPiece = true);
            mouse.at(key += tap(), () -> uses = true);
            mouse.at(key + TICK + tap(), () -> toWeapon = true);
            return;
        }
        open = true;
        double first = Math.max(key + travels(150D), now + 2D * TICK);
        if (cfg.way == Way.SCREEN_CLICKS || cfg.way == Way.SCREEN_SWAPS) {
            at(first, this::module);
            at(first + 200D, this::close);
            return;
        }
        if (cfg.way == Way.HAND_KEY) {
            at(first, () -> {
                click(CHEST, 1, MODE_SWAP);
                changed();
            });
            at(first + tap(), this::close);
            return;
        }
        int from = 9 + r.nextInt(27);
        double on = first + travels(90D);
        double back = on + travels(90D);
        double shut = back + tap();
        at(first, () -> click(from, 0, MODE_PICKUP));
        at(on, () -> {
            click(CHEST, 0, MODE_PICKUP);
            changed();
        });
        at(back, () -> click(from, 0, MODE_PICKUP));
        at(shut, this::close);
    }

    /** The mouse to a slot so many pixels away, and its click there. */
    private double travels(double pixels) {
        return Math.max(80D, 60D + cfg.perBit * Math.log(pixels / 18D + 1D) / Math.log(2D) + cfg.spread * r.nextGaussian());
    }

    private void close() {
        open = false;
        up(() -> sink.clientCloseWindow(nanos(), 0));
    }

    // ---- packets ---------------------------------------------------------------------------------------------------

    private void click(int slot, int button, int mode) {
        up(() -> sink.clientWindowClick(nanos(), 0, slot, button, mode));
    }

    private void slot(int slot) {
        if (held == slot) {
            return;
        }
        held = slot;
        up(() -> {
            sink.traceUsedItem(nanos(), slot == 0 ? 276 : ELYTRA, 0);
            sink.clientHeldItemChange(nanos(), slot);
        });
    }

    private void use() {
        up(() -> {
            sink.traceUsedItem(nanos(), ELYTRA, 0);
            sink.clientBlockPlace(nanos(), ConnectionEvents.PLACE_FACE_USE_ITEM);
        });
        changed();
    }

    private void module() {
        int step = apart > 0 ? 3 - apart-- : 0;
        switch (cfg.way) {
            case CLICKS:
            case SCREEN_CLICKS:
                click(20, 0, MODE_PICKUP);
                click(CHEST, 0, MODE_PICKUP);
                click(20, 0, MODE_PICKUP);
                break;
            case SWAP:
                click(CHEST, 1, MODE_SWAP);
                break;
            case SWAPS:
            case SCREEN_SWAPS:
                click(20, 1, MODE_SWAP);
                click(CHEST, 1, MODE_SWAP);
                click(20, 1, MODE_SWAP);
                break;
            case CLICKS_APART:
                click(step == 1 ? CHEST : 20, 0, MODE_PICKUP);
                break;
            case HOTBAR:
                slot(1);
                use();
                slot(0);
                return;
            default:
                if (step == 1) {
                    use();
                } else {
                    slot(step == 0 ? 1 : 0);
                }
                return;
        }
        if (step == 0 && cfg.way == Way.CLICKS_APART || step == 1) {
            return;
        }
        changed();
        if (cfg.closes) {
            up(() -> sink.clientCloseWindow(nanos(), 0));
        }
    }
}
