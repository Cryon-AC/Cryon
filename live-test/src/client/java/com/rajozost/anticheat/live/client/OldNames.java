package com.rajozost.anticheat.live.client;

import java.util.function.Consumer;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.GeneratorAdapter;
import org.objectweb.asm.commons.Method;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * What the clients before 1.20 have under another name, given to them under the one that the plugin's reader of a
 * 1.20+ server and {@link RealClient} ask for.
 */
final class OldNames {

    private static final String STATE = "net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase";
    private static final Type MATERIAL = Type.getObjectType("net/minecraft/world/level/material/Material");

    private static final Type BLOCK = Type.getObjectType("net/minecraft/world/level/block/Block");
    private static final Type OFFSET = Type.getObjectType("net/minecraft/world/level/block/state/BlockBehaviour$OffsetType");
    private static final String[][] OF_MATERIAL = {{"blocksMotion", "blocksMotion"}, {"canBeReplaced", "isReplaceable"}};
    private static final Type REGISTRY = Type.getObjectType("net/minecraft/core/Registry");
    /** The first {@link #DEFAULTED} are registries with a default. */
    private static final String[] REGISTRIES = {"BLOCK", "FLUID", "ITEM", "ENTITY_TYPE", "MOB_EFFECT", "ENCHANTMENT", "ATTRIBUTE"};
    private static final int DEFAULTED = 4;

    private OldNames() {
    }

    static void add(ClassNode node) {
        Type own = Type.getObjectType(node.name);
        if (node.name.equals(STATE) && has(node, "getMaterial")) {
            for (String[] name : OF_MATERIAL) {
                is(node, name[0], code -> {
                    code.invokeVirtual(own, asks("getMaterial", MATERIAL));
                    code.invokeVirtual(MATERIAL, asks(name[1], Type.BOOLEAN_TYPE));
                });
            }
            boolean state = has(node, "getOffsetType");
            is(node, "hasOffsetFunction", code -> {
                if (!state) {
                    code.invokeVirtual(own, asks("getBlock", BLOCK)); // up to 1.18.2
                }
                code.invokeVirtual(state ? own : BLOCK, asks("getOffsetType", OFFSET));
                code.invokeVirtual(OFFSET, asks("ordinal", Type.INT_TYPE)); // none, XZ, XYZ
                code.push(1);
                code.math(GeneratorAdapter.ADD, Type.INT_TYPE);
                code.push(1);
                code.math(GeneratorAdapter.SHR, Type.INT_TYPE);
            });
        } else if (node.name.equals("net/minecraft/world/entity/Entity") && has(node, "isOnGround")) {
            is(node, "onGround", code -> code.invokeVirtual(own, asks("isOnGround", Type.BOOLEAN_TYPE)));
            if (!has(node, "getYRot")) {
                turns(node, own); // up to 1.16.5
            }
        }
    }

    /** Its rotation, and where it was a tick ago: fields, with nothing to ask for them. */
    private static void turns(ClassNode node, Type own) {
        for (String field : new String[] {"yRot", "xRot"}) {
            String name = Character.toUpperCase(field.charAt(0)) + field.substring(1);
            add(node, "get" + name, "()F", code -> {
                code.loadThis();
                code.getField(own, field, Type.FLOAT_TYPE);
            });
            add(node, "set" + name, "(F)V", code -> {
                code.loadThis();
                code.loadArg(0);
                code.putField(own, field, Type.FLOAT_TYPE);
            });
        }
        add(node, "setOldPosAndRot", "()V", code -> {
            for (String axis : new String[] {"X", "Y", "Z"}) {
                for (String old : new String[] {axis.toLowerCase() + "o", axis.toLowerCase() + "Old"}) {
                    code.loadThis();
                    code.loadThis();
                    code.invokeVirtual(own, asks("get" + axis, Type.DOUBLE_TYPE));
                    code.putField(own, old, Type.DOUBLE_TYPE);
                }
            }
            for (String field : new String[] {"yRot", "xRot"}) {
                code.loadThis();
                code.loadThis();
                code.getField(own, field, Type.FLOAT_TYPE);
                code.putField(own, field + "O", Type.FLOAT_TYPE);
            }
        });
    }

    /** 1.19.3's {@code BuiltInRegistries} for those before it, which have the same ones in {@code Registry}; else null. */
    static byte[] made(String path) {
        if (!path.equals("net/minecraft/core/registries/BuiltInRegistries")) {
            return null;
        }
        ClassWriter made = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        made.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, path, null, "java/lang/Object", null);
        Method start = new Method("<clinit>", Type.VOID_TYPE, new Type[0]);
        GeneratorAdapter code = new GeneratorAdapter(Opcodes.ACC_STATIC, start, null, null, made);
        for (int i = 0; i < REGISTRIES.length; i++) {
            made.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, REGISTRIES[i], "Ljava/lang/Object;", null, null);
            code.getStatic(REGISTRY, REGISTRIES[i], i < DEFAULTED ? Type.getObjectType("net/minecraft/core/DefaultedRegistry")
                    : REGISTRY);
            code.putStatic(Type.getObjectType(path), REGISTRIES[i], Type.getType(Object.class));
        }
        code.returnValue();
        code.endMethod();
        made.visitEnd();
        return made.toByteArray();
    }

    private static boolean has(ClassNode node, String method) {
        return node.methods.stream().anyMatch(m -> m.name.equals(method));
    }

    private static Method asks(String name, Type answer) {
        return new Method(name, answer, new Type[0]);
    }

    /** {@code boolean name()} for {@code node} if it has none: {@code answer} finds the object itself on the stack. */
    private static void is(ClassNode node, String name, Consumer<GeneratorAdapter> answer) {
        if (node.methods.stream().anyMatch(m -> m.name.equals(name) && m.desc.equals("()Z"))) {
            return;
        }
        add(node, name, "()Z", code -> {
            code.loadThis();
            answer.accept(code);
        });
    }

    private static void add(ClassNode node, String name, String describes, Consumer<GeneratorAdapter> does) {
        MethodNode method = new MethodNode(Opcodes.ASM9, Opcodes.ACC_PUBLIC, name, describes, null, null);
        GeneratorAdapter code = new GeneratorAdapter(method, Opcodes.ACC_PUBLIC, name, describes);
        does.accept(code);
        code.returnValue();
        method.maxStack = 4;
        method.maxLocals = 2;
        node.methods.add(method);
    }
}
