package com.rajozost.anticheat.live.pvp;

import com.rajozost.anticheat.live.net.Buf;

import java.io.IOException;

/** Takes a new totem of undying into its off hand after each pop. Totems in every slot of its inventory. */
public final class TotemFighter extends PvpPlayer {

    /** How it does it. */
    public enum Way {
        /** Slot key and swap key, once the hand saw the pop. */
        KEYS,
        /** Opens its inventory, moves the mouse to a totem and presses the swap key on it. */
        INVENTORY,
        /** A module: slot and swap in one tick, 0-2 ticks after the pop. */
        MODULE_KEYS,
        /** A module that opens the inventory itself, 1-6 ticks after the pop, and clicks a totem in the next tick. */
        MODULE_INVENTORY,
        /** A module that looks at the off hand's item and swaps 2-8 ticks after it found none: slower than many a hand. */
        MODULE_LOOKS,
        /**
         * A module that wakes at the pop and never looks at the off hand: it swaps 2-8 ticks later if it finds a totem in the
         * hotbar, by the item. If it finds none, its player does it by hand.
         */
        MODULE_POPS;

        /** It fights with a sword in the first slot, and has totems in the others only. */
        public final boolean sword = name().startsWith("MODULE_") && !name().equals("MODULE_INVENTORY");
    }

    /** Until the server has carried out a swap: a hit before that would kill. */
    private static final long ARRIVES_NANOS = 200_000_000L;
    /** {@link Way#MODULE_LOOKS}: a fight that leaves time to ask it. */
    private static final long SLOWLY_NANOS = 2_000_000_000L;
    private static final int TOTEM_POP = 35;
    private static final int S_SET_SLOT = 0x14;
    private static final int S_SET_PLAYER_INVENTORY = 0x6A;
    private static final int FIRST_HOTBAR_SLOT = 36;
    private static final int OFF_HAND_SLOT = 45;
    private static final int HOTBAR = 9;
    private static final int OFF_HAND = 40;
    private static final int TOTEM = 1303;
    private static final int FIRST_MAIN = 9;
    private static final int MAIN = 27;

    private final Way way;
    private int self;
    private int phase;
    private double nextPress;
    private int from = FIRST_MAIN;
    private int last;
    private double camera;
    private volatile boolean ready = true;
    private volatile long readySince = System.nanoTime();
    private boolean popped;
    /** {@link Way#MODULE_LOOKS}: the off hand holds a totem, as this client knows it. */
    private boolean holds = true;
    /** {@link Way#MODULE_POPS}: the hotbar's items are none, as this client knows them; the module found none. */
    private final boolean[] others = new boolean[HOTBAR];
    private boolean byHand;
    public volatile int pops;

    public TotemFighter(long seed, Way way) {
        super(seed);
        this.way = way;
    }

    /** It holds a totem again, and the server knows: the next hit may come. */
    public boolean ready() {
        return ready && phase == 0 && System.nanoTime() - readySince > (way == Way.MODULE_LOOKS ? SLOWLY_NANOS : ARRIVES_NANOS);
    }

    private void nowReady() {
        readySince = System.nanoTime();
        ready = true;
    }

    /** The server is about to hit it. */
    public void hit() {
        ready = false;
    }

    @Override
    public void packet(int id, Buf in) {
        if (id == S_LOGIN) {
            self = in.readInt();
        } else if (id == S_ENTITY_EVENT && in.readInt() == self && in.readByte() == TOTEM_POP) {
            pops++;
            popped = true;
            if (way != Way.MODULE_LOOKS) {
                phase = 1;
                nextPress = now + delay();
            }
        } else if (id == S_SET_SLOT || id == S_SET_PLAYER_INVENTORY) {
            int at = id == S_SET_SLOT ? ownSlot(in) : in.readVarInt();
            if (at == OFF_HAND) {
                holds = in.readVarInt() > 0 && in.readVarInt() == TOTEM;
            } else if (at >= 0 && at < HOTBAR) {
                others[at] = in.readVarInt() <= 0 || in.readVarInt() != TOTEM;
            }
        }
    }

    /** From the pop to the first key, ms. */
    private double delay() {
        switch (way) {
            case MODULE_KEYS:
                return TICK * between(0, 2);
            case MODULE_INVENTORY:
                return TICK * between(1, 6);
            case MODULE_POPS:
                return TICK * between(2, 8);
            default:
                return around(230.0D, 35.0D);
        }
    }

    /** The inventory's slot of one of the own window's; -1: another window's. */
    private static int ownSlot(Buf in) {
        int window = in.readVarInt();
        in.readVarInt();
        int slot = in.readShort();
        return window != 0 ? -1 : slot == OFF_HAND_SLOT ? OFF_HAND : slot < FIRST_HOTBAR_SLOT ? -1 : slot - FIRST_HOTBAR_SLOT;
    }

    @Override
    void mouse() {
        boolean screen = (way == Way.INVENTORY || way == Way.MODULE_INVENTORY) && phase > 1;
        if (!screen) {
            camera += 0.02D + 0.05D * random.nextDouble();
            follow(x + 5.0D * Math.cos(camera), y + 1.0D, z + 5.0D * Math.sin(camera));
        }
    }

    @Override
    void fight() throws IOException {
        if (way == Way.MODULE_LOOKS && popped && holds && phase == 0) {
            nowReady(); // the hit came before the sword was back, and took the main hand's
            popped = false;
        }
        if (way == Way.MODULE_LOOKS && !holds && phase == 0) {
            // Every tick: a pop and a swap in one tick of the server leave the slot as it was, and it says nothing.
            phase = 1;
            nextPress = now + TICK * between(2, 8);
        }
        while (phase > 0 && nextPress <= now) {
            if (way == Way.MODULE_LOOKS && holds) {
                phase = 0;
            } else if (way != Way.INVENTORY && way != Way.MODULE_INVENTORY) {
                keys();
            } else {
                inventory();
            }
        }
    }

    private void keys() throws IOException {
        if (phase == 1) {
            int found = way == Way.MODULE_POPS && !byHand ? found() : 0;
            if (found < 0) {
                byHand = true;
                nextPress += around(700.0D, 150.0D);
                return;
            }
            byHand = false;
            slot = !armed() ? (slot + between(1, 2)) % HOTBAR // the test has filled the last ones again when their turn comes
                    : found > 0 ? found : 1 + ++last % 8;
            if (way != Way.KEYS) {
                syncSlot(); // a module sends it itself
                refilled();
                return;
            }
            phase = 2;
            nextPress += around(60.0D, 18.0D);
            return;
        }
        refilled();
    }

    /** The first totem in the hotbar behind the sword, by the item; -1: none. */
    private int found() {
        for (int i = 1; i < HOTBAR; i++) {
            if (!others[i]) {
                return i;
            }
        }
        return -1;
    }

    private void refilled() throws IOException {
        swapHands();
        if (armed()) {
            slot = 0; // back to the sword in the next tick: a totem in the main hand would pop first
        }
        phase = 0;
        if (popped) { // one that was only a look-alike is no reason to hit
            nowReady();
        }
        popped = false;
    }

    /** A sword in the first slot. */
    private boolean armed() {
        return way.sword;
    }

    /** Open, swap, close. */
    private void inventory() throws IOException {
        boolean module = way == Way.MODULE_INVENTORY;
        if (phase == 1) {
            from = FIRST_MAIN + (from - FIRST_MAIN + between(1, 5)) % MAIN;
            nextPress += module ? TICK : around(260.0D, 40.0D);
            phase = 2;
        } else if (phase == 2) {
            swapInInventory(from);
            nextPress += module ? TICK : around(170.0D, 30.0D);
            phase = 3;
        } else {
            closeInventory();
            phase = 0;
            nowReady();
        }
    }
}
