package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.live.net.Buf;

/** The fishing hook that holds a bot, and what the bot's own client does when it is reeled in ({@code FishingHook}). */
public final class Hooked {

    /** {@code ClientboundEntityEventPacket}. */
    static final int ENTITY_EVENT = 0x22;
    private static final int REELED_IN = 31;
    /** {@code FishingHook.DATA_HOOKED_ENTITY}, and the serializer of an int. */
    private static final int HOLDS = 8;
    private static final int INT = 1;

    private int hook = -1;
    private volatile double[] angler;
    private volatile int pulled;

    /** Where whoever holds the rod stands. */
    public void angler(double x, double y, double z) {
        angler = new double[] {x, y, z};
    }

    public int pulled() {
        return pulled;
    }

    /** The data of another entity, behind its id. */
    void data(int entity, Buf in, int self) {
        if (in.readUnsignedByte() != HOLDS || in.readVarInt() != INT) {
            return;
        }
        if (in.readVarInt() == self + 1) {
            hook = entity;
        } else if (hook == entity) {
            hook = -1;
        }
    }

    /** Whether the event is that of a rod, and pulls the bot. */
    boolean event(Buf in, PlayerPhysics p) {
        double[] to = angler;
        if (in.readInt() != hook || in.readByte() != REELED_IN || to == null) {
            return false;
        }
        // The hook is at the bot's chest since the bot's last tick.
        p.motionX += (to[0] - p.x) * 0.1D;
        p.motionY += (to[1] - p.y - 0.8D * PlayerPhysics.HEIGHT) * 0.1D;
        p.motionZ += (to[2] - p.z) * 0.1D;
        pulled++;
        return true;
    }
}
