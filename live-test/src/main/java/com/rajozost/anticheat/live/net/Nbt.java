package com.rajozost.anticheat.live.net;

/** Steps over NBT that the bots do not read. */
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
