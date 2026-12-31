package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.BlockPick;

import java.util.UUID;

/** One click on a block or one dig (START, FINISH) of a modern client, as {@link BlockClickChecks} judges it. */
final class BlockClick {

    /** In place of the side: a dig whose side was not told. */
    static final int ANY_SIDE = -1;
    /** The most of one tick: a second right click and a dig belong together, a tick of more is a module's. */
    static final int PER_TICK = 8;
    /** How far a spear's own ray goes at most: 6.5 blocks in creative and, falling, 3.92 more ({@code AttackRange}). */
    private static final double SPEAR_RAY = 10.5D;

    boolean judged;
    boolean dig;
    int x;
    int y;
    int z;
    /** Down, up, north, south, west, east. */
    int side;
    /** The point of a click, from the world's origin. */
    double px;
    double py;
    double pz;
    /** The feet and how far off they may be. */
    double feetX;
    double feetY;
    double feetZ;
    double slack;
    /** The same where the server put it back: it may have left that place by less than it sends. */
    double backSlack;
    double range;
    /** How long its ray is: a block may be hit no farther than {@link #range}, but one it is inside of at a part of this. */
    double ray;
    /** The tick it arrived in. */
    private long tick;
    /** The eye above the feet in each pose. */
    final double[] heights = new double[3];
    final float[] yaws = new float[BlockPick.MAX_ROTATIONS];
    final float[] pitches = new float[BlockPick.MAX_ROTATIONS];
    int rotations;
    /** The look when it arrived, and that of the last tick. */
    float yaw;
    float pitch;
    float tickYaw;
    float tickPitch;
    /**
     * What the client had answered when it picked, and when: at the first click of its tick. A client that skips ticks
     * may have picked anew before each click since its last packet.
     */
    final long[] acked = new long[PER_TICK];
    final long[] nanos = new long[PER_TICK];
    int picks;
    /** What it had answered in the tick before. */
    long lastAcked;
    UUID player;
    String name;
    long ping;

    /** The place of the pick, from the state at the packet's arrival: before its tick moves anything. */
    void arrived(PlayerContext player, BlockPick pick, int x, int y, int z) {
        SelfState self = player.self();
        ModernSelf modern = player.modernSelf();
        judged = self.hasPosition() && self.hasLook() && !player.selfPossiblyRiding() && !modern.tinyPossible()
                && !player.gameMode().possiblyAtPick(GameModeTracker.SPECTATOR, false) && modern.scale().sure();
        if (!judged) {
            return;
        }
        pick.follow(player);
        this.x = x;
        this.y = y;
        this.z = z;
        feetX = self.baseX();
        feetY = self.baseY();
        feetZ = self.baseZ();
        slack = pick.positionSlack(self) + ClickPointChecks.ROUNDING;
        backSlack = pick.threshold() + ClickPointChecks.ROUNDING;
        boolean creative = player.gameMode().possiblyAtPick(GameModeTracker.CREATIVE, false);
        range = Math.max(modern.blockRange(), creative ? InteractChecks.CREATIVE_REACH : 0.0D);
        ray = range;
        tick = self.tick();
        // Any pose, as ClickPointChecks: the point of a click is only on the ray of another by chance.
        float scale = (float) modern.scale().applied();
        heights[0] = (float) SelfState.EYE_HEIGHT * scale;
        heights[1] = (float) pick.sneakEye() * scale;
        heights[2] = (float) BlockPick.SWIM_EYE_HEIGHT * scale;
        yaw = self.yaw();
        pitch = self.pitch();
        tickYaw = self.tickYaw();
        tickPitch = self.tickPitch();
    }

    /** After {@link #arrived}: it is a click, at this point of the block. */
    void point(int side, float cursorX, float cursorY, float cursorZ) {
        dig = false;
        this.side = side;
        judged &= side >= 0 && side <= 5;
        px = x + (double) cursorX;
        py = y + (double) cursorY;
        pz = z + (double) cursorZ;
    }

    /** The looks of the pick, at the end of the tick; false if they are not known. */
    boolean tickEnded(PlayerContext player, BlockPick pick) {
        judged &= !player.rotationForcedThisTick() && !player.camera().cameraAwayThisTick();
        if (judged) {
            if (player.hand().spearTick() >= tick) {
                ray = Math.max(ray, SPEAR_RAY);
            }
            rotations = pick.rotations(yaw, pitch, player.self().yaw(), player.self().pitch(), tickYaw, tickPitch,
                    player.skipsTicks(), yaws, pitches);
        }
        return judged;
    }

    /** Down, up, north, south, west, east: y, y, z, z, x, x. */
    static int axis(int side) {
        return side < 2 ? 1 : side < 4 ? 2 : 0;
    }

    /** The part of the way along the side's outward normal: above 0 where the side faces away. */
    static double outwards(int side, double dx, double dy, double dz) {
        double part = side < 2 ? dy : side < 4 ? dz : dx;
        return (side & 1) == 0 ? -part : part;
    }

    String describe() {
        String what = (dig ? "dug " : "clicked ") + x + "," + y + "," + z
                + (side == ANY_SIDE ? "" : " on its " + InteractChecks.FACE_NAMES[side] + " side");
        return dig ? what : what + String.format(" at %.4f,%.4f,%.4f", px - x, py - y, pz - z);
    }
}
