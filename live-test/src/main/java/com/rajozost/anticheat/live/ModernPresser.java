package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;

/**
 * Stands on a flat floor and presses what a hand presses: a bow, a shield in the other hand, a brush on the floor, the
 * hotbar, the jump key and shift. Or sends what a module makes up beside it.
 */
public final class ModernPresser implements ModernClient.Script {

    /** Who presses; also a player name in the live test. */
    public enum Way {
        HAND,
        /** Starts to dig three blocks in one tick. */
        NUKER,
        /** Lets go of an item it does not use, tick after tick. */
        RELEASER,
        /** Tells the slot it has again. */
        REPEATER,
        /** Jumps without the jump key; it pressed another one before, as everybody who plays. */
        HOPPER;

        public boolean legit() {
            return this == HAND;
        }
    }

    private static final int C_PLAYER_ACTION = 0x28;
    private static final int C_SET_CARRIED_ITEM = 0x34;
    private static final int C_SWING = 0x3C;
    private static final int C_USE_ITEM_ON = 0x3F;
    private static final int C_USE_ITEM = 0x40;
    private static final int DIG_START = 0;
    private static final int RELEASE_USE_ITEM = 5;
    private static final int UP = 1;
    /** Ticks of one round of {@link Way#HAND}. */
    private static final int ROUND = 200;
    /** {@code Player.getEyeHeight}, standing. */
    private static final double EYE = 1.62F;
    private static final float DOWN = 60.0F;
    private static final float AHEAD = 5.0F;

    private final Way way;
    private volatile boolean started;
    private volatile int ticks;
    private int sequence;
    private double x;
    private double z;
    private double floor = Double.NaN;
    private double y;
    private double speed;
    /** {@code LivingEntity.noJumpDelay}. */
    private int delay;
    private int keys;

    public ModernPresser(Way way) {
        this.way = way;
    }

    public void start() {
        started = true;
    }

    public int rounds() {
        return ticks / ROUND;
    }

    @Override
    public void packet(int id, Buf in) {
        // Nothing the server says changes what it presses.
    }

    @Override
    public void placed(double atX, double atY, double atZ) {
        x = atX;
        y = atY;
        z = atZ;
        floor = atY;
        speed = 0.0D;
    }

    @Override
    public void tick(int tick, Connection out) throws IOException {
        if (!started) {
            return;
        }
        int step = ticks++ % ROUND;
        switch (way) {
            case HAND:
                press(step, out);
                break;
            case NUKER:
                if (step % 10 == 0) {
                    for (int i = -1; i <= 1; i++) {
                        action(out, DIG_START, blockX() + i, blockY(), blockZ(), UP);
                        out.send(C_SWING, new Buf().writeVarInt(0));
                    }
                }
                break;
            case RELEASER:
                action(out, RELEASE_USE_ITEM, 0, 0, 0, 0);
                break;
            case REPEATER:
                hold(out, 0);
                break;
            default:
                break;
        }
    }

    /** The clicks and the hotbar of a round; {@link #heldKeys} has its keys. */
    private void press(int step, Connection out) throws IOException {
        switch (step) {
            case 0:
                hold(out, 0);
                break;
            case 5: // draws the bow
                use(out, 0);
                break;
            case 27:
            case 55:
            case 92:
                action(out, RELEASE_USE_ITEM, 0, 0, 0, 0);
                break;
            case 35:
                hold(out, 1);
                break;
            case 40: // nothing in the main hand and no block in sight: the shield alone
                use(out, 1);
                break;
            case 65:
                hold(out, 2);
                break;
            case 72: // the brush is in use from here, without a use-item packet
                useOn(out);
                break;
            case 160:
            case 161:
            case 163:
                hold(out, step - 157);
                break;
            default:
                break;
        }
    }

    @Override
    public ModernClient.Move move(int tick) {
        if (Double.isNaN(floor)) {
            return null;
        }
        boolean pressed = started && (way == Way.HAND ? ticks % ROUND >= 100 && ticks % ROUND < 135
                : way == Way.HOPPER && ticks % 20 == 0);
        boolean stands = y == floor;
        keys = 0;
        if (delay > 0) {
            delay--;
        }
        if (!pressed) {
            delay = 0;
        } else if (stands && delay == 0) {
            speed = (double) 0.42F;
            delay = 10;
        }
        if (way == Way.HAND) {
            keys = (pressed ? InputKeys.JUMP : 0)
                    | (ticks % ROUND >= 140 && ticks % ROUND < 150 ? InputKeys.SHIFT : 0);
        } else if (way == Way.HOPPER && ticks % ROUND > 0 && ticks % ROUND < 10) {
            keys = InputKeys.SHIFT;
        }
        y = Math.max(floor, y + speed);
        boolean lands = y == floor;
        speed = ((lands ? 0.0D : speed) - 0.08D) * (double) 0.98F;
        return new ModernClient.Move(x, y, z, lands, false);
    }

    @Override
    public int heldKeys() {
        return keys;
    }

    @Override
    public float yaw(int tick, float now) {
        return 0.0F;
    }

    /** At the floor while it brushes. */
    @Override
    public float pitch(int tick, float now) {
        return way == Way.NUKER || way == Way.HAND && ticks % ROUND >= 68 && ticks % ROUND < 96 ? DOWN : AHEAD;
    }

    private int blockX() {
        return (int) Math.floor(x);
    }

    private int blockY() {
        return (int) Math.floor(floor) - 1;
    }

    private int blockZ() {
        return (int) Math.floor(z + (EYE / Math.tan(Math.toRadians(DOWN))));
    }

    private void hold(Connection out, int slot) throws IOException {
        out.send(C_SET_CARRIED_ITEM, new Buf().writeShort(slot));
    }

    private void use(Connection out, int hand) throws IOException {
        out.send(C_USE_ITEM, new Buf().writeVarInt(hand).writeVarInt(++sequence).writeFloat(0.0F).writeFloat(AHEAD));
    }

    /** The top of the floor where the look ends. */
    private void useOn(Connection out) throws IOException {
        Vec3 look = LookVector.variant(Protocols.lookFormula(Connection.BOTS), 0, 0.0F, DOWN, new Vec3());
        double t = -EYE / look.y;
        double hitX = x + look.x * t;
        double hitZ = z + look.z * t;
        out.send(C_USE_ITEM_ON, new Buf().writeVarInt(0)
                .writePosition14((int) Math.floor(hitX), blockY(), (int) Math.floor(hitZ)).writeVarInt(UP)
                .writeFloat((float) (hitX - Math.floor(hitX))).writeFloat(1.0F)
                .writeFloat((float) (hitZ - Math.floor(hitZ))).writeBoolean(false).writeBoolean(false)
                .writeVarInt(++sequence));
    }

    private void action(Connection out, int action, int blockX, int blockY, int blockZ, int side) throws IOException {
        out.send(C_PLAYER_ACTION, new Buf().writeVarInt(action).writePosition14(blockX, blockY, blockZ).writeByte(side)
                .writeVarInt(action == DIG_START ? ++sequence : 0));
    }
}
