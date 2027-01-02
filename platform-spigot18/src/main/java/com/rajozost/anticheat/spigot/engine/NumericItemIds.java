package com.rajozost.anticheat.spigot.engine;

import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateType;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;
import com.rajozost.anticheat.core.ConnectionEvents;

/**
 * The numeric id of a modern item by its name: 1.8's, 1.9-1.12's for an item new there, {@code ConnectionEvents.ITEM_*}
 * for a newer one. For tables built at startup, from PacketEvents' own, which it loads on every modern server anyway.
 */
public final class NumericItemIds {

    private NumericItemIds() {
    }

    /** {@code name}: the key without its namespace ({@code diamond_sword}). */
    public static int of(String name) {
        switch (name) {
            case "respawn_anchor":
                return ConnectionEvents.ITEM_RESPAWN_ANCHOR;
            case "wind_charge":
                return ConnectionEvents.ITEM_WIND_CHARGE;
            case "enchanted_golden_apple": // data values of one 1.12 item
                return 322;
            case "player_head":
            case "zombie_head":
            case "creeper_head":
            case "wither_skeleton_skull":
            case "dragon_head":
                return 397;
            default:
                if (name.endsWith("_spear")) {
                    return ConnectionEvents.ITEM_SPEAR;
                }
                break;
        }
        ItemType type = ItemTypes.getByName("minecraft:" + name);
        int id = type == null ? -1 : type.getId(ClientVersion.V_1_12);
        if (id >= 0) {
            return id;
        }
        // A colour or a kind of wood has no 1.12 item of its own there, but its block has a 1.12 state.
        StateType block = StateTypes.getByName(name);
        int state = block == null ? 0 : WrappedBlockState.getDefaultState(ClientVersion.V_1_12, block).getGlobalId();
        return state > 0 ? state >>> 4 : ConnectionEvents.ITEM_MODERN;
    }
}
