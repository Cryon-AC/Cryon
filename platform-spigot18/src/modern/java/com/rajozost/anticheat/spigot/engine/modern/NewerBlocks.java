package com.rajozost.anticheat.spigot.engine.modern;

import org.bukkit.Material;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * What a client older than the server has not: the blocks and tools of the releases since. ViaBackwards shows it others
 * in their place, and {@link ShownByVia} cannot ask one on a proxy which. Every other block is to it what it is to the
 * server.
 */
final class NewerBlocks {

    /** Per release what it brought, by the game's names ({@code clientOracleTest} compares it with each client). */
    private static final String FILE = "/blocks-since.txt";
    private static final String CONVERTER = "org.bukkit.craftbukkit.util.CraftMagicNumbers";

    private NewerBlocks() {
    }

    /** As {@link ShownByVia#of}: each of the {@code size} block states and each item is itself, -1 for a newer one. */
    static int[][] of(int client, int size) {
        try {
            Set<String> newer = since(client);
            Method block = Class.forName(CONVERTER).getMethod("getBlock", Material.class);
            boolean[] unknown = new boolean[ServerBlocks.block(size - 1) + 1];
            int[] items = new int[Material.values().length];
            Arrays.setAll(items, id -> id);
            for (Material m : Material.values()) {
                if (m.isLegacy() || !newer.contains(m.getKey().getKey())) {
                    continue;
                }
                if (m.isBlock()) {
                    unknown[ServerBlockReader.blockOf(block.invoke(null, m))] = true;
                }
                if (m.isItem()) {
                    items[ServerDigs.itemId(m)] = -1;
                }
            }
            int[] states = new int[size];
            Arrays.setAll(states, id -> unknown[ServerBlocks.block(id)] ? -1 : id);
            return new int[][] {states, items};
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot read this server's blocks", e);
        }
    }

    /** What the releases after protocol {@code client} brought. */
    private static Set<String> since(int client) {
        Set<String> since = new HashSet<>();
        try (InputStream in = NewerBlocks.class.getResourceAsStream(FILE);
             BufferedReader lines = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            boolean newer = false;
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                if (line.startsWith("    ")) {
                    if (newer) {
                        since.addAll(Arrays.asList(line.trim().split(" ")));
                    }
                } else if (!line.startsWith("#")) {
                    newer = Integer.parseInt(line) > client;
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot read the plugin's own " + FILE, e);
        }
        return since;
    }
}
