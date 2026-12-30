package com.rajozost.anticheat.live.pvp;

import com.rajozost.anticheat.live.net.Buf;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Follows another player that stands beside it with the mouse for a while, then looks about on the far side, and so on. A
 * hand clicks once its sword is charged, at the player or at nothing; a triggerbot clicks as soon as it is charged and
 * anybody is under the crosshair, up to three ticks late. A sword in the first hotbar slot.
 */
public final class TriggerFighter extends PvpPlayer {

    private static final int S_ENTITY_POSITION_SYNC = 0x23;
    private static final int S_MOVE_ENTITY_POS = 0x33;
    private static final int S_MOVE_ENTITY_POS_ROT = 0x34;
    private static final int PLAYER = 155;
    private static final int INVISIBLE = 0x20;
    private static final double NEAR = 10.0D;
    private static final double ENTITY_REACH = 3.0D;
    private static final int ROUND = 160;
    private static final int ON_IT = 60;
    /** Ticks until a sword is charged. */
    private static final int CHARGED = 13;

    private final boolean module;
    /** The players the client has: where they stand. */
    private final Map<Integer, double[]> players = new HashMap<>();
    /** Those without a body, ever. */
    private final Set<Integer> unseen = new HashSet<>();
    private int ticks;
    private double camera;
    private double nextClick;
    public volatile int hits;
    /** Invisible players it was shown, clicked at, and has now. */
    public volatile int shown;
    public volatile int taken;
    public volatile int left;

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
            return;
        } else if (id == S_REMOVE_ENTITIES) {
            for (int n = in.readVarInt(); n > 0; n--) {
                players.remove(in.readVarInt());
            }
        } else if (id == S_SET_ENTITY_DATA) {
            int entity = in.readVarInt();
            if (players.containsKey(entity) && in.readUnsignedByte() == 0 && in.readVarInt() == 0
                    && (in.readByte() & INVISIBLE) != 0) {
                unseen.add(entity);
            }
        } else {
            return;
        }
        shown = unseen.size();
        left = (int) players.keySet().stream().filter(unseen::contains).count();
    }

    private double[] rival() {
        for (Map.Entry<Integer, double[]> e : players.entrySet()) {
            double[] at = e.getValue();
            if (!unseen.contains(e.getKey()) && Math.hypot(at[0] - x, at[2] - z) < NEAR) {
                return at;
            }
        }
        return null;
    }

    private boolean onIt() {
        return ticks % ROUND < ON_IT;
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
            double away = Math.atan2(z - rival[2], x - rival[0]) + camera;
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
            taken += unseen.contains(target) ? 1 : 0;
        }
        nextClick = now + TICK * (module ? between(CHARGED, CHARGED + 3) : onIt() ? between(CHARGED, CHARGED + 8)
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
