package com.rajozost.anticheat.live.client;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.GeneratorAdapter;
import org.objectweb.asm.commons.Method;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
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

    /** Class, name and the name it had. */
    private static final String[][] UP_TO_1_15 = {
        {"entity/Entity", "isEyeInFluid", "isUnderLiquid"},
        {"entity/LivingEntity", "forceAddEffect", "addEffect"},
        {"entity/ai/attributes/ModifiableAttributeInstance", "addTransientModifier", "addModifier"},
        {"item/ItemStack", "isCorrectToolForDrops", "canDestroySpecial"},
        {"level/block/state/BlockState", "isSuffocating", "isViewBlocking"}}; // up to 1.14.4

    private OldNames() {
    }

    static void add(ClassNode node) {
        Type own = Type.getObjectType(node.name);
        for (String[] name : UP_TO_1_15) {
            if (node.name.equals("net/minecraft/world/" + name[0]) && !has(node, name[1])) {
                also(node, name[1], name[2]);
            }
        }
        if ((node.name.equals(STATE) || node.name.equals(MadeClasses.STATE)) && has(node, "getMaterial")) {
            for (String[] name : OF_MATERIAL) {
                is(node, name[0], code -> {
                    code.invokeVirtual(own, asks("getMaterial", MATERIAL));
                    code.invokeVirtual(MATERIAL, asks(name[1], Type.BOOLEAN_TYPE));
                });
            }
            is(node, "requiresCorrectToolForDrops", code -> { // up to 1.15.2
                code.invokeVirtual(own, asks("getMaterial", MATERIAL));
                code.invokeVirtual(MATERIAL, asks("isAlwaysDestroyable", Type.BOOLEAN_TYPE));
                code.not();
            });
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
        } else if (node.name.equals("net/minecraft/world/entity/Entity") && !has(node, "onGround")) {
            boolean asked = has(node, "isOnGround"); // 1.16 on
            is(node, "onGround", code -> {
                if (asked) {
                    code.invokeVirtual(own, asks("isOnGround", Type.BOOLEAN_TYPE));
                } else {
                    code.getField(own, "onGround", Type.BOOLEAN_TYPE);
                }
            });
            if (!asked) {
                add(node, "setOnGround", "(Z)V", code -> {
                    code.loadThis();
                    code.loadArg(0);
                    code.putField(own, "onGround", Type.BOOLEAN_TYPE);
                });
            }
            if (!has(node, "getYRot")) {
                turns(node, own); // up to 1.16.5
            }
        } else if (node.name.equals("net/minecraft/tags/BlockTags") && !hasField(node, "CLIMBABLE")) {
            climbable(node, own);
        } else if (node.name.equals(BLOCK.getInternalName()) && !has(node, "getSpeedFactor")) {
            // 1.14's soul sand slows whoever is in it, which the plugin tells by its later factor.
            add(node, "getJumpFactor", "()F", code -> code.push(1.0F));
            add(node, "getSpeedFactor", "()F", code -> {
                Label none = code.newLabel();
                code.push(1.0F);
                code.loadThis();
                code.instanceOf(Type.getObjectType("net/minecraft/world/level/block/SoulsandBlock"));
                code.ifZCmp(GeneratorAdapter.EQ, none);
                code.pop();
                code.push(0.4F);
                code.mark(none);
            });
        } else if (node.name.equals(MadeClasses.HORSE)) {
            node.fields.stream().filter(f -> f.name.equals("JUMP_STRENGTH")).forEach(f ->
                    f.access = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL);
        }
    }

    /** 1.16's tag, made as its others are; {@link ClientTags} knows what is in it. */
    private static void climbable(ClassNode node, Type own) {
        Type tag = Type.getObjectType("net/minecraft/tags/TagKey");
        node.fields.add(new FieldNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "CLIMBABLE", tag.getDescriptor(), null, null));
        MethodNode start = node.methods.stream().filter(m -> m.name.equals("<clinit>")).findFirst().orElseThrow();
        MethodNode made = new MethodNode();
        GeneratorAdapter code = new GeneratorAdapter(made, Opcodes.ACC_STATIC, "<clinit>", "()V");
        code.push("climbable");
        code.invokeStatic(own, new Method("bind", tag, new Type[] {Type.getType(String.class)}));
        code.putStatic(own, "CLIMBABLE", tag);
        for (AbstractInsnNode end : start.instructions.toArray()) {
            if (end.getOpcode() == Opcodes.RETURN) {
                start.instructions.insertBefore(end, made.instructions);
            }
        }
    }

    /** Its place (up to 1.14.4), its rotation, and where it was a tick ago: fields, with nothing to ask for them. */
    private static void turns(ClassNode node, Type own) {
        for (String axis : new String[] {"x", "y", "z"}) {
            if (!has(node, "get" + axis.toUpperCase(Locale.ROOT))) {
                add(node, "get" + axis.toUpperCase(Locale.ROOT), "()D", code -> {
                    code.loadThis();
                    code.getField(own, axis, Type.DOUBLE_TYPE);
                });
            }
        }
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

    /** The method {@code older} by its later name. */
    private static void also(ClassNode node, String name, String older) {
        for (MethodNode method : List.copyOf(node.methods)) {
            if (method.name.equals(older)) {
                add(node, name, method.desc, code -> {
                    code.loadThis();
                    code.loadArgs();
                    code.invokeVirtual(Type.getObjectType(node.name), new Method(older, method.desc));
                });
            }
        }
    }

    private static boolean has(ClassNode node, String method) {
        return node.methods.stream().anyMatch(m -> m.name.equals(method));
    }

    private static boolean hasField(ClassNode node, String field) {
        return node.fields.stream().anyMatch(f -> f.name.equals(field));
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
        method.maxLocals = Type.getArgumentsAndReturnSizes(describes) >> 2;
        node.methods.add(method);
    }
}
