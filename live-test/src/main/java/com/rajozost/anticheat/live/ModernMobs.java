package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.live.net.Buf;

import java.util.Map;
import java.util.TreeMap;

/** The mobs the bots know, and their size and age, in the numbers of 1.12.2, 1.16.5, 1.20.1 and 1.21.4. */
final class ModernMobs {

    /** {@code EntityType} registry ids of zombie, slime, cow, chicken (vanilla's {@code registries.json} report). */
    private static final int[][] IDS = {
        {RemoteMob.ZOMBIE, RemoteMob.SLIME, RemoteMob.COW, RemoteMob.CHICKEN}, // 1.12.2 kept the old ids
        {102, 75, 11, 9},
        {118, 88, 18, 15},
        {143, 110, 28, 25},
    };
    private static final int[] IDS_18 = IDS[0];

    private ModernMobs() {
    }

    /** The 1.8 id of a type, or -1 for one the bots do not know. */
    static int type18(int protocol, int type) {
        int[] ids = IDS[protocol == ModernBot.V1_12_2 ? 0 : protocol == ModernBot.V1_16_5 ? 1
                : protocol == ModernBot.V1_20_1 ? 2 : 3];
        for (int i = 0; i < ids.length; i++) {
            if (ids[i] == type) {
                return IDS_18[i];
            }
        }
        return -1;
    }

    /** The first index of a mob's own class: a slime's size, an animal's or a zombie's baby flag. */
    private static int ownIndex(int protocol) {
        return protocol >= Protocols.V1_17 ? 16 : protocol >= Protocols.V1_15 ? 15 : protocol >= Protocols.V1_14 ? 14 : 12;
    }

    /** A metadata packet's entries of a mob, in the 1.8 layout ({@link RemoteMob}). */
    static Buf metadata(int protocol, int type18, Buf in, Buf out) {
        Object own = read(protocol, in).get(ownIndex(protocol));
        if (type18 == RemoteMob.SLIME && own instanceof Integer) {
            out.writeByte(16).writeByte((Integer) own);
        } else if (own instanceof Boolean) {
            out.writeByte(12).writeByte(!(Boolean) own ? 0 : type18 == RemoteMob.ZOMBIE ? 1 : -1);
        }
        return out.writeByte(0x7F);
    }

    /** Entries up to the first of a type no mob here has before its own. */
    private static Map<Integer, Object> read(int protocol, Buf in) {
        Map<Integer, Object> entries = new TreeMap<>();
        // 1.13 put the optional text at 5, 1.19.3 the long number at 2.
        boolean longs = protocol >= Protocols.V1_19_3;
        boolean optionalText = protocol >= Protocols.V1_13;
        while (in.readable() > 0) {
            int index = in.readUnsignedByte();
            if (index == 0xFF) {
                break;
            }
            int type = in.readVarInt();
            if (longs && type == 2) {
                in.readVarLong();
                continue;
            }
            type -= longs && type > 2 ? 1 : 0;
            if (type == 0) {
                entries.put(index, in.readByte());
            } else if (type == 1) {
                entries.put(index, in.readVarInt());
            } else if (type == 2) {
                entries.put(index, in.readFloat());
            } else if (type == 3) {
                in.readString();
            } else if (optionalText && type == 5) {
                if (in.readBoolean()) {
                    break; // a name: the arenas' mobs have none
                }
            } else if (type == (optionalText ? 7 : 6)) {
                entries.put(index, in.readBoolean());
            } else if (type == (optionalText ? 10 : 9)) {
                if (in.readBoolean()) {
                    in.readLong();
                }
            } else if (longs && type == 19) {
                in.readVarInt(); // the pose, in 1.19.3-1.20.4
            } else if (protocol < Protocols.V1_19_3 && type == 18) {
                in.readVarInt();
            } else if (protocol >= Protocols.V1_20_5 && type == 17 && in.readVarInt() == 0) {
                continue; // no particles
            } else if (protocol >= Protocols.V1_20_5 && type == 20) {
                in.readVarInt(); // the pose
            } else {
                break;
            }
        }
        return entries;
    }
}
