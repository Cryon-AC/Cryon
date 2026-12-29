package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Nbt;

/**
 * Chests of 1.12.2, 1.16.5, 1.20.1 and 1.21.4: their window packets in the 1.8 layout and a click in the release's own.
 * An item keeps its release's id, and one with components is not read: the arenas' chests hold plain blocks.
 */
final class ModernWindows {

    private final int protocol;
    /** 1.17.1+: the newest state id, which a click carries. */
    private volatile int state;

    ModernWindows(int protocol) {
        this.protocol = protocol;
    }

    private boolean states() {
        return protocol >= Protocols.V1_17;
    }

    private int window(Buf in) {
        return protocol >= Protocols.V1_21_2 ? in.readVarInt() : in.readUnsignedByte();
    }

    Buf open(Buf in) {
        if (protocol == ModernBot.V1_12_2) {
            return in; // the 1.8 layout
        }
        int window = in.readVarInt();
        int rows = in.readVarInt() + 1; // minecraft:generic_9x1 is 0
        return new Buf().writeByte(window).writeString("minecraft:chest").writeString("").writeByte(rows * 9);
    }

    Buf close(Buf in) {
        return new Buf().writeByte(window(in));
    }

    /** Every slot of a window, or null for the player's own (the bots know what they were given). */
    Buf content(Buf in) {
        int window = window(in);
        if (states()) {
            state = in.readVarInt();
        }
        if (window == 0) {
            return null;
        }
        int n = states() ? in.readVarInt() : in.readShort();
        Buf out = new Buf().writeByte(window).writeShort(n);
        for (int i = 0; i < n; i++) {
            item(in, out);
        }
        return out;
    }

    Buf slot(Buf in) {
        int window = states() ? window(in) : in.readByte();
        if (states()) {
            state = in.readVarInt();
        }
        return window == 0 || window == -1 || window == 255 ? null
                : item(in, new Buf().writeByte(window).writeShort(in.readShort()));
    }

    /** A click in the 1.8 layout as this release sends it. */
    Buf click(Buf in) {
        int window = in.readByte();
        int slot = in.readShort();
        int button = in.readByte();
        int action = in.readShort();
        int mode = in.readByte();
        int[] item = in.readItem();
        Buf out = new Buf();
        if (!states()) {
            out.writeByte(window).writeShort(slot).writeByte(button).writeShort(action).writeVarInt(mode);
            return write(item, out);
        }
        if (protocol >= Protocols.V1_21_2) {
            out.writeVarInt(window);
        } else {
            out.writeByte(window);
        }
        out.writeVarInt(state).writeShort(slot).writeByte(button).writeVarInt(mode);
        out.writeVarInt(1).writeShort(slot); // the slots it changed: the bots tell the one they emptied
        int[] nothing = {-1, 0, 0};
        return write(nothing, write(nothing, out));
    }

    private Buf item(Buf in, Buf out) {
        if (protocol == ModernBot.V1_12_2) {
            int[] item = in.readItem();
            return item[0] < 0 ? out.writeShort(-1) : out.writeItem(item[0], item[1], item[2]);
        }
        int count = 0;
        int id = -1;
        if (protocol >= Protocols.V1_20_5) {
            count = in.readVarInt();
            if (count > 0) {
                id = in.readVarInt();
                if (in.readVarInt() + in.readVarInt() > 0) {
                    throw new IllegalStateException("an item with components");
                }
            }
        } else if (in.readBoolean()) {
            id = in.readVarInt();
            count = in.readByte();
            Nbt.skip(in, true);
        }
        return id < 0 ? out.writeShort(-1) : out.writeItem(id, count, 0);
    }

    private Buf write(int[] item, Buf out) {
        if (protocol == ModernBot.V1_12_2) {
            return item[0] < 0 ? out.writeShort(-1) : out.writeItem(item[0], item[1], item[2]);
        }
        if (protocol >= Protocols.V1_20_5) {
            return item[0] < 0 ? out.writeVarInt(0) : out.writeVarInt(item[1]).writeVarInt(item[0]).writeVarInt(0)
                    .writeVarInt(0);
        }
        return item[0] < 0 ? out.writeBoolean(false)
                : out.writeBoolean(true).writeVarInt(item[0]).writeByte(item[1]).writeByte(0);
    }
}
