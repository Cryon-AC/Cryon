package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.SECOND;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.latency.SocketAcks;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * BacktrackH: the client ran ticks without the server's packets that its machine already had ({@link SocketAcks}).
 *
 * <p>A client handles everything it has received at the start of each frame, before the frame's ticks. So an answer that
 * comes after a tick that was due well after the client's machine had the transaction was held back inside the client: no
 * line can do it. A lost packet, Wi-Fi or a full line delay the acknowledgement as much as the packet, and the tick's due
 * time does not move with its arrival. So it needs neither a low ping nor a calm line.
 *
 * <p>What is left is a client whose network thread falls behind (chunks to unpack, a full CPU) and a program on the
 * player's own machine that takes the connection over (an accelerator, a virus scanner). Neither waits for a fight, so
 * a second with such an answer counts against how often the player has them out of combat ({@link FightHolds}).
 */
final class UnreadTicks {

    private final SubCheck check;
    private final FightHolds rate;
    /** The last answer that counted: one a second does. */
    private long counted = Stamps.NEVER;

    UnreadTicks(SubCheck check, FightHolds rate) {
        this.check = check;
        this.rate = rate;
    }

    /**
     * True if the client ran a tick without own transaction {@code sequence}, just answered, which its machine had: one
     * hold, seen for itself. False if that machine is not known to be the player's: behind another one a packet can be
     * lost.
     */
    static boolean ranWithout(SocketAcks socket, long sequence) {
        long held = socket.direct() ? socket.unreadNanos(sequence) : Stamps.NEVER;
        return held != Stamps.NEVER && held > socket.marginNanos();
    }

    void onAnswer(PlayerContext player, long sequence, long nanos) {
        long held = player.socket().unreadNanos(sequence);
        long margin = player.socket().marginNanos() + player.socket().behindNanos()
                + (long) (check.settings().margin * MS);
        if (held == Stamps.NEVER || held <= margin || counted != Stamps.NEVER && nanos - counted < SECOND) {
            return;
        }
        counted = nanos;
        if (!rate.inCombat(player.socket().receivedNanos(sequence))) {
            rate.addCalm();
            return;
        }
        check.judged++;
        int recent = rate.addCombat(nanos);
        if (rate.tooOften(recent)) {
            check.failWeighted(player, FightHolds.weight(held), held / 1e6, String.format(
                    "ticks ran %.0fms after the server's packets had reached the player's machine, without them;"
                            + " %d of the last %ds of fighting, usually not out of combat",
                    held / 1e6, recent, FightHolds.WINDOW_SECONDS));
        }
    }
}
