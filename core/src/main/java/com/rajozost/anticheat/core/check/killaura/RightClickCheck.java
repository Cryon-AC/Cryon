package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.combat.HitPoints;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * AutoBlockD: a right click on an entity that vanilla does not make ("interact" auto block): not the pair {@code
 * INTERACT_AT}, {@code INTERACT} directly after each other, a hit point no box gives ({@link InteractVector}), or one
 * while an item is surely in use or in the tick of its release ({@link UseCheck}).
 */
final class RightClickCheck {

    private static final int NO_AT = 1;
    private static final int POINT = 2;
    private static final int NO_INTERACT = 4;
    private static final int RELEASE = 8;
    private static final int USING = 16;

    private final SubCheck check;

    // The right clicks of the current tick.
    private int count;
    private final int[] flags = new int[KillAuraChecks.MAX_TICK_ATTACKS];
    private final int[] targets = new int[KillAuraChecks.MAX_TICK_ATTACKS];
    private final float[] points = new float[3 * KillAuraChecks.MAX_TICK_ATTACKS];

    /** The INTERACT_AT still waiting for its INTERACT, or -1: its target, packet, and which right click it is. */
    private int openAt = -1;
    private long openPacket;
    private int openClick;
    private boolean openPair;

    RightClickCheck(SubCheck check) {
        this.check = check;
    }

    void onInteract(PlayerContext player, int entity, boolean at, float x, float y, float z, UseCheck uses) {
        long packet = player.clientPackets();
        if (!at && openAt == entity && packet == openPacket + 1) {
            openAt = -1; // the INTERACT of the right click its INTERACT_AT started
            return;
        }
        boolean late = !at && openAt == entity;
        closeOpenAt();
        if (late || count == flags.length) {
            return; // late: judged with its INTERACT_AT, not directly after it
        }
        TrackedPlayer target = player.entities().get(entity);
        // 1.7 sends no INTERACT_AT (ViaRewind passes its INTERACT on as it is).
        boolean pairs = !player.legacyClient() && !player.translation().oneRightClick();
        double rounding = player.translation().hitPointRounding(x, y, z);
        // A ray may begin inside a box: a spear's does 2 blocks from the eye. MisplaceA judges such a point.
        boolean inside = at && target != null && (!player.self().hasPosition()
                || player.hand().spearTick() == player.self().tick()
                || HitPoints.eyeMayBeInMovedBox(player.self().baseX(), player.self().baseZ(), target));
        boolean madeUp = at && target != null
                && InteractVector.madeUp(player.protocol(), target, x, y, z, rounding, inside);
        int i = count++;
        flags[i] = (at || !pairs ? 0 : NO_AT) | (madeUp ? POINT : 0) | (uses.released() ? RELEASE : 0)
                | (uses.surely(player) ? USING : 0);
        targets[i] = entity;
        points[3 * i] = x;
        points[3 * i + 1] = y;
        points[3 * i + 2] = z;
        if (at) {
            openAt = entity;
            openPacket = packet;
            openClick = i;
            openPair = target != null && pairs;
        }
    }

    /** The open INTERACT_AT got no INTERACT directly after it: a failure if it was on a player. */
    private void closeOpenAt() {
        if (openAt >= 0 && openPair) {
            flags[openClick] |= NO_INTERACT;
        }
        openAt = -1;
    }

    void onRelease() {
        for (int i = 0; i < count; i++) {
            flags[i] |= RELEASE;
        }
    }

    /** {@code oneTick}: the span was surely one tick, so what a release forbids in its own tick holds for all of it. */
    void onTick(PlayerContext player, boolean unknown, boolean oneTick, UseCheck uses) {
        closeOpenAt();
        // A spectator or a camera elsewhere: what is in use is not sure; the packets still are.
        int judged = NO_AT | POINT | NO_INTERACT | (unknown ? 0 : USING) | (unknown || !oneTick ? 0 : RELEASE);
        for (int i = 0; i < count; i++) {
            check.judged++;
            int wrong = flags[i] & judged;
            if (wrong == 0) {
                check.pass();
            } else {
                check.fail(player, 1.0D, "right click on #" + targets[i] + ":" + reasons(i, wrong, uses));
            }
        }
        count = 0;
    }

    private String reasons(int i, int wrong, UseCheck uses) {
        String point = String.format(", hit point (%.4f, %.4f, %.4f) not on its hitbox", points[3 * i],
                points[3 * i + 1], points[3 * i + 2]);
        return (((wrong & NO_AT) != 0 ? ", INTERACT without INTERACT_AT directly before it" : "")
                + ((wrong & POINT) != 0 ? point : "")
                + ((wrong & NO_INTERACT) != 0 ? ", INTERACT_AT without INTERACT directly after it" : "")
                + ((wrong & RELEASE) != 0 ? ", in the tick of an item release"
                : (wrong & USING) != 0 ? "," + uses.using() : "")).substring(1);
    }
}
