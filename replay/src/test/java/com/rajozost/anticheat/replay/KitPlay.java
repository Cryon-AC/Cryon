package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.replay.PacketFuzzer.Hit;
import com.rajozost.anticheat.replay.PacketFuzzer.Pk;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Kit PvP for {@link PacketFuzzer}'s 1.8.9 client: a hotbar of sword, blocks, shovel, rod, bow, golden apples, splash
 * potions, soup and pearls, used by {@link KitHands} in the middle of fights, with what a server answers. Each side
 * follows its decompiled code: {@code Minecraft.runTick} (clicks and keys counted per frame, the use key held on),
 * {@code PlayerControllerMP}, {@code EntityPlayerSP.onLivingUpdate} (sprint) on the client; the server's hits, damage,
 * effects, attributes and own metadata, slot packets, windows and food on the other.
 */
final class KitPlay {

    // Packets to the client, continuing PacketFuzzer's.
    static final int S20 = 40;
    static final int S1C = 41;
    static final int S1D = 42;
    static final int S1E = 43;
    static final int S27 = 44;
    static final int S2F = 45;
    static final int S30 = 46;
    static final int S19 = 47;
    static final int S06 = 48;
    static final int S2D = 49;
    static final int S2E = 50;

    static final int SWORD = 276;
    static final int DIRT = 3;
    static final int SHOVEL = 277;
    static final int ROD = 346;
    static final int BOW = 261;
    static final int APPLE = 322;
    static final int POTION = 373;
    static final int SOUP = 282;
    static final int BOWL = 281;
    static final int PEARL = 368;
    static final int STEAK = 364;
    static final int SNOWBALL = 332;

    static final int SPEED = 1;
    static final int SLOWNESS = 2;
    static final int HASTE = 3;
    static final int FATIGUE = 4;
    static final int JUMP = 8;
    static final int EFFECTS = 9;

    static final int GUI_NONE = 0;
    /** The own inventory: the tick's key block still runs ({@code allowUserInput}). */
    static final int GUI_INVENTORY = 1;
    /** A chest or a menu, or the chat: the key block does not run, an item in use stays in use. */
    static final int GUI_CHEST = 2;
    static final int GUI_CHAT = 3;

    final PacketFuzzer f;
    final Random k;
    final KitHands hands;
    final KitServer server;
    /** {@link KitServer#soups}. */
    final boolean soups;

    // ---- the client ----
    final int[] item = new int[9];
    final int[] count = new int[9];
    private final int[] stack = new int[9];
    private int stacks;
    private int usedStack;
    boolean useDown;
    boolean attackDown;
    int attacks;
    int uses;
    int drops;
    boolean inventoryKey;
    final boolean[] hotkeys = new boolean[9];
    int gui;
    private int guiWindow;
    private long guiUntil;
    private boolean sprintMod;
    private boolean endedSprinting;
    private int sprintLeft;
    private int toggleTimer;
    private boolean forwardBefore;
    int food = 20;
    private final int[] cAmp = new int[EFFECTS];
    private int cSpeed = -1;
    private int cSlow = -1;


    KitPlay(PacketFuzzer f, long seed) {
        this.f = f;
        this.k = new Random(seed * 0xA0761D6478BD642FL + 11);
        this.server = new KitServer(f, k);
        this.soups = server.soups;
        java.util.Arrays.fill(cAmp, -1);
        for (int i = 0; i < 9; i++) {
            item[i] = server.sItem[i];
            count[i] = server.sCount[i];
            stack[i] = ++stacks;
        }
        this.hands = new KitHands(this, seed);
    }

    // =====================================================================================================
    // The client
    // =====================================================================================================

    int held() {
        return count[f.slot] > 0 ? item[f.slot] : 0;
    }

    /** {@code Minecraft.runTick} between updateController and the world's update. */
    void tick(long at) {
        if (gui != GUI_NONE) {
            f.leftLock = 10_000;
            if (at >= guiUntil) {
                closeGui(at, true);
            }
        }
        if (f.firstOfFrame) {
            hands.frame(at);
        }
        hands.think(at);
        f.screen = gui != GUI_NONE;
        f.steer();
        double eye = f.p.sneaking ? 1.54F : 1.62F;
        f.mouseOver(f.p.x, f.p.y + eye, f.p.z, f.headYaw, f.pitch);
        if (gui == GUI_NONE || gui == GUI_INVENTORY) {
            keys(at);
        }
        f.screen = gui != GUI_NONE;
        if (f.screen) {
            f.forward = 0;
            f.strafe = 0;
            f.jumpKey = false;
            f.sneakKey = false;
        }
        // EntityPlayer.onUpdate: the item in use is the stack in hand, or the use ends without a packet.
        if (f.using && (count[f.slot] <= 0 || stack[f.slot] != usedStack)) {
            f.using = false;
        }
    }

    private void keys(long at) {
        for (int i = 0; i < 9; i++) {
            if (hotkeys[i]) {
                f.slot = i;
                hotkeys[i] = false;
            }
        }
        if (inventoryKey) {
            inventoryKey = false;
            if (gui == GUI_NONE) {
                f.send(at, Pk.status(ConnectionEvents.STATUS_OPEN_INVENTORY));
                openGui(GUI_INVENTORY, 0, at + (300 + k.nextInt(1500)) * 1_000_000L);
            }
        }
        while (drops > 0) {
            drops--;
            // dropOneItem: only the C07.
            f.dig(at, ConnectionEvents.DIG_DROP_ITEM, 0, 0, 0, 0, false);
        }
        if (f.using) {
            if (!useDown) {
                f.sync(at);
                f.dig(at, ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0, 0, 0, false);
                f.using = false;
            }
            attacks = 0;
            uses = 0;
        } else {
            while (attacks > 0) {
                attacks--;
                clickMouse(at);
            }
            while (uses > 0) {
                uses--;
                rightClickMouse(at);
            }
        }
        if (useDown && f.rightDelay == 0 && !f.using) {
            rightClickMouse(at);
        }
        holdAttack(at, gui == GUI_NONE && attackDown);
    }

    private void clickMouse(long at) {
        if (f.leftLock > 0) {
            return;
        }
        f.send(at, Pk.swing());
        if (f.hit.type == Hit.ENTITY) {
            f.sync(at);
            f.send(at, Pk.attack(PacketFuzzer.TARGET));
            if (f.p.sprinting || server.kbSword && held() == SWORD) {
                f.p.motionX *= 0.6D;
                f.p.motionZ *= 0.6D;
                setSprinting(false);
            }
        } else if (onBlock()) {
            clickBlock(at);
        } else {
            f.leftLock = 10;
        }
    }

    private boolean onBlock() {
        return f.hit.type == Hit.BLOCK && f.world.state(f.hit.x, f.hit.y, f.hit.z) != 0;
    }

    /** {@code sendClickBlockToController}. */
    private void holdAttack(long at, boolean down) {
        if (!down) {
            f.leftLock = 0;
        }
        if (f.leftLock > 0 || f.using) {
            return;
        }
        if (!down || f.hit.type != Hit.BLOCK) {
            f.resetBlockRemoving(at);
            return;
        }
        if (!onBlock()) {
            f.resetBlockRemoving(at);
            return;
        }
        // onPlayerDamageBlock
        f.sync(at);
        if (f.blockHitDelay > 0) {
            f.blockHitDelay--;
        } else if (f.hittingPosition()) {
            f.digDamage += strength(f.world.state(f.digX, f.digY, f.digZ));
            if (f.digDamage >= 1.0F) {
                f.digging = false;
                f.dig(at, ConnectionEvents.DIG_FINISH, f.digX, f.digY, f.digZ, f.hit.face, true);
                broken(at);
                f.digDamage = 0.0F;
                f.blockHitDelay = 5;
            }
        } else {
            clickBlock(at);
        }
        f.send(at, Pk.swing());
    }

    private void clickBlock(long at) {
        if (f.digging && f.hittingPosition()) {
            return;
        }
        if (f.digging) {
            f.dig(at, ConnectionEvents.DIG_ABORT, f.digX, f.digY, f.digZ, f.hit.face, false);
        }
        f.dig(at, ConnectionEvents.DIG_START, f.hit.x, f.hit.y, f.hit.z, f.hit.face, true);
        if (strength(f.world.state(f.hit.x, f.hit.y, f.hit.z)) >= 1.0F) {
            // onPlayerDestroyBlock at once: isHittingBlock stays as it was, false.
            f.digging = false;
            f.digX = f.hit.x;
            f.digY = f.hit.y;
            f.digZ = f.hit.z;
            broken(at);
            return;
        }
        f.digging = true;
        f.digX = f.hit.x;
        f.digY = f.hit.y;
        f.digZ = f.hit.z;
        f.digItem = held();
        f.digDamage = 0.0F;
    }

    private void broken(long at) {
        f.removePlaced(f.digX, f.digY, f.digZ);
        f.world.set(f.digX, f.digY, f.digZ, 0);
        f.send(at, Pk.block(f.digX, f.digY, f.digZ, 0));
        f.digItem = Integer.MIN_VALUE;
    }

    /** {@code getPlayerRelativeBlockHardness} of dirt or stone. */
    private float strength(int state) {
        boolean dirt = state >>> 4 == DIRT;
        float speed = dirt && held() == SHOVEL ? 8.0F : 1.0F;
        if (cAmp[HASTE] >= 0) {
            speed *= 1.0F + (float) (cAmp[HASTE] + 1) * 0.2F;
        }
        if (cAmp[FATIGUE] >= 0) {
            speed *= cAmp[FATIGUE] == 0 ? 0.3F : 0.09F;
        }
        if (!f.p.onGround) {
            speed /= 5.0F;
        }
        return dirt ? speed / 0.5F / 30.0F : speed / 1.5F / 100.0F;
    }

    private void rightClickMouse(long at) {
        if (f.digging) {
            return;
        }
        f.rightDelay = 4;
        int held = held();
        if (f.hit.type == Hit.ENTITY) {
            f.sync(at);
            f.send(at, Pk.interact(PacketFuzzer.TARGET, true, (float) (f.hit.hx - f.target.x),
                    (float) (f.hit.hy - f.target.y), (float) (f.hit.hz - f.target.z)));
            f.send(at, Pk.interact(PacketFuzzer.TARGET, false, Float.NaN, Float.NaN, Float.NaN));
        } else if (onBlock()) {
            f.sync(at);
            if (held != DIRT || mayPlace()) {
                f.placeHit(at, held);
                if (held == DIRT) {
                    int x = f.hit.x + PacketFuzzer.FACE_X[f.hit.face];
                    int y = f.hit.y + PacketFuzzer.FACE_Y[f.hit.face];
                    int z = f.hit.z + PacketFuzzer.FACE_Z[f.hit.face];
                    f.world.set(x, y, z, DIRT << 4);
                    f.placedX[f.placed] = x;
                    f.placedY[f.placed] = y;
                    f.placedZ[f.placed] = z;
                    f.placed++;
                    count[f.slot]--;
                    f.send(at, Pk.block(x, y, z, DIRT << 4));
                    f.send(at, Pk.swing());
                    return;
                }
            }
            if (held == 0) {
                return;
            }
        }
        if (held != 0) {
            useItem(at, held);
        }
    }

    /** {@code ItemBlock.canPlaceBlockOnSide} (and the fuzzer's own limits). */
    private boolean mayPlace() {
        int x = f.hit.x + PacketFuzzer.FACE_X[f.hit.face];
        int y = f.hit.y + PacketFuzzer.FACE_Y[f.hit.face];
        int z = f.hit.z + PacketFuzzer.FACE_Z[f.hit.face];
        // Past R only the ground is recorded, not the air a block takes.
        return Math.max(Math.abs(x), Math.abs(z)) < PacketFuzzer.R && f.placed < f.placedX.length && y <= 66 && f.world.state(x, y, z) == 0
                && !PacketFuzzer.boxTouches(f.p.x, f.p.y, f.p.z, x, y, z)
                && !(f.cTarget && PacketFuzzer.boxTouches(f.target.x, f.target.y, f.target.z, x, y, z))
                && !(f.targetSpawned && PacketFuzzer.boxTouches(f.sx / 32.0D, f.sy / 32.0D, f.sz / 32.0D, x, y, z));
    }

    /** {@code PlayerControllerMP.sendUseItem} and the item's {@code onItemRightClick}. */
    private void useItem(long at, int held) {
        f.sync(at);
        f.send(at, Pk.use(held, ConnectionEvents.USE_NONE));
        switch (held) {
            case SWORD:
            case BOW:
            case APPLE:
                start();
                break;
            case STEAK:
            case SOUP:
                if (food < 20) {
                    start();
                }
                break;
            case ROD:
                f.send(at, Pk.swing());
                break;
            case POTION:
            case PEARL:
            case SNOWBALL:
                count[f.slot]--;
                break;
            default:
                break;
        }
    }

    private void start() {
        f.using = true;
        usedStack = stack[f.slot];
    }

    void openGui(int kind, int id, long until) {
        gui = kind;
        guiWindow = id;
        guiUntil = until;
        // KeyBinding.unPressAllKeys
        attackDown = false;
        useDown = false;
        attacks = 0;
        uses = 0;
        drops = 0;
        inventoryKey = false;
        java.util.Arrays.fill(hotkeys, false);
        hands.guiOpened(at(until));
    }

    private static long at(long until) {
        return until;
    }

    private void closeGui(long at, boolean told) {
        if (told && gui != GUI_CHAT) {
            f.send(at, Pk.close(guiWindow));
        }
        gui = GUI_NONE;
    }

    /** {@code EntityLivingBase.setSprinting} and {@code EntityPlayerSP}'s 600 ticks. */
    private void setSprinting(boolean on) {
        f.p.sprinting = on;
        sprintMod = on;
        sprintLeft = on ? 600 : 0;
    }

    /** {@code EntityPlayerSP.onLivingUpdate} up to the move: the keys as they are held. Sets the physics' inputs. */
    boolean sprint(int forward, boolean sneak, boolean wall) {
        if (sprintLeft > 0 && --sprintLeft == 0) {
            setSprinting(false);
        }
        if (toggleTimer > 0) {
            toggleTimer--;
        }
        float move = forward * (sneak ? (float) 0.3D : 1.0F);
        if (f.using) {
            move *= 0.2F;
            toggleTimer = 0;
        }
        boolean runs = move >= 0.8F;
        boolean fed = food > 6 || f.allowFlying;
        if (f.p.onGround && !f.p.sneaking && !forwardBefore && runs && !f.p.sprinting && fed && !f.using) {
            if (toggleTimer <= 0 && !f.sprintKey) {
                toggleTimer = 7;
            } else {
                setSprinting(true);
            }
        }
        if (!f.p.sprinting && runs && fed && !f.using && f.sprintKey) {
            setSprinting(true);
        }
        if (f.p.sprinting && (!runs || wall || !fed)) {
            setSprinting(false);
        }
        forwardBefore = runs;
        f.p.airSprinting = endedSprinting;
        double speed = 0.10000000149011612D;
        if (cSpeed >= 0) {
            speed *= 1.0D + 0.20000000298023224D * (cSpeed + 1);
        }
        if (cSlow >= 0) {
            speed *= 1.0D - 0.15000000596046448D * (cSlow + 1);
        }
        if (sprintMod) {
            speed *= 1.0D + 0.30000001192092896D;
        }
        f.p.moveSpeed = (float) speed;
        f.p.jumpBoost = cAmp[JUMP] + 1;
        endedSprinting = f.p.sprinting;
        return f.p.sprinting;
    }

    /** {@code NetHandlerPlayClient}, before the frame's ticks. */
    void receive(long at, int kind, long a, double b, double c, double d) {
        switch (kind) {
            case S20:
                cSpeed = (int) (a & 15) - 1;
                cSlow = (int) (a >> 4 & 15) - 1;
                sprintMod = (a >> 8 & 1) != 0;
                break;
            case S1C:
                f.p.sprinting = (a & 8) != 0;
                break;
            case S1D:
                cAmp[(int) a] = Math.max(cAmp[(int) a], (int) b);
                break;
            case S1E:
                cAmp[(int) a] = -1;
                break;
            case S27:
                f.p.motionX += (double) (float) b;
                f.p.motionY += (double) (float) c;
                f.p.motionZ += (double) (float) d;
                break;
            case S2F:
                put((int) a, (int) b, (int) c);
                break;
            case S19:
                if (f.using) {
                    if (item[f.slot] == APPLE || item[f.slot] == STEAK || item[f.slot] == SOUP) {
                        count[f.slot]--;
                    }
                    f.using = false;
                }
                break;
            case S06:
                food = (int) a;
                break;
            case S2D:
                if (gui != GUI_NONE) {
                    gui = GUI_NONE;
                }
                openGui(GUI_CHEST, (int) a, at + (400 + k.nextInt(2000)) * 1_000_000L);
                break;
            case S2E:
                if (gui != GUI_NONE) {
                    gui = GUI_NONE;
                }
                break;
            default:
                throw new IllegalStateException("packet " + kind);
        }
    }

    private void put(int slot, int id, int n) {
        item[slot] = id;
        count[slot] = n;
        stack[slot] = ++stacks;
    }

}
