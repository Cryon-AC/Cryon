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
        MODULE_INVENTORY
    }

    private static final int TOTEM_POP = 35;
    private static final int FIRST_MAIN = 9;
    private static final int MAIN = 27;

    private final Way way;
    private int self;
    private int phase;
    private double nextPress;
    private int from = FIRST_MAIN;
    private double camera;
    private volatile boolean ready = true;
    public volatile int pops;

    public TotemFighter(long seed, Way way) {
        super(seed);
        this.way = way;
    }

    /** It holds a totem again: the next hit may come. */
    public boolean ready() {
        return ready && phase == 0;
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
            phase = 1;
            nextPress = now + (way == Way.MODULE_KEYS ? TICK * between(0, 2)
                    : way == Way.MODULE_INVENTORY ? TICK * between(1, 6) : around(230.0D, 35.0D));
        }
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
        while (phase > 0 && nextPress <= now) {
            if (way == Way.KEYS || way == Way.MODULE_KEYS) {
                keys();
            } else {
                inventory();
            }
        }
    }

    private void keys() throws IOException {
        if (phase == 1) {
            slot = (slot + between(1, 2)) % 9; // the test has filled the last ones again when their turn comes
            if (way == Way.MODULE_KEYS) {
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

    private void refilled() throws IOException {
        swapHands();
        phase = 0;
        ready = true;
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
            ready = true;
        }
    }
}
