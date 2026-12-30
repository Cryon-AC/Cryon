package com.rajozost.anticheat.live.pvp;

import com.rajozost.anticheat.live.net.Buf;

import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Places end crystals on the floor beside it and hits them. End crystals in the first hotbar slot, a sword in the second. */
public final class CrystalFighter extends PvpPlayer {

    /** How it does it. */
    public enum Way {
        /** By hand: right and left in turn, at the rhythm of its own fingers, aiming at one spot for a while. */
        HAND,
        /** ... with the sword in its hand in between. */
        SWITCHES,
        /** Turns to the crystal for each click alone and waits a few ticks drawn anew. */
        AURA,
        /** A hand aims and switches; the module clicks as slowly, while the item in the hand is an end crystal. */
        MODULE_LOOKS
    }

    private static final int S_SET_SLOT = 0x14;
    private static final int S_SET_PLAYER_INVENTORY = 0x6A;
    private static final int FIRST_HOTBAR = 36;
    private static final int END_CRYSTAL = 1282;
    private static final int CRYSTALS = 0;
    private static final int SWORD = 1;

    /** The entity type: a slime comes by now and then. */
    private static final int CRYSTAL = 45;
    /** Those of another fighter are further away. */
    private static final double OWN = 8.0D;
    private static final double[][] SPOTS = {{3, 0}, {0, 3}, {-3, 0}};
    private static final double ENTITY_REACH = 3.0D;

    private final Way way;
    /** The first slot has end crystals, as this client knows it. */
    private boolean real = true;
    private double nextSwitch;
    /** The crystals the client sees: the middle of their bases. */
    private final Map<Integer, double[]> crystals = new LinkedHashMap<>();
    private int spot;
    private double aimX;
    private double aimZ;
    private double nextClick;
    private boolean left;
    private int[] digging;
    private double camera;
    public volatile int placed;
    public volatile int hits;

    public CrystalFighter(long seed, Way way) {
        super(seed);
        this.way = way;
    }

    @Override
    public void packet(int id, Buf in) {
        if (id == S_LOGIN) {
            crystals.clear();
        } else if (id == S_ADD_ENTITY) {
            int entity = in.readVarInt();
            in.readUuid();
            int type = in.readVarInt();
            double[] at = {in.readDouble(), in.readDouble(), in.readDouble()};
            if (type == CRYSTAL && Math.hypot(at[0] - x, at[2] - z) < OWN) {
                crystals.put(entity, at);
            }
        } else if (id == S_REMOVE_ENTITIES) {
            for (int n = in.readVarInt(); n > 0; n--) {
                crystals.remove(in.readVarInt());
            }
        } else if (id == S_SET_SLOT && ownFirst(in) || id == S_SET_PLAYER_INVENTORY && in.readVarInt() == CRYSTALS) {
            real = in.readVarInt() > 0 && in.readVarInt() == END_CRYSTAL;
        }
    }

    private static boolean ownFirst(Buf in) {
        int window = in.readVarInt();
        in.readVarInt();
        return window == 0 && in.readShort() == FIRST_HOTBAR;
    }

    @Override
    void mouse() {
        if (way == Way.AURA) {
            // Looks about on the far side from its crystals.
            camera += 0.02D + 0.05D * random.nextDouble();
            follow(x + 5.0D * Math.cos(camera), y + 1.0D, z + 5.0D * Math.sin(camera));
            return;
        }
        if (aimX == 0.0D || random.nextInt(60) == 0) {
            spot = random.nextInt(SPOTS.length);
            aimX = Math.floor(x) + SPOTS[spot][0] + 0.5D + 0.15D * random.nextGaussian();
            aimZ = Math.floor(z) + SPOTS[spot][1] + 0.5D + 0.15D * random.nextGaussian();
        }
        follow(aimX, y + 0.1D, aimZ);
    }

    @Override
    void fight() throws IOException {
        if (way == Way.AURA) {
            aura();
            return;
        }
        if (way != Way.HAND && now >= nextSwitch) {
            slot = slot == CRYSTALS ? SWORD : CRYSTALS;
            nextSwitch = now + (slot == CRYSTALS ? around(1100.0D, 200.0D) : around(450.0D, 80.0D));
            nextClick = Math.max(nextClick, now + around(120.0D, 30.0D));
        }
        if (digging != null) {
            dig(DIG_ABORT, digging[0], digging[1], digging[2], DOWN);
            digging = null;
        }
        if (now < nextClick || !arrived() || slot != CRYSTALS) {
            return;
        }
        if (way == Way.MODULE_LOOKS) {
            module();
            return;
        }
        nextClick = Math.max(now - TICK, nextClick) + around(170.0D, 22.0D);
        int crystal = target();
        if (left) {
            if (crystal >= 0) {
                hit(crystal);
                left = false;
            } else if (onBlock) {
                // Too early: the click starts to dig the block, and the hand tries again.
                digging = new int[] {blockX, blockY, blockZ};
                dig(DIG_START, blockX, blockY, blockZ, face);
                swing();
                left = random.nextInt(4) != 0; // or there is none
            }
        } else if (crystal < 0 && onBlock) {
            useOn();
            placed++;
            left = true;
        } else {
            left = crystal >= 0;
        }
    }

    /** Clicks where the hand aims, the slower the better. */
    private void module() throws IOException {
        int crystal = target();
        if (!real || crystal < 0 && !onBlock) {
            return;
        }
        if (crystal >= 0) {
            hit(crystal);
        } else {
            useOn();
            placed++;
        }
        nextClick = now + TICK * between(3, 6);
    }

    private void hit(int crystal) throws IOException {
        attack(crystal);
        hits++;
    }

    /** The crystal the crosshair is on, or -1. */
    private int target() {
        int best = -1;
        double nearest = Math.min(blockDistance, ENTITY_REACH);
        for (Map.Entry<Integer, double[]> e : crystals.entrySet()) {
            double[] c = e.getValue();
            double at = enters(c[0] - 1.0D, c[1], c[2] - 1.0D, c[0] + 1.0D, c[1] + 2.0D, c[2] + 1.0D);
            if (at <= nearest) {
                nearest = at;
                best = e.getKey();
            }
        }
        return best;
    }

    private void aura() throws IOException {
        if (now < nextClick) {
            return;
        }
        Iterator<Map.Entry<Integer, double[]>> seen = crystals.entrySet().iterator();
        if (seen.hasNext()) {
            double[] c = seen.next().getValue();
            silently(c[0], c[1] + 1.0D, c[2], 1.0D);
            int crystal = target();
            if (crystal >= 0) {
                hit(crystal);
            }
        } else {
            spot = random.nextInt(SPOTS.length);
            silently(Math.floor(x) + SPOTS[spot][0] + 0.5D, y, Math.floor(z) + SPOTS[spot][1] + 0.5D, 1.0D);
            if (onBlock) {
                useOn();
                placed++;
            }
        }
        nextClick = now + TICK * between(3, 6);
    }
}
