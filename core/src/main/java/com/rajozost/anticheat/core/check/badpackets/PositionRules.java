package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * The client's {@code positionUpdateTicks}: BadPacketsE, too many flying packets in a row without a position, and L, a
 * position sent although it had not moved and none was due.
 */
final class PositionRules {

    /** E: {@code positionUpdateTicks >= 20} sends a position, so at most 20 ticks in a row omit it. */
    private static final int MAX_NO_POSITION_TICKS = 21;
    /** L: {@code positionUpdateTicks >= 20} sends the position even when it did not move. */
    private static final int FORCED_POSITION_TICKS = 20;

    private final PacketRule missing;
    private final PacketRule needless;
    private int withoutPosition;
    // The last position a tick-ending flying packet sent, and the ticks since.
    private boolean sentKnown;
    /**
     * On a client that skips idle ticks: every span since the last sent position was proven one tick, so the packets
     * count its ticks exactly. A skipped or unproven tick leaves the count unknown until the next position.
     */
    private boolean sentExact;
    private double sentX;
    private double sentY;
    private double sentZ;
    private int ticksSinceSent;

    PositionRules(PacketRule missing, PacketRule needless) {
        this.missing = missing;
        this.needless = needless;
    }

    /** A flying packet; {@code still}: riding or teleported, so its position says nothing. */
    void onTick(PlayerContext player, boolean oneTick, boolean maybeUse, boolean still) {
        boolean position = player.self().positionExact();
        missing.pass();
        if (position || still || player.tickEndAlone()) {
            withoutPosition = 0;
        } else if (++withoutPosition >= MAX_NO_POSITION_TICKS) {
            withoutPosition = 0;
            missing.fail(player, MAX_NO_POSITION_TICKS + " movement packets in a row without a position");
        }
        if (still) {
            sentKnown = false;
            return;
        }
        ticksSinceSent++;
        sentExact &= oneTick;
        // A use rotation sends the position without moving xLast or positionReminder: not judged, and the client's own
        // next position compares with the one before it (a forced one at positionReminder 20 comes after
        // FORCED_POSITION_TICKS here too).
        if (position && !maybeUse) {
            if (sentKnown && sentExact) {
                judgeNeed(player);
            }
            sentKnown = true;
            sentExact = true;
            sentX = player.self().x();
            sentY = player.self().y();
            sentZ = player.self().z();
            ticksSinceSent = 0;
        }
    }

    /** L: a position sent without moving 0.03 (1.18.2+: 2.0E-4) before positionUpdateTicks reached 20. */
    private void judgeNeed(PlayerContext player) {
        SelfState self = player.self();
        double dx = self.x() - sentX;
        double dy = self.y() - sentY;
        double dz = self.z() - sentZ;
        double moved = dx * dx + dy * dy + dz * dz;
        boolean needed = moved > Protocols.movementThresholdSquared(player.protocol())
                || ticksSinceSent >= FORCED_POSITION_TICKS;
        needless.judge(player, needed ? null : String.format("sent a position %.6f from the last one after %d ticks "
                        + "(the client leaves out moves within %s for %d ticks)", Math.sqrt(moved), ticksSinceSent,
                Protocols.movementThreshold(player.protocol()), FORCED_POSITION_TICKS));
    }
}
