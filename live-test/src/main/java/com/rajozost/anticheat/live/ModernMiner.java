package com.rajozost.anticheat.live;

import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.live.net.Connection;
import com.rajozost.anticheat.live.script.Aim;

import java.io.IOException;
import java.util.Random;

/**
 * Mines the stone wall in front of it with the button held down. By hand: the mouse goes to somewhere on any block of
 * the wall. As a mining bot: the look goes to the exact middle of the nearest stone its world has, wherever that is.
 */
public final class ModernMiner extends ModernBuilder {

    private static final double REACH = 4.4D;
    private static final int AROUND = 4;
    /** One count of a mouse at the default sensitivity. */
    private static final float COUNT = 0.15F;

    private final boolean bot;
    private final Random random;
    private final Aim aim;
    private final int wallX;
    private final int wallY;
    private final int wallZ;
    private final double[] eye = new double[3];
    private float yaw;
    private float pitch;
    private int[] target;
    /** The point on the target that the hand goes to. */
    private double[] point;
    private volatile int baits;
    private boolean shown;

    /** The wall is 5 wide, 3 high and 2 deep, from this corner on. */
    public ModernMiner(boolean bot, long seed, int wallX, int wallY, int wallZ) {
        super(false, 1.0F, seed);
        this.bot = bot;
        this.wallX = wallX;
        this.wallY = wallY;
        this.wallZ = wallZ;
        random = new Random(seed);
        aim = new Aim(random);
    }

    /** Blocks above the wall that only this client was shown. */
    public int baits() {
        return baits;
    }

    /** One is there now. */
    public boolean shown() {
        return shown;
    }

    @Override
    public void placed(double x, double y, double z) {
        eye[0] = x;
        eye[1] = y + 1.62F;
        eye[2] = z;
    }

    @Override
    public void turned(float yaw, float pitch) {
        this.yaw = yaw;
        this.pitch = pitch;
    }

    @Override
    public void tick(int tick, Connection out) throws IOException {
        boolean now = above();
        baits += now && !shown ? 1 : 0;
        shown = now;
        if (target != null && !stone(target[0], target[1], target[2])) {
            target = null;
        }
        if (target == null && (bot ? nearest() : any())) {
            point = new double[] {target[0] + (bot ? 0.5D : 0.2D + 0.6D * random.nextDouble()),
                target[1] + (bot ? 0.5D : 0.2D + 0.6D * random.nextDouble()), target[2] + (bot ? 0.5D : 0.0D)};
        }
        if (target != null) {
            turn();
        }
        super.tick(tick, out);
    }

    private void turn() {
        double dx = point[0] - eye[0];
        double dy = point[1] - eye[1];
        double dz = point[2] - eye[2];
        float turnYaw = (float) Math.IEEEremainder(Math.toDegrees(Math.atan2(dz, dx)) - 90.0D - yaw, 360.0D);
        float turnPitch = (float) (-Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))) - pitch);
        if (!bot) {
            aim.toward(turnYaw, turnPitch);
            turnYaw = Math.round(aim.turnYaw / COUNT) * COUNT;
            turnPitch = Math.round(aim.turnPitch / COUNT) * COUNT;
        }
        yaw += turnYaw;
        pitch = Math.max(-90.0F, Math.min(90.0F, pitch + turnPitch));
    }

    /** Any of the wall's front blocks: a person has no rule for which. */
    private boolean any() {
        int first = random.nextInt(15);
        for (int i = 0; i < 15; i++) {
            int cell = (first + i) % 15;
            for (int z = wallZ; z < wallZ + 2; z++) {
                if (stone(wallX + cell % 5, wallY + cell / 5, z)) {
                    target = new int[] {wallX + cell % 5, wallY + cell / 5, z};
                    return true;
                }
            }
        }
        return false;
    }

    private boolean nearest() {
        double least = REACH;
        int ex = (int) Math.floor(eye[0]);
        int ey = (int) Math.floor(eye[1]);
        int ez = (int) Math.floor(eye[2]);
        for (int x = ex - AROUND; x <= ex + AROUND; x++) {
            for (int y = wallY; y <= ey + AROUND; y++) {
                for (int z = ez - AROUND; z <= ez + AROUND; z++) {
                    double distance = Math.sqrt(Math.pow(x + 0.5D - eye[0], 2.0D) + Math.pow(y + 0.5D - eye[1], 2.0D)
                            + Math.pow(z + 0.5D - eye[2], 2.0D));
                    if (distance < least && stone(x, y, z)) {
                        least = distance;
                        target = new int[] {x, y, z};
                    }
                }
            }
        }
        return target != null;
    }

    private boolean stone(int x, int y, int z) {
        return world.loaded(x, z) && world.name(world.state(x, y, z)).equals("stone");
    }

    private boolean above() {
        for (int x = wallX - 3; x < wallX + 8; x++) {
            for (int z = wallZ - 7; z < wallZ + 4; z++) {
                for (int y = wallY + 3; y < wallY + 9; y++) {
                    if (stone(x, y, z)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** What the crosshair is on, if it is stone. */
    private BlockHit crosshair() {
        Vec3 look = new Vec3();
        LookVector.vanilla(yaw, pitch, look);
        BlockHit hit = BlockHit.pick(world, eye, look, 4.5D, 0);
        return hit != null && stone(hit.x, hit.y, hit.z) ? hit : null;
    }

    @Override
    void click(Connection out) throws IOException {
        BlockHit hit = crosshair();
        if (hit != null) {
            dig(out, hit);
        }
    }

    @Override
    BlockHit stillAt(BlockHit digging) {
        return crosshair();
    }

    @Override
    public float yaw(int tick, float now) {
        return yaw;
    }

    @Override
    public float pitch(int tick, float now) {
        return pitch;
    }
}
