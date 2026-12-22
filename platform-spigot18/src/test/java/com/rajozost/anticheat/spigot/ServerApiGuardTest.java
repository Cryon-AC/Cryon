package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Every Bukkit API member and type the plugin's own classes use, checked against the API of the oldest and the newest
 * modern server Cryon is designed for ({@code docs/design/multi-server-version.md}): a member missing there, or one that
 * only works for pre-1.13 data there ({@link #LEGACY_ONLY}), assumes a 1.8 server. Only the classes listed in
 * {@code server-api/legacy-only.tsv} may use such members, each exactly as listed: the file is the inventory of what
 * the modern engine must replace, and it may shrink, never grow. Classes of the 1.8.8 engine
 * ({@value #LEGACY_ENGINE}) are exempt: they are loaded on a 1.8.8 server only. Classes of the modern engine
 * ({@value #MODERN_ENGINE}, the {@code modern} source set) may never use one.
 *
 * <p>{@code ./gradlew :platform-spigot18:test --tests '*ServerApiGuardTest*' -Dserverapi.update=true} rewrites the file.
 */
class ServerApiGuardTest {

    private static final String LIST = "server-api/legacy-only.tsv";
    private static final File LIST_SOURCE = new File("src/test/resources/" + LIST);
    private static final String PLUGIN_PACKAGE = "com/rajozost/anticheat/spigot/";
    /** Package of the 1.8.8 engine: never loaded on a modern server, so free to use the 1.8 API. */
    private static final String LEGACY_ENGINE = "com.rajozost.anticheat.spigot.engine.legacy";
    /** Package of the modern engine: loaded on a modern server only, so never a 1.8-only use, listed or not. */
    private static final String MODERN_ENGINE = "com.rajozost.anticheat.spigot.engine.modern";
    private static final String BUKKIT = "org/bukkit/";

    /**
     * Members a modern server still has but that only work for the pre-1.13 numeric ids and data values: legacy
     * {@code Material} constants have no id on a modern server ({@code Material.getId} throws for every modern one),
     * and block and item data are block states and components there. Every type in {@code org.bukkit.material}
     * ({@code MaterialData}) is legacy-only as well.
     */
    private static final Set<String> LEGACY_ONLY = new HashSet<>(java.util.Arrays.asList(
            "org/bukkit/Material.getId()I",
            "org/bukkit/Material.getMaterial(I)Lorg/bukkit/Material;",
            "org/bukkit/Material.getData()Ljava/lang/Class;",
            "org/bukkit/Material.getNewData(B)Lorg/bukkit/material/MaterialData;",
            "org/bukkit/block/Block.getData()B",
            "org/bukkit/block/BlockState.getData()Lorg/bukkit/material/MaterialData;",
            "org/bukkit/block/BlockState.getRawData()B",
            "org/bukkit/block/BlockState.setData(Lorg/bukkit/material/MaterialData;)V",
            "org/bukkit/block/BlockState.setRawData(B)V",
            "org/bukkit/inventory/ItemStack.getData()Lorg/bukkit/material/MaterialData;",
            "org/bukkit/inventory/ItemStack.setData(Lorg/bukkit/material/MaterialData;)V",
            "org/bukkit/inventory/ItemStack.getTypeId()I"));
    private static final String LEGACY_ONLY_PACKAGE = "org/bukkit/material/";

    @Test
    void onlyListedClassesAssumeA18Server() throws Exception {
        Api oldest = Api.read(System.getProperty("serverapi.oldest"));
        Api newest = Api.read(System.getProperty("serverapi.newest"));
        Map<String, Set<String>> found = new TreeMap<>();
        List<String> modern = new ArrayList<>();
        for (Path file : pluginClasses()) {
            Refs refs = Refs.of(file);
            String owner = refs.name.replace('/', '.');
            if (owner.startsWith(LEGACY_ENGINE + ".")) {
                continue;
            }
            Set<String> legacy = new TreeSet<>();
            for (String type : refs.types) {
                String why = typeProblem(type, oldest, newest);
                if (why != null) {
                    legacy.add(dotted(type) + "\t" + why);
                }
            }
            for (String member : refs.members) {
                String why = memberProblem(member, oldest, newest);
                if (why == null) {
                    why = kindProblem(member, refs.interfaceCalls.contains(member), oldest, newest);
                }
                if (why != null) {
                    legacy.add(dottedMember(member) + "\t" + why);
                }
            }
            if (owner.startsWith(MODERN_ENGINE + ".")) {
                for (String l : legacy) {
                    modern.add(owner + "\t" + l);
                }
            } else if (!legacy.isEmpty()) {
                found.put(topLevel(owner), merge(found.get(topLevel(owner)), legacy));
            }
        }
        assertTrue(modern.isEmpty(), () -> "the modern engine uses 1.8-only API:\n" + String.join("\n", modern));
        List<String> lines = new ArrayList<>();
        for (Map.Entry<String, Set<String>> e : found.entrySet()) {
            for (String l : e.getValue()) {
                lines.add(e.getKey() + "\t" + l);
            }
        }
        if (Boolean.getBoolean("serverapi.update")) {
            Files.write(LIST_SOURCE.toPath(), (header() + String.join("\n", lines) + "\n")
                    .getBytes(StandardCharsets.UTF_8));
            return;
        }
        Set<String> listed = listed();
        List<String> failures = new ArrayList<>();
        for (String l : lines) {
            if (!listed.contains(l)) {
                failures.add("new 1.8-only API use (move it into " + LEGACY_ENGINE
                        + " or behind the server engine): " + l);
            }
        }
        Set<String> current = new HashSet<>(lines);
        for (String l : listed) {
            if (!current.contains(l)) {
                failures.add("no longer used, remove it from " + LIST + " (-Dserverapi.update=true): " + l);
            }
        }
        assertTrue(failures.isEmpty(), () -> failures.size() + " difference(s) against " + LIST + ":\n"
                + String.join("\n", failures));
    }

    /** The guard itself: a member gone from the newest API, one only legacy there, and a plain one. */
    @Test
    void recognisesMissingAndLegacyOnlyMembers() throws Exception {
        Api oldest = Api.read(System.getProperty("serverapi.oldest"));
        Api newest = Api.read(System.getProperty("serverapi.newest"));
        assertTrue(memberProblem("org/bukkit/World.getBlockTypeIdAt(III)I", oldest, newest) != null);
        assertTrue(memberProblem("org/bukkit/Material.WOOD:Lorg/bukkit/Material;", oldest, newest) != null);
        assertTrue(memberProblem("org/bukkit/Material.getId()I", oldest, newest) != null);
        assertTrue(typeProblem("org/bukkit/material/MaterialData", oldest, newest) != null);
        assertTrue(memberProblem("org/bukkit/entity/Player.getName()Ljava/lang/String;", oldest, newest) == null);
        assertTrue(memberProblem("org/bukkit/World.isChunkLoaded(II)Z", oldest, newest) == null);
        // Inherited from the JDK through a Bukkit type (an enum's ordinal, an inventory's iterator).
        assertTrue(memberProblem("org/bukkit/GameMode.ordinal()I", oldest, newest) == null);
        // Sound is an interface in the newest API: a call compiled against the 1.8 enum fails there.
        assertTrue(kindProblem("org/bukkit/Sound.name()Ljava/lang/String;", false, oldest, newest) != null);
        assertTrue(kindProblem("org/bukkit/entity/Player.getName()Ljava/lang/String;", true, oldest, newest) == null);
    }

    private static String header() {
        return "# Classes outside the 1.8.8 engine that use Bukkit API a modern server (1.17.1 and 26.4.1 API) lacks or"
                + " only supports for\n# pre-1.13 data. Written by ServerApiGuardTest (-Dserverapi.update=true);"
                + " may only shrink. docs/design/multi-server-version.md\n# class\tmember or type\tproblem\n";
    }

    private static Set<String> merge(Set<String> a, Set<String> b) {
        if (a == null) {
            return b;
        }
        a.addAll(b);
        return a;
    }

    private static Set<String> listed() throws IOException {
        Set<String> out = new HashSet<>();
        try (InputStream in = ServerApiGuardTest.class.getResourceAsStream("/" + LIST)) {
            if (in == null) {
                return out;
            }
            for (String l : new String(readAll(in), StandardCharsets.UTF_8).split("\n")) {
                if (!l.isEmpty() && !l.startsWith("#")) {
                    out.add(l);
                }
            }
        }
        return out;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** The main classes, and the modern engine's ({@code serverapi.modern}, set by Gradle). */
    private static List<Path> pluginClasses() throws Exception {
        List<Path> roots = new ArrayList<>();
        roots.add(Paths.get(AntiCheatPlugin.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
        String modern = System.getProperty("serverapi.modern");
        if (modern == null) {
            throw new IllegalStateException("serverapi.modern not set: run through Gradle");
        }
        for (String dir : modern.split(File.pathSeparator)) {
            if (!dir.isEmpty() && new File(dir).isDirectory()) {
                roots.add(Paths.get(dir));
            }
        }
        List<Path> classes = new ArrayList<>();
        for (Path root : roots) {
            try (Stream<Path> s = Files.walk(root)) {
                s.filter(p -> p.toString().endsWith(".class")).sorted().forEach(classes::add);
            }
        }
        return classes;
    }

    /** Why {@code type} (internal name) assumes a 1.8 server, or null. */
    static String typeProblem(String type, Api oldest, Api newest) {
        if (!type.startsWith(BUKKIT)) {
            return null;
        }
        if (type.startsWith(LEGACY_ONLY_PACKAGE)) {
            return "legacy-only";
        }
        if (!oldest.classes.containsKey(type) || !newest.classes.containsKey(type)) {
            return "missing";
        }
        return null;
    }

    /** Why {@code member} ({@code owner.name(desc)} or {@code owner.name:desc} for a field) assumes a 1.8 server. */
    static String memberProblem(String member, Api oldest, Api newest) {
        int dot = member.indexOf('.');
        String owner = member.substring(0, dot);
        if (!owner.startsWith(BUKKIT)) {
            return null;
        }
        if (LEGACY_ONLY.contains(member) || owner.startsWith(LEGACY_ONLY_PACKAGE)) {
            return "legacy-only";
        }
        String rest = member.substring(dot + 1);
        boolean field = rest.indexOf('(') < 0;
        return oldest.has(owner, rest, field) && newest.has(owner, rest, field) ? null : "missing";
    }

    /**
     * {@code "changed-kind"} if {@code member}'s owner is an interface in an API where the call was compiled for a class,
     * or the other way round ({@code IncompatibleClassChangeError}: {@code Sound} is an interface in newer APIs).
     */
    static String kindProblem(String member, boolean calledOnInterface, Api oldest, Api newest) {
        if (member.indexOf('(') < 0) {
            return null;
        }
        String owner = member.substring(0, member.indexOf('.'));
        for (Api api : new Api[] {oldest, newest}) {
            ApiClass c = api.classes.get(owner);
            if (c != null && c.isInterface != calledOnInterface) {
                return "changed-kind";
            }
        }
        return null;
    }

    private static String dotted(String type) {
        return type.replace('/', '.');
    }

    private static String dottedMember(String member) {
        int dot = member.indexOf('.');
        return dotted(member.substring(0, dot)) + "." + member.substring(dot + 1);
    }

    private static String topLevel(String className) {
        int i = className.indexOf('$');
        return i < 0 ? className : className.substring(0, i);
    }

    /** The Bukkit types and members one class file refers to. */
    static final class Refs extends ClassVisitor {

        String name;
        final Set<String> types = new TreeSet<>();
        final Set<String> members = new TreeSet<>();
        /** Members of {@link #members} called as interface methods. */
        final Set<String> interfaceCalls = new HashSet<>();

        private Refs() {
            super(Opcodes.ASM9);
        }

        static Refs of(Path file) throws IOException {
            Refs refs = new Refs();
            new ClassReader(Files.readAllBytes(file)).accept(refs, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return refs;
        }

        private void type(Type t) {
            while (t.getSort() == Type.ARRAY) {
                t = t.getElementType();
            }
            if (t.getSort() == Type.OBJECT && t.getInternalName().startsWith(BUKKIT)) {
                types.add(t.getInternalName());
            } else if (t.getSort() == Type.METHOD) {
                type(t.getReturnType());
                for (Type a : t.getArgumentTypes()) {
                    type(a);
                }
            }
        }

        private void internal(String internalName) {
            if (internalName != null) {
                type(Type.getObjectType(internalName));
            }
        }

        private void member(String owner, String memberName, String desc, boolean field) {
            internal(owner);
            type(field ? Type.getType(desc) : Type.getMethodType(desc));
            Type o = Type.getObjectType(owner);
            if (o.getSort() == Type.OBJECT && owner.startsWith(BUKKIT)) {
                members.add(owner + "." + memberName + (field ? ":" + desc : desc));
            }
        }

        @Override
        public void visit(int version, int access, String className, String signature, String superName,
                          String[] interfaces) {
            name = className;
            internal(superName);
            if (interfaces != null) {
                for (String i : interfaces) {
                    internal(i);
                }
            }
        }

        @Override
        public FieldVisitor visitField(int access, String fieldName, String desc, String signature, Object value) {
            type(Type.getType(desc));
            return null;
        }

        @Override
        public MethodVisitor visitMethod(int access, String methodName, String desc, String signature,
                                         String[] exceptions) {
            type(Type.getMethodType(desc));
            return new MethodVisitor(Opcodes.ASM9) {
                @Override
                public void visitTypeInsn(int opcode, String type) {
                    internal(type);
                }

                @Override
                public void visitFieldInsn(int opcode, String owner, String fieldName, String fieldDesc) {
                    member(owner, fieldName, fieldDesc, true);
                }

                @Override
                public void visitMethodInsn(int opcode, String owner, String name, String methodDesc, boolean itf) {
                    member(owner, name, methodDesc, false);
                    if (itf) {
                        interfaceCalls.add(owner + "." + name + methodDesc);
                    }
                }

                @Override
                public void visitInvokeDynamicInsn(String name, String indyDesc, Handle bsm, Object... args) {
                    type(Type.getMethodType(indyDesc));
                    for (Object a : args) {
                        constant(a);
                    }
                }

                @Override
                public void visitLdcInsn(Object value) {
                    constant(value);
                }

                @Override
                public void visitMultiANewArrayInsn(String desc, int dims) {
                    type(Type.getType(desc));
                }

                @Override
                public void visitTryCatchBlock(org.objectweb.asm.Label start, org.objectweb.asm.Label end,
                                               org.objectweb.asm.Label handler, String type) {
                    internal(type);
                }
            };
        }

        private void constant(Object c) {
            if (c instanceof Type) {
                type((Type) c);
            } else if (c instanceof Handle) {
                Handle h = (Handle) c;
                boolean field = h.getTag() <= Opcodes.H_PUTSTATIC;
                member(h.getOwner(), h.getName(), h.getDesc(), field);
                if (!field && h.isInterface()) {
                    interfaceCalls.add(h.getOwner() + "." + h.getName() + h.getDesc());
                }
            }
        }
    }

    /** One server API jar: its Bukkit classes with their supertypes, fields and methods. */
    static final class Api {

        final Map<String, ApiClass> classes = new HashMap<>();

        static Api read(String jar) throws IOException {
            if (jar == null) {
                throw new IllegalStateException("serverapi.oldest/newest not set: run through Gradle");
            }
            Api api = new Api();
            try (JarFile in = new JarFile(jar)) {
                Enumeration<JarEntry> entries = in.entries();
                while (entries.hasMoreElements()) {
                    JarEntry e = entries.nextElement();
                    if (!e.getName().startsWith(BUKKIT) || !e.getName().endsWith(".class")) {
                        continue;
                    }
                    try (InputStream s = in.getInputStream(e)) {
                        ApiClass c = ApiClass.read(readAll(s));
                        api.classes.put(c.name, c);
                    }
                }
            }
            return api;
        }

        /** True if {@code owner} has {@code rest} ({@code name(desc)} or {@code name:desc}), declared or inherited. */
        boolean has(String owner, String rest, boolean field) {
            return has(owner, rest, field, new HashSet<>());
        }

        private boolean has(String owner, String rest, boolean field, Set<String> seen) {
            if (owner == null || !seen.add(owner)) {
                return false;
            }
            ApiClass c = classes.get(owner);
            if (c == null) {
                return !owner.startsWith(BUKKIT) && jdkHas(owner, rest, field);
            }
            if ((field ? c.fields : c.methods).contains(rest)) {
                return true;
            }
            if (rest.startsWith("<init>")) {
                return false;
            }
            if (has(c.superName, rest, field, seen)) {
                return true;
            }
            for (String i : c.interfaces) {
                if (has(i, rest, field, seen)) {
                    return true;
                }
            }
            // Every interface inherits Object's methods.
            return !field && c.isInterface && jdkHas("java/lang/Object", rest, false);
        }

        /** A JDK supertype of a Bukkit type ({@code Enum.ordinal}, {@code Iterable.iterator}) declares it. */
        private static boolean jdkHas(String owner, String rest, boolean field) {
            try {
                Class<?> c = Class.forName(owner.replace('/', '.'), false, ClassLoader.getSystemClassLoader());
                if (field) {
                    String n = rest.substring(0, rest.indexOf(':'));
                    for (Field f : c.getFields()) {
                        if (f.getName().equals(n) && Type.getDescriptor(f.getType()).equals(rest.substring(n.length() + 1))) {
                            return true;
                        }
                    }
                    return false;
                }
                String n = rest.substring(0, rest.indexOf('('));
                String desc = rest.substring(n.length());
                for (Class<?> k = c; k != null; k = k.getSuperclass()) {
                    for (Method m : k.getDeclaredMethods()) {
                        if (m.getName().equals(n) && Type.getMethodDescriptor(m).equals(desc)) {
                            return true;
                        }
                    }
                }
                if ("<init>".equals(n)) {
                    for (Constructor<?> k : c.getDeclaredConstructors()) {
                        if (Type.getConstructorDescriptor(k).equals(desc)) {
                            return true;
                        }
                    }
                }
                for (Class<?> i : c.getInterfaces()) {
                    if (jdkHas(Type.getInternalName(i), rest, false)) {
                        return true;
                    }
                }
                return false;
            } catch (ClassNotFoundException e) {
                return false;
            }
        }
    }

    /** One API class file, read without its code. */
    static final class ApiClass extends ClassVisitor {

        String name;
        String superName;
        String[] interfaces = new String[0];
        boolean isInterface;
        final Set<String> fields = new HashSet<>();
        final Set<String> methods = new HashSet<>();

        private ApiClass() {
            super(Opcodes.ASM9);
        }

        static ApiClass read(byte[] bytes) {
            ApiClass c = new ApiClass();
            try {
                new ClassReader(bytes).accept(c, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            } catch (RuntimeException e) {
                throw new UncheckedIOException(new IOException("cannot read an API class", e));
            }
            return c;
        }

        @Override
        public void visit(int version, int access, String className, String signature, String superClass,
                          String[] ifaces) {
            name = className;
            superName = superClass;
            interfaces = ifaces == null ? new String[0] : ifaces;
            isInterface = (access & Opcodes.ACC_INTERFACE) != 0;
        }

        @Override
        public FieldVisitor visitField(int access, String fieldName, String desc, String signature, Object value) {
            fields.add(fieldName + ":" + desc);
            return null;
        }

        @Override
        public MethodVisitor visitMethod(int access, String methodName, String desc, String signature,
                                         String[] exceptions) {
            methods.add(methodName + desc);
            return null;
        }
    }
}
