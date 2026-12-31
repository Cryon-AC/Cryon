package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;
import com.rajozost.anticheat.live.RemotePlayer;
import com.rajozost.anticheat.live.net.Buf;

/** Legit: draws a bow on the only other player for a second or so, walks about meanwhile, shoots, and draws again. */
public final class Archer implements Bot.Script {

    private static final int BOW = 261;
    private static final int C_PLACE = 0x08;

    private Aim aim;
    private int drawn;
    private int wait = 20;
    public volatile int shots;
    /** Whether the bow is being drawn; the bot's thread writes it. */
    public volatile boolean drawing;

    @Override
    public void start(Bot b) {
        aim = new Aim(b.random);
    }

    @Override
    public void tick(Bot b) {
        for (RemotePlayer t : b.players()) {
            if (Math.hypot(t.x - b.p.x, t.z - b.p.z) > 40.0D) {
                continue;
            }
            float[] at = b.rotationTo(t.x, t.y + 1.6D, t.z);
            aim.toward(b, at[0], at[1] - 2.0F);
        }
        b.strafe = b.ticks / 30 % 2 == 0 ? 1 : -1;
        int[] held = b.inventory[36 + b.heldSlot];
        if (held == null || held[0] != BOW) {
            return;
        }
        if (drawn > 0) {
            if (--drawn == 0) {
                b.useKey = false; // the client releases it in this tick
                drawing = false;
                shots++;
                wait = 5 + b.random.nextInt(10);
            }
        } else if (--wait <= 0) {
            b.send(C_PLACE, new Buf().writeLong(-1L).writeByte(255).writeItem(held[0], held[1], held[2]).writeByte(0)
                    .writeByte(0).writeByte(0));
            b.draw(held);
            drawing = true;
            drawn = 12 + b.random.nextInt(20);
        }
    }
}
