package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.self.ScreenKeys;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;

/** The movement keys a 1.21.2+ client reports ({@link ConnectionEvents#clientInput}). */
public final class KeyInput {

    /** {@link #strayInput}: the same keys as the last ones, ... */
    public static final int REPEATED = 1;
    /** ... a second packet in one tick, ... */
    public static final int SECOND = 1 << 1;
    /** ... after its tick's movement packet. */
    public static final int LATE = 1 << 2;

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
    private final ScreenKeys behindScreen = new ScreenKeys();
    private final TickEnds ends;
    private int stray;
    /** A packet came since the client's last tick end ({@link TickEnds#read}). */
    private boolean sentInTick;
    /** The next packet may be the first of a new player, which may repeat the keys of the old one. */
    private boolean mayBeFirst = true;

    KeyInput(TickEnds ends) {
        this.ends = ends;
    }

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
        if (!state) {
            stray |= strayAs(!inputUnsure && !mayBeFirst && (flags & InputKeys.ALL) == inputKeys);
            sentInTick = ends.read();
        }
        mayBeFirst = state || respawnsPending > 0;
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

    private int strayAs(boolean repeated) {
        return (repeated ? REPEATED : 0) | (ends.moved() ? LATE : sentInTick ? SECOND : 0);
    }

    /** The client may have a new player from here on: a join, or a respawn written or processed. */
    void mayBeReplaced() {
        mayBeFirst = true;
    }

    /** The client's tick ended ({@link TickEnds}). */
    void endOfTick() {
        sentInTick = false;
    }

    /** The current tick's keys were sent already ({@link TickEnds#read} only): its clicks are over. */
    boolean sentInTick() {
        return sentInTick;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: what no client does with its key packets, of those since
     * the previous tick-ending flying packet ({@link #REPEATED}, {@link #SECOND}, {@link #LATE}).
     */
    public int strayInput() {
        return stray;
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

    /** None were the client's: it is of a release that sends none, and a translator made them up. */
    void forget() {
        inputReported = false;
        inputUnsure = false;
        inputKeys = 0;
        inputKeysThroughout = 0;
        stray = 0;
        sentInTick = false;
        mayBeFirst = true;
    }

    /** After the tick listeners. */
    void nextTick() {
        stray = 0;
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

    /** The keys this client may hold with a screen open. */
    public ScreenKeys behindScreen() {
        return behindScreen;
    }

    /** {@link PlayerContext#clientInput} packets so far (not the state records at the start of a stream). */
    public long inputPackets() {
        return inputPackets;
    }
}
