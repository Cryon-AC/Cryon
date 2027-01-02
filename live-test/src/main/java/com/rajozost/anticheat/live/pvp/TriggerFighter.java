package com.rajozost.anticheat.live.pvp;

import com.rajozost.anticheat.live.net.Buf;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Follows another player that stands beside it with the mouse for a while, then looks about on the far side, and so on. A
 * hand clicks once its sword is charged, at the player or at nothing. A triggerbot clicks as soon as it is charged and
 * anybody is under the crosshair, and its player looks to the side and back while it charges. A sword in the first hotbar slot.
 */
public final class TriggerFighter extends PvpPlayer {

    private static final int S_ENTITY_POSITION_SYNC = 0x23;
    private static final int S_MOVE_ENTITY_POS = 0x33;
    private static final int S_MOVE_ENTITY_POS_ROT = 0x34;
    private static final int PLAYER = 155;
    private static final double NEAR = 10.0D;
    private static final double ENTITY_REACH = 3.0D;
    private static final int ROUND = 160;
    private static final int ON_IT = 60;
    /** The same for a triggerbot's player: gone until its sword is charged. */
    private static final int SHORT_ROUND = 20;
    private static final int SHORT_ON_IT = 8;
    /** How far to the side, in radians. */
    private static final double ASIDE = 0.6D;
    /** Ticks until a sword is charged. */
    private static final int CHARGED = 13;

    private final boolean module;
    /** The players the client has: where they stand. */
    private final Map<Integer, double[]> players = new HashMap<>();
    private int ticks;
    private double camera;
    private double nextClick;
    public volatile int hits;

    public TriggerFighter(long seed, boolean module) {
        super(seed);
        this.module = module;
    }

    @Override
    public void packet(int id, Buf in) {
        if (id == S_LOGIN) {
            players.clear();
        } else if (id == S_ADD_ENTITY) {
            int entity = in.readVarInt();
            in.readUuid();
            if (in.readVarInt() == PLAYER) {
                players.put(entity, new double[] {in.readDouble(), in.readDouble(), in.readDouble()});
            }
        } else if (id == S_ENTITY_POSITION_SYNC || id == S_MOVE_ENTITY_POS || id == S_MOVE_ENTITY_POS_ROT) {
            double[] at = players.get(in.readVarInt());
            for (int i = 0; at != null && i < 3; i++) {
                at[i] = id == S_ENTITY_POSITION_SYNC ? in.readDouble() : at[i] + in.readShort() / 4096.0D;
            }
        } else if (id == S_REMOVE_ENTITIES) {
            for (int n = in.readVarInt(); n > 0; n--) {
                players.remove(in.readVarInt());
            }
        }
    }

    private double[] rival() {
        for (double[] at : players.values()) {
            if (Math.hypot(at[0] - x, at[2] - z) < NEAR) {
                return at;
            }
        }
        return null;
    }

    private boolean onIt() {
        return module ? ticks % SHORT_ROUND < SHORT_ON_IT : ticks % ROUND < ON_IT;
    }

    @Override
    void mouse() {
        ticks++;
        double[] rival = rival();
        if (rival == null) {
            return;
        }
        if (onIt()) {
            follow(rival[0], rival[1] + 1.2D, rival[2]);
        } else {
            camera = Math.max(-1.0D, Math.min(1.0D, camera + 0.05D * random.nextGaussian()));
            double away = module ? Math.atan2(rival[2] - z, rival[0] - x) + ASIDE + 0.2D * camera
                    : Math.atan2(z - rival[2], x - rival[0]) + camera;
            follow(x + 5.0D * Math.cos(away), y + 1.4D, z + 5.0D * Math.sin(away));
        }
    }

    @Override
    void fight() throws IOException {
        if (now < nextClick) {
            return;
        }
        int target = target();
        if (target < 0 && module) {
            return;
        }
        if (target < 0) {
            swing();
        } else {
            attack(target);
            hits++;
        }
        nextClick = now + TICK * (module ? CHARGED : onIt() ? between(CHARGED, CHARGED + 8)
                : between(CHARGED + 8, CHARGED + 40));
    }

    /** The player the crosshair is on, or -1. */
    private int target() {
        int best = -1;
        double nearest = Math.min(blockDistance, ENTITY_REACH);
        for (Map.Entry<Integer, double[]> e : players.entrySet()) {
            double[] at = e.getValue();
            double d = enters(at[0] - 0.3D, at[1], at[2] - 0.3D, at[0] + 0.3D, at[1] + 1.8D, at[2] + 0.3D);
            if (d <= nearest) {
                nearest = d;
                best = e.getKey();
            }
        }
        return best;
    }
}
