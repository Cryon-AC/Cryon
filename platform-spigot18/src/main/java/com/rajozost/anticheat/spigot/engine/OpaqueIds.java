package com.rajozost.anticheat.spigot.engine;

/** 1.8's blocks nobody sees through: whole and opaque in every state. */
public final class OpaqueIds {

    private static final int[] IDS = {
        1, 2, 3, 4, 5, 7, 12, 13, 14, 15, 16, 17, 162, 19, 21, 22, // stone, grass, dirt, planks, bedrock, sand, ores, logs
        23, 158, 24, 179, 25, 35, 41, 42, 43, 125, 181, 45, 46, 47, // dispenser, sandstone, wool, double slabs, bricks
        48, 49, 56, 57, 58, 61, 62, 73, 74, 174, 80, 82, 172, 159, // obsidian, workbench, furnaces, redstone ore, clay
        84, 86, 91, 103, 87, 89, 169, 97, 98, 99, 100, 110, 112, // jukebox, pumpkins, melon, nether, stone bricks, mycelium
        121, 123, 124, 129, 133, 153, 155, 152, 173, 170, 168}; // end stone, redstone lamps, quartz, hay, prismarine

    private static final boolean[] OPAQUE = new boolean[4096];

    static {
        for (int id : IDS) {
            OPAQUE[id] = true;
        }
    }

    private OpaqueIds() {
    }

    public static boolean holds(int id) {
        return id >= 0 && id < OPAQUE.length && OPAQUE[id];
    }
}
