package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Stands two blocks north of a chest and empties it with shift-clicks, chest after chest, as a hand or as a stealer
 * does. It keeps both inventories as {@code AbstractContainerMenu.quickMoveStack} does and names every slot a click
 * changed: where a server disagrees, it sends the slot again ({@link #corrections}).
 */
public final class ModernLooter implements ModernClient.Script {

    /** Who empties the chest; also a player name in the live test. */
    public enum Way {
        /** Goes to the closest slot next, as long as a hand needs for the way. */
        HAND,
        /** So does this, and a shift double-click with a stack on the cursor takes all stacks of one item at once. */
        RELEASE,
        /** Everything in the first tick. */
        INSTANT,
        /** A slot anywhere every 150 to 200 ms. */
        DELAYED,
        /** Loots by hand while it turns, as an aura behind the screen does. */
        TURNS
    }

    public static final int SLOTS = 27;
    private static final int ALL = SLOTS + 36;
    private static final int STACK = 64;

    private static final int S_CONTAINER_SET_CONTENT = 0x12;
    private static final int S_CONTAINER_SET_SLOT = 0x14;
    private static final int S_OPEN_SCREEN = 0x39;
    private static final int C_CONTAINER_CLICK = 0x11;
    private static final int C_CONTAINER_CLOSE = 0x12;
    private static final int C_SWING = 0x3C;
    private static final int C_USE_ITEM_ON = 0x3F;
    private static final int UP = 1;
    private static final int PICKUP = 0;
    private static final int QUICK_MOVE = 1;
    /** The top of a chest. */
    private static final double TOP = 0.875D;
    private static final double TICK_MS = 50.0D;
    /** A hand's bits a second, how much a way differs from it, and its time for the click itself. */
    private static final double BITS = 8.0D;
    private static final double SPREAD = 0.2D;
    private static final double CLICK_MS = 60.0D;

    private final Way way;
    private final Random random;
    private double[] feet;
    private float yaw;
    private float pitch;
    /** Items and counts of the open window: the chest, then the main inventory and the hotbar. */
    private final int[] items = new int[ALL];
    private final int[] counts = new int[ALL];
    private int window;
    private int state;
    private boolean filled;
    /** On the cursor, and the slot it came from. */
    private int carried;
    private int from = -1;
    /** The slot the mouse is on, and when it clicks the next one, in ms of ticks. */
    private int at;
    private int next = -1;
    private double due;
    private boolean again;
    private int sequence;
    private volatile boolean wanted;
    private volatile boolean open;
    private volatile int looted;
    private volatile int corrections;

    public ModernLooter(Way way, long seed) {
        this.way = way;
        random = new Random(seed);
    }

    /** It opens the chest and empties it. */
    public void loot() {
        wanted = true;
    }

    public boolean looting() {
        return wanted || open;
    }

    /** Slots it emptied. */
    public int looted() {
        return looted;
    }

    /** Slots the server set otherwise than it had them. */
    public int corrections() {
        return corrections;
    }

    @Override
    public void placed(double x, double y, double z) {
        feet = new double[] {x, y, z};
    }

    // ---- What the server sends -------------------------------------------------------------------------------------

    @Override
    public void packet(int id, Buf in) {
        if (id == S_OPEN_SCREEN) {
            window = in.readVarInt();
            filled = false;
        } else if (id == S_CONTAINER_SET_CONTENT && in.readVarInt() == window && window != 0) {
            state = in.readVarInt();
            int n = in.readVarInt();
            for (int i = 0; i < n; i++) {
                stack(in, i);
            }
            filled = true;
        } else if (id == S_CONTAINER_SET_SLOT && in.readVarInt() == window && open) {
            state = in.readVarInt();
            int slot = in.readShort();
            int item = items[slot];
            int count = counts[slot];
            stack(in, slot);
            if (items[slot] != item || counts[slot] != count) {
                corrections++;
            }
        }
    }

    private void stack(Buf in, int slot) {
        counts[slot] = in.readVarInt();
        items[slot] = counts[slot] > 0 ? in.readVarInt() : 0;
        if (counts[slot] > 0 && in.readVarInt() + in.readVarInt() > 0) {
            throw new IllegalStateException("an item with components in slot " + slot);
        }
    }

    // ---- The hand --------------------------------------------------------------------------------------------------

    @Override
    public void tick(int tick, Connection out) throws IOException {
        double now = tick * TICK_MS;
        if (!open) {
            // Never quite still: the game does not send a look again that a teleport changed and the mouse turned back.
            pitch = (float) Math.toDegrees(Math.atan2(eye() - TOP, 2.0D)) + (tick / 20 % 2 == 0 ? 0.0F : 0.15F);
        }
        if (wanted && !open) {
            wanted = false;
            open = true;
            filled = false;
            next = -1;
            click(out);
        } else if (open && filled && next == -1) {
            at = 13; // the middle of the window
            next = nearest();
            due = way == Way.INSTANT ? now : now + 300.0D + 300.0D * random.nextDouble();
        }
        while (open && filled && next >= 0 && now >= due) {
            step(out, now);
        }
    }

    private void step(Connection out, double now) throws IOException {
        if (next == ALL) {
            out.send(C_CONTAINER_CLOSE, new Buf().writeVarInt(window));
            open = false;
            return;
        }
        if (again) {
            // The second press on the same slot: its release takes every stack of that item.
            again = false;
            int item = items[SLOTS + 35];
            for (int i = 0; i < SLOTS; i++) {
                if (items[i] == item && counts[i] > 0) {
                    take(out, i);
                }
            }
            put(out, from);
            due = now + 250.0D;
            next = nearest();
            return;
        }
        at = next;
        if (way == Way.RELEASE && from < 0) {
            pick(out, at);
            next = most();
            due = now + time(next);
            return;
        }
        take(out, at);
        if (carried != 0) {
            again = true;
            due = now + 100.0D + 50.0D * random.nextDouble();
            return;
        }
        next = way == Way.DELAYED ? any() : nearest();
        due = next == ALL ? now + 300.0D : way == Way.INSTANT ? now
                : now + (way == Way.DELAYED ? 150.0D + 50.0D * random.nextDouble() : time(next));
    }

    /** How long a hand needs to a slot, and to click it (Fitts' law). */
    private double time(int slot) {
        if (slot == ALL) {
            return 300.0D;
        }
        double way = Math.hypot(slot % 9 - at % 9, slot / 9 - at / 9);
        double bits = Math.log(way + 1.0D) / Math.log(2.0D);
        return CLICK_MS + 1000.0D * bits / BITS * Math.max(0.5D, 1.0D + SPREAD * random.nextGaussian());
    }

    private int nearest() {
        int best = ALL;
        double least = Double.MAX_VALUE;
        for (int i = 0; i < SLOTS; i++) {
            double away = Math.hypot(i % 9 - at % 9, i / 9 - at / 9);
            if (counts[i] > 0 && away < least) {
                least = away;
                best = i;
            }
        }
        return best;
    }

    private int any() {
        List<Integer> left = new ArrayList<>();
        for (int i = 0; i < SLOTS; i++) {
            if (counts[i] > 0) {
                left.add(i);
            }
        }
        return left.isEmpty() ? ALL : left.get(random.nextInt(left.size()));
    }

    /** A slot of the item there is most of. */
    private int most() {
        int best = ALL;
        int most = 0;
        for (int i = 0; i < SLOTS; i++) {
            int n = 0;
            for (int j = 0; j < SLOTS; j++) {
                n += counts[i] > 0 && items[i] == items[j] && counts[j] > 0 ? 1 : 0;
            }
            if (n > most) {
                most = n;
                best = i;
            }
        }
        return best;
    }

    // ---- The clicks ------------------------------------------------------------------------------------------------

    /** A shift-click: into the stacks of that item, or the last free slot of the hotbar and the rows above it. */
    private void take(Connection out, int slot) throws IOException {
        int item = items[slot];
        int to = -1;
        for (int i = ALL - 1; i >= SLOTS && to < 0; i--) {
            to = items[i] == item && counts[i] > 0 && counts[i] + counts[slot] <= STACK ? i : -1;
        }
        for (int i = ALL - 1; i >= SLOTS && to < 0; i--) {
            to = counts[i] == 0 ? i : -1;
        }
        if (to < 0) {
            throw new IllegalStateException("no room for slot " + slot);
        }
        items[to] = item;
        counts[to] += counts[slot];
        counts[slot] = 0;
        looted++;
        send(out, slot, QUICK_MOVE, slot, to);
    }

    /** The stack goes to the cursor. */
    private void pick(Connection out, int slot) throws IOException {
        carried = items[slot];
        from = slot;
        counts[slot]--;
        send(out, slot, PICKUP, slot);
    }

    /** And back. */
    private void put(Connection out, int slot) throws IOException {
        items[slot] = carried;
        counts[slot]++;
        carried = 0;
        send(out, slot, PICKUP, slot);
    }

    /** {@code MultiPlayerGameMode.handleInventoryMouseClick}. */
    private void send(Connection out, int slot, int mode, int... changed) throws IOException {
        Buf click = new Buf().writeVarInt(window).writeVarInt(state).writeShort(slot).writeByte(0).writeVarInt(mode)
                .writeVarInt(changed.length);
        for (int i : changed) {
            hashed(click.writeShort(i), items[i], counts[i]);
        }
        out.send(C_CONTAINER_CLICK, hashed(click, carried, carried == 0 ? 0 : 1));
    }

    /** {@code HashedStack} of an item with nothing of its own. */
    private static Buf hashed(Buf out, int item, int count) {
        return count == 0 ? out.writeBoolean(false)
                : out.writeBoolean(true).writeVarInt(item).writeVarInt(count).writeVarInt(0).writeVarInt(0);
    }

    // ---- The look --------------------------------------------------------------------------------------------------

    /** A right click on the top of the chest, where it looks. */
    private void click(Connection out) throws IOException {
        from = -1;
        Vec3 look = LookVector.variant(Protocols.lookFormula(Connection.BOTS), 0, yaw, pitch, new Vec3());
        int x = (int) Math.floor(feet[0]);
        int y = (int) Math.floor(feet[1]);
        int z = (int) Math.floor(feet[2]) + 2;
        double t = (y + TOP - feet[1] - eye()) / look.y;
        out.send(C_USE_ITEM_ON, new Buf().writeVarInt(0).writePosition14(x, y, z).writeVarInt(UP)
                .writeFloat((float) (feet[0] + look.x * t - x)).writeFloat((float) TOP)
                .writeFloat((float) (feet[2] + look.z * t - z)).writeBoolean(false).writeBoolean(false)
                .writeVarInt(++sequence));
        out.send(C_SWING, new Buf().writeVarInt(0));
    }

    @Override
    public float yaw(int tick, float now) {
        yaw = way == Way.TURNS && open && filled ? now + 7.0F : 0.0F;
        return yaw;
    }

    @Override
    public float pitch(int tick, float now) {
        return pitch;
    }
}
