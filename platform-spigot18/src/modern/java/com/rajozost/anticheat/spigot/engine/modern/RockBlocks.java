package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.spigot.engine.HiddenRock;
import org.bukkit.Material;
import org.bukkit.World;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

/** The rock of a modern server's worlds, and what Paper's own anti-xray makes of it for the clients. */
final class RockBlocks implements HiddenRock {

    private static final Material[] ROCKS = {Material.STONE, Material.DEEPSLATE, Material.TUFF, Material.GRANITE,
        Material.DIORITE, Material.ANDESITE, Material.NETHERRACK, Material.BLACKSTONE, Material.BASALT};
    /** Diamonds lie from the bottom of the world up to here. */
    private static final int DIAMONDS = 14;
    /** Most ancient debris lies in here. */
    private static final int DEBRIS_LOWEST = 8;
    private static final int DEBRIS_HIGHEST = 40;
    /** Above the bedrock, with the rock that has to be below a place. */
    private static final int ABOVE_BOTTOM = 8;

    /** By {@link ServerBlocks#block}: the ore that lies in this rock, -1 for any other block. */
    private final int[] ores = new int[ServerBlocks.block(ServerBlocks.STATES.length - 1) + 1];
    private final Object airBlock;
    /** Paper's settings of a world; null on a server without its anti-xray. */
    private final Method paperConfig;

    RockBlocks() throws ReflectiveOperationException {
        Method blockOf = ServerNames.method(ServerBlocks.MAGIC, "getBlock", Material.class);
        Arrays.fill(ores, -1);
        int diamond = ServerBlockReader.usual(blockOf.invoke(null, Material.DIAMOND_ORE));
        int deep = ServerBlockReader.usual(blockOf.invoke(null, Material.DEEPSLATE_DIAMOND_ORE));
        int debris = ServerBlockReader.usual(blockOf.invoke(null, Material.ANCIENT_DEBRIS));
        for (Material rock : ROCKS) {
            boolean nether = rock == Material.NETHERRACK || rock == Material.BLACKSTONE || rock == Material.BASALT;
            ores[ServerBlocks.block(ServerBlockReader.usual(blockOf.invoke(null, rock)))] = nether ? debris
                    : rock == Material.DEEPSLATE || rock == Material.TUFF ? deep : diamond;
        }
        airBlock = blockOf.invoke(null, Material.AIR);
        paperConfig = paperConfig();
    }

    private static Method paperConfig() {
        try {
            return ServerNames.type("net.minecraft.world.level.Level").getMethod("paperConfig");
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    /**
     * Mode 1 shows plain rock in place of buried ores, modes 2 and 3 fill the rock with made-up ones, and with air among
     * its {@code hidden-blocks} also with made-up holes.
     */
    @Override
    public Cover cover(World world) {
        if (world.getEnvironment() == World.Environment.THE_END) {
            return Cover.USELESS; // no ores
        }
        if (paperConfig == null) {
            return Cover.PLAIN;
        }
        try {
            Object antiXray = in(in(paperConfig.invoke(ServerBlocks.level(world)), "anticheat"), "antiXray");
            if (!(boolean) in(antiXray, "enabled") || ((Enum<?>) in(antiXray, "engineMode")).name().equals("HIDE")) {
                return Cover.PLAIN;
            }
            return ((List<?>) in(antiXray, "hiddenBlocks")).contains(airBlock) ? Cover.USELESS : Cover.NOISE;
        } catch (ReflectiveOperationException e) {
            return Cover.USELESS;
        }
    }

    private static Object in(Object settings, String name) throws ReflectiveOperationException {
        Field f = settings.getClass().getField(name);
        return f.get(settings);
    }

    @Override
    public int lowest(World world) {
        return world.getEnvironment() == World.Environment.NETHER ? world.getMinHeight() + DEBRIS_LOWEST
                : world.getMinHeight() + ABOVE_BOTTOM;
    }

    @Override
    public int highest(World world) {
        return world.getEnvironment() == World.Environment.NETHER ? DEBRIS_HIGHEST : DIAMONDS;
    }

    @Override
    public int ore(World world, int x, int y, int z) {
        int id = block(world, x, y, z);
        return id < 0 ? -1 : ores[ServerBlocks.block(id)];
    }

    @Override
    public boolean solid(World world, int x0, int y0, int z0, int x1, int y1, int z1) {
        Object level = ServerBlocks.level(world);
        int minSection = world.getMinHeight() >> 4;
        for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) {
                Object[] sections = ServerBlocks.sections(level, cx, cz);
                if (sections == null || !solid(sections, minSection, Math.max(x0, cx << 4), y0, Math.max(z0, cz << 4),
                        Math.min(x1, cx << 4 | 15), y1, Math.min(z1, cz << 4 | 15))) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean solid(Object[] sections, int minSection, int x0, int y0, int z0, int x1, int y1, int z1) {
        for (int y = y0; y <= y1; y++) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    if (ores[ServerBlocks.block(ServerBlocks.id(sections, minSection, x, y, z))] < 0) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    @Override
    public int block(World world, int x, int y, int z) {
        Object[] sections = ServerBlocks.sections(ServerBlocks.level(world), x >> 4, z >> 4);
        return sections == null ? -1 : ServerBlocks.id(sections, world.getMinHeight() >> 4, x, y, z);
    }

    @Override
    public int air() {
        return 0;
    }
}
