package com.rajozost.anticheat.replay;

import static com.rajozost.anticheat.replay.KitPlay.*;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.replay.PacketFuzzer.Pk;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * The server of a {@link KitPlay} fight: its hits and their knockback, damage, food, effects and attributes, the
 * player's own metadata, slot packets, windows, explosions, launch pads and pearls.
 */
final class KitServer {

    private final PacketFuzzer f;
    private final Random k;
    /** Off: the server never answers a hit with its sword's wear (an unbreakable one). */
    private final boolean wears;
    final boolean kbSword;
    /** The plugin's soups: a click turns one into a bowl. */
    final boolean soups;

    final int[] sItem = new int[9];
    final int[] sCount = new int[9];
    private final boolean[] dirty = new boolean[9];
    private int sSlot;
    private int nettySlot;
    private float sYaw;
    private float sPitch;
    private boolean sSprint;
    private boolean sSneak;
    private int sUsing = -1;
    private int sUseLeft;
    private int flags;
    private int sentFlags;
    private int sFood = 20;
    private float sHealth = 20.0F;
    private boolean healthDirty;
    private final int[] amp = new int[EFFECTS];
    private final int[] ampLeft = new int[EFFECTS];
    private boolean speedDirty;
    private double mx;
    private double my;
    private double mz;
    private int comboLeft;
    private int nextHit;
    private double comboAngle;
    private int hurt;
    private int burning;
    private int padLeft;
    private double padX;
    private double padZ;
    private int pearlIn;
    private int splashIn;
    private int window;
    private int windowCount = 1;
    private int windowLeft;
    private boolean useDone;
    /** Handled in the next server tick, as the main thread does. */
    private final List<Pk> inbox = new ArrayList<>();

    KitServer(PacketFuzzer f, Random k) {
        this.f = f;
        this.k = k;
        this.wears = k.nextInt(3) > 0;
        this.kbSword = k.nextInt(4) == 0;
        this.soups = k.nextInt(3) == 0;
        Arrays.fill(amp, -1);
        kit();
    }

    private void kit() {
        int[] items = {SWORD, DIRT, SHOVEL, ROD, BOW, APPLE, soups ? SOUP : POTION, soups ? SOUP : PEARL,
                soups ? SOUP : SNOWBALL};
        int[] counts = {1, 64, 1, 1, 1, 6, soups ? 1 : 1, soups ? 1 : 16, soups ? 1 : 16};
        System.arraycopy(items, 0, sItem, 0, 9);
        System.arraycopy(counts, 0, sCount, 0, 9);
    }


    /** What the platform tells about a C08 without a block, read on the network thread. */
    void beforeUse(ConnectionEvents sink, long t, Pk use) {
        sink.clientUsedStack(t, key(use.itemId));
        int id = sCount[nettySlot] > 0 ? sItem[nettySlot] : 0;
        sink.traceUsedItem(t, id, id == POTION ? 16421 : 0);
        sink.traceItemUse(t, kind(id));
    }

    private static int key(int id) {
        return id <= 0 ? ConnectionEvents.ITEM_EMPTY : id << 16 | (id == POTION ? 16421 : 0);
    }

    private int kind(int id) {
        switch (id) {
            case SWORD:
                return ConnectionEvents.USE_BLOCK;
            case BOW:
                return ConnectionEvents.USE_BOW;
            case APPLE:
                return ConnectionEvents.USE_CONSUME;
            case STEAK:
            case SOUP:
                return sFood <= 18 ? ConnectionEvents.USE_CONSUME : sFood < 20 ? ConnectionEvents.USE_UNCLEAR
                        : ConnectionEvents.USE_NONE;
            default:
                return ConnectionEvents.USE_NONE;
        }
    }

    /** A client packet reached the network thread. */
    void arrived(Pk p) {
        if (p.type == Pk.HELD) {
            nettySlot = p.b;
        }
        inbox.add(p);
    }

    /** The server's tick: what came since the last, then its own. */
    void tick(long t) {
        for (Pk p : inbox) {
            handle(t, p);
        }
        inbox.clear();
        if (hurt > 0) {
            hurt--;
        }
        events(t);
        slots(t);
        tracker(t);
    }

    private void handle(long t, Pk p) {
        switch (p.type) {
            case Pk.FLY:
                if (p.b2) {
                    sYaw = p.f1;
                    sPitch = p.f2;
                }
                serverPlayerTick();
                break;
            case Pk.HELD:
                sSlot = p.b;
                break;
            case Pk.ACTION:
                if (p.a == ConnectionEvents.ACTION_START_SPRINTING || p.a == ConnectionEvents.ACTION_STOP_SPRINTING) {
                    boolean on = p.a == ConnectionEvents.ACTION_START_SPRINTING;
                    speedDirty |= on != sSprint;
                    sSprint = on;
                } else {
                    sSneak = p.a == ConnectionEvents.ACTION_START_SNEAKING;
                }
                break;
            case Pk.ATTACK:
                // attackTargetEntityWithCurrentItem: only a hit that counts (no hurt time) wears the sword and stops the sprint.
                if (k.nextInt(3) == 0) {
                    speedDirty |= sSprint;
                    sSprint = false;
                    if (wears && sItem[sSlot] == SWORD) {
                        dirty[sSlot] = true;
                    }
                }
                break;
            case Pk.PLACE:
                if (sItem[sSlot] == DIRT && p.itemId == DIRT) {
                    sCount[sSlot]--;
                    dirty[sSlot] = true;
                }
                break;
            case Pk.USE:
                serverUse();
                break;
            case Pk.DIG:
                if (p.a == ConnectionEvents.DIG_RELEASE_USE_ITEM) {
                    if (sUsing >= 0 && sItem[sUsing] == BOW) {
                        dirty[sUsing] |= wears;
                    }
                    sUsing = -1;
                } else if (p.a == ConnectionEvents.DIG_DROP_ITEM && sCount[sSlot] > 0) {
                    sCount[sSlot]--;
                    dirty[sSlot] = true;
                } else if (p.a == ConnectionEvents.DIG_FINISH && sItem[sSlot] == SHOVEL) {
                    dirty[sSlot] |= wears;
                }
                break;
            case Pk.CLOSE:
                window = 0;
                break;
            default:
                break;
        }
    }

    private void serverUse() {
        if (sCount[sSlot] <= 0) {
            return;
        }
        switch (sItem[sSlot]) {
            case SWORD:
            case BOW:
                sUsing = sSlot;
                break;
            case APPLE:
                if (sUsing != sSlot) {
                    sUsing = sSlot;
                    sUseLeft = 32;
                }
                break;
            case STEAK:
                if (sFood < 20 && sUsing != sSlot) {
                    sUsing = sSlot;
                    sUseLeft = 32;
                }
                break;
            case SOUP:
                sItem[sSlot] = BOWL;
                dirty[sSlot] = true;
                health(Math.min(20.0F, sHealth + 7.0F), sFood);
                break;
            case ROD:
                dirty[sSlot] |= wears && k.nextInt(2) == 0;
                break;
            case POTION:
                sCount[sSlot]--;
                dirty[sSlot] = true;
                splashIn = 2 + k.nextInt(12);
                break;
            case PEARL:
                sCount[sSlot]--;
                dirty[sSlot] = true;
                pearlIn = 6 + k.nextInt(20);
                break;
            case SNOWBALL:
                sCount[sSlot]--;
                dirty[sSlot] = true;
                break;
            default:
                break;
        }
    }

    /** {@code EntityPlayerMP.onUpdateEntity}, once per flying packet. */
    private void serverPlayerTick() {
        double drag = f.p.onGround ? 0.546D : 0.91D;
        mx = Math.abs(mx * drag) < 0.005D ? 0.0D : mx * drag;
        mz = Math.abs(mz * drag) < 0.005D ? 0.0D : mz * drag;
        my = f.p.onGround ? -0.0784000015258789D : (my - 0.08D) * 0.9800000190734863D;
        if (sUsing >= 0 && sUsing != sSlot) {
            sUsing = -1;
        }
        if (sUsing >= 0 && sUseLeft > 0 && (sItem[sUsing] == APPLE || sItem[sUsing] == STEAK) && --sUseLeft == 0) {
            boolean apple = sItem[sUsing] == APPLE;
            sCount[sUsing]--;
            dirty[sUsing] = true;
            sUsing = -1;
            useDone = true;
            health(sHealth, Math.min(20, sFood + (apple ? 4 : 8)));
        }
    }

    private void health(float health, int level) {
        healthDirty |= health != sHealth || level != sFood;
        sHealth = health;
        sFood = level;
    }

    private void damage(float amount) {
        health(sHealth - amount <= 1.0F ? 16.0F : sHealth - amount, sFood);
    }

    private void events(long t) {
        if (comboLeft == 0 && k.nextInt(120) == 0) {
            // The opponent lands a combo: a hit every 10-13 ticks, from about where it stands.
            comboLeft = 1 + k.nextInt(7);
            nextHit = 1;
            comboAngle = k.nextDouble() * Math.PI * 2.0D;
        }
        if (comboLeft > 0 && --nextHit <= 0) {
            comboLeft--;
            nextHit = 10 + k.nextInt(4);
            comboAngle += k.nextGaussian() * 0.3D;
            knock(t, comboAngle, k.nextInt(3) > 0 ? 0.5D : 0.0D);
            damage(1.0F + k.nextInt(4));
            comboDone();
        }
        if (k.nextInt(700) == 0) {
            // Another player's arrow, rod or snowball: no sprint knockback, sent by the tracker.
            knock(t, k.nextDouble() * Math.PI * 2.0D, k.nextInt(4) == 0 ? 0.6D : 0.0D);
        }
        if (k.nextInt(1500) == 0) {
            explode(t);
        }
        if (burning == 0 && k.nextInt(1500) == 0) {
            burning = 20 * (1 + k.nextInt(5));
        }
        if (burning > 0 && burning-- % 20 == 1) {
            // Fire, poison, a cactus, a fall: damage without an attacker sends the motion the server has.
            damage(1.0F);
            velocity(t, mx, my, mz);
        }
        if (padLeft == 0 && k.nextInt(2500) == 0) {
            padLeft = 1 + k.nextInt(5);
            double a = Math.hypot(f.p.x, f.p.z) > 10.0D ? Math.atan2(-f.p.x, -f.p.z) : k.nextDouble() * Math.PI * 2.0D;
            padX = Math.sin(a) * 1.2D;
            padZ = Math.cos(a) * 1.2D;
        }
        if (padLeft > 0) {
            padLeft--;
            velocity(t, padX, 0.6D, padZ);
        }
        if (splashIn > 0 && --splashIn == 0) {
            int[] kinds = {SPEED, SLOWNESS, JUMP, SPEED, HASTE};
            effect(t, kinds[k.nextInt(kinds.length)], k.nextInt(3), 60 + k.nextInt(600));
        }
        for (int id = 1; id < EFFECTS; id++) {
            if (amp[id] >= 0 && --ampLeft[id] <= 0) {
                effect(t, id, -1, 0);
            }
        }
        if (k.nextInt(900) == 0) {
            int[] kinds = {SPEED, SLOWNESS, JUMP, HASTE, FATIGUE};
            effect(t, kinds[k.nextInt(kinds.length)], k.nextInt(2), 60 + k.nextInt(300));
        }
        if (k.nextInt(300) == 0) {
            health(sHealth, k.nextInt(6) == 0 ? 6 : 7 + k.nextInt(14));
        }
        if (window != 0 && --windowLeft == 0) {
            window = 0;
            f.sink.serverCloseWindow(t, windowCount);
            f.down(t, S2E, windowCount, 0, 0, 0, 0);
        }
        if (window == 0 && k.nextInt(1600) == 0) {
            windowCount = windowCount % 100 + 1;
            window = windowCount;
            windowLeft = k.nextInt(4) == 0 ? 5 + k.nextInt(30) : 0;
            f.sink.serverChestSlots(t, 27);
            f.sink.serverOpenWindow(t, window);
            f.postTransaction = true;
            f.down(t, S2D, window, 0, 0, 0, 0);
        }
        if (pearlIn > 0 && --pearlIn == 0) {
            pearl(t);
        }
        if (k.nextInt(1200) == 0) {
            refill(t);
        }
        if (k.nextInt(3000) == 0) {
            sSlot = nettySlot = k.nextInt(9);
            f.sink.serverHeldItemChange(t, sSlot);
            f.down(t, PacketFuzzer.D_SLOT, sSlot, 0, 0, 0, 0);
        }
    }

    private void comboDone() {
        hurt = 10;
    }

    /** {@code EntityLivingBase.knockBack}, a sprint hit's or Knockback's on top. */
    private void knock(long t, double angle, double extra) {
        double x = mx / 2.0D + Math.sin(angle) * (0.4D + extra);
        double y = Math.min(0.4000000059604645D, my / 2.0D + 0.4D) + (extra > 0.0D ? 0.1D : 0.0D);
        double z = mz / 2.0D + Math.cos(angle) * (0.4D + extra);
        velocity(t, x, y, z);
    }

    private void explode(long t) {
        double a = k.nextDouble() * Math.PI * 2.0D;
        double h = k.nextDouble() * 1.3D;
        float x = (float) (Math.sin(a) * h);
        float y = (float) (k.nextDouble() * 0.9D);
        float z = (float) (Math.cos(a) * h);
        f.sink.serverExplosion(t, x, y, z);
        f.postTransaction = true;
        f.down(t, S27, 0, x, y, z, 0);
        if (k.nextInt(3) > 0) {
            // The damage: the tracker sends the motion the server's player got as well.
            damage(4.0F);
            mx += x;
            my += y;
            mz += z;
            velocity(t, mx, my, mz);
        }
    }

    private void velocity(long t, double x, double y, double z) {
        int vx = (int) (clip(x) * 8000.0D);
        int vy = (int) (clip(y) * 8000.0D);
        int vz = (int) (clip(z) * 8000.0D);
        f.transaction(t);
        f.sink.serverEntityVelocity(t, PacketFuzzer.SELF, vx, vy, vz);
        f.counts[PacketFuzzer.K_VELOCITY]++;
        f.down(t, PacketFuzzer.D_VELOCITY, 0, vx, vy, vz, 0);
        f.postTransaction = true;
    }

    private static double clip(double v) {
        return Math.max(-3.9D, Math.min(3.9D, v));
    }

    private void effect(long t, int id, int level, int ticks) {
        if (level >= 0) {
            // PotionEffect.combine: a weaker one changes nothing, the same one can only last longer.
            ticks = level > amp[id] ? ticks : level < amp[id] ? ampLeft[id] : Math.max(ticks, ampLeft[id]);
            level = Math.max(level, amp[id]);
        }
        if (level < 0) {
            f.sink.serverRemoveEntityEffect(t, PacketFuzzer.SELF, id);
            f.down(t, S1E, id, 0, 0, 0, 0);
        } else {
            f.sink.serverEntityEffect(t, PacketFuzzer.SELF, id, level);
            f.down(t, S1D, id, level, 0, 0, 0);
        }
        speedDirty |= id == SPEED || id == SLOWNESS;
        amp[id] = level;
        ampLeft[id] = ticks;
    }

    /** The pearl lands: the player is put there, looking as the server knows it, and hurt. */
    private void pearl(long t) {
        double x = f.p.x + (k.nextDouble() - 0.5D) * 8.0D;
        double z = f.p.z + (k.nextDouble() - 0.5D) * 8.0D;
        if (Math.abs(x) > PacketFuzzer.ROAM || Math.abs(z) > PacketFuzzer.ROAM
                || touchesPlaced(x, z)) {
            return;
        }
        f.teleport(t, x, 64.0D, z, sYaw, sPitch, 0);
        mx = mz = 0.0D;
        damage(5.0F);
        velocity(t, mx, my, mz);
    }

    private boolean touchesPlaced(double x, double z) {
        for (int i = 0; i < f.placed; i++) {
            if (Math.abs(f.placedX[i] + 0.5D - x) < 1.0D && Math.abs(f.placedZ[i] + 0.5D - z) < 1.0D) {
                return true;
            }
        }
        return false;
    }

    /** A kit again: S30, and every stack is a new object. */
    private void refill(long t) {
        kit();
        for (int i = 0; i < 9; i++) {
            named(t, i);
            dirty[i] = false;
        }
        f.sink.serverWindowItems(t, 0);
        for (int i = 0; i < 9; i++) {
            f.down(t, S2F, i, sItem[i], sCount[i], 0, 0);
        }
        f.postTransaction = true;
    }

    private void named(long t, int i) {
        f.sink.serverSlotItem(t, 0, 36 + i, key(sCount[i] > 0 ? sItem[i] : 0));
        if (sCount[i] > 0 && kbSword && sItem[i] == SWORD) {
            f.sink.serverSlotKnockback(t, 36 + i);
        }
    }

    private void slots(long t) {
        if (useDone) {
            useDone = false;
            f.sink.serverUseDone(t);
            f.postTransaction = true;
            f.down(t, S19, 0, 0, 0, 0, 0);
        }
        for (int i = 0; i < 9; i++) {
            if (dirty[i]) {
                dirty[i] = false;
                named(t, i);
                f.sink.serverSetSlot(t, 0, 36 + i);
                f.postTransaction |= i == nettySlot;
                f.down(t, S2F, i, sItem[i], sCount[i], 0, 0);
            }
        }
    }

    /** {@code EntityPlayerMP.onUpdateEntity}'s S06 and {@code EntityTrackerEntry}: own flags, then attributes. */
    private void tracker(long t) {
        if (healthDirty) {
            healthDirty = false;
            f.sink.serverHealth(t, sHealth, sFood);
            f.down(t, S06, sFood, 0, 0, 0, 0);
        }
        flags = (sSneak ? 2 : 0) | (sSprint ? 8 : 0) | (sUsing >= 0 ? 16 : 0) | (burning > 0 ? 1 : 0);
        if (flags != sentFlags) {
            sentFlags = flags;
            f.sink.serverSelfFlags(t, flags);
            f.postTransaction |= (flags & 8) == 0;
            f.down(t, S1C, flags, 0, 0, 0, 0);
        }
        if (speedDirty) {
            speedDirty = false;
            attributes(t);
        }
    }

    private void attributes(long t) {
        int n = (amp[SPEED] >= 0 ? 1 : 0) + (amp[SLOWNESS] >= 0 ? 1 : 0) + (sSprint ? 1 : 0);
        long[] most = new long[n];
        long[] least = new long[n];
        double[] amounts = new double[n];
        int[] ops = new int[n];
        int i = 0;
        if (amp[SPEED] >= 0) {
            most[i] = 0x91AEAA56376B4498L;
            least[i] = 0x935B2F7F68070635L;
            amounts[i++] = 0.20000000298023224D * (amp[SPEED] + 1);
        }
        if (amp[SLOWNESS] >= 0) {
            most[i] = 0x7107DE5E7CE84030L;
            least[i] = 0x940E514C1F160890L;
            amounts[i++] = -0.15000000596046448D * (amp[SLOWNESS] + 1);
        }
        if (sSprint) {
            most[i] = 0x662A6B8DDA3E4C1CL;
            least[i] = 0x881396EA6097278DL;
            amounts[i] = 0.30000001192092896D;
        }
        java.util.Arrays.fill(ops, 2);
        f.sink.serverMovementSpeed(t, 0.10000000149011612D, most, least, amounts, ops);
        f.down(t, S20, amp[SPEED] + 1 | amp[SLOWNESS] + 1 << 4 | (sSprint ? 1 << 8 : 0), 0, 0, 0, 0);
    }
}
