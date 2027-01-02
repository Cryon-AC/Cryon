package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.movement.Worn;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/**
 * Blocks, a place to start, what the player has on it, and how its keys are pressed. All of it is drawn from a seed, so
 * a failure can be played again alone ({@code -Doracle.only=<name> -Doracle.seed=<n>}). The scenes: {@link Scenes}.
 */
final class Scene {

    /** Puts a block, named as {@link SharedBlocks#put} reads it; {@code {a|b}} is one of them by chance. */
    interface Blocks {
        void put(int x, int y, int z, String block);
    }

    interface Layout {
        void build(Blocks b, Random r);
    }

    final String name;
    final Layout layout;
    final double startX;
    final double startY;
    final double startZ;
    /** How likely each key is held for a while. */
    double jump = 0.3D;
    double sneak = 0.12D;
    double sprint = 0.5D;
    double use = 0.08D;
    /** How far from its start the player may walk before it turns back. */
    double radius = 6.0D;
    /** How far up and down it looks, in degrees. */
    float pitch = 30.0F;
    /** Base values of {@code Attributes}. */
    final Map<String, Double> attributes = new HashMap<>();
    /** Amplifiers of {@code MobEffects}. */
    final Map<String, Integer> effects = new HashMap<>();

    /** Leather boots: it walks on powder snow. */
    boolean boots;
    /** All that it wears as {@link Worn} has it. */
    int worn;
    boolean aquaAffinity;
    /** The levels of what only a client up to 1.20.6 asks its armor for; null: nothing. */
    int[] enchanted;
    /** What the server puts in and around the player now and then, null: nothing. */
    String[] placed;
    /** Of how many layers, from the one that holds it up. */
    int placedHeight = 4;
    /** One such block every so many ticks. */
    int placedEvery = 8;
    /** It wears something to glide with, uses rockets then, and throws itself with a Riptide trident of this level. */
    boolean glider;
    boolean rockets;
    int riptide;
    /** The server throws the player now and then, up to this fast. */
    double thrown;
    /** The release its blocks came with: no older one plays it. */
    int since;
    /** Wind charges burst beside the player, each adding this much to its motion at the most. */
    double blown;

    Scene(String name, double startX, double startY, double startZ, Layout layout) {
        this.name = name;
        this.layout = layout;
        this.startX = startX;
        this.startY = startY;
        this.startZ = startZ;
    }

    Scene keys(double jump, double sneak, double sprint, double use) {
        this.jump = jump;
        this.sneak = sneak;
        this.sprint = sprint;
        this.use = use;
        return this;
    }

    Scene radius(double blocks) {
        radius = blocks;
        return this;
    }

    Scene pitch(float degrees) {
        pitch = degrees;
        return this;
    }

    Scene attribute(String name, double value) {
        attributes.put(name, value);
        return this;
    }

    Scene boots() {
        boots = true;
        worn = Worn.of(true, 0, 0, 0);
        return this;
    }

    Scene enchanted(int soulSpeed, int depthStrider, int swiftSneak) {
        enchanted = new int[] {soulSpeed, depthStrider, swiftSneak};
        worn = Worn.of(false, soulSpeed, depthStrider, swiftSneak);
        return this;
    }

    /** Aqua Affinity on its helmet, of a client whose own armor tells. */
    Scene aquaAffinity() {
        aquaAffinity = true;
        worn |= Worn.AQUA_AFFINITY;
        return this;
    }

    Scene glider() {
        glider = true;
        return this;
    }

    Scene rockets() {
        rockets = true;
        return this;
    }

    Scene riptide(int level) {
        riptide = level;
        return this;
    }

    Scene placed(String... palette) {
        placed = palette;
        return this;
    }

    /** Only the floor under its feet changes. */
    Scene undermined(String... palette) {
        placedHeight = 1;
        placedEvery = 2;
        return placed(palette);
    }

    Scene since(int protocol) {
        since = protocol;
        return this;
    }

    Scene blown(double blocks) {
        blown = blocks;
        return this;
    }

    Scene thrown(double blocks) {
        thrown = blocks;
        return this;
    }

    Scene effect(String name, int amplifier) {
        effects.put(name, amplifier);
        return this;
    }

    /** What the player holds down and looks at in one tick. */
    static final class Input {
        int forward;
        int strafe;
        boolean jump;
        boolean sneak;
        boolean sprint;
        boolean using;
        float yaw;
        float pitch;

        @Override
        public String toString() {
            return "forward " + forward + " strafe " + strafe + (jump ? " jump" : "") + (sneak ? " sneak" : "")
                    + (sprint ? " sprint" : "") + (using ? " use" : "") + " yaw " + yaw + " pitch " + pitch;
        }
    }

    /** Keys held for 1-10 ticks at a time, the look drifting a little every tick. */
    final class Keys {
        private final Random r;
        private final Input in = new Input();
        private int left;

        Keys(Random r) {
            this.r = r;
            in.yaw = r.nextFloat() * 360.0F - 180.0F;
        }

        Input next(double x, double z) {
            if (left-- <= 0) {
                left = 1 + r.nextInt(10);
                double dx = startX - x;
                double dz = startZ - z;
                if (dx * dx + dz * dz > radius * radius) {
                    in.yaw = (float) Math.toDegrees(Math.atan2(-dx, dz)) + (r.nextFloat() - 0.5F) * 20.0F;
                    in.forward = 1;
                } else {
                    in.yaw += (r.nextFloat() - 0.5F) * 90.0F;
                    double f = r.nextDouble();
                    in.forward = f < 0.15D ? -1 : f < 0.35D ? 0 : 1;
                }
                double s = r.nextDouble();
                in.strafe = s < 0.18D ? -1 : s < 0.35D ? 1 : 0;
                in.jump = r.nextDouble() < jump;
                in.sneak = r.nextDouble() < sneak;
                in.using = r.nextDouble() < use;
                in.sprint = r.nextDouble() < sprint;
                in.pitch = (r.nextFloat() - 0.5F) * 2.0F * pitch;
            }
            in.yaw += (r.nextFloat() - 0.5F) * 4.0F;
            in.pitch = Math.max(-90.0F, Math.min(90.0F, in.pitch + (r.nextFloat() - 0.5F) * 2.0F));
            return in;
        }
    }

    /** {@code stairs[facing={north|south}]} with one of each choice. */
    static String choose(String block, Random r) {
        String text = block;
        int open = text.indexOf('{');
        while (open >= 0) {
            int close = text.indexOf('}', open);
            String[] choices = text.substring(open + 1, close).split("\\|", -1);
            text = text.substring(0, open) + choices[r.nextInt(choices.length)] + text.substring(close + 1);
            open = text.indexOf('{');
        }
        return text;
    }
}
