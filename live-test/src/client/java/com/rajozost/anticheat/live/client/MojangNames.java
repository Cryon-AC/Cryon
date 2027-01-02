package com.rajozost.anticheat.live.client;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.Remapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Gives a client's classes the names they have in Mojang's source, from the file Mojang publishes with each release. */
final class MojangNames extends Remapper {

    /** What a block is asked for from 1.18.2 on; before that the tag itself, which gets its name here. */
    private static final String TAG_KEY = "net/minecraft/tags/TagKey";

    /** What 1.14 called the key and the state that later releases call shift. */
    private static final Map<String, String> SNEAKS =
            Map.of("keySneak", "keyShift", "sneakKeyDown", "shiftKeyDown", "isSneaking", "isShiftKeyDown");

    private final Map<String, String> classes = new HashMap<>();
    private final Map<String, String> inJar = new HashMap<>();
    /** {@code owner.name desc} in the jar's names to the source's name. */
    private final Map<String, String> fields = new HashMap<>();
    private final Map<String, String> methods = new HashMap<>();
    /** The one abstract method of an interface is asked for without its arguments (a lambda's name). */
    private final Map<String, String> lambdas = new HashMap<>();
    private final Map<String, String[]> parents = new ConcurrentHashMap<>();
    private final ZipFile jar;

    MojangNames(Path names, Path jar) throws IOException {
        this.jar = new ZipFile(jar.toFile());
        List<String> lines = Files.readAllLines(names);
        for (String line : lines) {
            if (!line.startsWith("#") && !line.startsWith(" ")) {
                int arrow = line.indexOf(" -> ");
                String name = line.substring(0, arrow).replace('.', '/');
                String short_ = line.substring(arrow + 4, line.length() - 1).replace('.', '/');
                classes.put(short_, name);
                inJar.put(name, short_);
            }
        }
        renamed("net/minecraft/tags/Tag", TAG_KEY);
        renamed("net/minecraft/world/level/block/Block$OffsetType",
                "net/minecraft/world/level/block/state/BlockBehaviour$OffsetType"); // 1.16
        renamed("net/minecraft/world/level/storage/LevelData",
                "net/minecraft/client/multiplayer/ClientLevel$ClientLevelData"); // 1.16
        renamed("net/minecraft/client/multiplayer/MultiPlayerLevel", "net/minecraft/client/multiplayer/ClientLevel"); // 1.15
        String owner = null;
        for (String line : lines) {
            if (line.startsWith("#")) {
                continue;
            }
            int arrow = line.indexOf(" -> ");
            if (line.startsWith(" ")) {
                member(owner, line.substring(0, arrow).trim(), line.substring(arrow + 4));
            } else {
                owner = inJar(line.substring(0, arrow).replace('.', '/'));
            }
        }
    }

    /** A class that later releases call {@code later}, if this is not one of them. */
    private void renamed(String name, String later) {
        String short_ = inJar.get(name);
        if (short_ != null && !inJar.containsKey(later)) {
            classes.put(short_, later);
            inJar.put(later, short_);
        }
    }

    /** {@code float x} or {@code 12:15:void set(double,net.minecraft.Foo)}. */
    private void member(String owner, String member, String name) {
        int open = member.indexOf('(');
        if (open < 0) {
            int space = member.indexOf(' ');
            String field = member.substring(space + 1);
            fields.put(owner + "." + name + " " + type(member.substring(0, space)), SNEAKS.getOrDefault(field, field));
            return;
        }
        String method = member.substring(member.lastIndexOf(':', open) + 1);
        open = method.indexOf('(');
        int space = method.indexOf(' ');
        StringBuilder desc = new StringBuilder("(");
        for (String argument : method.substring(open + 1, method.indexOf(')')).split(",")) {
            desc.append(argument.isEmpty() ? "" : type(argument));
        }
        desc.append(')').append(type(method.substring(0, space)));
        methods.put(owner + "." + name + desc, method.substring(space + 1, open));
        lambdas.put(owner + "." + name, method.substring(space + 1, open));
    }

    private String type(String source) {
        int dims = 0;
        String name = source;
        while (name.endsWith("[]")) {
            name = name.substring(0, name.length() - 2);
            dims++;
        }
        String desc = switch (name) {
            case "void" -> "V";
            case "int" -> "I";
            case "long" -> "J";
            case "float" -> "F";
            case "double" -> "D";
            case "boolean" -> "Z";
            case "byte" -> "B";
            case "short" -> "S";
            case "char" -> "C";
            default -> "L" + inJar(name.replace('.', '/')) + ";";
        };
        return "[".repeat(dims) + desc;
    }

    /** The name in the jar of a class with this name in the source. */
    String inJar(String name) {
        return inJar.getOrDefault(name, name);
    }

    @Override
    public String map(String name) {
        return classes.getOrDefault(name, name);
    }

    @Override
    public String mapFieldName(String owner, String name, String desc) {
        String found = find(fields, owner, name + " " + desc);
        return found == null ? name : found;
    }

    @Override
    public String mapRecordComponentName(String owner, String name, String desc) {
        return mapFieldName(owner, name, desc);
    }

    @Override
    public String mapMethodName(String owner, String name, String desc) {
        if (owner.startsWith("[") || name.startsWith("<")) {
            return name;
        }
        String found = find(methods, owner, name + desc);
        return found == null ? name : found;
    }

    @Override
    public String mapInvokeDynamicMethodName(String name, String desc) {
        String[] above = {Type.getReturnType(desc).getInternalName()};
        String found = null;
        while (found == null && above.length > 0) {
            String owner = above[above.length - 1];
            found = lambdas.get(owner + "." + name);
            String[] next = parents(owner);
            // An interface's parents: Object, then those it extends.
            above = next.length > 1 ? next : new String[0];
        }
        return found == null ? name : found;
    }

    private String find(Map<String, String> names, String owner, String key) {
        String found = names.get(owner + "." + key);
        String[] above = found == null ? parents(owner) : new String[0];
        for (int i = 0; i < above.length && found == null; i++) {
            found = find(names, above[i], key);
        }
        return found;
    }

    /** The superclass and the interfaces, in the jar's names; none for a class that is not in it. */
    private String[] parents(String name) {
        return parents.computeIfAbsent(name, n -> {
            ZipEntry entry = jar.getEntry(n + ".class");
            if (entry == null) {
                return new String[0];
            }
            try (InputStream in = jar.getInputStream(entry)) {
                ClassReader reader = new ClassReader(in.readAllBytes());
                String[] interfaces = reader.getInterfaces();
                String[] all = new String[interfaces.length + 1];
                all[0] = reader.getSuperName();
                System.arraycopy(interfaces, 0, all, 1, interfaces.length);
                return all;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }
}
