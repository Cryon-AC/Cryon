package com.rajozost.anticheat.live.pvp;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.live.ModernClient;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;
import com.rajozost.anticheat.live.script.Aim;

import java.io.IOException;
import java.util.Arrays;
import java.util.Queue;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * A 1.21.11 player on one spot of a floor of full blocks who fights with what modern servers add: the tick of {@code
 * Minecraft.tick} (the mouse has turned the view, the pick looks along it, {@code gameMode.tick} sends the slot, then
 * the keys and clicks), its packets and its hand. A module turns the view for its click alone ({@link #silently}). The
 * subclasses say what they fight with.
 */
abstract class PvpPlayer implements ModernClient.Script {

    static final int DIG_START = 0;
    static final int DIG_ABORT = 1;
    static final int SWAP_HANDS = 6;
    static final int UP = 1;
    static final double EYE = 1.62F;
    static final double TICK = 50D;
    private static final double BLOCK_REACH = 4.5D;
    /** {@code MouseHandler.turnPlayer} at a sensitivity of 50 %. */
    private static final float DEGREES_PER_COUNT = 0.15F;

    static final int S_ADD_ENTITY = 0x01;
    static final int S_BLOCK_UPDATE = 0x08;
    static final int S_ENTITY_EVENT = 0x22;
    static final int S_LOGIN = 0x30;
    static final int S_REMOVE_ENTITIES = 0x4B;
    private static final int C_CONTAINER_CLICK = 0x11;
    private static final int C_CONTAINER_CLOSE = 0x12;
    private static final int C_INTERACT = 0x19;
    private static final int C_PLAYER_ACTION = 0x28;
    private static final int C_SET_CARRIED_ITEM = 0x34;
    private static final int C_SWING = 0x3C;
    private static final int C_USE_ITEM_ON = 0x3F;

    final Random random;
    private final Aim hand;
    private final Vec3 look = new Vec3();
    private Connection out;
    /** The client's own clock: a click between two ticks is handled by the second. */
    double now;
    double x;
    double y;
    double z;
    private boolean stands;
    private volatile boolean on;
    /** What the server sent since the last tick: the game handles it on the thread of its ticks. */
    private final Queue<Received> received = new ConcurrentLinkedQueue<>();
    float yaw;
    float pitch;
    /** The view a module gives back after its click, or NaN. */
    private float cameraYaw = Float.NaN;
    private float cameraPitch;
    int slot;
    private int sentSlot;
    private int sequence;

    // What the crosshair is on: a block with the point it meets, else nothing.
    boolean onBlock;
    int blockX;
    int blockY;
    int blockZ;
    int face;
    private final float[] cursor = new float[3];
    /** Along the look, to the block it is on, or infinite. */
    double blockDistance;

    PvpPlayer(long seed) {
        random = new Random(seed);
        hand = new Aim(random);
        hand.maxTurn = 25.0F;
        hand.tremor = 0.5D;
    }

    /** Fights from now on, or stands still. */
    public void on(boolean on) {
        this.on = on;
    }

    /** A packet the server sent, on the thread of the ticks. */
    abstract void handle(int id, Buf in);

    /** One tick of the fight, after the slot was sent and before the movement packet. */
    abstract void fight() throws IOException;

    /** Turns the view as the mouse did since the last tick. */
    abstract void mouse();

    @Override
    public final void packet(int id, Buf in) {
        if (id == S_ADD_ENTITY || id == S_BLOCK_UPDATE || id == S_ENTITY_EVENT || id == S_LOGIN
                || id == S_REMOVE_ENTITIES) {
            byte[] body = Arrays.copyOfRange(in.array(), in.readerIndex(), in.readerIndex() + in.readable());
            received.add(new Received(id, body));
        }
    }

    private static final class Received {
        private final int id;
        private final byte[] body;

        Received(int id, byte[] body) {
            this.id = id;
            this.body = body;
        }
    }

    @Override
    public final void tick(int tick, Connection connection) throws IOException {
        out = connection;
        now += TICK;
        for (Received r = received.poll(); r != null; r = received.poll()) {
            handle(r.id, Buf.wrap(r.body, 0, r.body.length));
        }
        if (!stands || !on) {
            return;
        }
        mouse();
        pick();
        syncSlot();
        fight();
    }

    @Override
    public float yaw(int tick) {
        return yaw;
    }

    @Override
    public float pitch(int tick) {
        float sent = pitch;
        if (cameraYaw == cameraYaw) {
            yaw = cameraYaw;
            pitch = cameraPitch;
            cameraYaw = Float.NaN;
        }
        return sent;
    }

    @Override
    public void placed(double toX, double toY, double toZ) {
        x = toX;
        y = toY;
        z = toZ;
        stands = true;
    }

    // ---- the view --------------------------------------------------------------------------------------------------

    /** The hand moves the mouse towards a point. */
    void follow(double toX, double toY, double toZ) {
        hand.toward(wrap(yawTo(toX, toZ) - yaw), pitchTo(toX, toY, toZ) - pitch);
        turn(hand.turnYaw, hand.turnPitch);
    }

    /** Whether the hand is as good as there. */
    boolean arrived() {
        return hand.error < 4.0F;
    }

    void turn(double byYaw, double byPitch) {
        yaw += Math.round(byYaw / DEGREES_PER_COUNT) * DEGREES_PER_COUNT;
        pitch = Math.max(-90.0F, Math.min(90.0F, pitch + Math.round(byPitch / DEGREES_PER_COUNT) * DEGREES_PER_COUNT));
    }

    /** A module's turn for this tick only: {@code off} degrees (one sigma) past the point; the camera stays. */
    void silently(double toX, double toY, double toZ, double off) {
        cameraYaw = yaw;
        cameraPitch = pitch;
        yaw += wrap(yawTo(toX, toZ) - yaw) + (float) (off * random.nextGaussian());
        pitch = pitchTo(toX, toY, toZ) + (float) (off * random.nextGaussian());
        pick();
    }

    private float yawTo(double toX, double toZ) {
        return (float) (Math.toDegrees(Math.atan2(toZ - z, toX - x)) - 90.0D);
    }

    private float pitchTo(double toX, double toY, double toZ) {
        return (float) -Math.toDegrees(Math.atan2(toY - y - EYE, Math.hypot(toX - x, toZ - z)));
    }

    static float wrap(float degrees) {
        return (float) Math.IEEEremainder(degrees, 360.0D);
    }

    // ---- the pick --------------------------------------------------------------------------------------------------

    /** {@code GameRenderer.pick} among the floor's blocks and {@link #standing}. */
    void pick() {
        LookVector.variant(Protocols.lookFormula(Connection.PROTOCOL_1_21_11), 0, yaw, pitch, look);
        blockDistance = Double.POSITIVE_INFINITY;
        onBlock = false;
        if (look.y < 0.0D) {
            blockDistance = -EYE / look.y;
            face = UP;
            meet(blockDistance);
            blockX = (int) Math.floor(hitX);
            blockY = (int) Math.floor(y) - 1;
            blockZ = (int) Math.floor(hitZ);
        }
        int[] block = standing();
        if (block != null) {
            double at = enters(block[0], block[1], block[2], block[0] + 1.0D, block[1] + 1.0D, block[2] + 1.0D);
            if (at < blockDistance) {
                blockDistance = at;
                blockX = block[0];
                blockY = block[1];
                blockZ = block[2];
                meet(at);
                face = side(hitX - blockX, hitY - blockY, hitZ - blockZ);
            }
        }
        onBlock = blockDistance <= BLOCK_REACH;
        cursor[0] = (float) (hitX - blockX);
        cursor[1] = face == UP ? 1.0F : (float) (hitY - blockY);
        cursor[2] = (float) (hitZ - blockZ);
    }

    private double hitX;
    private double hitY;
    private double hitZ;

    private void meet(double at) {
        hitX = x + look.x * at;
        hitY = y + EYE + look.y * at;
        hitZ = z + look.z * at;
    }

    /** {@code Direction} of the side a point of a full block lies on. */
    private static int side(double x, double y, double z) {
        double[] past = {y, 1.0D - y, z, 1.0D - z, x, 1.0D - x};
        int best = 0;
        for (int i = 1; i < past.length; i++) {
            best = past[i] < past[best] ? i : best;
        }
        return best;
    }

    /** A full block that stands on the floor, or null. */
    int[] standing() {
        return null;
    }

    /** How far along the look a box begins, or infinite. */
    double enters(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return look.length() * Intersections.rayEntryDistance(x, y + EYE, z, look.x, look.y, look.z,
                new Aabb().set(minX, minY, minZ, maxX, maxY, maxZ));
    }

    // ---- packets ---------------------------------------------------------------------------------------------------

    void syncSlot() throws IOException {
        if (slot != sentSlot) {
            sentSlot = slot;
            out.send(C_SET_CARRIED_ITEM, new Buf().writeShort(slot));
        }
    }

    void swing() throws IOException {
        out.send(C_SWING, new Buf().writeVarInt(0));
    }

    /** {@code useItemOn} with the main hand on what the crosshair is on. */
    void useOn() throws IOException {
        syncSlot();
        out.send(C_USE_ITEM_ON, new Buf().writeVarInt(0).writePosition14(blockX, blockY, blockZ).writeVarInt(face)
                .writeFloat(cursor[0]).writeFloat(cursor[1]).writeFloat(cursor[2]).writeBoolean(false)
                .writeBoolean(false).writeVarInt(++sequence));
        swing();
    }

    void attack(int entity) throws IOException {
        syncSlot();
        out.send(C_INTERACT, new Buf().writeVarInt(entity).writeVarInt(1).writeBoolean(false));
        swing();
    }

    void dig(int action, int atX, int atY, int atZ, int side) throws IOException {
        out.send(C_PLAYER_ACTION, new Buf().writeVarInt(action).writePosition14(atX, atY, atZ).writeByte(side)
                .writeVarInt(action == DIG_START ? ++sequence : 0));
    }

    /** The key alone does not send the slot of a slot key of the same tick. */
    void swapHands() throws IOException {
        dig(SWAP_HANDS, 0, 0, 0, 0);
    }

    /** The swap key on a slot of the own inventory; the server works out what changes. */
    void swapInInventory(int inventorySlot) throws IOException {
        out.send(C_CONTAINER_CLICK, new Buf().writeVarInt(0).writeVarInt(0).writeShort(inventorySlot).writeByte(40)
                .writeVarInt(2).writeVarInt(0).writeBoolean(false));
    }

    void closeInventory() throws IOException {
        out.send(C_CONTAINER_CLOSE, new Buf().writeVarInt(0));
    }

    double around(double mean, double spread) {
        return Math.max(20.0D, mean + spread * random.nextGaussian());
    }

    int between(int min, int max) {
        return min + random.nextInt(max - min + 1);
    }
}
