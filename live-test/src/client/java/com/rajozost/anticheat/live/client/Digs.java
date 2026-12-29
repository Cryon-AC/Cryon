package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Random;
import java.util.function.Consumer;

/**
 * The attack button of the {@link JudgeRun}'s client, held now and then: {@code MultiPlayerGameMode} with the damage per
 * tick of the real player and block ({@code BlockState.getDestroyProgress}), and the FastBreakA of what the server hears.
 * A block it broke is there again at once, as in a cobblestone generator: with the button down it digs on without a START.
 */
final class Digs {

    /** The hotbar slot the client sends. */
    record Held(int slot) {
    }

    private static final String[] TOOLS = {"DIAMOND_PICKAXE", "GOLDEN_PICKAXE", "WOODEN_PICKAXE", "IRON_SHOVEL",
        "NETHERITE_PICKAXE", "NETHERITE_AXE", "SHEARS", "IRON_SWORD", "BOW"};
    private static final int BOW = TOOLS.length - 1;
    private static final double RANGE = 4.5D;
    private static final int DELAY = 5;

    private final RealClient client;
    private final PlayerContext player;
    private final Random random;
    private final FastBreakChecks checks;
    private final Object[] hotbar = new Object[TOOLS.length];
    /** What Efficiency adds to each. */
    private final float[] efficiency = new float[TOOLS.length];
    /** A block is broken at this much of its damage; less is a cheat's. */
    float needed = 1.0F;
    /** Digs with its eyes in water as with dry ones: a cheat's. */
    boolean asOnLand;

    private boolean busy;
    private int slot;
    private int sentSlot;
    private int serverSlot;
    private float told;
    private int held;
    private boolean still;
    private boolean digging;
    private RealClient.Pick on;
    private int diggingWith;
    private float progress;
    private int delay;
    /** Blocks broken with FINISH. */
    long made;

    Digs(RealClient client, PlayerContext player, PredictionChecks prediction, CheckConfig config, ViolationSink sink,
            Random random) throws ReflectiveOperationException {
        this.client = client;
        this.player = player;
        this.random = random;
        checks = new FastBreakChecks(() -> config, sink);
        checks.setEyes(prediction.eyes(), prediction::ticksReceived);
        player.addListeners(checks);
        for (int i = 0; i < TOOLS.length; i++) {
            int level = Math.max(0, random.nextInt(9) - 3);
            hotbar[i] = client.item(TOOLS[i], client.protocol < Protocols.V1_21 ? level : 0);
            efficiency[i] = level == 0 ? 0.0F : level * level + 1;
        }
    }

    long judged() {
        return checks.judged();
    }

    /** Its hand is for something else in the whole scene (a trident). */
    void busy() {
        busy = true;
    }

    /** The look stays while the button is down, and now and then the feet do. */
    void steady(Scene.Input in) throws ReflectiveOperationException {
        if (held > 0) {
            in.yaw = (float) client.number("getYRot");
            in.pitch = (float) client.number("getXRot");
            if (still) {
                in.forward = 0;
                in.strafe = 0;
                in.jump = false;
            }
        }
    }

    boolean digging() {
        return digging;
    }

    /** {@code MultiPlayerGameMode.tick}, then the hotbar's keys: to the bow before it {@code draws} one. */
    void keys(boolean draws, Consumer<Object> sends) throws ReflectiveOperationException {
        if (busy) {
            return;
        }
        sync(sends);
        if (draws) {
            slot = BOW;
        } else if (!client.is("isUsingItem") && random.nextInt(60) == 0) {
            slot = random.nextInt(hotbar.length);
        }
        client.hold(hotbar[slot]);
        if (draws) {
            sync(sends);
        }
    }

    /** The attack button; or its click was for the bow or an entity. */
    void tick(boolean other, Consumer<Object> sends) throws ReflectiveOperationException {
        if (busy || other) {
            held = 0;
            stop(sends);
            return;
        }
        boolean pressed = held == 0 && random.nextInt(3) == 0;
        if (pressed) {
            still = random.nextInt(8) == 0;
            held = 1 + random.nextInt(still ? 40 : 120);
        }
        RealClient.Pick at = held == 0 ? null : client.pick(RANGE);
        held = Math.max(0, held - 1);
        if (at == null) {
            stop(sends);
            return;
        }
        if (pressed) {
            start(at, sends);
            sends.accept("swing");
        }
        proceed(at, sends);
        sends.accept("swing");
    }

    /** {@code ensureHasSentCarriedItem}. */
    void sync(Consumer<Object> sends) {
        if (slot != sentSlot) {
            sentSlot = slot;
            sends.accept(new Held(slot));
        }
    }

    /** {@code startDestroyBlock}. */
    private void start(RealClient.Pick at, Consumer<Object> sends) throws ReflectiveOperationException {
        if (digging && same(at)) {
            return;
        }
        if (digging) {
            sends.accept(new Clicks.Click(on, ConnectionEvents.DIG_ABORT));
        }
        // One that breaks at once leaves the dig before it as it is: back on that block it goes on without a new START.
        if (client.digging(at) < 1.0F) {
            digging = true;
            on = at;
            diggingWith = slot;
            progress = 0.0F;
        }
        sends.accept(new Clicks.Click(at, ConnectionEvents.DIG_START));
    }

    /** {@code continueDestroyBlock}. */
    private void proceed(RealClient.Pick at, Consumer<Object> sends) throws ReflectiveOperationException {
        sync(sends);
        if (delay > 0) {
            delay--;
        } else if (same(at)) {
            progress += damage(at);
            if (progress >= needed) {
                digging = false;
                progress = 0.0F;
                delay = DELAY;
                made++;
                sends.accept(new Clicks.Click(at, ConnectionEvents.DIG_FINISH));
            }
        } else {
            start(at, sends);
        }
    }

    private float damage(RealClient.Pick at) throws ReflectiveOperationException {
        float damage = client.digging(at);
        if (!asOnLand || !(Boolean) client.call("isEyeInFluid", client.water)) {
            return damage;
        }
        return damage / (client.protocol < Protocols.V1_21 ? 0.2F : (float) client.attribute("SUBMERGED_MINING_SPEED"));
    }

    private boolean same(RealClient.Pick at) {
        return on != null && at.x() == on.x() && at.y() == on.y() && at.z() == on.z() && diggingWith == slot;
    }

    /** {@code stopDestroyBlock}. */
    private void stop(Consumer<Object> sends) {
        if (digging) {
            sends.accept(new Clicks.Click(on, ConnectionEvents.DIG_ABORT));
            digging = false;
            progress = 0.0F;
        }
    }

    /** The server's tick: the Efficiency of the item it saw taken into the hand, and now and then an effect. */
    void serve(long now, int self, Consumer<Object> sends) {
        if (client.protocol >= Protocols.V1_21 && told != efficiency[serverSlot]) {
            told = efficiency[serverSlot];
            player.serverEntityAttribute(now, self, ConnectionEvents.ATTRIBUTE_MINING_EFFICIENCY, told);
            sends.accept(new JudgeRun.Attribute("MINING_EFFICIENCY", told));
        }
        if (random.nextInt(100) == 0 && client.protocol >= Protocols.V1_20_5) {
            double speed = random.nextBoolean() ? 1.0D : random.nextInt(9) * 0.25D;
            player.serverEntityAttribute(now, self, ConnectionEvents.ATTRIBUTE_BLOCK_BREAK_SPEED, speed);
            sends.accept(new JudgeRun.Attribute("BLOCK_BREAK_SPEED", speed));
        }
        if (random.nextInt(150) == 0 && client.protocol >= Protocols.V1_21) {
            // Aqua Affinity makes it 1, and an item of a data pack may make it more.
            double speed = random.nextInt(3) > 0 ? 0.2D : random.nextInt(4) * 0.4D + 0.2D;
            player.serverEntityAttribute(now, self, ConnectionEvents.ATTRIBUTE_SUBMERGED_MINING_SPEED, speed);
            sends.accept(new JudgeRun.Attribute("SUBMERGED_MINING_SPEED", speed));
        }
        if (random.nextInt(50) == 0) {
            int kind = random.nextInt(3);
            int level = random.nextInt(4);
            int id = kind == 0 ? 3 : kind == 1 ? 4 : 29;
            if (level == 0) {
                player.serverRemoveEntityEffect(now, self, id);
            } else {
                player.serverEntityEffect(now, self, id, level - 1);
            }
            sends.accept(new JudgeRun.Effect(kind == 0 ? "HASTE" : kind == 1 ? "MINING_FATIGUE" : "CONDUIT_POWER",
                    level - 1));
        }
    }

    void holds(long now, Held held) {
        serverSlot = held.slot;
        player.clientHeldItemChange(now, held.slot);
    }

    /** As {@code ServerDigs} tells it, of the server's same item and block. */
    void tell(long now, RealClient.Pick at) throws ReflectiveOperationException {
        Object state = client.state(at);
        Object item = hotbar[serverSlot];
        float speed = (Float) client.reach.call(item, "getDestroySpeed", state);
        if (client.protocol < Protocols.V1_21 && speed > 1.0F) {
            speed += efficiency[serverSlot];
        }
        boolean needsTool = (Boolean) client.reach.call(state, "requiresCorrectToolForDrops");
        int flags = !needsTool ? ConnectionEvents.DIG_DROPS | ConnectionEvents.DIG_DROPS_BY_HAND
                : (Boolean) client.reach.call(item, "isCorrectToolForDrops", state) ? ConnectionEvents.DIG_DROPS : 0;
        int block = System.identityHashCode(client.reach.call(state, "getBlock"));
        player.digSpeed(now, block, speed, client.hardness(at), flags);
    }
}
