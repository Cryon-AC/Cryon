package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** The blocks the player's box is in: cobwebs, and what 1.14+ meets on its way ({@link InsideWalk}). */
final class InsideBlocks {

    private static final int SOUL_SAND = 88;

    private final PlayerPhysics p;
    private final PlayerBox box;
    /** Only a 1.14+ client has one. */
    private InsideWalk walk;

    InsideBlocks(PlayerPhysics p, PlayerBox box) {
        this.p = p;
        this.box = box;
    }

    /**
     * {@code Entity.doBlockCollisions}: soul sand slows, cobweb catches (not a flying player:
     * {@code EntityPlayer.setInWeb}), for blocks inside the box shrunk by 0.001.
     */
    void blockCollisions(BlockStates w) {
        int x0 = PlayerPhysics.floor(box.minX + 0.001D);
        int y0 = PlayerPhysics.floor(box.minY + 0.001D);
        int z0 = PlayerPhysics.floor(box.minZ + 0.001D);
        int x1 = PlayerPhysics.floor(box.maxX - 0.001D);
        int y1 = PlayerPhysics.floor(box.maxY - 0.001D);
        int z1 = PlayerPhysics.floor(box.maxZ - 0.001D);
        for (int i = x0; i <= x1; i++) {
            for (int j = y0; j <= y1; j++) {
                for (int k = z0; k <= z1; k++) {
                    int s = w.state(i, j, k);
                    if (s == BlockStates.UNKNOWN) {
                        p.uncertain = true;
                        continue;
                    }
                    int id = s >>> 4;
                    if (id == 88 && p.protocol < Protocols.V1_15) {
                        // From 1.15 soul sand slows by its speed factor instead (speedFactor).
                        p.motionX *= 0.4D;
                        p.motionZ *= 0.4D;
                    } else if (id == 30 && !p.flying) {
                        // BlockWeb calls setInWeb, which EntityPlayer ignores while flying.
                        p.inWeb = true;
                    }
                }
            }
        }
    }

    /**
     * The cobweb test of {@code Entity.doBlockCollisions} for the box at {@link PlayerPhysics#x}, {@link
     * PlayerPhysics#y}, {@link PlayerPhysics#z}: 1 in a web, 0 not (or flying: {@code EntityPlayer.setInWeb} ignores
     * the web), -1 a block there is unknown. For a position moved after the tick (the client's, sent). A modern
     * server's web is any block that holds, {@link PlayerPhysics#stuckIn} then says which.
     */
    public int webAt(BlockStates w) {
        if (p.flying) {
            return 0;
        }
        if (Protocols.modernCollision(p.protocol)) {
            return stuckAt(w);
        }
        int x0 = PlayerPhysics.floor(p.x - PlayerPhysics.HALF_WIDTH + 0.001D);
        int y0 = PlayerPhysics.floor(p.y + 0.001D);
        int z0 = PlayerPhysics.floor(p.z - PlayerPhysics.HALF_WIDTH + 0.001D);
        int x1 = PlayerPhysics.floor(p.x + PlayerPhysics.HALF_WIDTH - 0.001D);
        int y1 = PlayerPhysics.floor(p.y + box.height() - 0.001D);
        int z1 = PlayerPhysics.floor(p.z + PlayerPhysics.HALF_WIDTH - 0.001D);
        int result = 0;
        for (int i = x0; i <= x1; i++) {
            for (int j = y0; j <= y1; j++) {
                for (int k = z0; k <= z1; k++) {
                    int s = w.state(i, j, k);
                    if (s == BlockStates.UNKNOWN) {
                        result = -1;
                    } else if (s >>> 4 == 30) {
                        return 1;
                    }
                }
            }
        }
        return result;
    }

    /**
     * {@link #webAt} of the move that ended there from where {@code start} is: from 1.21.2 a block it only passed holds
     * as well.
     */
    int webOn(BlockStates w, PlayerPhysics start) {
        return p.protocol < Protocols.V1_21_2 || p.flying ? webAt(w) : walk().held(w, start.x, start.y, start.z);
    }

    /** {@link #webAt} of a 1.14+ client, and {@link Body#IN_SNOW} if it is there. */
    private int stuckAt(BlockStates w) {
        double e = Protocols.insideMargin(p.protocol);
        int x1 = PlayerPhysics.floor(p.x + PlayerPhysics.HALF_WIDTH - e);
        int y1 = PlayerPhysics.floor(p.y + box.height() - e);
        int z1 = PlayerPhysics.floor(p.z + PlayerPhysics.HALF_WIDTH - e);
        int feet = w.state(PlayerPhysics.floor(p.x), PlayerPhysics.floor(p.y), PlayerPhysics.floor(p.z));
        boolean snow = feet > 0 && BlockEffects.kind(w, BlockStates.first(feet)) == BlockTable.POWDER_SNOW;
        int found = 0;
        boolean unknown = false;
        for (int i = PlayerPhysics.floor(p.x - PlayerPhysics.HALF_WIDTH + e); i <= x1; i++) {
            for (int j = PlayerPhysics.floor(p.y + e); j <= y1; j++) {
                for (int k = PlayerPhysics.floor(p.z - PlayerPhysics.HALF_WIDTH + e); k <= z1; k++) {
                    int s = w.state(i, j, k);
                    int kind = s > 0 && BlockEffects.mayStick(w, s) ? BlockEffects.kind(w, BlockStates.first(s)) : 0;
                    p.body |= kind == BlockTable.POWDER_SNOW ? Body.IN_SNOW : 0;
                    boolean holds = kind != 0 && (snow || kind != BlockTable.POWDER_SNOW);
                    unknown |= s == BlockStates.UNKNOWN || holds && found != 0 && found != kind;
                    found = holds ? kind : found;
                }
            }
        }
        if (found == 0) {
            return unknown ? -1 : 0;
        }
        p.stuckIn = found == BlockTable.COBWEB && p.own.weaving ? InsideWalk.WEAVING_WEB : found;
        return 1;
    }

    /** True if a cobweb is within {@code m} of the box. */
    public boolean webNear(BlockStates w, double m) {
        int x0 = PlayerPhysics.floor(p.x - PlayerPhysics.HALF_WIDTH - m);
        int y0 = PlayerPhysics.floor(p.y - m);
        int z0 = PlayerPhysics.floor(p.z - PlayerPhysics.HALF_WIDTH - m);
        int x1 = PlayerPhysics.floor(p.x + PlayerPhysics.HALF_WIDTH + m);
        int y1 = PlayerPhysics.floor(p.y + PlayerPhysics.HEIGHT + m);
        int z1 = PlayerPhysics.floor(p.z + PlayerPhysics.HALF_WIDTH + m);
        for (int i = x0; i <= x1; i++) {
            for (int j = y0; j <= y1; j++) {
                for (int k = z0; k <= z1; k++) {
                    if (BlockEffects.mayStick(w, w.state(i, j, k))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 1.14+ {@code Entity.checkInsideBlocks} after a move from {@code x0, y0, z0}. */
    void enter(BlockStates w, double x0, double y0, double z0) {
        int before = (p.body & Body.IN_SNOW) != 0 ? Body.WAS_IN_SNOW : 0;
        p.body = p.body & ~(Body.TOUCHED_LAVA | Body.IN_SNOW | Body.WAS_IN_SNOW) | before;
        if (p.protocol < Protocols.V1_16_2) {
            touch(w);
        }
        if (p.lift != 0.0D && p.protocol >= Protocols.V1_21_5) {
            lifted(w, x0, y0, z0); // Entity.move records its way since then
        }
        walk().pass(w, x0, y0, z0);
    }

    private InsideWalk walk() {
        if (walk == null) {
            walk = new InsideWalk(p, box);
        }
        return walk;
    }

    /** {@code Entity.applyEffectsFromBlocks}, from 1.21.2 behind the whole travel, with the motion it leaves. */
    void travelled(BlockStates w, double x0, double y0, double z0) {
        if (p.protocol >= Protocols.V1_21_2) {
            p.footing.stepOnSlime(w);
            enter(w, x0, y0, z0);
        }
        if (p.protocol >= Protocols.V26_4) {
            p.falls.travelled(y0 - p.lift);
        }
        p.lift = 0.0D;
    }

    /**
     * What the {@link PlayerPhysics#lift} before the tick, up to {@code x, y, z}, went through. The client looks at both
     * moves of the tick in one go: a block met here does nothing again.
     */
    private void lifted(BlockStates w, double x, double y, double z) {
        double x1 = p.x;
        double y1 = p.y;
        double z1 = p.z;
        p.x = x;
        p.y = y;
        p.z = z;
        walk().pass(w, x, y - p.lift, z);
        walk().goesOn();
        p.x = x1;
        p.y = y1;
        p.z = z1;
    }

    /**
     * What the blocks up to 1.16.1 did to a player in them beside {@link InsideWalk}: soul sand slows (1.14), lava sets
     * the flag, from 1.16 on below its surface only.
     */
    void touch(BlockStates w) {
        double e = Protocols.insideMargin(p.protocol);
        int x1 = PlayerPhysics.floor(p.x + PlayerPhysics.HALF_WIDTH - e);
        int y1 = PlayerPhysics.floor(p.y + box.height() - e);
        int z1 = PlayerPhysics.floor(p.z + PlayerPhysics.HALF_WIDTH - e);
        for (int i = PlayerPhysics.floor(p.x - PlayerPhysics.HALF_WIDTH + e); i <= x1; i++) {
            for (int j = PlayerPhysics.floor(p.y + e); j <= y1; j++) {
                for (int k = PlayerPhysics.floor(p.z - PlayerPhysics.HALF_WIDTH + e); k <= z1; k++) {
                    int s = w.state(i, j, k);
                    if (s == BlockStates.UNKNOWN) {
                        p.uncertain = true;
                        continue;
                    }
                    int first = BlockStates.first(s);
                    p.uncertain |= BlockStates.twoStates(s) && (touches(w, first) || touches(w, BlockStates.second(s)));
                    if (soulSand(w, first)) {
                        // From 1.15 soul sand slows by its speed factor instead (speedFactor).
                        p.motionX *= 0.4D;
                        p.motionZ *= 0.4D;
                    } else if (BlockEffects.lava(w, first)
                            && (p.protocol < Protocols.V1_16 || p.y < p.fluids.lavaTop(w, i, j, k))) {
                        p.body |= Body.TOUCHED_LAVA;
                    }
                }
            }
        }
    }

    private boolean touches(BlockStates w, int state) {
        return soulSand(w, state) || BlockEffects.lava(w, state);
    }

    /** 1.14's, which slows whoever is in it. */
    private boolean soulSand(BlockStates w, int state) {
        return p.protocol < Protocols.V1_15 && (BlockEffects.tabled(w, state) ? w.table().speed(state) != 1.0F
                : state >>> 4 == SOUL_SAND);
    }
}
