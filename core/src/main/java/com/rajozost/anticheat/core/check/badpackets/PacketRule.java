package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;

/** One rule about a packet the client never sends: a failure is a proof, and the second within the decay confirms. */
final class PacketRule {

    private static final double WEIGHT = 2.0D;

    final SubCheck check;
    /** Packets or ticks that had what the rule needs to judge. */
    long judged;

    PacketRule(SubCheck check) {
        this.check = check;
    }

    void count() {
        judged++;
    }

    void pass() {
        check.pass();
    }

    /** A failure that the arrival times tell and nothing proves: the third within the decay confirms. */
    void failByTiming(PlayerContext player, String detail) {
        check.failWeighted(player, WEIGHT / 2.0D, 1.0D, detail);
    }

    void fail(PlayerContext player, String detail) {
        check.failWeighted(player, WEIGHT, 1.0D, detail);
    }

    /** Judges one packet: {@code wrong} says what no client sends, or null. */
    void judge(PlayerContext player, String wrong) {
        judged++;
        if (wrong == null) {
            check.pass();
        } else {
            fail(player, wrong);
        }
    }
}
