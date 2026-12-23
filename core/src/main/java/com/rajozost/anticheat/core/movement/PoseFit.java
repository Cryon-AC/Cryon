package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** The pose a 1.9+ client's box takes: the one its keys ask for, if it fits between the blocks. */
final class PoseFit {

    private final PlayerPhysics p;
    private final BoxClip clip;
    private final InsideBlocks inside;
    private final PlayerBox box;

    PoseFit(PlayerPhysics p, BoxClip clip, InsideBlocks inside, PlayerBox box) {
        this.p = p;
        this.clip = clip;
        this.inside = inside;
        this.box = box;
    }

    /**
     * A tick of a 1.9+ client that is not played (a teleport on its way, a ride) and ended at {@code px, py, pz}: the
     * shift key, the pose, the swim it may have begun, and the cobweb or lava it touched, which a teleport keeps. One
     * that crawled may still.
     */
    void skipped(BlockStates w, double px, double py, double pz, boolean sneaks, boolean sprints) {
        p.protocol = w.protocol();
        p.x = px;
        p.y = py;
        p.z = pz;
        p.sneaking = sneaks;
        boolean swims = (p.body & Body.SWIMS) != 0;
        int unsure = p.body & Body.UNSURE | ((p.body & Body.POSE) == Body.SWIMMING && !swims ? Body.UNSURE : 0);
        p.body = (sneaks ? Body.CROUCHING : Body.STANDING) | unsure;
        int web = inside.webAt(w);
        p.inWeb = web == 1;
        if (web < 0) {
            p.body |= Body.UNSURE;
        }
        if (Protocols.modernCollision(p.protocol)) {
            if (sprints || swims) {
                p.body |= Body.SWIM_UNSEEN;
            }
            box.build();
            boolean wasUncertain = p.uncertain;
            inside.touchBlocks(w, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, inside.insideMargin(),
                    true);
            p.uncertain = wasUncertain;
        }
    }

    /** The lowest block bound over the feet inside the standing box (a hair taken off): a pose fits below it. */
    double headroom(BlockStates w) {
        clip.collide(w, p.x - PlayerPhysics.HALF_WIDTH + 1.0E-7D, p.y + 1.0E-7D, p.z - PlayerPhysics.HALF_WIDTH
                + 1.0E-7D, p.x + PlayerPhysics.HALF_WIDTH - 1.0E-7D,
                p.y + PlayerPhysics.HEIGHT - 1.0E-7D, p.z + PlayerPhysics.HALF_WIDTH - 1.0E-7D);
        double low = Double.MAX_VALUE;
        for (int i = 0; i < clip.boxes.size(); i++) {
            low = Math.min(low, clip.boxes.minY(i));
        }
        return low;
    }

    boolean fits(double headroom, double height) {
        return headroom >= p.y + height - 1.0E-7D;
    }

    /**
     * 1.14+ {@code Player.updatePlayerPose}, at the end of the client's tick where its move ended: the pose the box has
     * in the next one.
     */
    public void endPose(BlockStates w) {
        p.protocol = w.protocol();
        if (!Protocols.modernCollision(p.protocol)) {
            int pose = p.sneaking ? Body.CROUCHING : Body.STANDING;
            if (p.body != pose && Protocols.lowestBox(p.protocol) < PlayerPhysics.HEIGHT) {
                // 1.9-1.13 EntityPlayer.updateSize: 1.65F while sneaking; the box stays as it is while blocks are in
                // the new one, a wall beside it too that an ulp of the client's box reaches.
                boolean wasUncertain = p.uncertain;
                p.uncertain = false;
                double height = pose == Body.CROUCHING ? (double) 1.65F : PlayerPhysics.HEIGHT;
                if (fits(headroom(w), height)) {
                    p.body = p.body & ~(Body.POSE | Body.POSE_EITHER) | pose;
                    double side = PlayerPhysics.HALF_WIDTH + 3.0D * PlayerBox.TOUCH;
                    if (!clip.empty(w, p.x - side, p.y + PlayerBox.TOUCH, p.z - side, p.x + side, p.y + height
                            - PlayerBox.TOUCH, p.z + side)) {
                        p.body |= Body.POSE_EITHER;
                    }
                }
                p.body = p.uncertain ? p.body | Body.UNSURE : p.body & ~Body.UNSURE;
                p.uncertain = wasUncertain;
            }
            return;
        }
        boolean wasUncertain = p.uncertain;
        p.uncertain = false;
        double room = headroom(w);
        int b = p.body & ~Body.UNSURE;
        if (fits(room, (double) 0.6F)) {
            int pose = (b & Body.SWIMS) != 0 ? Body.SWIMMING : p.sneaking && !p.flying ? Body.CROUCHING : Body.STANDING;
            if (pose == Body.STANDING && !fits(room, PlayerPhysics.HEIGHT) || pose == Body.CROUCHING
                    && !fits(room, (double) 1.5F)) {
                pose = fits(room, (double) 1.5F) ? Body.CROUCHING : Body.SWIMMING;
            }
            b = b & ~Body.POSE | pose;
        }
        p.body = p.uncertain ? b | Body.UNSURE : b;
        p.uncertain = wasUncertain;
    }
}
