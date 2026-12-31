package com.rajozost.anticheat.core.check.client;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code minecraft:mod_list}, which a 26.4.1 client sends by itself after its brand ({@code ModListPayload}): every mod's
 * id with up to 32 properties. The game without mods sends an empty one; a mod loader fills it in.
 */
final class ModList {

    static final String CHANNEL = "minecraft:mod_list";
    private static final int MAX_MODS = 8192;
    private static final int MAX_ID = 256;
    private static final int MAX_PROPERTIES = 32;
    private static final int MAX_PROPERTY = 128 * 3;

    private ModList() {
    }

    /** The ids, or null when it is not what the game writes. */
    static List<String> read(byte[] data) {
        if (data == null) {
            return null;
        }
        int[] pos = {0};
        int count = PayloadText.readVarInt(data, pos);
        if (count < 0 || count > MAX_MODS) {
            return null;
        }
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String id = PayloadText.readString(data, pos, MAX_ID);
            int properties = id == null ? -1 : PayloadText.readVarInt(data, pos);
            if (properties < 0 || properties > MAX_PROPERTIES) {
                return null;
            }
            for (int p = 0; p < 2 * properties; p++) {
                if (PayloadText.readString(data, pos, MAX_PROPERTY) == null) {
                    return null;
                }
            }
            ids.add(id);
        }
        return pos[0] == data.length ? ids : null;
    }
}
