package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.ConnectionEvents;
import org.bukkit.entity.Player;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;

import static com.rajozost.anticheat.spigot.engine.modern.ServerEntities.STACK;

/**
 * What a stack's components make of its use ({@code Item.use}, {@code LocalPlayer.modifyInput}), from 1.20.5 on: a
 * plugin's or a data pack's sword that blocks, food that is eaten faster, a weapon that does not slow whoever uses it.
 * Read without a lock, as {@link ModernItems} does.
 */
final class UseComponents {

    private static final String KIND = "net.minecraft.core.component.DataComponentType";
    private static final String MAP = "net.minecraft.core.component.DataComponentMap";
    private static final String INVENTORY = "net.minecraft.world.entity.player.Inventory";
    private static final String EFFECTS = "net.minecraft.world.item.component.UseEffects";
    /** {@code UseEffects.DEFAULT}. */
    private static final float SLOW = 0.2F;
    static final int NOT_OWN = -1;

    /** The components by which a use starts, or not, and how long it lasts: those that this release has. */
    private static final Object[] USES = known("FOOD", "CONSUMABLE", "USE_COOLDOWN", "EQUIPPABLE", "BLOCKS_ATTACKS",
            "KINETIC_WEAPON");
    /** 1.21.11+. */
    private static final Object[] SLOWS = known("USE_EFFECTS");
    private static final Object[] CHARGES = known("MINIMUM_ATTACK_CHARGE");

    private static final MethodHandle GET_INVENTORY = method(USES, Object.class, "net.minecraft.world.entity.player.Player",
            "getInventory", INVENTORY);
    private static final MethodHandle GET_STACK = method(USES, Object.class, INVENTORY, "getItem", STACK, "int");
    private static final MethodHandle GET = method(USES, Object.class, STACK, "get", "java.lang.Object", KIND);
    private static final MethodHandle OF_TYPE = method(USES, Object.class, "net.minecraft.world.item.Item", "components",
            MAP);
    private static final MethodHandle GET_OF_TYPE = method(USES, Object.class, MAP, "get", "java.lang.Object", KIND);
    private static final MethodHandle SPEED = method(SLOWS, float.class, EFFECTS, "speedMultiplier", "float");
    private static final MethodHandle SPRINTS = method(SLOWS, boolean.class, EFFECTS, "canSprint", "boolean");

    private UseComponents() {
    }

    /** The server's stack in that slot of the inventory, to ask the others about; null before 1.20.5. */
    static Object stack(Player player, int slot) {
        if (GET_STACK == null) {
            return null;
        }
        try {
            return (Object) GET_STACK.invokeExact((Object) GET_INVENTORY.invokeExact(ServerBlocks.player(player)), slot);
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }

    /** Its use is not that of its type. */
    static boolean ownUse(Object stack) {
        if (stack == null) {
            return false;
        }
        try {
            Object all = (Object) OF_TYPE.invokeExact((Object) ServerEntities.GET_ITEM.invokeExact(stack));
            for (Object c : USES) {
                if ((Object) GET.invokeExact(stack, c) != (Object) GET_OF_TYPE.invokeExact(all, c)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }

    /** The {@code USE_*} of an item that slows its user otherwise than most, as a spear, which does not; else -1. */
    static int ownPace(Object stack) {
        if (stack == null || SLOWS.length == 0) {
            return NOT_OWN;
        }
        try {
            Object effects = (Object) GET.invokeExact(stack, SLOWS[0]);
            if (effects == null) {
                return NOT_OWN;
            }
            float pace = (float) SPEED.invokeExact(effects);
            return pace != SLOW ? ConnectionEvents.USE_PACE + Math.round(pace * 100.0F)
                    : (boolean) SPRINTS.invokeExact(effects) ? ConnectionEvents.USE_UNCLEAR : NOT_OWN;
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }

    /** Its owner's client sends no attack with it before it is fully charged. */
    static boolean fullCharge(Object stack) {
        if (stack == null || CHARGES.length == 0) {
            return false;
        }
        try {
            Object least = (Object) GET.invokeExact(stack, CHARGES[0]);
            return least instanceof Float && (Float) least >= 1.0F;
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }

    /** Null if this release has none of the components. */
    private static MethodHandle method(Object[] components, Class<?> returns, String owner, String name, String type,
                                       String... parameters) {
        if (components.length == 0) {
            return null;
        }
        Class<?>[] real = new Class<?>[parameters.length];
        MethodType as = MethodType.methodType(returns, Object.class);
        for (int i = 0; i < real.length; i++) {
            real[i] = ServerNames.type(parameters[i]);
            as = as.appendParameterTypes(real[i].isPrimitive() ? real[i] : Object.class);
        }
        return ServerNames.find(owner, name, type, real).asType(as);
    }

    private static Object[] known(String... names) {
        Class<?> components = ServerNames.known("net.minecraft.core.component.DataComponents");
        List<Object> all = new ArrayList<>();
        for (String name : names) {
            try {
                if (components != null) {
                    all.add(components.getField(name).get(null));
                }
            } catch (NoSuchFieldException e) {
                continue; // of a later release
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        return all.toArray();
    }
}
