package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.PlayerEvents.TickListener;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;

/** The movement keys a 1.21.2+ client reports ({@link ConnectionEvents#clientInput}). */
public final class KeyInput {

    /**
     * Whose keys the last {@link PlayerContext#clientInput} since that S07 shows: none came, one of the two players',
     * the new one's.
     */
    private byte respawnInput;
    private static final byte INPUT_NONE = 0;
    private static final byte INPUT_EITHER = 1;
    private static final byte INPUT_NEW = 2;
    /**
     * {@link PlayerContext#clientInput}: the keys ({@code InputKeys}) held, whether they are reported, and the packets
     * so far.
     */
    private int inputKeys;
    /** {@link #inputKeysThroughout}: the keys of every input state since the last tick-ending flying packet (AND). */
    private int inputKeysThroughout;
    private boolean inputReported;
    /** The keys came from the player before or after a respawn that keeps none: known again with the next input. */
    private boolean inputUnsure;
    private long inputPackets;

    /** {@code respawnsPending}: respawns written that the client has not certainly processed. */
    void onInput(int flags, int respawnsPending, int protocol, SelfState self) {
        boolean state = (flags & InputKeys.STATE) != 0;
        inputReported = true;
        if (!state && respawnsPending > 0 && respawnInput != INPUT_NEW) {
            // A client sends its keys only when they change: the same ones again are a new player's first. With two
            // respawns on the way they may be the first one's, and so they may right after one that left them unsure.
            respawnInput = respawnsPending == 1 && !inputUnsure && (flags & InputKeys.ALL) == inputKeys ? INPUT_NEW
                    : INPUT_EITHER;
        }
        inputUnsure = false;
        inputKeys = flags & InputKeys.ALL;
        if (state) {
            inputKeysThroughout = inputKeys;
            return;
        }
        if (protocol >= Protocols.V1_21_6) {
            // ViaVersion makes a sneak action of the key only where it differs from what it holds, and it forgets that
            // with every respawn packet (SneakStorage).
            self.onShiftKey((flags & InputKeys.SHIFT) != 0);
        }
        inputPackets++;
        inputKeysThroughout &= inputKeys;
    }

    /** An {@code S07} is written; {@code first}: no other one waits. */
    void respawnWritten(boolean first) {
        if (first) {
            respawnInput = INPUT_NONE;
        } else if (respawnInput == INPUT_NEW) {
            respawnInput = INPUT_EITHER; // the keys of a player that this packet replaces
        }
    }

    /** The client's new player has sent no keys (LocalPlayer.lastSentInput): none are held until it sends some. */
    void newPlayer() {
        if (respawnInput == INPUT_NONE) {
            inputKeys = 0;
            inputKeysThroughout = 0;
        } else {
            inputUnsure = respawnInput == INPUT_EITHER && inputKeys != 0;
        }
    }

    /** After the tick listeners. */
    void nextTick() {
        inputKeysThroughout = inputKeys;
    }

    /** The translator reports the keys at all; {@link #inputReported} also asks whether the last ones are known. */
    boolean everReported() {
        return inputReported;
    }

    boolean unsure() {
        return inputUnsure;
    }

    /**
     * The translator reports this 1.21.2+ client's keys ({@link PlayerContext#clientInput}): {@link #inputKeys} are
     * exact. False while it is open whether the last ones were the player's before a respawn that kept none.
     */
    public boolean inputReported() {
        return inputReported && !inputUnsure;
    }

    /**
     * The keys ({@code InputKeys} bits) of the last {@link PlayerContext#clientInput}: at a flying packet, the keys of
     * its tick (the input of a tick precedes its movement packet and holds until the next). 0 when not
     * {@link #inputReported}.
     */
    public int inputKeys() {
        return inputKeys;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: the keys held in every input state since the previous
     * tick-ending flying packet, that one's included (the AND). A key missing here was up in some tick of the span,
     * also in a tick without a flying packet of its own (a use rotation that was the tick's only one,
     * {@link UseTicks#useTicks}).
     */
    public int inputKeysThroughout() {
        return inputKeysThroughout;
    }

    /** {@link PlayerContext#clientInput} packets so far (not the state records at the start of a stream). */
    public long inputPackets() {
        return inputPackets;
    }
}
