package com.rajozost.anticheat.live.oracle;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The size of every mob in one of Mojang's server jars, read from its classes without running them, so a jar for a newer
 * Java than the test's works too. Names are obfuscated up to 1.21.11, so the code is found by what it does: the method
 * with the most mob names in it registers them. From 1.14 it gives each type its size, before that the mob's constructor
 * does ({@code setSize(float, float)}).
 */
final class MojangMobs {

    private static final String SIZED = "(FF)L";
    private static final String SET_SIZE = "(FF)V";

    private final Map<String, ClassNode> classes = new HashMap<>();
    /** Width and height by name, lower case without underscores ({@code cavespider}, as 1.9 has it too). */
    private final Map<String, float[]> sizes = new HashMap<>();
    /** What a slime's size is multiplied by. */
    final float slimeFactor;

    MojangMobs(Path jar, Iterable<String> names) throws IOException {
        try (InputStream in = Files.newInputStream(jar)) {
            read(in);
        }
        Map<String, Boolean> wanted = new HashMap<>();
        names.forEach(n -> wanted.put(n, true));
        MethodNode registry = null;
        int most = 0;
        for (ClassNode c : classes.values()) {
            for (MethodNode m : c.methods) {
                int known = 0;
                boolean registers = false;
                for (AbstractInsnNode i : m.instructions) {
                    known += wanted.containsKey(name(i)) ? 1 : 0;
                    registers |= sized(i) || type(i) != null;
                }
                if (registers && known > most) {
                    most = known;
                    registry = m;
                }
            }
        }
        if (registry == null) {
            throw new IOException("no mobs in " + jar);
        }
        readSizes(registry, wanted);
        slimeFactor = readSlimeFactor();
    }

    /** Width and height, or null if this release has no such mob. */
    float[] size(String name) {
        return sizes.get(name);
    }

    private void read(InputStream in) throws IOException {
        ZipInputStream zip = new ZipInputStream(in);
        for (ZipEntry e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
            String n = e.getName();
            if (n.startsWith("META-INF/versions/") && n.endsWith(".jar")) {
                read(new ByteArrayInputStream(bytes(zip))); // 1.18+: the server is inside
            } else if (n.endsWith(".class") && (n.indexOf('/') < 0 || n.startsWith("net/minecraft/"))) {
                ClassNode c = new ClassNode();
                new ClassReader(bytes(zip)).accept(c, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                classes.put(c.name, c);
            }
        }
    }

    private static byte[] bytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1 << 16];
        for (int n = in.read(buffer); n > 0; n = in.read(buffer)) {
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    /** 1.9 and 1.10 name a mob after its class, 1.11+ before it or before its size. */
    private void readSizes(MethodNode registry, Map<String, Boolean> wanted) {
        boolean classFirst = classFirst(registry);
        String name = null;
        String mob = null;
        for (AbstractInsnNode i : registry.instructions) {
            float[] size = null;
            if (type(i) != null) {
                mob = type(i);
                size = classFirst ? null : constructorSize(mob);
            } else if (wanted.containsKey(name(i))) {
                name = name(i);
                size = classFirst ? constructorSize(mob) : null;
            } else if (sized(i)) {
                size = floats(i);
            }
            if (size != null && name != null) {
                sizes.putIfAbsent(name, size);
            }
        }
    }

    private static boolean classFirst(MethodNode registry) {
        for (AbstractInsnNode i : registry.instructions) {
            if (type(i) != null || name(i) != null) {
                return type(i) != null;
            }
        }
        return false;
    }

    private float[] constructorSize(String mob) {
        for (ClassNode c = classes.get(mob); c != null; c = classes.get(c.superName)) {
            float[] largest = null;
            for (MethodNode m : c.methods) {
                for (AbstractInsnNode i : m.instructions) {
                    // The skeleton's is in the method that changes its type.
                    if (i.getOpcode() == Opcodes.INVOKEVIRTUAL && ((MethodInsnNode) i).desc.equals(SET_SIZE)) {
                        float[] s = floats(i);
                        if (s != null && s[0] > 0.0F && (largest == null || s[0] > largest[0])) {
                            largest = s;
                        }
                    }
                }
            }
            if (largest != null) {
                return largest;
            }
        }
        return new float[]{0.6F, 1.8F}; // Entity's own
    }

    /**
     * What a baby's size is multiplied by: {@code baby ? 0.5F : 1.0F}, up to 1.13 in the animal's and the zombie's own
     * class, from 1.14 in the class of all living entities.
     */
    boolean halvesBabies() {
        ClassNode animal = saving("ForcedAge");
        for (ClassNode c = animal; c != null; c = classes.get(c.superName)) {
            for (MethodNode m : c.methods) {
                for (AbstractInsnNode i : m.instructions) {
                    AbstractInsnNode jump = before(i);
                    if (jump != null && jump.getOpcode() == Opcodes.IFEQ && Float.valueOf(0.5F).equals(constant(i))
                            && i.getNext().getOpcode() == Opcodes.GOTO && (m.desc.equals("(Z)V") || m.desc.equals("()F"))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 26.1+: the width and height a class gives its babies, or null if it keeps half of a grown one's. */
    float[] babySize(String simpleName) {
        for (ClassNode c : classes.values()) {
            if (!c.name.startsWith("net/minecraft/world/entity/") || !c.name.endsWith("/" + simpleName)) {
                continue;
            }
            for (MethodNode m : c.methods) {
                float[] size = null;
                for (AbstractInsnNode i : m.instructions) {
                    if (i.getOpcode() == Opcodes.INVOKESTATIC && ((MethodInsnNode) i).name.equals("scalable")) {
                        size = floats(i);
                    } else if (i.getOpcode() == Opcodes.PUTSTATIC && ((FieldInsnNode) i).name.equals("BABY_DIMENSIONS")) {
                        return size;
                    }
                }
            }
        }
        return null;
    }

    private ClassNode saving(String tag) {
        for (ClassNode c : classes.values()) {
            for (MethodNode m : c.methods) {
                for (AbstractInsnNode i : m.instructions) {
                    if (i instanceof LdcInsnNode && tag.equals(((LdcInsnNode) i).cst)) {
                        return c;
                    }
                }
            }
        }
        throw new IllegalStateException("nothing saves " + tag);
    }

    /** The slime is the mob that saves its size and whether it was on the ground. */
    private float readSlimeFactor() {
        for (ClassNode c : classes.values()) {
            boolean size = false;
            boolean ground = false;
            float factor = 1.0F;
            for (MethodNode m : c.methods) {
                for (AbstractInsnNode i : m.instructions) {
                    Object constant = i instanceof LdcInsnNode ? ((LdcInsnNode) i).cst : null;
                    size |= "Size".equals(constant);
                    ground |= "wasOnGround".equals(constant);
                    if (constant instanceof Float && ((Float) constant == 0.51000005F || (Float) constant == 0.255F)) {
                        factor = (Float) constant;
                    }
                }
            }
            if (size && ground) {
                return factor;
            }
        }
        throw new IllegalStateException("no slime");
    }

    private static boolean sized(AbstractInsnNode i) {
        return i.getOpcode() == Opcodes.INVOKEVIRTUAL && ((MethodInsnNode) i).desc.startsWith(SIZED) && floats(i) != null;
    }

    private static String type(AbstractInsnNode i) {
        return i instanceof LdcInsnNode && ((LdcInsnNode) i).cst instanceof Type
                ? ((Type) ((LdcInsnNode) i).cst).getInternalName() : null;
    }

    /** A name as a string or, from 26.2, a field of {@code EntityTypeIds}. */
    private static String name(AbstractInsnNode i) {
        String s = i instanceof LdcInsnNode && ((LdcInsnNode) i).cst instanceof String ? (String) ((LdcInsnNode) i).cst
                : i.getOpcode() == Opcodes.GETSTATIC && ((FieldInsnNode) i).owner.endsWith("/EntityTypeIds")
                ? ((FieldInsnNode) i).name : null;
        return s == null ? null : s.toLowerCase(Locale.ROOT).replace("_", "");
    }

    /** The two constants a call gets, or null. */
    private static float[] floats(AbstractInsnNode call) {
        AbstractInsnNode second = before(call);
        Float height = constant(second);
        Float width = height == null ? null : constant(before(second));
        return width == null ? null : new float[]{width, height};
    }

    private static AbstractInsnNode before(AbstractInsnNode i) {
        AbstractInsnNode p = i.getPrevious();
        while (p != null && p.getOpcode() < 0) {
            p = p.getPrevious();
        }
        return p;
    }

    private static Float constant(AbstractInsnNode i) {
        if (i == null) {
            return null;
        }
        if (i.getOpcode() >= Opcodes.FCONST_0 && i.getOpcode() <= Opcodes.FCONST_2) {
            return (float) (i.getOpcode() - Opcodes.FCONST_0);
        }
        return i instanceof LdcInsnNode && ((LdcInsnNode) i).cst instanceof Float ? (Float) ((LdcInsnNode) i).cst : null;
    }
}
