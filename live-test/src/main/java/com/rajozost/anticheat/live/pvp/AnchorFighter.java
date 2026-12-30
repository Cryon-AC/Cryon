package com.rajozost.anticheat.live.pvp;

import com.rajozost.anticheat.live.net.Buf;

import java.io.IOException;

/**
 * Places a respawn anchor on the floor, charges it with glowstone and sets it off, by hand (slot key and click in turn)
 * or as an anchor aura that turns to the block for each click alone, or by a hand whose glowstone a module clicks. Respawn
 * anchors, glowstone and a sword in the first three hotbar slots.
 */
public final class AnchorFighter extends PvpPlayer {

    private static final int STEPS = 3;
    private static final int HOLD = 4;
    private static final int[] AT = {3, 0};
    private static final int CHARGE = 1;
    private static final int GLOWSTONE = 367;

    private final boolean module;
    /** Of a hand: from one press to the next, ms. A module charges for it, waiting as a hand does. */
    private final double rhythm;
    private final boolean charges;
    /** The second slot has glowstone, as this client knows it. */
    private boolean real = true;
    private double chargeAt;
    private double helpAt;
    private final int delayMin;
    private final int delayMax;
    /** It clicks once its turn is out, and keeps looking there for {@link #HOLD} ticks, as many modules do. */
    private final boolean late;
    private boolean clickDue;
    private int held = HOLD;
    /** The anchor as the client sees it, or null. */
    private int[] anchor;
    /** Clicks made on it. */
    private int step;
    private double nextPress;
    private boolean pressed;
    private double camera;
    public volatile int exploded;

    /** A hand, alone or with a module that charges its anchors. */
    public AnchorFighter(long seed, double rhythm, boolean charges) {
        super(seed);
        module = false;
        this.rhythm = rhythm;
        this.charges = charges;
        delayMin = 0;
        delayMax = 0;
        late = false;
    }

    /** A module that waits so many ticks from one click to the next. */
    public AnchorFighter(long seed, int delayMin, int delayMax, boolean late) {
        super(seed);
        module = true;
        rhythm = 0.0D;
        charges = false;
        this.delayMin = delayMin;
        this.delayMax = delayMax;
        this.late = late;
    }

    @Override
    public void packet(int id, Buf in) {
        if (id == S_BLOCK_UPDATE && anchor != null && step == STEPS) {
            int[] at = new int[3];
            readPosition(in.readLong(), at);
            if (in.readVarInt() == 0 && at[0] == anchor[0] && at[1] == anchor[1] && at[2] == anchor[2]) {
                anchor = null;
                step = 0;
                exploded++;
                nextPress = now + (module ? TICK * between(delayMin, delayMax) : around(350.0D, 80.0D));
            }
        } else if (id != S_BLOCK_UPDATE) {
            int item = set(id, in, CHARGE);
            real = item < 0 ? real : item == GLOWSTONE;
        }
    }

    /** {@code BlockPos.of}: x and z in 26 bits, y in the last 12. */
    private static void readPosition(long packed, int[] at) {
        at[0] = (int) (packed >> 38);
        at[1] = (int) (packed << 52 >> 52);
        at[2] = (int) (packed << 26 >> 38);
    }

    @Override
    int[] standing() {
        return anchor;
    }

    @Override
    void mouse() {
        if (module) {
            camera += 0.02D + 0.05D * random.nextDouble();
            follow(x + 5.0D * Math.cos(camera), y + 1.0D, z + 5.0D * Math.sin(camera));
        } else {
            // The middle of the floor's block: through the side of the anchor on it, and far from the next block.
            follow(Math.floor(x) + AT[0] + 0.5D, y, Math.floor(z) + AT[1] + 0.55D);
        }
    }

    @Override
    void fight() throws IOException {
        if (module) {
            aura();
            return;
        }
        if (step == STEPS || !arrived()) {
            return;
        }
        if (charges && step == CHARGE) {
            charge();
            return;
        }
        // Slot key, click, slot key, click.
        while (nextPress <= now && step < STEPS && !(charges && step == CHARGE)) {
            if (pressed) {
                click();
            } else {
                slot = step;
            }
            pressed = !pressed;
            nextPress = Math.max(now - TICK, nextPress) + around(rhythm, rhythm / 5.0D);
        }
    }

    /** The module, some ticks after the anchor is there; its player, once nothing happens. */
    private void charge() throws IOException {
        if (chargeAt == 0.0D) {
            chargeAt = now + TICK * between(1, 4);
            helpAt = now + around(750.0D, 100.0D);
        }
        if (now < (real ? chargeAt : helpAt)) {
            return;
        }
        if (slot != CHARGE) {
            slot = CHARGE; // the click follows a tick later
            return;
        }
        click();
        if (step > CHARGE) {
            chargeAt = 0.0D;
            pressed = false;
            nextPress = now + around(rhythm, rhythm / 5.0D);
        }
    }

    private void aura() throws IOException {
        if (step < STEPS && now >= nextPress) {
            // To the exact middle of the block, or a degree past it.
            silently(Math.floor(x) + AT[0] + 0.5D, y + (anchor == null ? 0.0D : 0.5D), Math.floor(z) + AT[1] + 0.5D,
                    late ? 0.0D : 1.0D);
            held = 0;
            slot = step;
            nextPress = now + TICK * between(delayMin, delayMax);
            clickDue = late;
            if (!late) {
                click();
            }
        } else if (late && held < HOLD) {
            held++;
            silentlyAgain();
        }
    }

    @Override
    public void afterMovement() throws IOException {
        if (clickDue) {
            clickDue = false;
            click();
        }
    }

    private void click() throws IOException {
        if (!onBlock || (step > 0) != (anchor != null && blockY == anchor[1])) {
            return;
        }
        useOn();
        if (step == 0) {
            anchor = new int[] {blockX, blockY + 1, blockZ};
        }
        step++;
        pick(); // the next frame's
    }
}
