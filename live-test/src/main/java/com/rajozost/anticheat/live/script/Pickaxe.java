package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;
import com.rajozost.anticheat.live.net.Buf;

/**
 * The attack key held on stone with a diamond pickaxe, as {@code PlayerControllerMP} digs: START on a new block, a
 * share of it each tick, FINISH once it is through, then five ticks before the next. A block the crosshair leaves is
 * aborted, with the face of the next one right before its START or with DOWN once the crosshair is on none. Works on the block of the tick's pick, so the scripts only turn.
 */
final class Pickaxe {

    static final int STONE = 1;
    private static final int C_DIGGING = 0x07;
    private static final int START = 0;
    private static final int ABORT = 1;
    private static final int FINISH = 2;
    /** Speed 8 over hardness 1.5, by 30, standing on the ground. */
    private static final float SHARE = 8.0F / 1.5F / 30.0F;
    private static final int REST = 5;

    private final int[] at = new int[4];
    private boolean digging;
    private float done;
    private int rest;
    /** Blocks dug through. */
    int broken;

    void tick(Bot b, boolean held) {
        int[] hit = b.hitBlock;
        if (!held || hit[0] == Integer.MIN_VALUE || b.world.state(hit[0], hit[1], hit[2]) >> 4 != STONE) {
            release(b, 0);
            return;
        }
        if (rest > 0) {
            rest--;
        } else if (digging && at[0] == hit[0] && at[1] == hit[1] && at[2] == hit[2]) {
            done += SHARE;
            if (done >= 1.0F) {
                send(b, FINISH, at[3]);
                b.world.set(at[0], at[1], at[2], 0);
                digging = false;
                broken++;
                rest = REST;
            }
        } else {
            release(b, hit[3]);
            System.arraycopy(hit, 0, at, 0, 4);
            digging = true;
            done = 0.0F;
            send(b, START, at[3]);
        }
        b.swing();
    }

    private void release(Bot b, int face) {
        if (digging) {
            send(b, ABORT, face);
            digging = false;
        }
    }

    private void send(Bot b, int action, int face) {
        b.send(C_DIGGING, new Buf().writeByte(action).writePosition(at[0], at[1], at[2]).writeByte(face));
    }
}
