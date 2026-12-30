package com.rajozost.anticheat.live.net;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Steps over NBT that the bots do not read, and reads the enchantments of an item's. */
public final class Nbt {
    private Nbt() {
    }

    public static void skip(Buf in, boolean namedRoot) {
        int type = in.readUnsignedByte();
        if (type == 0) {
            return;
        }
        if (namedRoot) {
            in.skip(in.readUnsignedShort());
        }
        payload(in, type);
    }

    /** The enchantments in the root of an item of 1.20.4 or older, by name without a namespace; none without a root. */
    static Map<String, Integer> enchantments(Buf in, boolean namedRoot) {
        Map<String, Integer> found = new HashMap<>();
        if (in.readUnsignedByte() == 0) {
            return found;
        }
        if (namedRoot) {
            in.skip(in.readUnsignedShort());
        }
        for (int type = in.readUnsignedByte(); type != 0; type = in.readUnsignedByte()) {
            if (!string(in).equals("Enchantments") || type != 9) {
                payload(in, type);
                continue;
            }
            in.readByte();
            for (int n = in.readInt(); n > 0; n--) {
                String id = "";
                int level = 0;
                for (int field = in.readUnsignedByte(); field != 0; field = in.readUnsignedByte()) {
                    String name = string(in);
                    if (field == 8 && name.equals("id")) {
                        id = string(in).replaceFirst("^minecraft:", ""); // ViaBackwards leaves it out
                    } else if (field == 2 && name.equals("lvl")) {
                        level = in.readShort();
                    } else {
                        payload(in, field);
                    }
                }
                found.put(id, level);
            }
        }
        return found;
    }

    private static String string(Buf in) {
        int length = in.readUnsignedShort();
        String s = new String(in.array(), in.readerIndex(), length, StandardCharsets.UTF_8);
        in.skip(length);
        return s;
    }

    private static void payload(Buf in, int type) {
        switch (type) {
            case 1:
                in.skip(1);
                break;
            case 2:
                in.skip(2);
                break;
            case 3:
            case 5:
                in.skip(4);
                break;
            case 4:
            case 6:
                in.skip(8);
                break;
            case 7:
                in.skip(in.readInt());
                break;
            case 8:
                in.skip(in.readUnsignedShort());
                break;
            case 9: {
                int et = in.readUnsignedByte();
                int n = in.readInt();
                for (int i = 0; i < n; i++) {
                    payload(in, et);
                }
                break;
            }
            case 10:
                while (true) {
                    int t = in.readUnsignedByte();
                    if (t == 0) {
                        return;
                    }
                    in.skip(in.readUnsignedShort());
                    payload(in, t);
                }
            case 11:
                in.skip(4 * in.readInt());
                break;
            case 12:
                in.skip(8 * in.readInt());
                break;
            default:
                throw new IllegalStateException("bad NBT tag " + type);
        }
    }
}
