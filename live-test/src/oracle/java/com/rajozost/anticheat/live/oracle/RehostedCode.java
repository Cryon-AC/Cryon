package com.rajozost.anticheat.live.oracle;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Single methods of a modern Mojang jar, run without the game around them: their own instructions, moved into a class of
 * static methods ({@code this} is the first argument). Mojang's vector and maths classes are the real ones; every other
 * call or field goes to a handler, which answers by name (null: false, 0 or null). So nothing of the server has to
 * start, and code for a newer Java runs too.
 */
final class RehostedCode {

    private static final String VEC3 = "net/minecraft/world/phys/Vec3";
    private static final String MTH = "net/minecraft/util/Mth";
    private static final String NAME = "RehostedMethods";
    private static final String OBJECT = "java/lang/Object";
    private static final String HANDLER = "Ljava/util/function/BiFunction;";

    private final Loader loader;
    private final Class<?> methods;
    private final Class<?> vec3;

    /** {@code wanted}: {@code class name.method name}, every overload of it. */
    RehostedCode(URL[] jars, Set<String> wanted, BiFunction<String, Object[], Object> handler)
            throws IOException, ReflectiveOperationException {
        loader = new Loader(jars);
        Map<String, MethodNode> moved = new HashMap<>();
        for (String w : wanted) {
            int dot = w.lastIndexOf('.');
            ClassNode node = new ClassNode();
            new ClassReader(loader.bytes(w.substring(0, dot))).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            for (MethodNode m : node.methods) {
                if (m.name.equals(w.substring(dot + 1)) && (m.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_BRIDGE)) == 0) {
                    moved.put(m.name + m.desc, m);
                }
            }
        }
        ClassNode out = new ClassNode();
        out.version = Opcodes.V1_5; // checked by inference: no frames to rebuild
        out.access = Opcodes.ACC_PUBLIC;
        out.name = NAME;
        out.superName = OBJECT;
        out.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "handler", HANDLER, null, null);
        Map<String, MethodNode> stubs = new HashMap<>();
        for (MethodNode m : moved.values()) {
            out.methods.add(move(m, moved, stubs));
        }
        out.methods.addAll(stubs.values());
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        out.accept(writer);
        methods = loader.define(writer.toByteArray());
        methods.getField("handler").set(null, handler);
        vec3 = loader.loadClass(VEC3.replace('/', '.'));
    }

    Object vec(double x, double y, double z) {
        try {
            return vec3.getConstructor(double.class, double.class, double.class).newInstance(x, y, z);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    double[] xyz(Object vec) {
        try {
            return new double[] {vec3.getField("x").getDouble(vec), vec3.getField("y").getDouble(vec),
                    vec3.getField("z").getDouble(vec)};
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs the moved method of this name; {@code args} starts with {@code this}. */
    void run(String name, Object... args) throws ReflectiveOperationException {
        for (Method m : methods.getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                m.invoke(null, args);
                return;
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static MethodNode move(MethodNode m, Map<String, MethodNode> moved, Map<String, MethodNode> stubs) {
        boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
        MethodNode out = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, m.name, erased(m.desc, !isStatic),
                null, null);
        out.instructions = m.instructions;
        out.tryCatchBlocks = m.tryCatchBlocks;
        InsnList code = m.instructions;
        for (AbstractInsnNode i : code.toArray()) {
            if (i instanceof FrameNode) {
                code.remove(i);
            } else if (i instanceof MethodInsnNode) {
                MethodInsnNode call = (MethodInsnNode) i;
                if (!real(call.owner)) {
                    boolean own = i.getOpcode() != Opcodes.INVOKESPECIAL || !call.name.equals(m.name);
                    boolean here = own && moved.containsKey(call.name + call.desc);
                    String desc = erased(call.desc, i.getOpcode() != Opcodes.INVOKESTATIC);
                    code.set(i, here ? new MethodInsnNode(Opcodes.INVOKESTATIC, NAME, call.name, desc, false)
                            : stub(stubs, call.name.equals("<init>") ? "new" : call.name, desc));
                } else {
                    call.desc = erased(call.desc, false);
                }
            } else if (i instanceof FieldInsnNode && !real(((FieldInsnNode) i).owner)) {
                FieldInsnNode f = (FieldInsnNode) i;
                boolean instance = f.getOpcode() == Opcodes.GETFIELD || f.getOpcode() == Opcodes.PUTFIELD;
                boolean get = f.getOpcode() == Opcodes.GETFIELD || f.getOpcode() == Opcodes.GETSTATIC;
                String desc = get ? "()" + f.desc : "(" + f.desc + ")V";
                code.set(i, stub(stubs, (get ? "get_" : "set_") + f.name, erased(desc, instance)));
            } else if (i instanceof InvokeDynamicInsnNode) {
                code.set(i, stub(stubs, "lambda", erased(((InvokeDynamicInsnNode) i).desc, false)));
            } else if (i instanceof TypeInsnNode && !real(((TypeInsnNode) i).desc)) {
                TypeInsnNode t = (TypeInsnNode) i;
                if (t.getOpcode() == Opcodes.NEW) {
                    code.set(i, new InsnNode(Opcodes.ACONST_NULL));
                } else if (t.getOpcode() == Opcodes.INSTANCEOF) {
                    String type = t.desc.substring(t.desc.lastIndexOf('/') + 1);
                    code.set(i, stub(stubs, "is_" + type, "(L" + OBJECT + ";)Z"));
                } else if (t.getOpcode() == Opcodes.CHECKCAST) {
                    code.remove(i);
                }
            }
        }
        return out;
    }

    private static boolean real(String type) {
        return type.startsWith("java/") || type.equals(VEC3) || type.equals(MTH);
    }

    /** The descriptor with every class that is not {@link #real} as Object, and {@code this} in front. */
    private static String erased(String desc, boolean self) {
        StringBuilder b = new StringBuilder(self ? "(L" + OBJECT + ";" : "(");
        for (Type t : Type.getArgumentTypes(desc)) {
            b.append(erased(t));
        }
        return b.append(')').append(erased(Type.getReturnType(desc))).toString();
    }

    private static String erased(Type t) {
        return t.getSort() < Type.ARRAY || t.getSort() == Type.OBJECT && real(t.getInternalName()) ? t.getDescriptor()
                : "L" + OBJECT + ";";
    }

    /** A static method that hands its arguments to the handler. */
    private static MethodInsnNode stub(Map<String, MethodNode> stubs, String name, String desc) {
        String id = "call_" + name;
        stubs.computeIfAbsent(id + desc, k -> {
            MethodNode s = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, id, desc, null, null);
            Type[] args = Type.getArgumentTypes(desc);
            s.visitFieldInsn(Opcodes.GETSTATIC, NAME, "handler", HANDLER);
            s.visitLdcInsn(name);
            s.visitIntInsn(Opcodes.BIPUSH, args.length);
            s.visitTypeInsn(Opcodes.ANEWARRAY, OBJECT);
            int slot = 0;
            for (int i = 0; i < args.length; i++) {
                s.visitInsn(Opcodes.DUP);
                s.visitIntInsn(Opcodes.BIPUSH, i);
                s.visitVarInsn(args[i].getOpcode(Opcodes.ILOAD), slot);
                String box = box(args[i]);
                if (box != null) {
                    s.visitMethodInsn(Opcodes.INVOKESTATIC, box, "valueOf",
                            "(" + args[i].getDescriptor() + ")L" + box + ";", false);
                }
                s.visitInsn(Opcodes.AASTORE);
                slot += args[i].getSize();
            }
            s.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/function/BiFunction", "apply",
                    "(L" + OBJECT + ";L" + OBJECT + ";)L" + OBJECT + ";", true);
            result(s, Type.getReturnType(desc));
            return s;
        });
        return new MethodInsnNode(Opcodes.INVOKESTATIC, NAME, id, desc, false);
    }

    private static void result(MethodNode s, Type type) {
        String box = box(type);
        if (type.getSort() == Type.VOID) {
            s.visitInsn(Opcodes.POP);
        } else if (box == null) {
            s.visitTypeInsn(Opcodes.CHECKCAST, type.getInternalName());
        } else {
            Label some = new Label();
            s.visitInsn(Opcodes.DUP);
            s.visitJumpInsn(Opcodes.IFNONNULL, some);
            s.visitInsn(Opcodes.POP);
            boolean wide = type.getSize() == 2;
            s.visitInsn(type.getSort() == Type.DOUBLE ? Opcodes.DCONST_0 : wide ? Opcodes.LCONST_0
                    : type.getSort() == Type.FLOAT ? Opcodes.FCONST_0 : Opcodes.ICONST_0);
            s.visitInsn(type.getOpcode(Opcodes.IRETURN));
            s.visitLabel(some);
            s.visitTypeInsn(Opcodes.CHECKCAST, box);
            s.visitMethodInsn(Opcodes.INVOKEVIRTUAL, box, type.getClassName() + "Value", "()" + type.getDescriptor(), false);
        }
        s.visitInsn(type.getOpcode(Opcodes.IRETURN));
    }

    private static String box(Type t) {
        switch (t.getSort()) {
            case Type.BOOLEAN: return "java/lang/Boolean";
            case Type.BYTE: return "java/lang/Byte";
            case Type.CHAR: return "java/lang/Character";
            case Type.SHORT: return "java/lang/Short";
            case Type.INT: return "java/lang/Integer";
            case Type.LONG: return "java/lang/Long";
            case Type.FLOAT: return "java/lang/Float";
            case Type.DOUBLE: return "java/lang/Double";
            default: return null;
        }
    }

    /** Mojang's classes and libraries, those of a newer Java marked as this one's: the vectors and maths use nothing newer. */
    private static final class Loader extends URLClassLoader {

        private static final int NEWEST = (int) Float.parseFloat(System.getProperty("java.class.version"));

        Loader(URL[] jars) {
            super(jars, ClassLoader.getSystemClassLoader().getParent());
        }

        Class<?> define(byte[] code) {
            return defineClass(null, code, 0, code.length);
        }

        byte[] bytes(String name) throws IOException {
            try (InputStream in = getResourceAsStream(name + ".class")) {
                if (in == null) {
                    throw new IOException("no class " + name);
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] part = new byte[8192];
                for (int n = in.read(part); n > 0; n = in.read(part)) {
                    out.write(part, 0, n);
                }
                return out.toByteArray();
            }
        }

        /** Of {@code Util} the maths only need {@code make}; its start makes thread pools with calls of a newer Java. */
        private static byte[] withoutStart(byte[] code) {
            ClassNode node = new ClassNode();
            new ClassReader(code).accept(node, 0);
            node.methods.removeIf(m -> m.name.equals("<clinit>"));
            ClassWriter writer = new ClassWriter(0);
            node.accept(writer);
            return writer.toByteArray();
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            try {
                byte[] code = bytes(name.replace('.', '/'));
                if (name.startsWith("net.minecraft.") && name.endsWith(".Util")) {
                    code = withoutStart(code);
                }
                int version = (code[6] & 0xFF) << 8 | code[7] & 0xFF;
                if (version > NEWEST) {
                    code[6] = 0;
                    code[7] = (byte) NEWEST;
                }
                return define(code);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }
}
