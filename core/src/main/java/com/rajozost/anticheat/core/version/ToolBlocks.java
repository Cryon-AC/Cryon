package com.rajozost.anticheat.core.version;

/**
 * Which blocks a release stopped asking for a tool ({@code requiresCorrectToolForDrops}): from then on they break more
 * than three times as fast with anything else. All that differs in digging between the releases from 1.20.5 on.
 */
public final class ToolBlocks {

    private ToolBlocks() {
    }

    /** The protocol of the first client that asks for no tool for {@code block} (no namespace); 0 if none did. */
    public static int freeSince(String block) {
        switch (block) {
            case "trial_spawner":
            case "vault":
                return Protocols.V1_21;
            case "bell":
            case "brewing_stand":
            case "ender_chest":
            case "iron_door":
            case "lantern":
            case "soul_lantern":
            case "stone_pressure_plate":
            case "polished_blackstone_pressure_plate":
                return Protocols.V1_21_4;
            default:
                return block.endsWith("copper_door") || block.endsWith("weighted_pressure_plate")
                        ? Protocols.V1_21_4 : 0;
        }
    }

    /** The release that made the block harder than nothing, 0 for all others: before it, it breaks at once. */
    public static int hardSince(String block) {
        return block.startsWith("infested_") ? Protocols.V1_17 : 0;
    }
}
