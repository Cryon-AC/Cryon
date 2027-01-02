package com.rajozost.anticheat.live.client;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Gives a registry's entries the tags a vanilla server sends (climbable, fences, water ...), from the jar's data. */
final class ClientTags {

    private static final String DIR = "data/minecraft/tags/";
    private static final Pattern ENTRY = Pattern.compile("\"(#?minecraft:[a-z0-9_/]+)\"");

    /** What {@code LivingEntity.onLadder} asks for before 1.16, which has a tag for it. */
    private static final Set<String> CLIMBABLE = Set.of("minecraft:ladder", "minecraft:vine", "minecraft:scaffolding");

    private final Reach reach;
    private final Path jar;

    ClientTags(Reach reach, Path jar) {
        this.reach = reach;
        this.jar = jar;
    }

    /** Binds the tags of {@code BuiltInRegistries.<registry>}, which are in the directory {@code kind}. */
    void bind(String registry, String kind) throws IOException, ReflectiveOperationException {
        Map<String, Set<String>> tags = read(kind);
        Object entries = reach.constant("core.registries.BuiltInRegistries", registry);
        Class<?> id = reach.anyType("resources.Identifier", "resources.ResourceLocation");
        Class<?> tagKey = reach.type("tags.TagKey");
        if (reach.method(tagKey, "create", 2) == null) {
            fill(entries, id, kind, tags);
            return;
        }
        Object key = reach.call(entries, "key");
        Map<String, List<Object>> of = new HashMap<>();
        for (String tag : tags.keySet()) {
            Object it = reach.callStatic(tagKey, "create", key, id(id, tag));
            Set<String> members = new HashSet<>();
            expand(tags, tag, members);
            for (String member : members) {
                of.computeIfAbsent(member, k -> new ArrayList<>()).add(it);
            }
        }
        for (Object value : (Iterable<?>) entries) {
            Object holder = reach.method(entries.getClass(), "wrapAsHolder", 1) != null
                    ? reach.call(entries, "wrapAsHolder", value) // 1.19.3+
                    : reach.call(reach.call(entries, "asHolderIdMap"), "byId", reach.call(entries, "getId", value));
            String name = reach.call(entries, "getKey", value).toString();
            reach.call(holder, "bindTags", of.getOrDefault(name, Collections.emptyList()));
        }
    }

    /** Up to 1.18.1 the tags are lists of their own, which the server's packet fills. */
    private void fill(Object entries, Class<?> id, String kind, Map<String, Set<String>> tags)
            throws ReflectiveOperationException {
        String holder = "tags." + (kind.equals("entity_type") ? "EntityType"
                : Character.toUpperCase(kind.charAt(0)) + kind.substring(1)) + "Tags";
        for (Field f : reach.type(holder).getDeclaredFields()) {
            f.setAccessible(true);
            Object tag = Modifier.isStatic(f.getModifiers()) ? f.get(null) : null;
            boolean named = tag != null && reach.method(tag.getClass(), "getName", 0) != null; // from 1.16 on
            if (tag == null || !named && reach.method(tag.getClass(), "getId", 0) == null) {
                continue;
            }
            Set<String> names = new HashSet<>();
            Object path = reach.call(tag, named ? "getName" : "getId");
            expand(tags, reach.call(path, "getPath").toString(), names);
            Set<Object> members = new HashSet<>();
            for (String name : names) {
                members.add(reach.call(entries, "get", id(id, name.substring(name.indexOf(':') + 1))));
            }
            if (named) {
                Reach.set(tag, "tag", reach.callStatic(reach.type("tags.TagKey"), "fromSet", members));
                continue;
            }
            Object list = reach.type("tags.TagKey").getConstructor(id).newInstance(path);
            Reach.set(list, "values", members);
            Reach.set(tag, "actual", list);
            Reach.field(tag.getClass(), "check").setInt(tag, 0); // the first list, which no packet has replaced
        }
    }

    /** 1.21 made its constructor private and added {@code parse}. */
    private Object id(Class<?> type, String path) throws ReflectiveOperationException {
        return reach.method(type, "parse", 1) != null ? reach.callStatic(type, "parse", "minecraft:" + path)
                : type.getConstructor(String.class).newInstance("minecraft:" + path);
    }

    private static void expand(Map<String, Set<String>> tags, String tag, Set<String> to) {
        for (String member : tags.getOrDefault(tag, Collections.emptySet())) {
            if (member.startsWith("#")) {
                expand(tags, member.substring(member.indexOf(':') + 1), to);
            } else {
                to.add(member);
            }
        }
    }

    /** Tag name to its entries; up to 1.20.6 the directory is in the plural. */
    private Map<String, Set<String>> read(String kind) throws IOException {
        Map<String, Set<String>> tags = new HashMap<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (ZipEntry e : Collections.list(zip.entries())) {
                String name = e.getName();
                for (String dir : new String[] {DIR + kind + "/", DIR + kind + "s/"}) {
                    if (name.startsWith(dir) && name.endsWith(".json")) {
                        Set<String> members = new HashSet<>();
                        try (InputStream in = zip.getInputStream(e)) {
                            Matcher m = ENTRY.matcher(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                            while (m.find()) {
                                members.add(m.group(1));
                            }
                        }
                        tags.put(name.substring(dir.length(), name.length() - 5), members);
                    }
                }
            }
        }
        if (kind.equals("block")) {
            tags.putIfAbsent("climbable", CLIMBABLE);
        }
        return tags;
    }
}
