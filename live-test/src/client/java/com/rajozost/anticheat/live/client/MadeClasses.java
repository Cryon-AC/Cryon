package com.rajozost.anticheat.live.client;

import java.util.List;
import java.util.function.Function;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.GeneratorAdapter;
import org.objectweb.asm.commons.Method;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Classes that the older clients do not have, made for them, since the plugin's reader of a 1.20+ server and
 * {@link RealClient} ask for them.
 */
final class MadeClasses {

    private static final String LEVEL = "net/minecraft/world/level/block/";
    static final String STATE = LEVEL + "state/BlockState";
    /** From 1.16 on what the block states of the client and the server have in common. */
    private static final String STATE_BASE = LEVEL + "state/BlockBehaviour$BlockStateBase";
    private static final String REGISTRY = "net/minecraft/core/Registry";
    private static final List<String> REGISTRIES =
            List.of("BLOCK", "FLUID", "ITEM", "ENTITY_TYPE", "MOB_EFFECT", "ENCHANTMENT", "ATTRIBUTE");
    static final String HORSE = "net/minecraft/world/entity/animal/horse/AbstractHorse";
    private static final String ATTRIBUTES = "net/minecraft/world/entity/ai/attributes/Attributes";

    private MadeClasses() {
    }

    /** The class at {@code path}, or null; {@code client} gives the client's own ones. */
    static byte[] of(String path, Function<String, ClassNode> client) {
        return switch (path) {
            // 1.19.3's, for those before it
            case "net/minecraft/core/registries/BuiltInRegistries" -> constants(path, REGISTRIES, client.apply(REGISTRY));
            // 1.16's
            case ATTRIBUTES -> constants(path,
                    List.of("KNOCKBACK_RESISTANCE", "MOVEMENT_SPEED", "FLYING_SPEED", "ATTACK_SPEED", "JUMP_STRENGTH"),
                    client.apply("net/minecraft/world/entity/monster/SharedMonsterAttributes"), client.apply(HORSE));
            case STATE_BASE -> base(client.apply(STATE));
            case LEVEL + "GrowingPlantBlock" -> bytes(empty(path, "java/lang/Object"));
            default -> null;
        };
    }

    private static ClassWriter empty(String path, String parent) {
        ClassWriter made = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        made.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, path, null, parent, null);
        return made;
    }

    private static byte[] bytes(ClassWriter made) {
        made.visitEnd();
        return made.toByteArray();
    }

    /** With those of the fields that {@code from} have. */
    private static byte[] constants(String path, List<String> fields, ClassNode... from) {
        ClassWriter made = empty(path, "java/lang/Object");
        GeneratorAdapter code = new GeneratorAdapter(Opcodes.ACC_STATIC, new Method("<clinit>", Type.VOID_TYPE, new Type[0]),
                null, null, made);
        for (ClassNode has : from) {
            for (FieldNode field : has.fields) {
                if (fields.contains(field.name)) {
                    made.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, field.name, "Ljava/lang/Object;", null, null);
                    code.getStatic(Type.getObjectType(has.name), field.name, Type.getType(field.desc));
                    code.putStatic(Type.getObjectType(path), field.name, Type.getType(Object.class));
                }
            }
        }
        code.returnValue();
        code.endMethod();
        return bytes(made);
    }

    /** What {@code state} answers, for whoever asks by the base's name; {@link #onBase} puts the state on it. */
    private static byte[] base(ClassNode state) {
        ClassWriter made = empty(STATE_BASE, state.superName);
        for (MethodNode method : state.methods) {
            if (method.name.equals("<init>")) {
                Method start = new Method("<init>", start(method, state.superName).desc);
                GeneratorAdapter code = new GeneratorAdapter(Opcodes.ACC_PUBLIC, start, null, null, made);
                code.loadThis();
                code.loadArgs();
                code.invokeConstructor(Type.getObjectType(state.superName), start);
                code.returnValue();
                code.endMethod();
            } else if ((method.access & Opcodes.ACC_PUBLIC) != 0 && (method.access & Opcodes.ACC_STATIC) == 0) {
                made.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, method.name, method.desc, null, null).visitEnd();
            }
        }
        return bytes(made);
    }

    /** {@code node}, if it is a block state of a client before 1.16, on the {@link #base} made for it. */
    static void onBase(ClassNode node) {
        if (!node.name.equals(STATE) || node.superName.equals(STATE_BASE)) {
            return;
        }
        for (MethodNode method : node.methods) {
            if (method.name.equals("<init>")) {
                start(method, node.superName).owner = STATE_BASE;
            }
        }
        node.superName = STATE_BASE;
    }

    /** Where the constructor calls its parent's. */
    private static MethodInsnNode start(MethodNode constructor, String parent) {
        for (AbstractInsnNode code : constructor.instructions) {
            if (code instanceof MethodInsnNode call && call.name.equals("<init>") && call.owner.equals(parent)) {
                return call;
            }
        }
        throw new IllegalStateException("no parent in " + constructor.desc);
    }
}
