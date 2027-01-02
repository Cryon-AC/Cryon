package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.util.List;
import java.util.Random;

/**
 * Digs tunnels through solid rock with a pickaxe that breaks every block at once. Without eyes for it: to one random spot
 * after another. With an X-ray module: to the nearest diamond ore its client has, if it has one.
 */
public final class ModernTunneler implements ModernClient.Script {

    private static final int C_PLAYER_ACTION = 0x28;
    private static final double STEP = 0.2D;
    private static final int SEES = 26;
    private static final int LOOKS_EVERY = 20;
    /** How far it goes from where it started. */
    private static final int ROOM = 34;

    final ModernWorld world = new ModernWorld();
    private final XrayView view = new XrayView(world);
    private final boolean xray;
    private final boolean exposedOnly;
    private final Random random;
    private double[] feet;
    private int[] home;
    private int[] goal;
    /** The cell it goes to now. */
    private int[] heading = new int[3];
    private boolean toOre;
    private float yaw;
    private float pitch;
    private volatile boolean on;
    private volatile int digs;
    private volatile int oresSeen;
    private volatile int oresReached;

    ModernTunneler(ModernStates states, boolean xray, boolean exposedOnly, long seed) {
        this.xray = xray;
        this.exposedOnly = exposedOnly;
        random = new Random(seed);
        world.states(states);
    }

    void on(boolean on) {
        this.on = on;
    }

    int digs() {
        return digs;
    }

    /** Ores it set out for, and those that were still there from four blocks away. */
    int oresSeen() {
        return oresSeen;
    }

    int oresReached() {
        return oresReached;
    }

    /** Diamond ores with an open side that the client has now, and holes in the rock that no tunnel leads to. */
    int leftovers() {
        int[] c = home;
        int holes = 0;
        for (int x = c[0] - ROOM; x <= c[0] + ROOM; x++) {
            for (int z = c[2] - ROOM; z <= c[2] + ROOM; z++) {
                for (int y = c[1] - 12; y <= c[1] + 12; y++) {
                    holes += open(x, y, z) && !open(x + 1, y, z) && !open(x - 1, y, z) && !open(x, y, z + 1)
                            && !open(x, y, z - 1) && !open(x, y + 1, z) && !open(x, y - 1, z) ? 1 : 0;
                }
            }
        }
        return holes + view.ores(c[0], c[1], c[2], ROOM, true).size();
    }

    private boolean open(int x, int y, int z) {
        return world.open(world.state(x, y, z));
    }

    @Override
    public void packet(int id, Buf in) {
        world.packet(id, in);
    }

    @Override
    public void placed(double x, double y, double z) {
        feet = new double[] {x, y, z};
    }

    @Override
    public void tick(int tick, Connection out) throws IOException {
        if (!on || feet == null) {
            return;
        }
        int[] at = {floor(feet[0]), floor(feet[1]), floor(feet[2])};
        if (home == null) {
            home = at;
        }
        choose(tick, at);
        int[] next = next(at);
        // The cell it goes to, for its feet and its head; up or down, head or feet first.
        for (int dy = 1; dy >= 0; dy--) {
            if (!open(next[0], next[1] + dy, next[2])) {
                dig(out, next[0], next[1] + dy, next[2]);
                return;
            }
        }
        for (int i = 0; i < 3; i++) {
            double to = next[i] + (i == 1 ? 0.0D : 0.5D);
            feet[i] += Math.max(-STEP, Math.min(STEP, to - feet[i]));
        }
    }

    private void choose(int tick, int[] at) {
        if (xray && (goal == null || tick % LOOKS_EVERY == 0)) {
            int[] ore = nearest(at);
            if (ore != null && !(toOre && same(ore, goal))) {
                goal = ore;
                toOre = true;
                oresSeen++;
            }
        }
        if (toOre && !view.diamond(goal[0], goal[1], goal[2])) {
            toOre = false;
            goal = null;
            oresReached++;
        }
        if (goal == null || same(goal, at)) {
            goal = new int[] {home[0] + random.nextInt(2 * ROOM - 9) - ROOM + 5, home[1] + random.nextInt(9) - 4,
                home[2] + random.nextInt(2 * ROOM - 9) - ROOM + 5};
            toOre = false;
        }
    }

    private int[] nearest(int[] at) {
        List<int[]> ores = view.ores(at[0], at[1], at[2], SEES, exposedOnly);
        int[] best = null;
        for (int[] o : ores) {
            best = best == null || far(o, at) < far(best, at) ? o : best;
        }
        return best;
    }

    private static int far(int[] a, int[] b) {
        return Math.abs(a[0] - b[0]) + Math.abs(a[1] - b[1]) + Math.abs(a[2] - b[2]);
    }

    private static boolean same(int[] a, int[] b) {
        return a != null && b != null && far(a, b) == 0;
    }

    /** One block along the longest way left. It is in the middle of its cell before it turns. */
    private int[] next(int[] at) {
        for (int i = 0; i < 3; i++) {
            if (Math.abs(feet[i] - at[i] - (i == 1 ? 0.0D : 0.5D)) > 1.0E-6D) {
                // Between two cells: on to the one it was going to.
                int[] on = at.clone();
                on[i] = heading[i];
                return on;
            }
        }
        int axis = 0;
        for (int i = 1; i < 3; i++) {
            axis = Math.abs(goal[i] - at[i]) > Math.abs(goal[axis] - at[axis]) ? i : axis;
        }
        int[] next = at.clone();
        next[axis] += Integer.signum(goal[axis] - at[axis]);
        heading = next;
        return next;
    }

    private void dig(Connection out, int x, int y, int z) throws IOException {
        double dx = x + 0.3D + 0.4D * random.nextDouble() - feet[0];
        double dy = y + 0.3D + 0.4D * random.nextDouble() - feet[1] - 1.62D;
        double dz = z + 0.3D + 0.4D * random.nextDouble() - feet[2];
        yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0F;
        pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz)));
        int number = world.predict();
        world.set(x, y, z, 0);
        world.predicted();
        int face = Math.abs(dy) > Math.hypot(dx, dz) ? dy > 0 ? 0 : 1 : Math.abs(dx) > Math.abs(dz) ? dx > 0 ? 4 : 5
                : dz > 0 ? 2 : 3;
        out.send(C_PLAYER_ACTION, new Buf().writeVarInt(0).writePosition14(x, y, z).writeByte(face).writeVarInt(number));
        ModernBuilder.swing(out);
        digs++;
    }

    @Override
    public float yaw(int tick, float now) {
        return yaw;
    }

    @Override
    public float pitch(int tick, float now) {
        return pitch;
    }

    @Override
    public ModernClient.Move move(int tick) {
        return feet == null ? null : new ModernClient.Move(feet[0], feet[1], feet[2], true, false);
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }
}
