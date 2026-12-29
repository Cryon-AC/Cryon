package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.movement.SpecialMotion;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** What a {@link RealClient} flies with: an elytra, the rockets that carry it, and a trident with Riptide. */
final class Gear {

    /** {@code Entity.FLAG_FALL_FLYING} of its flag byte. */
    static final int GLIDES = 0x80;
    /** {@code LivingEntity.LIVING_ENTITY_FLAG_SPIN_ATTACK}. */
    private static final int SPINS = 4;

    private final RealClient client;
    private final List<Object> rockets = new ArrayList<>();

    Gear(RealClient client) {
        this.client = client;
    }

    void wear(Scene scene) throws ReflectiveOperationException {
        rockets.clear();
        glider(scene.glider);
        client.answers.put("EnchantmentHelper.pickHighestLevel", Optional.empty());
        // Another item in the hand starts the charge of its attacks over, which a real client tells the server of.
        hold(scene.riptide > 0 ? "TRIDENT" : "BOW");
    }

    /** An elytra on its chest, or none. */
    void glider(boolean wears) throws ReflectiveOperationException {
        // From 1.21.2 on any armor may be a glider.
        client.answers.put("LivingEntity.canGlideUsing", wears);
        Object chest = client.reach.constant("world.entity.EquipmentSlot", "CHEST");
        client.call("setItemSlot", chest, stack(wears ? "ELYTRA" : "AIR"));
    }

    /** Has drawn its item long enough for a throw. */
    void drawn() throws ReflectiveOperationException {
        Reach.field(client.player.getClass(), "useItemRemaining").set(client.player, 100);
    }

    private Object stack(String item) throws ReflectiveOperationException {
        Reach reach = client.reach;
        Object type = reach.constant("world.item.Items", item);
        Object holder = reach.call(type, "builtInRegistryHolder");
        if (reach.method(holder.getClass(), "bindComponents", 1) != null) {
            // 26.x: an item's components come with the data packs; none matters here.
            reach.call(holder, "bindComponents", reach.constant("core.component.DataComponentMap", "EMPTY"));
        }
        return reach.call(type, "getDefaultInstance");
    }

    /** Starts to use the item, now in its hand. */
    void use(String item) throws ReflectiveOperationException {
        client.call("startUsingItem", hold(item));
    }

    private Object hold(String item) throws ReflectiveOperationException {
        Object hand = client.reach.constant("world.InteractionHand", "MAIN_HAND");
        client.call("setItemInHand", hand, stack(item));
        return hand;
    }

    /**
     * {@code MultiPlayerGameMode.releaseUsingItem} with a trident of this level of Riptide in the hand, in the rain or
     * not. {@code far}: the client throws it farther than the level does. True if it threw the player.
     */
    boolean release(int level, boolean far, boolean rain) throws ReflectiveOperationException {
        float strength = SpecialMotion.riptideStrength(client.protocol, level);
        client.answers.put("EnchantmentHelper.getTridentSpinAttackStrength", far ? strength * 1.1F : strength);
        // Up to 1.20.6 the trident asks for the level and works out the strength itself.
        client.answers.put("EnchantmentHelper.getRiptide", far ? level + 1 : level);
        client.answers.put("Level.isRainingAt", rain);
        int before = (Integer) client.field("autoSpinAttackTicks");
        Reach.field(client.player.getClass(), "autoSpinAttackTicks").set(client.player, 0);
        client.call("releaseUsingItem");
        boolean thrown = (Integer) client.field("autoSpinAttackTicks") > 0;
        if (!thrown) {
            Reach.field(client.player.getClass(), "autoSpinAttackTicks").set(client.player, before);
        }
        return thrown;
    }

    /** The server's word on whether it spins. */
    void spins(boolean spins) throws ReflectiveOperationException {
        client.data("DATA_LIVING_ENTITY_FLAGS", spins ? SPINS : 0);
    }

    boolean spinning() throws ReflectiveOperationException {
        return client.is("isAutoSpinAttack");
    }

    /** The server's {@code ClientboundAddEntityPacket} for a rocket the player used while gliding. */
    Object rocket() throws ReflectiveOperationException {
        Reach reach = client.reach;
        Class<?> type = reach.anyType("world.entity.projectile.FireworkRocketEntity",
                "world.entity.projectile.projectile.FireworkRocketEntity");
        for (Constructor<?> c : type.getDeclaredConstructors()) {
            Class<?>[] p = c.getParameterTypes();
            if (p.length == 3 && p[2].getSimpleName().equals("LivingEntity")) {
                c.setAccessible(true);
                Object rocket = c.newInstance(client.level, stack("FIREWORK_ROCKET"), client.player);
                Reach.flag(rocket, "noPhysics", true);
                rockets.add(rocket);
                return rocket;
            }
        }
        throw new IllegalStateException("no rocket for a player");
    }

    void remove(Object rocket) {
        rockets.removeIf(r -> r == rocket);
    }

    int rockets() {
        return rockets.size();
    }

    /** The rockets' ticks: the level's entities tick in the order they came, the player first. */
    void tick() throws ReflectiveOperationException {
        for (Object rocket : rockets) {
            client.reach.call(rocket, "tick");
        }
    }
}
