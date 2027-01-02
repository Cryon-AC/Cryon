package com.rajozost.anticheat.live.client;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.GeneratorAdapter;
import org.objectweb.asm.commons.Method;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Loads a client's own classes under the names of Mojang's source. The classes in {@link #hollow} (the game, its level,
 * its connection, its screen; or one method, {@code path.name}) lose their code: each method only asks {@link Answers},
 * so a player can live in them without a window or a server. Everything else, the player and the blocks above all, is what Mojang shipped.
 */
final class ClientLoader extends URLClassLoader {

    static {
        registerAsParallelCapable();
    }

    private static final Method ASK = Method.getMethod("Object ask(String, Object[])");
    private static final Type ANSWERS = Type.getType(Answers.class);

    private final Set<String> hollow;
    private final Set<String> real;
    private final Set<String> ours;
    private final MojangNames names;

    /**
     * {@code real}: methods of the hollow classes that keep their code, {@code path.name}. {@code ours}: classes of Cryon that find the client's by name, so this loader must be the one that has them.
     */
    ClientLoader(List<Path> jars, MojangNames names, Set<String> hollow, Set<String> real,
                 Set<String> ours) throws IOException {
        super(urls(jars), ClientLoader.class.getClassLoader());
        this.hollow = hollow;
        this.real = real;
        this.names = names;
        this.ours = ours;
    }

    private static URL[] urls(List<Path> jars) throws MalformedURLException {
        URL[] urls = new URL[jars.size()];
        for (int i = 0; i < urls.length; i++) {
            urls[i] = jars.get(i).toUri().toURL();
        }
        return urls;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (ours.contains(name)) {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    byte[] code = read(getParent().getResource(name.replace('.', '/') + ".class"), name);
                    loaded = defineClass(name, code, 0, code.length);
                }
                return loaded;
            }
        }
        return super.loadClass(name, resolve);
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        String path = name.replace('.', '/');
        URL file = findResource((names == null ? path : names.inJar(path)) + ".class");
        byte[] made = file == null ? MadeClasses.of(path, this::rewritten) : null;
        if (made != null) {
            return defineClass(name, made, 0, made.length);
        }
        byte[] code = read(file, name);
        if (path.startsWith("net/minecraft/") || names != null && (path.startsWith("com/mojang/blaze3d/")
                || path.startsWith("com/mojang/math/") || path.startsWith("com/mojang/realmsclient/"))) {
            ClassWriter writer = new ClassWriter(0);
            ClassNode node = rewrite(path, code);
            MadeClasses.onBase(node);
            node.accept(writer);
            code = writer.toByteArray();
        }
        return defineClass(name, code, 0, code.length);
    }

    private static byte[] read(URL from, String name) throws ClassNotFoundException {
        if (from == null) {
            throw new ClassNotFoundException(name);
        }
        try (InputStream in = from.openStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new ClassNotFoundException(name, e);
        }
    }

    private ClassNode rewritten(String path) {
        try {
            return rewrite(path, read(findResource(names.inJar(path) + ".class"), path));
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private ClassNode rewrite(String path, byte[] code) {
        ClassNode node = new ClassNode();
        new ClassReader(code).accept(names == null ? node : new ClassRemapper(node, names), 0);
        boolean all = hollow.contains(path);
        node.methods.replaceAll(m -> hollow.contains(path + "." + m.name)
                || all && !computes(node, m) && !real.contains(path + "." + m.name) ? hollowed(node, m) : m);
        OldNames.add(node);
        return node;
    }

    /** The static methods of the classes the server has too only compute, and stay. */
    private static boolean computes(ClassNode owner, MethodNode method) {
        return (method.access & Opcodes.ACC_STATIC) != 0 && !owner.name.startsWith("net/minecraft/client/");
    }

    /**
     * The method asking {@link Answers} instead. Constructors stay; what a client's class sets up when it is loaded (its
     * window, its textures) goes.
     */
    private static MethodNode hollowed(ClassNode owner, MethodNode method) {
        boolean client = owner.name.startsWith("net/minecraft/client/");
        boolean isStatic = (method.access & Opcodes.ACC_STATIC) != 0;
        if (method.name.equals("<clinit>") && client && !owner.name.endsWith("/ClientLevel")) {
            MethodNode empty = new MethodNode(method.access, method.name, method.desc, null, null);
            empty.instructions.add(new InsnNode(Opcodes.RETURN));
            return empty;
        }
        if ((method.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0 || method.name.startsWith("<")) {
            return method;
        }
        MethodNode asking = new MethodNode(Opcodes.ASM9, method.access, method.name, method.desc, method.signature,
                method.exceptions.toArray(new String[0]));
        GeneratorAdapter code = new GeneratorAdapter(asking, method.access, method.name, method.desc);
        Type[] arguments = Type.getArgumentTypes(method.desc);
        int first = isStatic ? 0 : 1;
        code.push(owner.name.substring(owner.name.lastIndexOf('/') + 1) + "." + method.name);
        code.push(arguments.length + first);
        code.newArray(Type.getType(Object.class));
        for (int i = 0; i < arguments.length + first; i++) {
            code.dup();
            code.push(i);
            if (i < first) {
                code.loadThis();
            } else {
                code.loadArg(i - first);
                code.box(arguments[i - first]);
            }
            code.arrayStore(Type.getType(Object.class));
        }
        code.invokeStatic(ANSWERS, ASK);
        answer(code, Type.getReturnType(method.desc));
        code.returnValue();
        asking.maxStack = 8;
        asking.maxLocals = 2 * arguments.length + 1;
        return asking;
    }

    /** The answer as the method's own type; null is 0 or false. */
    private static void answer(GeneratorAdapter code, Type type) {
        if (type.getSort() == Type.VOID) {
            code.pop();
        } else if (type.getSort() >= Type.ARRAY) {
            code.checkCast(type);
        } else if (type.getSort() == Type.BOOLEAN) {
            code.invokeStatic(ANSWERS, Method.getMethod("boolean truth(Object)"));
        } else {
            code.invokeStatic(ANSWERS, Method.getMethod("Number number(Object)"));
            code.unbox(type);
        }
    }
}
