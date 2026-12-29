package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.self.SelfWord;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * In which of its ticks a modern client certainly had its eyes in water ({@code Entity.updateFluidOnEyes}, at the start
 * of the tick), which slows its digs from the next one on: where it said it was, with the pose its moves tell or
 * in every pose it may have. The main thread tells each tick, the network thread asks.
 */
public final class EyesInWater {

    /** Ticks kept, more than the network thread ever asks back. A power of two. */
    private static final int KEPT = 256;
    /** One bit for each {@link Body#POSE}. */
    private static final int ANY_POSE = 0b1111;

    private final ClientState client;
    private final ModernFluid fluid = new ModernFluid();
    private final boolean[] slow = new boolean[KEPT];
    /** Ticks told. */
    private volatile long told;
    /** What the client sent last, and how far from it the client may be; none known yet: NaN. */
    private double x = Double.NaN;
    private double y;
    private double z;
    private double within;

    EyesInWater(ClientState client) {
        this.client = client;
    }

    /** Any thread: whether {@link #slow} knows the client's {@code tick}. */
    public boolean tells(long tick) {
        return tick < told;
    }

    /** Any thread: whether the client certainly digs slower for the water its eyes were in when {@code tick} began. */
    public boolean slow(long tick) {
        return tick >= 0L && tick < told && told - tick < KEPT && slow[(int) (tick & KEPT - 1)];
    }

    /** Main thread, before the client's {@code tick} is predicted. */
    public void tick(BlockStates w, ClientTick t, long tick) {
        boolean moved = t.unknown || t.reset || t.maybeAnswer;
        slow[(int) (tick & KEPT - 1)] = !moved && x == x && !mayHaveAquaAffinity(t) && wet(w, t, x, y, z)
                && (!t.back || wet(w, t, t.backX, t.backY, t.backZ));
        if (t.exact) {
            x = t.x;
            y = t.y;
            z = t.z;
            within = 0.0D;
        } else if (moved) {
            x = Double.NaN;
        } else {
            within = Protocols.movementThreshold(t.protocol);
        }
        told = tick + 1L;
    }

    /** From 1.21 on the server's {@code submerged_mining_speed} has it. */
    private static boolean mayHaveAquaAffinity(ClientTick t) {
        return t.protocol < Protocols.V1_21 && (t.own.aquaAffinity || t.own.unsure(Worn.AQUA_AFFINITY));
    }

    private boolean wet(BlockStates w, ClientTick t, double x, double y, double z) {
        int poses = SelfWord.poses(t.word) ? ANY_POSE : poses();
        for (int pose = Body.STANDING; pose <= Body.POSE; pose++) {
            if ((poses & 1 << pose) != 0 && !under(w, t.protocol, x, y + FluidTravel.eyeHeight(pose), z)) {
                return false;
            }
        }
        return true;
    }

    /** The poses the client may be in, one bit each. */
    private int poses() {
        int poses = 0;
        for (int i = 0; i <= client.altStartCount; i++) {
            int body = client.start(i).body;
            if (!client.known || (body & (Body.UNSURE | Body.POSE_EITHER | Body.SWIM_UNSEEN)) != 0) {
                return ANY_POSE;
            }
            poses |= 1 << (body & Body.POSE);
        }
        return poses;
    }

    private boolean under(BlockStates w, int protocol, double x, double eye, double z) {
        if (within == 0.0D) {
            return covers(w, protocol, x, eye, z);
        }
        for (int corner = 0; corner < 8; corner++) {
            if (!covers(w, protocol, x + ((corner & 1) == 0 ? -within : within),
                    eye + ((corner & 2) == 0 ? -within : within), z + ((corner & 4) == 0 ? -within : within))) {
                return false;
            }
        }
        return true;
    }

    private boolean covers(BlockStates w, int protocol, double x, double eye, double z) {
        return fluid.covers(w, protocol, x, eye, z) && !fluid.uncertain;
    }
}
