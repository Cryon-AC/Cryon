package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.killaura.TriggerTrapChecks;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Random;

/**
 * What the plugin does with {@link TriggerTrapChecks}: draws a lot each tick, shows the trap and takes it back; and what a
 * client does with it, whoever plays: a click with the crosshair on it hits it, and a triggerbot clicks by itself. Stands
 * between a simulated or recorded connection and its {@link PlayerContext} ({@link #events}).
 */
public final class TrapServer implements InvocationHandler {

    /** Server ticks a trap stays, as in the plugin. */
    private static final int STAYS = 4;
    /** Transactions closer than this belong to one server tick. */
    private static final long TICK = 35_000_000L;

    private final PlayerContext player;
    private final TriggerTrapChecks trap;
    private final Random random;
    private int id = 1_000_000;
    private int left;
    private long lastTick = Long.MIN_VALUE / 2;

    private int fewest = -1;
    private int most;
    private int wait;
    private int on;
    private boolean swung;
    private boolean attacked;
    private int bites;
    private int touches;
    private int stolen;

    public TrapServer(PlayerContext player, TriggerTrapChecks trap, long seed) {
        this.player = player;
        this.trap = trap;
        this.random = new Random(seed);
    }

    /** The client runs a triggerbot that waits {@code fewest} to {@code most} ticks on a player before it clicks. */
    public TrapServer triggerbot(int fewest, int most) {
        this.fewest = fewest;
        this.most = most;
        this.wait = fewest + random.nextInt(most - fewest + 1);
        return this;
    }

    /** To feed the connection to instead of its {@link PlayerContext}. */
    public ConnectionEvents events() {
        return (ConnectionEvents) Proxy.newProxyInstance(TrapServer.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, this);
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        before(method.getName(), args);
        try {
            return method.invoke(player, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /** Right before {@code event} reaches the player's context. */
    public void before(String event, Object[] args) {
        if (event.equals("serverTransaction") && (Integer) args[1] == 0 && !(Boolean) args[3]) {
            long nanos = (Long) args[0];
            if (nanos - lastTick > TICK) {
                lastTick = nanos;
                tick(nanos);
            }
        } else if (event.equals("clientSwing")) {
            swung = true;
        } else if (event.equals("clientAttack")) {
            attacked = true;
        } else if (event.equals("clientFlying")) {
            boolean turned = (Boolean) args[5];
            clientTick((Long) args[0], turned ? (Float) args[6] : player.self().yaw(),
                    turned ? (Float) args[7] : player.self().pitch());
        }
    }

    private void tick(long nanos) {
        if (left > 0 && (--left == 0 || trap.inTheWay(player))) {
            left = 0;
            player.serverDecoy(nanos, ConnectionEvents.DECOY_GONE, id, -1, 0);
        }
        double chance = trap.chance();
        if (chance > 0D) {
            player.serverDecoy(nanos, ConnectionEvents.DECOY_LOT, 0, -1, 0);
        }
        if (chance > 0D && random.nextDouble() < chance && trap.fits(player, chance)) {
            player.serverDecoy(nanos, ConnectionEvents.DECOY_UNSEEN, ++id, -1, 0);
            left = STAYS;
        }
    }

    private void clientTick(long nanos, float yaw, float pitch) {
        TrackedPlayer decoy = player.decoys().get(id);
        boolean there = decoy != null && decoy.branchCount() > 0
                && decoy.spawnedOnClient(player.latency().ackedSequence());
        if (there && touches(decoy)) {
            touches++;
        }
        boolean meets = there && meets(decoy, yaw, pitch);
        if (meets && attacked) {
            stolen++;
        }
        if (meets) {
            boolean bites = fewest >= 0 && on++ >= wait;
            if (bites && !swung) {
                player.clientSwing(nanos);
            }
            if (bites || swung && !attacked) {
                player.clientHiddenAttack(nanos, id);
                this.bites++;
                if (left > 0) {
                    left = 0;
                    player.serverDecoy(nanos, ConnectionEvents.DECOY_GONE, id, -1, 0);
                }
            }
        } else {
            on = 0;
            wait = fewest < 0 ? 0 : fewest + random.nextInt(most - fewest + 1);
        }
        swung = false;
        attacked = false;
    }

    /** Close enough for the client to push its player away. */
    private boolean touches(TrackedPlayer decoy) {
        return Math.abs(player.self().x() - decoy.serverX()) < 0.8D && Math.abs(player.self().z() - decoy.serverZ()) < 0.8D
                && Math.abs(player.self().y() - decoy.serverY()) < 1.8D;
    }

    private boolean meets(TrackedPlayer decoy, float yaw, float pitch) {
        double cos = Math.cos(Math.toRadians(pitch));
        double[] eye = {player.self().x(), player.self().eyeY(), player.self().z()};
        double[] look = {-Math.sin(Math.toRadians(yaw)) * cos, -Math.sin(Math.toRadians(pitch)),
                Math.cos(Math.toRadians(yaw)) * cos};
        double[] low = {decoy.serverX() - 0.4D, decoy.serverY() - 0.1D, decoy.serverZ() - 0.4D};
        double[] high = {decoy.serverX() + 0.4D, decoy.serverY() + 1.9D, decoy.serverZ() + 0.4D};
        double enters = 0D;
        double leaves = 3D;
        for (int axis = 0; axis < 3; axis++) {
            double a = (low[axis] - eye[axis]) / look[axis];
            double b = (high[axis] - eye[axis]) / look[axis];
            enters = Math.max(enters, Math.min(a, b));
            leaves = Math.min(leaves, Math.max(a, b));
        }
        return enters <= leaves;
    }

    /** Clicks at the trap. */
    public int bites() {
        return bites;
    }

    /** The player's own hits on somebody else that it may have stood before. */
    public int stolen() {
        return stolen;
    }

    /** Client ticks in which it pushed the player: there should be none. */
    public int touches() {
        return touches;
    }
}
