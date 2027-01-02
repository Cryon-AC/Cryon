package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Every {@link Scene}: each surface, shape and liquid a player of 1.20.5+ moves on, in and through. */
final class Scenes {

    private static final int SIZE = 12;
    private static final int SKY = 28;

    private static final String SIDES = "facing={north|south|east|west}";
    private static final String HALF = "half={top|bottom}";
    private static final String WET = "waterlogged={true|false}";
    private static final String JOINS = "[north={true|false},south={true|false},east={true|false},west={true|false}]";

    static final String[] SOLIDS = {"stone", "glass", "ice", "packed_ice", "blue_ice", "slime_block", "soul_sand",
        "soul_soil", "clay", "honey_block", "mud"};
    static final String[] STAIRS = {
        "oak_stairs[" + SIDES + "," + HALF + ",shape={straight|inner_left|inner_right|outer_left|outer_right}]",
        "stone_slab[type={top|bottom|double}]", "snow[layers={1|2|3|4|5|6|7|8}]"};
    static final String[] THIN = {"oak_fence" + JOINS, "nether_brick_fence" + JOINS, "glass_pane" + JOINS,
        "iron_bars" + JOINS, "oak_fence_gate[" + SIDES + ",open={true|false}]",
        "cobblestone_wall[north={none|low|tall},south={none|low|tall},east={none|low|tall},west={none|low|tall}"
            + ",up={true|false}]"};
    static final String[] DOORS = {"oak_door[" + SIDES + ",half={lower|upper},hinge={left|right},open={true|false}]",
        "oak_trapdoor[" + SIDES + "," + HALF + ",open={true|false}]"};
    static final String[] SHAPES = {"white_carpet", "farmland", "dirt_path", "campfire", "lantern[hanging={true|false}]",
        "cake[bites={0|1|2|3|4|5|6}]", "red_bed[" + SIDES + ",part={head|foot}]", "anvil[" + SIDES + "]",
        "chest[" + SIDES + ",type={single|left|right}]", "ender_chest", "lectern", "stonecutter",
        "grindstone[face={floor|wall|ceiling}," + SIDES + "]", "bell[attachment={floor|ceiling|single_wall|double_wall},"
            + SIDES + "]", "composter[level={0|3|8}]", "cauldron", "hopper[facing={down|north|south|east|west}]",
        "brewing_stand", "end_rod[facing={up|down|north|east}]", "amethyst_cluster[facing={up|down|north|east}]",
        "big_dripleaf[tilt=none," + SIDES + "]", "sculk_sensor", "azalea", "conduit", "turtle_egg[eggs={1|4}]",
        "sea_pickle[pickles={1|4},waterlogged=false]", "decorated_pot", "skeleton_skull", "flower_pot",
        "end_portal_frame[eye={true|false}]", "daylight_detector", "cocoa[age={0|1|2}," + SIDES + "]", "cactus",
        "lily_pad", "chorus_plant", "chorus_flower",
        "dragon_egg", "enchanting_table", "repeater", "candle[candles={1|4}]", "chain[axis={x|y|z}]",
        "respawn_anchor", "sniffer_egg", "cobweb", "ladder[" + SIDES + "]"};
    /** Heights a player walks up. */
    static final String[] HILLS = {"stone_slab[type=bottom]", "oak_stairs[" + SIDES + ",half=bottom,shape=straight]",
        "snow[layers={2|3|4|5|6|7}]", "white_carpet"};
    static final String[] CLIMBS = {"ladder[" + SIDES + "," + WET + "]",
        "vine[north={true|false},south={true|false},east={true|false},west={true|false}]", "cave_vines_plant",
        "twisting_vines_plant", "weeping_vines_plant"};
    static final String[] WATER = {"water[level={0|1|2|3|4|5|6|7}]", "water[level={8|9|15}]", "water",
        "kelp_plant", "seagrass"};
    static final String[] LAVA = {"lava[level={0|0|0|1|2|4|6|7|8}]"};
    static final String[] SLOWING = {"cobweb", "sweet_berry_bush[age={0|1|2|3}]", "powder_snow"};

    /** What a geyser's water may be: some of it lets the gas through, some does not. */
    private static final String[] IN_WATER = {"kelp_plant", "seagrass", "bubble_column[drag=true]",
        "bubble_column[drag=false]", "oak_sign[waterlogged=true]", "oak_fence[waterlogged=true]",
        "stone_slab[type=bottom,waterlogged=true]", "ladder[facing={north|south},waterlogged=true]", "water[level=3]"};
    private static final String[] LIDS = {"water[level=2]", "water[level=8]", "stone_slab[type=top]", "white_carpet",
        "cobweb", "powder_snow", "lava", "oak_fence_gate[open=true]", "oak_trapdoor[open=true]", "stone", "torch",
        "scaffolding[bottom=false,distance=0]", "scaffolding[bottom=true,distance=3]", "honey_block", "ladder"};

    private Scenes() {
    }

    // ---- layouts ----------------------------------------------------------------------------------------------------

    static Scene.Layout floor(int y, String... palette) {
        return (b, r) -> {
            for (int x = -SIZE; x <= SIZE; x++) {
                for (int z = -SIZE; z <= SIZE; z++) {
                    b.put(x, y, z, palette[r.nextInt(palette.length)]);
                }
            }
        };
    }

    /** Columns up to {@code height} high from {@code y} on, not where the player starts. */
    static Scene.Layout scatter(int y, int height, double part, String... palette) {
        return (b, r) -> {
            for (int x = -SIZE; x <= SIZE; x++) {
                for (int z = -SIZE; z <= SIZE; z++) {
                    if ((x != 0 || z != 0) && r.nextDouble() < part) {
                        String block = Scene.choose(palette[r.nextInt(palette.length)], r);
                        int h = 1 + r.nextInt(height);
                        for (int k = 0; k < h; k++) {
                            b.put(x, y + k, z, block);
                        }
                    }
                }
            }
        };
    }

    static Scene.Layout all(Scene.Layout... parts) {
        return (b, r) -> {
            for (Scene.Layout part : parts) {
                part.build(b, r);
            }
        };
    }

    static String[] join(String[]... palettes) {
        List<String> all = new ArrayList<>();
        for (String[] palette : palettes) {
            all.addAll(List.of(palette));
        }
        return all.toArray(new String[0]);
    }

    /** A pool up to {@code depth} deep with an uneven floor. */
    private static Scene.Layout pool(int y, int depth, String liquid) {
        return (b, r) -> {
            for (int x = -SIZE; x <= SIZE; x++) {
                for (int z = -SIZE; z <= SIZE; z++) {
                    int floor = r.nextInt(depth + 1);
                    for (int k = 0; k < depth; k++) {
                        b.put(x, y + k, z, k < floor / 2 ? "stone" : liquid);
                    }
                }
            }
        };
    }

    /** A ceiling 1 to 2 blocks over the floor, with holes: to crouch and crawl under. */
    private static void low(Scene.Blocks b, Random r) {
        for (int x = -SIZE; x <= SIZE; x++) {
            for (int z = -SIZE; z <= SIZE; z++) {
                double f = r.nextDouble();
                if (f < 0.25D) {
                    b.put(x, 65, z, "stone_slab[type={top|bottom}]");
                } else if (f < 0.4D) {
                    b.put(x, 65, z, "stone");
                } else if (f < 0.5D) {
                    b.put(x, 65, z, "oak_trapdoor[half=top,open=false]");
                } else if (f < 0.6D) {
                    b.put(x, 64, z, "snow[layers={2|3|5}]");
                }
            }
        }
    }

    /** A shaft of 1x1, climbable, with an open trapdoor at the top of a ladder. */
    private static void shaft(Scene.Blocks b, Random r) {
        String climb = Scene.choose(CLIMBS[r.nextInt(CLIMBS.length)], r);
        b.put(0, 63, 0, "stone");
        for (int k = 0; k < SIZE; k++) {
            b.put(0, 64 + k, -1, "stone");
            b.put(0, 64 + k, 1, "stone");
            b.put(-1, 64 + k, 0, "stone");
            b.put(1, 64 + k, 0, "stone");
            if (k < 8) {
                b.put(0, 64 + k, 0, climb);
            }
        }
        if (climb.startsWith("ladder")) {
            int from = climb.indexOf("facing=") + 7;
            String facing = climb.substring(from, climb.indexOf(',', from));
            b.put(0, 72, 0, "oak_trapdoor[open=true,half={top|bottom},facing={" + facing + "|north}]");
        }
    }

    /** Extended pistons, most of them with the head they need. */
    private static void pistons(Scene.Blocks b, Random r) {
        String[] sides = {"down", "up", "north", "south", "west", "east"};
        for (int x = -SIZE; x <= SIZE; x += 3) {
            for (int z = -SIZE; z <= SIZE; z += 3) {
                int d = r.nextInt(6);
                int way = (d & 1) == 0 ? -1 : 1;
                int y = d == 0 ? 65 : 64;
                b.put(x, y, z, "piston[extended=true,facing=" + sides[d] + "]");
                if (r.nextInt(5) > 0) {
                    b.put(x + (d >= 4 ? way : 0), y + (d < 2 ? way : 0), z + (d == 2 || d == 3 ? way : 0),
                            "piston_head[facing=" + sides[d] + "]");
                }
            }
        }
    }

    private static void columns(Scene.Blocks b, Random r) {
        for (int x = -SIZE; x <= SIZE; x++) {
            for (int z = -SIZE; z <= SIZE; z++) {
                String liquid = r.nextInt(3) == 0 ? "water" : "bubble_column[drag={true|false}]";
                String column = Scene.choose(liquid, r);
                int height = 3 + r.nextInt(4);
                for (int k = 0; k < height; k++) {
                    b.put(x, 61 + k, z, column);
                }
            }
        }
    }

    /** Geysers 1 to 3 blocks up, each under water of its own or too much of it, some with a lid or something in the way. */
    private static void geysers(Scene.Blocks b, Random r) {
        for (int x = -SIZE; x <= SIZE; x++) {
            for (int z = -SIZE; z <= SIZE; z++) {
                int y = 60 + r.nextInt(3);
                if (r.nextInt(7) > 0) {
                    b.put(x, y, z, "stone");
                    continue;
                }
                b.put(x, y, z, "potent_sulfur[potent_sulfur_state={erupting|continuous|dormant}]");
                int water = r.nextInt(6);
                for (int k = 1; k <= water; k++) {
                    b.put(x, y + k, z, r.nextInt(5) > 0 ? "water" : IN_WATER[r.nextInt(IN_WATER.length)]);
                }
                if (r.nextInt(3) == 0) {
                    b.put(x, y + water + 1, z, LIDS[r.nextInt(LIDS.length)]);
                }
                if (r.nextInt(3) == 0) {
                    b.put(x, y + water + 2 + r.nextInt(8), z, LIDS[r.nextInt(LIDS.length)]);
                }
            }
        }
    }

    // ---- the scenes -------------------------------------------------------------------------------------------------

    static List<Scene> all() {
        List<Scene> s = new ArrayList<>();
        Scene.Layout stone = floor(63, "stone");
        s.add(new Scene("stone", 0.5D, 64.0D, 0.5D, stone));
        for (String block : new String[] {"ice", "blue_ice", "slime_block", "honey_block", "soul_sand", "red_bed"}) {
            s.add(new Scene(block, 0.5D, 70.0D, 0.5D, floor(63, block)).keys(0.4D, 0.25D, 0.5D, 0.05D));
        }
        s.add(new Scene("floors", 0.5D, 66.0D, 0.5D, floor(63, SOLIDS)));
        s.add(new Scene("steps", 0.5D, 67.0D, 0.5D, all(stone, scatter(64, 3, 0.45D, SOLIDS))));
        s.add(new Scene("stairs", 0.5D, 67.0D, 0.5D, all(stone, scatter(64, 2, 0.6D, STAIRS))));
        s.add(new Scene("hills", 0.5D, 67.0D, 0.5D, all(stone, scatter(64, 1, 0.7D, HILLS)))
                .keys(0.12D, 0.2D, 0.5D, 0.05D));
        s.add(new Scene("thin", 0.5D, 67.0D, 0.5D, all(stone, scatter(64, 2, 0.45D, THIN))));
        s.add(new Scene("doors", 0.5D, 67.0D, 0.5D, all(stone, scatter(64, 2, 0.4D, DOORS))));
        s.add(new Scene("shapes", 0.5D, 67.0D, 0.5D, all(stone, scatter(64, 1, 0.5D, SHAPES))));
        s.add(new Scene("shapes-sneak", 0.5D, 67.0D, 0.5D, all(stone, scatter(64, 1, 0.5D, join(SHAPES, STAIRS))))
                .keys(0.25D, 0.7D, 0.2D, 0.05D));
        s.add(new Scene("slowing", 0.5D, 67.0D, 0.5D, all(stone, scatter(64, 2, 0.35D, SLOWING))));
        s.add(new Scene("low", 0.5D, 64.0D, 0.5D, all(stone, Scenes::low)).keys(0.25D, 0.4D, 0.4D, 0.05D));
        s.add(new Scene("climbs", 0.5D, 67.0D, 0.5D, all(stone, scatter(64, 6, 0.1D, CLIMBS)))
                .keys(0.5D, 0.25D, 0.3D, 0.0D));
        s.add(new Scene("shaft", 0.5D, 64.0D, 0.5D, Scenes::shaft).keys(0.5D, 0.3D, 0.3D, 0.05D).radius(0.2D));
        s.add(new Scene("pool", 0.5D, 64.0D, 0.5D, all(floor(58, "stone"), pool(59, 5, "water")))
                .keys(0.4D, 0.15D, 0.7D, 0.05D).pitch(70.0F));
        s.add(new Scene("flows", 0.5D, 66.0D, 0.5D, all(floor(61, "stone"), scatter(62, 1, 0.9D, WATER)))
                .keys(0.4D, 0.15D, 0.6D, 0.05D));
        s.add(new Scene("bubbles", 0.5D, 68.0D, 0.5D, all(floor(60, "stone"), Scenes::columns))
                .keys(0.4D, 0.15D, 0.6D, 0.05D).pitch(60.0F));
        s.add(new Scene("geysers", 0.5D, 66.0D, 0.5D, all(floor(59, "stone"), Scenes::geysers))
                .keys(0.3D, 0.15D, 0.6D, 0.05D).since(Protocols.V26_2));
        s.add(new Scene("lava", 0.5D, 66.0D, 0.5D, all(floor(60, "stone"), scatter(61, 3, 0.9D, LAVA)))
                .keys(0.5D, 0.1D, 0.5D, 0.05D));
        s.add(new Scene("mixed", 0.5D, 68.0D, 0.5D, all(floor(62, SOLIDS), scatter(63, 1, 0.5D,
                join(SOLIDS, STAIRS, THIN, SHAPES, WATER, LAVA, SLOWING)), scatter(64, 1, 0.25D,
                join(SOLIDS, STAIRS, THIN, SHAPES, WATER, CLIMBS)))));
        s.add(new Scene("speed-jump", 0.5D, 67.0D, 0.5D, all(stone, scatter(64, 3, 0.4D, SOLIDS)))
                .effect("SPEED", 1).effect("JUMP_BOOST", 1));
        s.add(new Scene("slowness", 0.5D, 67.0D, 0.5D, all(floor(63, "ice"), scatter(64, 2, 0.3D, SOLIDS)))
                .effect("SLOWNESS", 1));
        s.add(new Scene("pistons", 0.5D, 67.0D, 0.5D, all(stone, Scenes::pistons)).keys(0.4D, 0.4D, 0.3D, 0.05D));
        s.add(new Scene("placed", 0.5D, 67.0D, 0.5D, all(stone, scatter(64, 2, 0.3D, SOLIDS)))
                .placed(join(SOLIDS, STAIRS, THIN, DOORS, SHAPES, SLOWING, CLIMBS, WATER, new String[] {"air", "air"})));
        s.add(new Scene("undermined", 0.5D, 65.0D, 0.5D, scatter(34, 30, 1.0D, "ice", "blue_ice", "slime_block", "stone"))
                .undermined("ice", "blue_ice", "slime_block", "stone", "soul_sand", "air", "air").keys(0.5D, 0.1D, 0.4D, 0.1D));
        s.add(new Scene("thrown", 0.5D, 67.0D, 0.5D, all(floor(50, SOLIDS), scatter(51, 30, 0.12D,
                join(CLIMBS, SLOWING, WATER, SOLIDS)))).thrown(4.0D));
        worn(s, stone);
        flown(s);
        return s;
    }

    /** Pillars and floating blocks around the start, over a floor that is far wider than the others. */
    private static Scene.Layout sky(double part, String... palette) {
        return (b, r) -> {
            for (int x = -SKY; x <= SKY; x++) {
                for (int z = -SKY; z <= SKY; z++) {
                    b.put(x, 63, z, "stone");
                    for (int y = 64; y <= 90; y++) {
                        if (r.nextDouble() < part) {
                            String block = Scene.choose(palette[r.nextInt(palette.length)], r);
                            for (int k = r.nextInt(4); k >= 0; k--) {
                                b.put(x, y + k, z, block);
                            }
                        }
                    }
                }
            }
        };
    }

    /** An elytra, with rockets and without, and a trident. */
    private static void flown(List<Scene> s) {
        Scene.Layout open = sky(0.0D, "stone");
        Scene.Layout blocks = sky(0.02D, join(SOLIDS, STAIRS, SHAPES));
        s.add(new Scene("glide", 0.5D, 110.0D, 0.5D, open).glider().keys(0.4D, 0.1D, 0.5D, 0.0D).radius(20.0D)
                .pitch(80.0F));
        s.add(new Scene("rockets", 0.5D, 90.0D, 0.5D, open).glider().rockets().keys(0.4D, 0.1D, 0.5D, 0.0D)
                .radius(20.0D).pitch(80.0F));
        s.add(new Scene("glide-blocks", 0.5D, 95.0D, 0.5D, blocks).glider().rockets().keys(0.4D, 0.2D, 0.5D, 0.0D)
                .radius(15.0D).pitch(60.0F));
        s.add(new Scene("glide-climbs", 0.5D, 95.0D, 0.5D, sky(0.05D, join(CLIMBS, SLOWING))).glider().rockets()
                .keys(0.4D, 0.2D, 0.5D, 0.0D).radius(15.0D).pitch(60.0F));
        s.add(new Scene("glide-water", 0.5D, 95.0D, 0.5D, sky(0.05D, WATER)).glider().rockets()
                .keys(0.4D, 0.2D, 0.7D, 0.0D).radius(15.0D).pitch(80.0F));
        s.add(new Scene("glide-lava", 0.5D, 95.0D, 0.5D, sky(0.05D, LAVA)).glider().rockets()
                .keys(0.4D, 0.2D, 0.7D, 0.0D).radius(15.0D).pitch(80.0F));
        s.add(new Scene("glide-geysers", 0.5D, 95.0D, 0.5D, all(floor(59, "stone"), Scenes::geysers)).glider()
                .keys(0.4D, 0.1D, 0.5D, 0.0D).pitch(80.0F).since(Protocols.V26_2));
        s.add(new Scene("glide-low", 0.5D, 66.0D, 0.5D, all(sky(0.0D, "stone"), scatter(64, 2, 0.2D, STAIRS),
                floor(67, "stone", "air", "air"))).glider().keys(0.5D, 0.3D, 0.5D, 0.0D));
        s.add(new Scene("glide-slow", 0.5D, 95.0D, 0.5D, open).glider().rockets().effect("SLOW_FALLING", 0)
                .keys(0.4D, 0.1D, 0.5D, 0.0D).radius(20.0D).pitch(80.0F));
        s.add(new Scene("riptide", 0.5D, 66.0D, 0.5D, sky(0.01D, join(SOLIDS, WATER, STAIRS))).riptide(3)
                .keys(0.3D, 0.2D, 0.5D, 0.0D).radius(15.0D).pitch(80.0F));
        s.add(new Scene("riptide-low", 0.5D, 64.0D, 0.5D, all(sky(0.0D, "stone"), pool(63, 1, "water"),
                scatter(64, 1, 0.2D, STAIRS), floor(66, "stone", "air"))).riptide(1).keys(0.3D, 0.2D, 0.5D, 0.0D)
                .pitch(80.0F));
        s.add(new Scene("riptide-held", 0.5D, 64.0D, 0.5D, all(sky(0.0D, "stone"),
                scatter(64, 3, 0.15D, join(SLOWING, WATER, CLIMBS)))).riptide(2).keys(0.3D, 0.2D, 0.5D, 0.0D)
                .pitch(80.0F));
        s.add(new Scene("riptide-bubbles", 0.5D, 64.0D, 0.5D, all(sky(0.0D, "stone"),
                scatter(64, 3, 0.4D, "bubble_column[drag=true]", "bubble_column[drag=false]", "water", "stone")))
                .riptide(2).keys(0.3D, 0.2D, 0.5D, 0.0D).pitch(80.0F));
        s.add(new Scene("riptide-glide", 0.5D, 80.0D, 0.5D, blocks).riptide(3).glider().rockets()
                .keys(0.4D, 0.2D, 0.5D, 0.0D).radius(15.0D).pitch(80.0F));
        s.add(new Scene("blown", 0.5D, 67.0D, 0.5D, blocks).blown(2.0D));
        s.add(new Scene("glide-blown", 0.5D, 95.0D, 0.5D, blocks).glider().rockets().blown(2.0D)
                .keys(0.4D, 0.2D, 0.5D, 0.0D).radius(15.0D).pitch(60.0F));
        s.add(new Scene("riptide-blown", 0.5D, 66.0D, 0.5D, blocks).riptide(2).blown(2.0D)
                .keys(0.3D, 0.2D, 0.5D, 0.0D).radius(15.0D).pitch(80.0F));
    }

    /** What the player has of attributes, effects and boots, over blocks that make it matter. */
    private static void worn(List<Scene> s, Scene.Layout stone) {
        String[] slow = {"soul_sand", "soul_soil", "honey_block", "stone"};
        Scene.Layout steps = all(floor(63, slow), scatter(64, 2, 0.4D, join(STAIRS, slow)));
        Scene.Layout water = all(floor(58, slow), pool(59, 5, "water"));
        s.add(new Scene("step-height", 0.5D, 67.0D, 0.5D, steps).attribute("STEP_HEIGHT", 1.1D)
                .keys(0.2D, 0.3D, 0.5D, 0.0D));
        s.add(new Scene("gravity", 0.5D, 67.0D, 0.5D, all(steps)).attribute("GRAVITY", 0.05D)
                .attribute("JUMP_STRENGTH", 0.6D));
        s.add(new Scene("no-gravity", 0.5D, 67.0D, 0.5D, all(steps)).attribute("GRAVITY", 0.0D)
                .keys(0.1D, 0.2D, 0.5D, 0.0D));
        s.add(new Scene("swift-sneak", 0.5D, 67.0D, 0.5D, steps).attribute("SNEAKING_SPEED", 0.75D)
                .keys(0.2D, 0.8D, 0.3D, 0.05D));
        s.add(new Scene("soul-speed", 0.5D, 67.0D, 0.5D, steps).attribute("MOVEMENT_EFFICIENCY", 0.6D));
        s.add(new Scene("strider", 0.5D, 64.0D, 0.5D, water).attribute("WATER_MOVEMENT_EFFICIENCY", 0.7D)
                .keys(0.4D, 0.15D, 0.7D, 0.05D).pitch(70.0F));
        s.add(new Scene("soul-speed-boots", 0.5D, 67.0D, 0.5D, steps).enchanted(2, 0, 0));
        s.add(new Scene("strider-boots", 0.5D, 64.0D, 0.5D, water).enchanted(0, 2, 0)
                .keys(0.4D, 0.15D, 0.7D, 0.05D).pitch(70.0F));
        s.add(new Scene("strider-boots-10", 0.5D, 64.0D, 0.5D, water).enchanted(0, 10, 0)
                .keys(0.4D, 0.15D, 0.7D, 0.05D).pitch(70.0F));
        Scene.Layout sunk = all(floor(58, "netherrack", "dirt", "stone", "oak_planks"), pool(59, 3, "water"));
        s.add(new Scene("sunk", 0.5D, 60.0D, 0.5D, sunk).keys(0.1D, 0.6D, 0.3D, 0.0D).pitch(80.0F));
        s.add(new Scene("aqua-affinity-helmet", 0.5D, 60.0D, 0.5D, sunk).aquaAffinity()
                .keys(0.1D, 0.6D, 0.3D, 0.0D).pitch(80.0F));
        s.add(new Scene("swift-sneak-leggings", 0.5D, 67.0D, 0.5D, steps).enchanted(0, 0, 3)
                .keys(0.2D, 0.8D, 0.3D, 0.05D));
        s.add(new Scene("dolphin", 0.5D, 64.0D, 0.5D, water).effect("DOLPHINS_GRACE", 0)
                .keys(0.4D, 0.15D, 0.7D, 0.05D).pitch(70.0F));
        s.add(new Scene("slow-falling", 0.5D, 80.0D, 0.5D, all(floor(61, "slime_block"), scatter(62, 3, 0.5D,
                join(SOLIDS, WATER, LAVA)))).effect("SLOW_FALLING", 0));
        s.add(new Scene("levitation", 0.5D, 64.0D, 0.5D, all(stone, scatter(64, 1, 0.3D, join(WATER, STAIRS)),
                floor(75, "stone_slab[type={top|bottom}]"))).effect("LEVITATION", 1));
        s.add(new Scene("weaving", 0.5D, 67.0D, 0.5D, all(stone, scatter(64, 2, 0.5D, SLOWING))).effect("WEAVING", 0));
        s.add(new Scene("leather-boots", 0.5D, 67.0D, 0.5D, all(stone, scatter(64, 4, 0.4D, "powder_snow", "powder_snow",
                "stone"))).boots().keys(0.4D, 0.3D, 0.4D, 0.0D));
        s.add(new Scene("scaffolding", 0.5D, 67.0D, 0.5D, all(stone, scatter(64, 3, 0.5D,
                "scaffolding[bottom={true|false},distance={0|1|3}]"))).keys(0.4D, 0.4D, 0.3D, 0.0D));
    }
}
