package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;

import java.util.List;
import java.util.Random;
import java.util.function.LongConsumer;

/**
 * Item uses as the 1.8.9 client and a 1.8.8 server play them: a hotbar of sword, golden apple, bow, steak and a stack
 * that cannot be used, the use key held or tapped, slot changes, drops, the server's {@code S2F}, {@code S30} and
 * {@code S09}, food that is finished, a bow that every shot wears. Both sides follow the decompiled code: the client's {@code Minecraft.runTick},
 * {@code PlayerControllerMP}, {@code EntityPlayer.onUpdate} (the use ends once the stack in hand is another object) and
 * {@code onItemUseFinish} ({@code S19} 9); the server's {@code EntityPlayer.onUpdate}, which runs per flying packet.
 */
final class ClientItems {

    /** Client-bound packets, continuing {@link VanillaClientTest}'s: {@code {S2F, slot, count}}, S30, S09, S19 9. */
    static final int S2F = 20;
    static final int S30 = 21;
    static final int S09 = 22;
    static final int S19 = 23;

    private static final int SWORD = 0;
    private static final int APPLE = 1;
    private static final int BOW = 2;
    private static final int STEAK = 3;
    private static final int STONE = 4;
    private static final int SLOTS = 5;
    private static final int[] ITEM = {267, 322, 261, 364, 1};
    private static final int FOOD_TICKS = 32;
    /** {@code ItemBow.a}: a shorter draw shoots nothing. */
    private static final int SHOT_TICKS = 3;
    /** {@code ItemUseKinds}: the client may not know the server's food level yet at 19. */
    private static final int SURELY_HUNGRY = 18;

    private final Random r;
    private final VanillaPlayer v;
    private final PlayerContext ctx;
    /** No 1.8.9 client: right clicks go on while it uses its item. */
    private final boolean clicksOn;

    // The client: the object in each slot (a new number for each new object), its count, the one in use.
    private final int[] stack = new int[SLOTS];
    private final int[] count = new int[SLOTS];
    private int stacks;
    private int slot;
    private int sentSlot;
    private int used = -1;
    private int usedSlot;
    private int clickDelay;
    private boolean keyDown;
    private int keyLeft;

    // The server.
    private final int[] has = new int[SLOTS];
    private int serverSlot;
    private int serverUsed = -1;
    private int serverLeft;
    private int serverDrawn;
    private final boolean[] dirty = new boolean[SLOTS];
    private int food = 20;
    private int foodSent = 20;
    private boolean finished;

    // Knockback on the stack in each slot, the client's and the server's; null: none ever.
    private final Random enchants;
    private final boolean[] knockback = new boolean[SLOTS];
    private final boolean[] hasKnockback = new boolean[SLOTS];

    /** Ticks the client used each kind of item. */
    final long[] ticks = new long[SLOTS];
    long finishes;
    long shots;
    /** Draws a server packet ended with the key down: the client draws again at once, without a {@code C07}. */
    long redraws;
    private boolean cut;

    ClientItems(Random r, VanillaPlayer v, PlayerContext ctx, boolean knockbackItems, boolean clicksOn) {
        this.r = r;
        this.v = v;
        this.ctx = ctx;
        this.clicksOn = clicksOn;
        for (int i = 0; i < SLOTS; i++) {
            count[i] = has[i] = i == SWORD || i == BOW ? 1 : 1 + r.nextInt(8);
            stack[i] = ++stacks;
        }
        keyLeft = 1 + r.nextInt(6);
        enchants = knockbackItems ? new Random(r.nextLong()) : null;
        knockback[SWORD] = knockback[BOW] = hasKnockback[SWORD] = hasKnockback[BOW] = knockbackItems;
    }

    /** The client's stack in hand has Knockback. */
    boolean knockback() {
        return count[slot] > 0 && knockback[slot];
    }

    /** {@code PlayerList.initializeConnectionToPlayer} tells the client its slot. */
    void join(long n) {
        ctx.serverHeldItemChange(n, serverSlot);
    }

    boolean nextBoolean() {
        return r.nextBoolean();
    }

    boolean using() {
        return used >= 0;
    }

    boolean serverUsing() {
        return serverUsed >= 0;
    }

    /** {@code NetHandlerPlayClient}, before the tick. False if the packet is not one of these. */
    boolean receive(double[] p, StringBuilder got) {
        int kind = (int) p[0];
        if (kind == S2F) {
            replace((int) p[1], (int) p[2], p[3] != 0.0D);
            got.append(" S2F ").append((int) p[1]).append('x').append((int) p[2]);
        } else if (kind == S30) {
            for (int i = 0; i < SLOTS; i++) {
                replace(i, (int) p[1 + i], p[1 + SLOTS + i] != 0.0D);
            }
            got.append(" S30");
        } else if (kind == S09) {
            slot = (int) p[1];
            got.append(" S09 ").append(slot);
        } else if (kind == S19) {
            got.append(" S19");
            if (used >= 0) {
                // onItemUseFinish of whatever it uses now: food is eaten, the stack stays the same object.
                if (usedSlot == STEAK || usedSlot == APPLE) {
                    count[usedSlot]--;
                    v.food = Math.min(20, v.food + (usedSlot == STEAK ? 8 : 4));
                }
                used = -1;
            }
        } else {
            return false;
        }
        return true;
    }

    private void replace(int i, int n, boolean enchanted) {
        stack[i] = ++stacks;
        count[i] = n;
        knockback[i] = enchanted;
    }

    /** {@code Minecraft.runTick} up to the player's tick, and {@code EntityPlayer.onUpdate}'s look at the stack. */
    void tick(List<LongConsumer> out, StringBuilder got) {
        if (clickDelay > 0) {
            clickDelay--;
        }
        syncSlot(out);
        if (r.nextInt(25) == 0) {
            slot = r.nextInt(SLOTS);
            got.append(" slot ").append(slot);
        }
        if (r.nextInt(60) == 0 && count[slot] > 0) {
            // dropOneItem only sends the C07.
            got.append(" drop");
            out.add(n -> {
                ctx.clientDigging(n, ConnectionEvents.DIG_DROP_ITEM);
                debug("drop");
                if (has[serverSlot] > 0) {
                    has[serverSlot]--;
                    dirty[serverSlot] = true;
                }
            });
        }
        boolean pressed = false;
        if (--keyLeft <= 0) {
            keyDown = !keyDown;
            pressed = keyDown;
            keyLeft = !keyDown ? 1 + r.nextInt(8) : r.nextInt(3) == 0 ? 30 + r.nextInt(60) : 1 + r.nextInt(10);
        }
        if (used >= 0) {
            if (!keyDown) {
                syncSlot(out);
                got.append(" C07");
                out.add(n -> {
                    ctx.clientDigging(n, ConnectionEvents.DIG_RELEASE_USE_ITEM);
                    debug("C07");
                    if (serverUsed == BOW && serverDrawn >= SHOT_TICKS) {
                        shots++;
                        dirty[BOW] = true;
                    }
                    serverUsed = -1;
                });
                used = -1;
            }
        } else if (pressed) {
            click(out, got);
        }
        if (keyDown && clickDelay == 0 && used < 0) {
            click(out, got);
        }
        if (used >= 0 && (stack[slot] != used || count[slot] <= 0)) {
            cut = usedSlot == BOW && slot == BOW && keyDown;
            used = -1;
            got.append(" gone");
        }
        if (used >= 0) {
            ticks[usedSlot]++;
        }
    }

    /** {@code PlayerControllerMP.syncCurrentPlayItem}: every tick, before an attack and before a use. */
    void syncSlot(List<LongConsumer> out) {
        if (slot != sentSlot) {
            sentSlot = slot;
            int s = slot;
            out.add(n -> {
                ctx.clientHeldItemChange(n, s);
                serverSlot = s;
                debug("C09 " + s);
            });
        }
    }

    /** {@code rightClickMouse} at the air, {@code sendUseItem}. */
    private void click(List<LongConsumer> out, StringBuilder got) {
        clickDelay = 4;
        if (count[slot] <= 0) {
            return;
        }
        syncSlot(out);
        int item = ITEM[slot] << 16;
        out.add(n -> {
            ctx.clientUsedStack(n, item);
            ctx.traceUsedItem(n, has[serverSlot] > 0 ? ITEM[serverSlot] : 0, 0);
            ctx.traceItemUse(n, kind());
            debug("C08 kind " + kind());
            ctx.clientBlockPlace(n, ConnectionEvents.PLACE_FACE_USE_ITEM);
            if (has[serverSlot] > 0 && usable(serverSlot, food) && serverUsed != serverSlot) {
                serverUsed = serverSlot;
                serverLeft = FOOD_TICKS;
                serverDrawn = 0;
            }
        });
        if (usable(slot, v.food) && !clicksOn) {
            used = stack[slot];
            usedSlot = slot;
            redraws += cut && slot == BOW ? 1 : 0;
        }
        cut = false;
        got.append(" C08 ").append(slot).append(used >= 0 ? "" : "-");
    }

    /** With {@code -Doracle.debug=true}: what the server handled and wrote since the last flying packet. */
    final StringBuilder log = new StringBuilder();

    private void debug(String what) {
        if (VanillaClientTest.DEBUG) {
            log.append(' ').append(what).append('/').append(ctx.latency().sentSequence()).append('/')
                    .append(ctx.latency().ackedSequence());
        }
    }

    private static boolean usable(int slot, int food) {
        return slot != STONE && (slot != STEAK || food < 20);
    }

    /** The platform's {@code ItemUseKinds}. */
    private int kind() {
        if (has[serverSlot] <= 0) {
            return ConnectionEvents.USE_NONE;
        }
        switch (serverSlot) {
            case SWORD:
                return ConnectionEvents.USE_BLOCK;
            case APPLE:
                return ConnectionEvents.USE_CONSUME;
            case BOW:
                return ConnectionEvents.USE_BOW;
            case STEAK:
                return food <= SURELY_HUNGRY ? ConnectionEvents.USE_CONSUME
                        : food < 20 ? ConnectionEvents.USE_UNCLEAR : ConnectionEvents.USE_NONE;
            default:
                return ConnectionEvents.USE_NONE;
        }
    }

    /** The server handled a flying packet: {@code EntityPlayer.onUpdate} ({@code PlayerConnection}). */
    void serverFlying() {
        if (serverUsed < 0) {
            return;
        }
        serverDrawn++;
        if (serverUsed != serverSlot || has[serverSlot] <= 0) {
            serverUsed = -1;
        } else if ((serverUsed == APPLE || serverUsed == STEAK) && --serverLeft == 0) {
            has[serverUsed]--;
            dirty[serverUsed] = true;
            food = Math.min(20, food + (serverUsed == STEAK ? 8 : 4));
            serverUsed = -1;
            finished = true;
            finishes++;
        }
    }

    /**
     * A plugin sets the food. Written even if it is the level sent last: a server that takes back a meal in the very tick
     * it was finished, and writes nothing, leaves the client above its level until the next S06 (not modelled).
     */
    void setFood(int level) {
        food = level;
        foodSent = -1;
    }

    /** What the server writes: the finish ({@code S19} 9), the food, then the changed slots. */
    void serverTick(long n, List<double[]> back) {
        if (finished) {
            finished = false;
            debug("S19");
            back.add(new double[] {S19});
        }
        if (food != foodSent) {
            foodSent = food;
            ctx.serverHealth(n, 20.0F, food);
            back.add(new double[] {VanillaClientTest.S06, food});
        }
        if (r.nextInt(30) == 0) {
            // The sword's durability, a plugin's change, a refill.
            int i = r.nextBoolean() ? serverSlot : r.nextInt(SLOTS);
            has[i] = i == SWORD || i == BOW ? 1 : 1 + r.nextInt(8);
            dirty[i] = true;
        }
        if (enchants != null && enchants.nextInt(20) == 0) {
            // A plugin's sword for another, or only its wear.
            int i = enchants.nextBoolean() ? SWORD : BOW;
            hasKnockback[i] = enchants.nextInt(3) > 0;
            dirty[i] = true;
        }
        for (int i = 0; i < SLOTS; i++) {
            if (dirty[i]) {
                dirty[i] = false;
                ctx.serverSlotItem(n, 0, 36 + i, has[i] > 0 ? ITEM[i] << 16 : ConnectionEvents.ITEM_EMPTY);
                nameKnockback(n, i);
                ctx.serverSetSlot(n, 0, 36 + i);
                debug("S2F " + i + 'x' + has[i]);
                back.add(new double[] {S2F, i, has[i], hasKnockback[i] ? 1 : 0});
            }
        }
        if (r.nextInt(150) == 0) {
            double[] p = new double[1 + 2 * SLOTS];
            p[0] = S30;
            for (int i = 0; i < SLOTS; i++) {
                p[1 + i] = has[i];
                p[1 + SLOTS + i] = hasKnockback[i] ? 1 : 0;
                ctx.serverSlotItem(n, 0, 36 + i, has[i] > 0 ? ITEM[i] << 16 : ConnectionEvents.ITEM_EMPTY);
                nameKnockback(n, i);
            }
            ctx.serverWindowItems(n, 0);
            debug("S30");
            back.add(p);
        }
        if (r.nextInt(150) == 0) {
            serverSlot = r.nextInt(SLOTS);
            ctx.serverHeldItemChange(n, serverSlot);
            debug("S09 " + serverSlot);
            back.add(new double[] {S09, serverSlot});
        }
    }

    private void nameKnockback(long n, int i) {
        if (has[i] > 0 && hasKnockback[i]) {
            ctx.serverSlotKnockback(n, 36 + i);
        }
    }
}
