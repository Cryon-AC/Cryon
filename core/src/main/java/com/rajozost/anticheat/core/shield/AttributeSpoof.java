package com.rajozost.anticheat.core.shield;

/**
 * Which attributes of another player ({@code S20 UpdateAttributes}) a viewer is not sent. A 1.8 server sends two for a
 * player, a modern one over twenty; a client uses none of these for someone else (it draws no health and does not move
 * the player itself, unlike the scale or how far a name tag shows, which stay):
 * <ul>
 *   <li>the maximum health, which shows a Health Boost and turns any number into a share: with {@code health};</li>
 *   <li>the movement speed, whose modifiers name Speed and Slowness and their level: with {@code effects}. Sprinting is
 *       in it as well, and in the flags every client gets. On a modern server also what Haste, Strength, Luck and Jump
 *       Boost change;</li>
 *   <li>on a modern server what the armor and its enchantments give (Swift Sneak, Depth Strider, Blast Protection,
 *       Efficiency, ...): with {@code equipment}.</li>
 * </ul>
 * They are left out, not replaced: a packet that came with an effect would tell that there was one.
 */
public final class AttributeSpoof {

    private static final String MAX_HEALTH = "maxhealth";
    private static final String MOVEMENT_SPEED = "movementspeed";
    private static final String[] HEALTH = {"maxabsorption"};
    private static final String[] EFFECTS = {"attackspeed", "attackdamage", "luck", "jumpstrength", "safefalldistance"};
    private static final String[] EQUIPMENT = {"armor", "armortoughness", "knockbackresistance", "attackdamage",
            "explosionknockbackresistance", "burningtime", "miningefficiency", "movementefficiency", "oxygenbonus",
            "sneakingspeed", "submergedminingspeed", "sweepingdamageratio", "watermovementefficiency"};

    private AttributeSpoof() {
    }

    /** Whether the attribute of this name is not sent. {@code generic.maxHealth}, {@code minecraft:max_health}, ... */
    public static boolean hidden(String key, ShieldSettings settings) {
        return settings.health() && named(key, MAX_HEALTH) || settings.effects() && named(key, MOVEMENT_SPEED);
    }

    /** {@link #hidden} on a modern server. */
    public static boolean hiddenOnModern(String key, ShieldSettings settings) {
        return hidden(key, settings) || settings.health() && named(key, HEALTH)
                || settings.effects() && named(key, EFFECTS) || settings.equipment() && named(key, EQUIPMENT);
    }

    private static boolean named(String key, String[] names) {
        for (String name : names) {
            if (named(key, name)) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code key} ends in {@code name} (lower case), whatever its case and underscores. No allocation. */
    private static boolean named(String key, String name) {
        if (key == null) {
            return false;
        }
        int k = key.length() - 1;
        for (int n = name.length() - 1; n >= 0; n--, k--) {
            while (k >= 0 && key.charAt(k) == '_') {
                k--;
            }
            if (k < 0 || Character.toLowerCase(key.charAt(k)) != name.charAt(n)) {
                return false;
            }
        }
        return k < 0 || !Character.isLetterOrDigit(key.charAt(k));
    }
}
