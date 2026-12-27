package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.function.Supplier;

/**
 * <b>KillAuraL</b>, the last-hit trap: this client alone is shown a copy of the guard it fights
 * ({@link ConnectionEvents#serverDecoy}). The copy waits below the ground; when the guard is about to die it comes up
 * straight behind the guard with a little less health. The mouse-over of a vanilla client picks the guard in front of it;
 * an aura that chooses the weakest entity from its list attacks the copy.
 *
 * <p>The copy follows every tick of this client and every move of the guard, the latter in the same flush, so the client
 * interpolates both alike. A hit on it is judged on every position the client may show the two at ({@link LastHitProof}):
 * when it arrives, whatever the look, and with the look of its tick after that. A hit a vanilla client may have made is
 * never a failure; the platform gives it to the guard ({@link #dropped}).
 *
 * <p>Network thread. Per tick O(1) while a copy is shown, else nothing.
 */
public final class LastHitChecks extends CheckFamily implements PlayerContext.DecoyListener, PlayerContext.TickListener,
        PlayerContext.EntityMoveListener {

    /** The client's side of the copy. Called on the network thread. */
    public interface Client {
        /** Write the copy's move ({@code far}: too far for a relative one; the position is {@link #copyX} and on). */
        void moved(int copyId, int dx, int dy, int dz, boolean far);

        /** The guard only turned: write the same for the copy, so the client restarts the way of both. */
        void turned(int copyId);

        /** The final verdict on one hit. */
        void judged(LastHitVerdict verdict, boolean behind, long nanos);
    }

    /** The farthest a 1.8 relative move goes on one axis, in 1/32 block. */
    private static final int RELATIVE = 127;

    private final SubCheck check = sub(CheckType.KILLAURA_L);
    private final LastHitProof proof;
    private final double[] place = new double[3];
    private Client client;

    private TrackedPlayer copy;
    private int copyId = Integer.MIN_VALUE;
    private int guardId = -1;
    private boolean test;
    private boolean waits;
    private double depth;
    private long hits;
    /** Hits of this tick that wait for its look. */
    private int unsettled;
    private boolean dropped;

    public LastHitChecks(Supplier<CheckConfig> config, ViolationSink sink, EntityWallChecks.Occluders occluders) {
        super(config, sink, CheckType.KILLAURA_L);
        proof = new LastHitProof(occluders);
    }

    public void setClient(Client client) {
        this.client = client;
    }

    // ---- the copy ---------------------------------------------------------------------------------------------------

    /** True while the client is shown a copy. */
    public boolean shown() {
        return copy != null;
    }

    public int guardId() {
        return copy == null ? -1 : guardId;
    }

    /** Whether {@code entityId} is the copy, or was the last one and may still be on the client. */
    public boolean isCopy(PlayerContext player, int entityId) {
        return entityId == copyId && (copy != null || player.decoys().get(entityId) != null);
    }

    /** Where the copy stands, 1/32 block. */
    public int copyX() {
        return copy.serverFixedX();
    }

    public int copyY() {
        return copy.serverFixedY();
    }

    public int copyZ() {
        return copy.serverFixedZ();
    }

    @Override
    public void onDecoy(PlayerContext player, int action, int decoyId, int realId, int value, long nanos) {
        switch (action) {
            case ConnectionEvents.DECOY_WAITS:
            case ConnectionEvents.DECOY_TEST:
                spawn(player, decoyId, realId, action == ConnectionEvents.DECOY_TEST);
                break;
            case ConnectionEvents.DECOY_BEHIND:
            case ConnectionEvents.DECOY_BELOW:
                if (copy != null && decoyId == copyId) {
                    waits = action == ConnectionEvents.DECOY_BELOW;
                    depth = value / 32.0D;
                    follow(player);
                }
                break;
            case ConnectionEvents.DECOY_GONE:
                if (decoyId == copyId) {
                    remove(player);
                }
                break;
            default:
                break;
        }
    }

    private void spawn(PlayerContext player, int decoyId, int realId, boolean staffTest) {
        remove(player);
        if (!LastHitPlace.find(player, realId, 0.0D, true, place)) {
            return;
        }
        player.decoys().onSpawn(decoyId, LastHitPlace.fixed(place[0]), LastHitPlace.fixed(place[1]),
                LastHitPlace.fixed(place[2]), player.latency().sentSequence());
        copy = player.decoys().get(decoyId);
        copyId = decoyId;
        guardId = realId;
        test = staffTest;
        waits = true;
        depth = 0.0D;
        hits = 0;
    }

    private void remove(PlayerContext player) {
        if (copy == null) {
            return;
        }
        player.decoys().onDestroy(copyId, player.latency().sentSequence());
        copy = null;
        if (hits == 0 && !waits && !test) {
            check.pass(settings(CheckType.KILLAURA_L));
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (copy != null) {
            follow(player);
        }
    }

    /** The guard's move is being written: the copy's goes in the same flush, or it would trail it and stick out. */
    @Override
    public void onEntityMove(PlayerContext player, int entityId, long seqBefore, long nanos) {
        if (copy != null && entityId == guardId && !follow(player)) {
            copy.onRotation(player.latency().sentSequence());
            if (client != null) {
                client.turned(copyId);
            }
        }
    }

    /** True if the copy moved. */
    private boolean follow(PlayerContext player) {
        if (!LastHitPlace.find(player, guardId, depth, waits, place)) {
            return false;
        }
        int x = LastHitPlace.fixed(place[0]);
        int y = LastHitPlace.fixed(place[1]);
        int z = LastHitPlace.fixed(place[2]);
        int dx = x - copy.serverFixedX();
        int dy = y - copy.serverFixedY();
        int dz = z - copy.serverFixedZ();
        if (dx == 0 && dy == 0 && dz == 0) {
            return false;
        }
        long sent = player.latency().sentSequence();
        boolean far = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))) > RELATIVE;
        if (far) {
            copy.onTeleport(x, y, z, sent);
        } else {
            copy.onRelativeMove(dx, dy, dz, sent);
        }
        if (client != null) {
            client.moved(copyId, dx, dy, dz, far);
        }
        return true;
    }

    // ---- hits -------------------------------------------------------------------------------------------------------

    /** The last hit on the copy must not reach the server; false: the platform gives it to the guard. */
    public boolean dropped() {
        return dropped;
    }

    @Override
    public void onDecoyHit(PlayerContext player, int decoyId, AttackResult pick, double excess, long nanos) {
        dropped = false;
        if (decoyId != copyId) {
            return;
        }
        hits++;
        TrackedPlayer shown = player.decoys().get(decoyId);
        LastHitVerdict verdict = pick == null || shown.degraded() ? LastHitVerdict.UNJUDGED
                : proof.anyLook(player, shown, guardId, pick);
        if (verdict == LastHitVerdict.HIDDEN) {
            dropped = true;
            settle(player, verdict, nanos);
        } else if (excess > settings(CheckType.REACH_B).margin) {
            dropped = true;
            settle(player, LastHitVerdict.TOO_FAR, nanos);
        } else if (verdict == LastHitVerdict.OPEN) {
            unsettled++;
        } else {
            settle(player, verdict, nanos);
        }
    }

    @Override
    public void onDecoyLook(PlayerContext player, int decoyId, AttackResult pick, long nanos) {
        int n = unsettled;
        unsettled = 0;
        TrackedPlayer shown = player.decoys().get(decoyId);
        if (n == 0) {
            return;
        }
        LastHitVerdict verdict = pick == null || shown == null || shown.degraded() ? LastHitVerdict.UNJUDGED
                : proof.tickLook(player, shown, guardId, pick);
        for (int i = 0; i < n; i++) {
            settle(player, verdict, nanos);
        }
    }

    private void settle(PlayerContext player, LastHitVerdict verdict, long nanos) {
        if (!test) {
            count(player, verdict);
        }
        if (client != null) {
            client.judged(verdict, !waits, nanos);
        }
    }

    private void count(PlayerContext player, LastHitVerdict verdict) {
        CheckSettings s = settings(CheckType.KILLAURA_L);
        if (verdict == LastHitVerdict.OPEN) {
            check.pass(s);
        } else if (verdict.proven() && s.enabled) {
            int by = proof.coveredBy();
            check.fail(player, s, sink, 1.0D, String.format("hit %d on a copy only it was shown: %s", hits,
                    verdict == LastHitVerdict.MISSED ? "no look of the tick reaches it"
                            : (by == guardId ? "the guard" : "player #" + by) + (verdict == LastHitVerdict.HIDDEN
                            ? " takes every line of sight first" : " takes every look of the tick first")));
        }
    }
}
