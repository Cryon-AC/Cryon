package com.rajozost.anticheat.live;

/** Paper's own anti-xray as its documentation sets it up for the overworld, one engine mode a server. */
public enum AntiXray {
    OFF(0, false),
    HIDE(1, false),
    NOISE(2, false),
    NOISE_AND_AIR(2, true),
    LAYERS(3, false);

    private static final String ORES = "copper_ore, deepslate_copper_ore, raw_copper_block, diamond_ore,"
            + " deepslate_diamond_ore, gold_ore, deepslate_gold_ore, iron_ore, deepslate_iron_ore, raw_iron_block,"
            + " lapis_ore, deepslate_lapis_ore, redstone_ore, deepslate_redstone_ore";
    private static final String GROUND = "chest, amethyst_block, andesite, budding_amethyst, calcite, coal_ore,"
            + " deepslate_coal_ore, deepslate, diorite, dirt, emerald_ore, deepslate_emerald_ore, granite, gravel,"
            + " oak_planks, smooth_basalt, stone, tuff";

    private final int mode;
    private final boolean air;

    AntiXray(int mode, boolean air) {
        this.mode = mode;
        this.air = air;
    }

    TestServer on(TestServer server) {
        return server.file("config/paper-world-defaults.yml", "anticheat:\n  anti-xray:\n"
                + "    enabled: " + (mode > 0) + "\n"
                + "    engine-mode: " + Math.max(1, mode) + "\n"
                + "    hidden-blocks: [" + (air ? "air, " : "") + ORES + (mode == 1 ? ", coal_ore, emerald_ore" : "") + "]\n"
                + "    lava-obscures: false\n"
                + "    max-block-height: 64\n"
                + "    replacement-blocks: [" + (mode < 2 ? "" : GROUND) + "]\n"
                + "    update-radius: 2\n"
                + "    use-permission: false\n");
    }
}
