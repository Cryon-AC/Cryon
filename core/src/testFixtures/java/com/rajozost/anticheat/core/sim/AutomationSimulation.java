package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.LowPrecisionVelocity;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Millisecond-stepped simulation of one 1.8.9 player using items, its inventory, a fishing rod, the death screen or a
 * horse, by hand or with one of the player-automation modules public cheat clients ship ({@link Module}: their module
 * lists and documented behaviour only, no code). Deterministic for a seed.
 *
 * <h2>Client (vanilla 1.8.9)</h2>
 * Game frames at the configured frame rate; at the start of each frame the client handles every packet that arrived
 * (an own transaction is answered there, a teleport answered with {@code C06}), then runs the ticks that are due. A tick
 * sends what {@code Minecraft.runTick} sends before the world tick (slot switch {@code C09}, drop {@code C07}, inventory
 * {@code C16}/{@code C0E}/{@code C0D}, item use {@code C08}, release {@code C07}, respawn {@code C16}), then the player's
 * own packets ({@code C0B} riding jump, then the flying packet, or {@code C05} + {@code C0C} on a horse). Keep-alives are
 * answered on the network thread. The player stands on the ground at (0.5, 64, 0.5).
 *
 * <h2>Server (1.8.8)</h2>
 * One own transaction per tick, a keep-alive every 2 s. The parts a module abuses are counted the way 1.8 does: an item
 * use, a bow's draw and natural regeneration ({@code FoodStats}: one health per 80 updates at food 18+) advance once per
 * flying packet ({@code EntityPlayerMP.onUpdateEntity}), not per server tick. A splash potion heals 4 to 8 ticks after
 * the throw, soup (kit servers) heals at once and turns into a bowl. A bite can be caught for 10-29 server ticks. A
 * killing hit writes the own metadata (health 0) with that world tick, the health packet the tick after, each with a
 * transaction after it, as the plugin does.
 *
 * <h2>Links</h2>
 * One TCP stream each way: half the ping plus jitter, in order.
 */
public final class AutomationSimulation {

    /** What the player does (by hand, or the module does it). */
    public enum Activity {
        /** Kit PvP: takes hits and throws healing splash potions. */
        POTS,
        /** Kit PvP: takes hits and eats soup (instant heal, bowl dropped). */
        SOUP,
        /** Moves potions from the inventory to the hotbar. */
        REFILL,
        /** Eats golden apples. */
        EAT,
        /** Hurt now and then, heals by natural regeneration. */
        REGEN,
        /** Draws and shoots a bow. */
        BOW,
        /** Fishes. */
        FISH,
        /** Dies now and then and respawns. */
        DEATHS,
        /** Rides a horse and jumps it. */
        HORSE,
        /** Stands on a stone floor and looks around now and then. */
        IDLE,
        /** Stands and is teleported now and then by the server (spawn, warps, setbacks), with a new rotation. */
        TELEPORTS,
        /** Opens the chest in front of it and shift-clicks items out, every 4-10 s. */
        CHEST,
        /**
         * Walks up and down a stone lane (x 0.5 to 30.5) and opens the inventory on the way: keys released, coasts,
         * shift-clicks 1-3 items, closes after 0.8-2.5 s and walks on.
         */
        INVENTORY_WALK,
        /**
         * Large fireballs fly at the player every 3-6 s (a ghast's, or thrown by a plugin with a speed of their own):
         * turns to each, clicks once it seems close enough and hits it when the crosshair picks it (3.0 blocks).
         */
        FIREBALLS,
        /** The same with a blaze's small fireballs, which no crosshair picks: turns to them and swings. */
        SMALL_FIREBALLS,
        /**
         * Sprints up and down the stone lane. Every 1-3 s it blocks with the sword for 0.2-1.5 s, opens the inventory
         * as {@link #INVENTORY_WALK} does, or right-clicks a compass and picks an item in the menu the server opens: each
         * takes the forward input away, so the client stops sprinting in that tick and starts again once it is over.
         */
        SPRINT_LANE,
        /**
         * Fights the player standing in front of it, 4 to 8 clicks a second, the camera a few whole turns round. The
         * other one leaves the client's world every 8-20 s (killed, warped away) for 3-6 s and hits back while it is
         * there; it kills now and then, and the player respawns by hand.
         */
        SPARRING,
        /**
         * Sorts its inventory every 4-9 s: some visits pick stacks up and put them down, some shift-click, with the
         * odd second click in the same tick; then closes it.
         */
        SORT_INVENTORY
    }

    /**
     * The module, with the defaults of the public clients that ship it (LiquidBounce legacy/nextgen, FDPClient, Raven,
     * Wurst, Meteor), as their module lists and settings describe them.
     */
    public enum Module {
        NONE,
        /** AutoPot: below 15 health, every 500 ms: switch to the pot, one tick looking straight down (server-side only), throw and switch back after that tick's flying packet. */
        AUTOPOT,
        /** AutoPot without silent rotation: switch, throw and switch back over three ticks with a visible look down, in the first tick the health is low. */
        AUTOPOT_SPREAD,
        /** AutoSoup: switch, eat, drop the bowl and switch back in one tick. */
        AUTOSOUP,
        /** Refill/InventoryFill/AutoArmor without opening the inventory: one shift-click every {@code moduleDelayMs}. */
        REFILL_NO_OPEN,
        /** The same with "simulate inventory": open, click and close in the same tick. */
        REFILL_SIMULATED,
        /** FastUse Instant: in the first tick of a use, 35 bare flying packets and the release. */
        FASTUSE_INSTANT,
        /** FastUse NCP: after 14 ticks of use, 20 bare flying packets and the release. */
        FASTUSE_NCP,
        /** FastUse with the game timer (AAC mode): 1.22x while eating. */
        FASTUSE_TIMER,
        /** Regen: {@code packets} bare flying packets per tick while health is below 18 and food above 18. */
        REGEN,
        /** FastBow: every tick the bow is held, use, {@code packets} look packets and release. */
        FASTBOW,
        /** BowAimbot with silent rotation: the tick before the release looks at the target, the release tick back. */
        BOWAIMBOT_SILENT,
        /** AutoFish: reels in the tick after the bite is seen, casts again 500 ms later. */
        AUTOFISH,
        /** PerfectHorseJump: jump power set to full every tick, whatever the key held. */
        PERFECT_HORSE_JUMP,
        /** NoRotate (NoRotateSet): answers a teleport with its own rotation and keeps the camera. */
        NO_ROTATE,
        /** Derp, headless and spinning, toggled on 20 s of every 60 s: server-side pitch 180, yaw 30 degrees further every tick. */
        DERP,
        /** ChestStealer (LiquidBounce defaults): the first click in the first tick the window is seen, then one shift-click every 150-200 ms, closes after the last. */
        CHESTSTEALER,
        /** ChestStealer with delay 0 (instant mode): every item in the first tick the window is seen, then closes. */
        CHESTSTEALER_INSTANT,
        /** Disabler, sprint mode: {@code C0B START_SPRINTING} every tick, sprinting or not. */
        DISABLER_SPRINT,
        /** Disabler, sprint toggle: {@code C0B STOP_SPRINTING} and {@code START_SPRINTING} every tick. */
        DISABLER_SPRINT_TOGGLE,
        /** Disabler, sneak mode: {@code C0B START_SNEAKING} and {@code STOP_SNEAKING} every tick. */
        DISABLER_SNEAK,
        /** Disabler, abilities mode: {@code C13} with the flying flag every tick, without being allowed to fly. */
        DISABLER_ABILITIES,
        /** Disabler, vehicle/input mode: {@code C0C} every tick without riding anything. */
        DISABLER_VEHICLE,
        /** Disabler, place mode: a {@code C08} item use at the player's own block every tick instead of -1, -1, -1. */
        DISABLER_PLACE,
        /** Disabler, digging mode: {@code C07 ABORT_DESTROY_BLOCK} at the player's feet every tick, no block started. */
        DISABLER_DIG,
        /** InventoryMove (InvWalk, GUIMove): keeps the movement keys with the inventory open. */
        INVMOVE,
        /** InventoryMove with its rotate option: also turns with the arrow keys while the inventory is open. */
        INVMOVE_ROTATE,
        /** InvManager/AutoArmor while walking, "open inventory" on: {@code C16}, 1-3 clicks and {@code C0D} in one tick. */
        INVMANAGER_SILENT,
        /** The same with "open inventory" off: 1-3 clicks in one tick, no {@code C16} and no {@code C0D}. */
        INVMANAGER_NO_OPEN,
        /**
         * AntiFireball (FDPClient's defaults): from the fireball's 11th tick, once its next position is within
         * {@code moduleRange} of the eye, a silent rotation to the nearest point of its box, then the hit.
         */
        ANTIFIREBALL,
        /** AntiFireball with rotations off: hits it as soon as its box is within range, whatever the look. */
        ANTIFIREBALL_NO_ROTATE,
        /** Disabler, transaction mode: every transaction answer goes out as not accepted. */
        DISABLER_NOT_ACCEPTED,
        /** Disabler, spectate mode: a {@code C18} every tick outside spectator mode. */
        DISABLER_SPECTATE,
        /** Disabler, keep-alive mode: a made-up keep-alive answer every second beside the real ones. */
        DISABLER_KEEPALIVE_FAKE,
        /** Refill with clicks built by hand: every one carries action number 1. */
        REFILL_FIXED_ACTION,
        /** KillAura that goes on with the inventory open: swings and hits every other tick. */
        AURA_IN_INVENTORY,
        /** KillAura that goes on after death: swings and hits every other tick. */
        AURA_WHILE_DEAD,
        /** Vehicle speed: steers the horse with a forward value of 2. */
        STEER_BOOST,
        /** AutoBlock around every tick: {@code C07 RELEASE_USE_ITEM} and a sword {@code C08} in the same tick. */
        AUTOBLOCK_TICK,
        /** Packet miner: a dig START and FINISH in one tick, without the arm swing. */
        DIG_NO_SWING,
        /**
         * No cheat: a 1.8.9 player with an old animations mod, which lifts the guard in {@code rightClickMouse}. It places
         * two blocks, or blocks with its sword, while it breaks one; during the block the mod only shows the arm.
         */
        OLD_ANIMATIONS,
        /** MultiTask: breaks a block during a sword block. */
        BREAKER_AND_BLOCK,
        /** KillAura and Scaffold together: an attack and a block click in the same tick. */
        AURA_AND_PLACE,
        /** InventoryCleaner: a pickup and a shift-click in the same tick. */
        CLEANER_MIXED_CLICKS,
        /** KillAura "interact" AutoBlock: a right click on the target without its {@code INTERACT_AT}. */
        AURA_INTERACT,
        /** KillAura that keeps its target after the server removed that player. */
        AURA_KEPT_TARGET,
        /** NoSlow that blocks with a sword for 10 of every 20 ticks and never stops sprinting. */
        NOSLOW_KEEP_SPRINT,
        /** AntiSetback: ignores every teleport after the join. */
        NO_TELEPORT,
        /** Packet flood: 250 arm swings a tick from the fifth second. */
        CRASHER_FLOOD,
        /** Window click crasher: a click on a slot no window has, every second. */
        CRASHER_CLICK,
        /** Position crasher: a position that is not a number, every second. */
        CRASHER_NAN,
        /** KillAura that takes the next of three players at every hit, one every other tick ({@code moduleDelayMs}). */
        AURA_THREE_TARGETS,
        /** AutoTool: switches to the pickaxe in the tick it starts to dig, and back after the block. */
        AUTOTOOL,
        /** AutoWeapon: another slot in the tick of every hit. */
        AUTOWEAPON,
        /** PotionSaver: no flying packets for 15 s of every 30 s, everything else goes on. */
        POTION_SAVER,
        /** Freecam that cancels every movement packet: 45 s of every 90 s. */
        FREECAM_CANCEL,
        /** KillAura that lets go of its target only 2 s after the client removed it from the world. */
        AURA_LETS_GO_LATE,
        /** HitSelect "wait for first hit": no click until the opponent's hit, then the clicker for 1.5 s, and again. */
        WAIT_FOR_HIT,
        /** SPARRING: clicks by hand, but those within 10 ticks after a hit only swing: the hit is not sent. */
        SWING_ONLY,
        /**
         * Blink on block, every 2 s: the client blocks, then holds everything it sends for 0.7 s. On its own screen it
         * lets go of the block at once and hits; the server sees it block until the packets come out.
         */
        BLINK_BLOCK,
        /** Fly: sets {@code isFlying} itself, so a {@code C13} goes out each time it is switched on or off, every 5-10 s. */
        FLY,
        /** Disabler, input mode on a horse: a second {@code C0C} with the largest float every tick. */
        DISABLER_INPUT,
        /** SpectatorTeleport outside spectator mode: one {@code C18} every 5-10 s. */
        SPECTATOR_TELEPORT,
        /** Position crasher: 5 positions far outside the world at once, every 5-10 s. */
        CRASHER_FAR,
        /** InvManager with compact on: the double click that gathers a stack and a shift-click in one tick. */
        INVMANAGER_COMPACT
    }

    public static final class Config {
        public long seed = 1;
        public long durationMs = 180_000;
        /** Round trip, ms. */
        public double pingMs = 40;
        public double jitterMs = 10;
        public double fps = 60;
        public Activity activity = Activity.POTS;
        public Module module = Module.NONE;
        /** Extra packets per tick or burst; {@code -1}: the module's default. */
        public int packets = -1;
        /** FastUse timer speed while eating. */
        public double useTimer = 1.22D;
        /** Module delay between actions, ms ({@code -1}: the module's default). */
        public long moduleDelayMs = -1;
        /** AntiFireball's range, blocks to the box the crosshair picks. */
        public double moduleRange = 4.5D;
        /**
         * The client's release, for the fireball activities (47: 1.8.9): its flight, what a packet does to it, ticks
         * without a packet (1.9-1.21.1), the attack before its swing.
         */
        public int protocol = Protocols.V1_8;
        /** Fireballs: the translator ends every tick of a 1.21.2+ client with a flying packet (not on a proxy). */
        public boolean tickEnd = true;
        /** Fireballs: the share of ticks with a small mouse movement while the player only looks around. */
        public double mouseShare;
        public long offsetNanos;
        /**
         * Fishing: the plugin's AutoFishB bait as {@code FishBaitService} sends it (silent variant: a one-tick dip no
         * human sees), 2-5 s after a cast, at most every 20-40 s, never close to a real bite.
         */
        public boolean baits;
    }

    private static final long MS = 1_000_000L;
    private static final int SELF = 1;
    private static final int HORSE = 40;
    private static final int HOOK = 41;
    private static final int SWORD_SLOT = 0;

    private static final int POTION = 373;
    /** Splash Instant Health II: splash (16384) + level II (32) + instant health (5). */
    private static final int HEAL_SPLASH = 16421;
    private static final int SOUP = 282;
    private static final int GOLDEN_APPLE = 322;
    private static final int BOW = 261;
    private static final int ROD = 346;
    private static final int SWORD = 276;
    private static final int COMPASS = 345;

    // Packets to the server.
    private static final int UP_FLYING = 0;
    private static final int UP_BARE = 1;
    private static final int UP_LOOK = 2;
    private static final int UP_TX = 3;
    private static final int UP_KEEPALIVE = 4;
    private static final int UP_HELD = 5;
    private static final int UP_USE = 6;
    private static final int UP_DIG = 7;
    private static final int UP_STATUS = 8;
    private static final int UP_CLICK = 9;
    private static final int UP_CLOSE = 10;
    private static final int UP_RIDING_JUMP = 11;
    private static final int UP_STEER = 12;
    private static final int UP_TELEPORT_ANSWER = 13;
    private static final int UP_CHEST_OPEN = 14;
    private static final int UP_CHEST_CLICK = 15;
    private static final int UP_ACTION = 16;
    private static final int UP_ABILITIES = 17;
    private static final int UP_STEER_IDLE = 18;
    private static final int UP_PLACE_RAW = 19;
    private static final int UP_DIG_RAW = 20;
    private static final int UP_SWING = 21;
    private static final int UP_ATTACK = 22;
    private static final int UP_SPECTATE = 23;
    private static final int UP_SWORD_BLOCK = 24;
    private static final int UP_INTERACT = 25;
    private static final int UP_BLOCK_CLICK = 26;
    private static final int UP_BLOCK_DIG = 27;
    private static final int UP_RAW_CLICK = 28;
    private static final int UP_NAN = 29;
    private static final int UP_STEER_MAX = 30;
    /** The player the aura modules with a target of their own aim at. */
    private static final int VICTIM = 60;

    // Packets to the client.
    private static final int DOWN_TX = 0;
    private static final int DOWN_KEEPALIVE = 1;
    private static final int DOWN_HEALTH = 2;
    private static final int DOWN_DEATH = 3;
    private static final int DOWN_BITE = 4;
    private static final int DOWN_RESPAWN = 5;
    private static final int DOWN_TELEPORT = 6;
    private static final int DOWN_BAIT = 7;
    private static final int DOWN_OPEN_WINDOW = 8;
    private static final int DOWN_BALL_SPAWN = 9;
    private static final int DOWN_BALL_TELEPORT = 10;
    private static final int DOWN_BALL_MOVE = 11;
    private static final int DOWN_BALL_VELOCITY = 12;
    private static final int DOWN_BALL_DESTROY = 13;
    private static final int DOWN_OPPONENT_SPAWN = 14;
    private static final int DOWN_OPPONENT_GONE = 15;
    /** Items a chest holds (1.8 ids): stone, cobblestone, iron, diamond, golden apple, arrow, steak, potion. */
    private static final int[] CHEST_ITEMS = {1, 4, 265, 264, 322, 262, 364, 373};

    private static final class Packet {
        final int kind;
        long at;
        final long a;
        final int b;
        final int c;
        final float yaw;
        final float pitch;
        /** The player's x (flying packets, teleports). */
        double x = 0.5D;
        /** A fireball packet's fields as sent: position or delta (1/32), speed (1/8000). */
        int[] ball;

        Packet(int kind, long a, int b, int c, float yaw, float pitch) {
            this.kind = kind;
            this.a = a;
            this.b = b;
            this.c = c;
            this.yaw = yaw;
            this.pitch = pitch;
        }

        Packet at(double x) {
            this.x = x;
            return this;
        }
    }

    private final Config cfg;
    private final ConnectionEvents sink;
    /** The hand's draws. */
    private final Random hand;
    /** The links' draws. */
    private final Random net;

    /** A fireball in the server's or the client's world. */
    private static final class Ball {
        int id;
        double x;
        double y;
        double z;
        double mx;
        double my;
        double mz;
        double ax;
        double ay;
        double az;
        /** Server: the tracker's last sent position; client: {@code serverPos}. */
        int fx;
        int fy;
        int fz;
        int age;
        /** Hit by this client (its own copy flies away). */
        boolean hit;
        /** Where it started and the direction it flies in; how far a block in its way is (newer releases only). */
        double fromX;
        double fromY;
        double fromZ;
        double dirX;
        double dirY;
        double dirZ;
        double wall = Double.POSITIVE_INFINITY;
        /** The hand's first tick on it, and the distance at which it clicks. */
        long noticedTick;
        double clickAt;

        /** {@code EntityFireball.onUpdate}: move, accelerate, slow down. */
        void tick() {
            x += mx;
            y += my;
            z += mz;
            mx = (mx + ax) * (double) 0.95F;
            my = (my + ay) * (double) 0.95F;
            mz = (mz + az) * (double) 0.95F;
            age++;
        }

        void aim(double x, double y, double z, double wall) {
            double length = Math.sqrt(x * x + y * y + z * z);
            fromX = this.x;
            fromY = this.y;
            fromZ = this.z;
            dirX = x / length;
            dirY = y / length;
            dirZ = z / length;
            this.wall = wall;
        }

        /** How far it has flown towards its wall. */
        double flown() {
            return (x - fromX) * dirX + (y - fromY) * dirY + (z - fromZ) * dirZ;
        }

        /** 1.21+: {@code movement.add(movement.normalize().scale(0.1)).scale(0.95F)}. */
        void faster(double shortest) {
            double length = Math.sqrt(mx * mx + my * my + mz * mz);
            boolean none = length < shortest;
            mx = (mx + (none ? 0.0D : mx / length * 0.1D)) * (double) 0.95F;
            my = (my + (none ? 0.0D : my / length * 0.1D)) * (double) 0.95F;
            mz = (mz + (none ? 0.0D : mz / length * 0.1D)) * (double) 0.95F;
        }

        /** {@code EntityFireball.attackEntityFrom}: flies off along the look, on the server and on the client. */
        void deflect(Vec3 look) {
            mx = look.x;
            my = look.y;
            mz = look.z;
            ax = mx * 0.1D;
            ay = my * 0.1D;
            az = mz * 0.1D;
        }
    }

    private final List<Ball> serverBalls = new ArrayList<>();
    private final List<Ball> clientBalls = new ArrayList<>();
    private int nextBall = 500;
    private long nextBallAt = 3_000;
    /** The look the server knows. */
    private float serverYaw;
    private float serverPitch;
    /** {@code rotationYawHead}: the yaw of the last tick, which the 1.8.9 mouse-over looks along. */
    private float headYaw;
    private int leftClickCounter;
    private long nextClickTick;
    /** The module's rotation of the last tick, NaN when it had none. */
    private float moduleYaw = Float.NaN;
    private float modulePitch;
    private final Vec3 look = new Vec3();
    private final Aabb pickBox = new Aabb();

    private final ArrayDeque<Packet> up = new ArrayDeque<>();
    private final ArrayDeque<Packet> down = new ArrayDeque<>();
    private final ArrayDeque<Packet> received = new ArrayDeque<>();
    private long upLast;
    private long downLast;
    private short txId = -1;
    private long keepAliveId = 1;
    private int clickAction = 1;

    // Server.
    private float health = 20.0F;
    private int food = 20;
    private boolean serverDead;
    private long deathHealthAt = -1;
    private int eatLeft = -1;
    private int eatSlot;
    private int regenTimer;
    private long nextHitAt = 2_000;
    private final List<long[]> heals = new ArrayList<>();
    private boolean hookOut;
    private long biteAt = -1;
    private long biteUntil = -1;
    private long baitAt = -1;
    private long nextBaitAt;
    private int serverWindow;
    private int windowCounter;
    private int serverSlot;
    private double serverX = 0.5D;
    private long nextTeleportAt = 5_000;
    private boolean opponentHere;
    /** When the opponent comes back, or leaves. */
    private long opponentAt = 1_000;

    // Client.
    private double frameAt;
    private double tickBase;
    private float yaw;
    private float pitch = 8.0F;
    private double x = 0.5D;
    private double sentX = 0.5D;
    private float sentYaw = Float.NaN;
    private float sentPitch = Float.NaN;
    private int positionTicks = 20;
    private int slot;
    private float knownHealth = 20.0F;
    private long lowSeenTick = -1;
    private boolean dead;
    private int deadFlying;
    private long deadSinceTick;
    private boolean awaitingRespawn;
    private boolean awaitingTeleport;
    private long tick;
    private final List<Packet> post = new ArrayList<>();

    // Activity state (client).
    private int step;
    private long stepTick;
    private long nextActionTick = 60;
    private float targetPitch;
    private int count;
    private int goal;
    private boolean usingItem;
    private long useStartTick;
    private long useEndTick;
    private long biteSeenTick = -1;
    /** The chest window the client shows (0: none) and the tick it appeared. */
    private int shownWindow;
    private long windowSeenTick = -1;
    private final int[] chestSlots = new int[27];
    private int chestNext;
    /** The chest container's own {@code transactionID} (a new container per {@code S2D}, from 0). */
    private int chestAction;
    /** INVENTORY_WALK: motion along x after friction, the lane direction, the inventory on screen. */
    private double motionX;
    private int laneDir = 1;
    private boolean inventoryOpen;
    private float turnLeft;
    /** The tick an InvManager visits the inventory next, between the player's own openings. */
    private long moduleTick = 40;
    /** SPRINT_LANE: {@code isSprinting()}, {@code serverSprintState} and {@code landMovementFactor} (a tick behind). */
    private boolean sprinting;
    private boolean sentSprinting;
    private float moveSpeed = 0.1F;
    /** SPARRING: whether the opponent is in the client's world, and the tick that changed. */
    private boolean opponentSeen;
    private long opponentTick;
    /** SPARRING: the tick the opponent can be hurt again ({@link Module#SWING_ONLY}). */
    private long resistedUntil;
    /** SPARRING: the tick the client last lost health, and the tick the module began to wait for that. */
    private long hurtTick = -1;
    private long waitTick;
    /** BLINK_BLOCK: what the client sends leaves it then at the earliest. */
    private long blinkUntil;
    /** Ticks the hand takes to notice that, and what is left of the turn it makes meanwhile. */
    private int reaction = 8;
    private float spinLeft;
    /** SORT_INVENTORY: this visit's clicks are shift-clicks; whether a stack is on the cursor. */
    private boolean shiftHeld;
    private boolean carrying;
    /** SORT_INVENTORY: the slot of a double click's first press, or -1. */
    private int pressedSlot = -1;
    /** The module's switch (Fly). */
    private boolean moduleOn;
    private boolean cast;
    private boolean jumpKey;
    private boolean prevJumpKey;
    private int horseCounter;
    private float horsePower;
    private long timerUntilTick = -1;
    private long lastModuleMs = -1_000_000;

    public AutomationSimulation(Config cfg, ConnectionEvents sink) {
        this.cfg = cfg;
        this.sink = sink;
        this.hand = new Random(cfg.seed);
        this.net = new Random(cfg.seed * 31L + 7L);
    }

    public void run() {
        long n0 = cfg.offsetNanos;
        if (newer()) {
            sink.clientVersion(n0, cfg.protocol);
            if (tickEnd()) {
                sink.clientTickEnd(n0);
            }
        }
        sink.serverJoinGame(n0, SELF);
        sink.serverGameMode(n0, ConnectionEvents.GAME_MODE_SURVIVAL);
        // ServerConfigurationManager.initializeConnectionToPlayer: S39 with the survival abilities (no flight).
        sink.serverAbilities(n0, 0, 0.05F, 0.1F);
        sink.serverHealth(n0, health, food);
        // The join's spawn teleport: the client ticks once it has answered it.
        sink.serverPlayerPosLook(n0, 0.5D, 64.0D, 0.5D, 0.0F, 0.0F, 0);
        send(down, 0, new Packet(DOWN_TELEPORT, 0, 0, 0, 0.0F, 0.0F));
        awaitingTeleport = true;
        if (cfg.module == Module.AURA_AND_PLACE || cfg.module == Module.AURA_INTERACT
                || cfg.module == Module.AURA_KEPT_TARGET || cfg.module == Module.AUTOWEAPON
                || cfg.module == Module.AURA_THREE_TARGETS) {
            sink.serverSpawnPlayer(n0, VICTIM, 2 * 32, 64 * 32, 16);
            if (cfg.module == Module.AURA_THREE_TARGETS) {
                sink.serverSpawnPlayer(n0, VICTIM + 1, 2 * 32, 64 * 32, 48);
                sink.serverSpawnPlayer(n0, VICTIM + 2, 2 * 32, 64 * 32, -16);
            }
        }
        if (cfg.activity == Activity.HORSE) {
            sink.serverSpawnMob(n0, HORSE, 100, 16, 64 * 32, 16);
            sink.serverAttachEntity(n0, SELF, HORSE);
        }
        if (cfg.activity == Activity.IDLE) {
            // A stone floor under the player (the plugin writes the blocks it knows).
            for (int x = -3; x <= 3; x++) {
                for (int z = -3; z <= 3; z++) {
                    sink.traceBlock(n0, x, 63, z, 1 << 4);
                }
            }
        }
        if (cfg.activity == Activity.INVENTORY_WALK || cfg.activity == Activity.SPRINT_LANE) {
            // The lane: a stone floor from x -3 to 34.
            for (int x = -3; x <= 34; x++) {
                for (int z = -2; z <= 2; z++) {
                    sink.traceBlock(n0, x, 63, z, 1 << 4);
                }
            }
            yaw = -90.0F;
        }
        if (cfg.activity == Activity.SPARRING) {
            // Two whole turns to the right since it joined.
            yaw = 722.0F;
        }
        for (long t = 0; t < cfg.durationMs; t++) {
            long nanos = n0 + t * MS + 1;
            if (t % 50 == 0) {
                serverTick(t, nanos);
            }
            if (t % 2_000 == 0) {
                sink.serverKeepAlive(nanos, keepAliveId);
                send(down, t, DOWN_KEEPALIVE, keepAliveId);
                keepAliveId++;
            }
            while (!up.isEmpty() && up.peek().at <= t) {
                serverReads(up.poll(), t, nanos);
            }
            while (!down.isEmpty() && down.peek().at <= t) {
                Packet p = down.poll();
                if (p.kind == DOWN_KEEPALIVE) {
                    send(up, t, UP_KEEPALIVE, p.a);
                } else {
                    received.add(p);
                }
            }
            if (t >= frameAt) {
                frame(t);
            }
        }
    }

    // ---------------------------------------------------------------- server

    private boolean victimRemoved;

    private void serverTick(long t, long nanos) {
        sink.serverTransaction(nanos, 0, txId, false);
        send(down, t, DOWN_TX, txId);
        txId = (short) (txId == -30_000 ? -1 : txId - 1);
        for (int i = heals.size() - 1; i >= 0; i--) {
            long[] h = heals.get(i);
            if (h[0] <= t) {
                heals.remove(i);
                if (!serverDead) {
                    heal(nanos, t, h[1]);
                }
            }
        }
        if (deathHealthAt >= 0 && deathHealthAt <= t) {
            // The health packet after the killing hit's metadata (health sync, up to a world tick later).
            deathHealthAt = -1;
            sink.serverHealth(nanos, 0.0F, food);
            sink.serverSelfDeath(nanos);
            send(down, t, DOWN_HEALTH, 0);
            postTransaction(t, nanos);
        }
        if (!serverDead && t >= nextHitAt) {
            hitsDue(t, nanos);
        }
        if (cfg.activity == Activity.TELEPORTS && t >= nextTeleportAt) {
            float toYaw = (float) Math.floor(hand.nextDouble() * 360.0D) - 180.0F;
            float toPitch = 0.0F;
            serverX = serverX == 0.5D ? 20.5D : 0.5D;
            sink.serverPlayerPosLook(nanos, serverX, 64.0D, 0.5D, toYaw, toPitch, 0);
            send(down, t, new Packet(DOWN_TELEPORT, 0, 0, 0, toYaw, toPitch).at(serverX));
            nextTeleportAt = t + 8_000 + hand.nextInt(20_000);
        }
        if (fireballs()) {
            serverFireballs(t, nanos);
        }
        if (cfg.module == Module.AURA_KEPT_TARGET && t >= 20_000 && !victimRemoved) {
            victimRemoved = true;
            sink.serverDestroyEntities(nanos, new int[]{VICTIM});
            postTransaction(t, nanos);
        }
        if (cfg.activity == Activity.SPARRING && t >= opponentAt) {
            if (opponentHere) {
                opponentLeaves(t, nanos);
                opponentAt = t + 3_000 + hand.nextInt(3_000);
            } else {
                // Two blocks in front of the player.
                opponentHere = true;
                sink.serverSpawnPlayer(nanos, VICTIM, 16, 64 * 32, 92);
                send(down, t, DOWN_OPPONENT_SPAWN, 0);
                postTransaction(t, nanos);
                opponentAt = t + 8_000 + hand.nextInt(12_000);
            }
        }
        if (cfg.activity == Activity.FISH && hookOut) {
            if (biteAt >= 0 && t >= biteAt && biteUntil < 0) {
                // The splash at the own hook (EntityFishHook.onUpdate), and the plugin's transaction after it.
                biteUntil = t + 50L * (10 + hand.nextInt(20));
                sink.serverFishBite(nanos);
                send(down, t, DOWN_BITE, 0);
                postTransaction(t, nanos);
            } else if (biteUntil >= 0 && t > biteUntil) {
                biteUntil = -1;
                biteAt = t + 5_000 + hand.nextInt(15_000);
            } else if (baitAt >= 0 && t >= baitAt) {
                baitAt = -1;
                if (biteUntil < 0 && biteAt - t > 2_000) {
                    // The silent bait (variant 0, dip 0.06 = 480/8000) and the plugin's transaction after it.
                    sink.serverFishSignal(nanos, ConnectionEvents.FISH_BAIT, HOOK, 0, 0, 480);
                    send(down, t, DOWN_BAIT, 0);
                    postTransaction(t, nanos);
                    nextBaitAt = t + 20_000 + hand.nextInt(20_000);
                }
            }
        }
    }

    /** {@code EntityTrackerEntry}: the opponent's {@code S13}, with the plugin's transaction after it. */
    private void opponentLeaves(long t, long nanos) {
        opponentHere = false;
        sink.serverDestroyEntities(nanos, new int[]{VICTIM});
        send(down, t, DOWN_OPPONENT_GONE, 0);
        postTransaction(t, nanos);
    }

    private void hitsDue(long t, long nanos) {
        switch (cfg.activity) {
            case POTS:
            case SOUP:
                // Fights of 6-12 s with a hit every 10-24 ticks, 4-10 s apart.
                if ((t / 1_000) % 18 < 11) {
                    hurt(nanos, 1.0F + hand.nextInt(5) * 0.5F);
                    send(down, t, DOWN_HEALTH, Float.floatToIntBits(health));
                    nextHitAt = t + 50L * (10 + hand.nextInt(15));
                } else {
                    nextHitAt = t + 1_000;
                }
                break;
            case REGEN:
                hurt(nanos, 4.0F + hand.nextInt(5));
                send(down, t, DOWN_HEALTH, Float.floatToIntBits(health));
                nextHitAt = t + 15_000 + hand.nextInt(10_000);
                break;
            case SPARRING:
                // The opponent's hits: 1-3 every 15-30 ticks while it is there.
                if (opponentHere) {
                    float damage = 1.0F + hand.nextInt(5) * 0.5F;
                    if (health - damage <= 0.0F) {
                        die(t, nanos);
                    } else {
                        // EntityLivingBase.knockBack from the front: 0.4 up and 0.4 back.
                        sink.serverEntityVelocity(nanos, SELF, 0, 3200, -3200);
                        hurt(nanos, damage);
                        send(down, t, DOWN_HEALTH, Float.floatToIntBits(health));
                        postTransaction(t, nanos);
                    }
                }
                nextHitAt = t + 50L * (15 + hand.nextInt(16));
                break;
            case DEATHS:
                // A fight every 25-40 s that kills: hits of 3-5 every 10-14 ticks.
                if ((t / 1_000) % 30 < 8) {
                    float damage = 3.0F + hand.nextInt(3);
                    if (health - damage <= 0.0F) {
                        die(t, nanos);
                    } else {
                        hurt(nanos, damage);
                        send(down, t, DOWN_HEALTH, Float.floatToIntBits(health));
                    }
                    nextHitAt = t + 50L * (10 + hand.nextInt(5));
                } else {
                    nextHitAt = t + 1_000;
                }
                break;
            default:
                nextHitAt = Long.MAX_VALUE;
                break;
        }
    }

    private void hurt(long nanos, float damage) {
        // Kit PvP and regen: never below 2 (the pots and soup keep the player alive).
        health = Math.max(cfg.activity == Activity.DEATHS || cfg.activity == Activity.SPARRING ? 0.5F : 2.0F,
                health - damage);
        sink.serverHealth(nanos, health, food);
    }

    private void heal(long nanos, long t, float amount) {
        float before = health;
        health = Math.min(20.0F, health + amount);
        if (health != before) {
            sink.serverHealth(nanos, health, food);
            send(down, t, DOWN_HEALTH, Float.floatToIntBits(health));
        }
    }

    private void die(long t, long nanos) {
        serverDead = true;
        health = 0.0F;
        // The tracker's metadata with health 0 in the world tick of the killing hit, then the health sync.
        sink.serverSelfDeath(nanos);
        send(down, t, DOWN_DEATH, 0);
        postTransaction(t, nanos);
        deathHealthAt = t + 50;
    }

    private void postTransaction(long t, long nanos) {
        sink.serverTransaction(nanos, 0, txId, false);
        send(down, t, DOWN_TX, txId);
        txId = (short) (txId == -30_000 ? -1 : txId - 1);
    }

    /** One flying packet handled: {@code EntityPlayerMP.onUpdateEntity} runs the player's update once. */
    private void serverUpdate(long t, long nanos) {
        if (serverDead) {
            return;
        }
        if (eatLeft > 0 && --eatLeft == 0) {
            eatLeft = -1;
            food = Math.min(20, food + 4);
            sink.serverSetSlot(nanos, 0, 36 + eatSlot);
            sink.serverHealth(nanos, health, food);
        }
        if (food >= 18 && health < 20.0F && cfg.activity == Activity.REGEN) {
            if (++regenTimer >= 80) {
                regenTimer = 0;
                heal(nanos, t, 1.0F);
            }
        } else {
            regenTimer = 0;
        }
    }

    private void serverReads(Packet p, long t, long nanos) {
        switch (p.kind) {
            case UP_FLYING:
                boolean hasPos = (p.b & 1) != 0;
                boolean hasLook = (p.b & 2) != 0;
                if (hasLook) {
                    serverYaw = p.yaw;
                    serverPitch = p.pitch;
                }
                sink.clientFlying(nanos, hasPos, hasPos ? p.x : 0, hasPos ? 64.0D : 0, hasPos ? 0.5D : 0, hasLook,
                        hasLook ? p.yaw : 0F, hasLook ? p.pitch : 0F, true);
                serverUpdate(t, nanos);
                break;
            case UP_BARE:
                sink.clientFlying(nanos, false, 0, 0, 0, false, 0F, 0F, true);
                serverUpdate(t, nanos);
                break;
            case UP_LOOK:
                sink.clientFlying(nanos, false, 0, 0, 0, true, p.yaw, p.pitch, p.b != 0);
                serverUpdate(t, nanos);
                break;
            case UP_TELEPORT_ANSWER:
                sink.clientFlying(nanos, true, p.x, 64.0D, 0.5D, true, p.yaw, p.pitch, false);
                break;
            case UP_TX:
                sink.clientTransaction(nanos, 0, (short) p.a, cfg.module != Module.DISABLER_NOT_ACCEPTED);
                break;
            case UP_KEEPALIVE:
                sink.clientKeepAlive(nanos, p.a);
                break;
            case UP_HELD:
                serverSlot = (int) p.a;
                sink.clientHeldItemChange(nanos, serverSlot);
                break;
            case UP_USE:
                serverUse(p, t, nanos);
                break;
            case UP_DIG:
                sink.clientDigging(nanos, (int) p.a);
                if (p.a == ConnectionEvents.DIG_RELEASE_USE_ITEM) {
                    eatLeft = -1;
                } else if (p.a == ConnectionEvents.DIG_DROP_ITEM) {
                    sink.serverSetSlot(nanos, 0, 36 + serverSlot);
                }
                break;
            case UP_STATUS:
                sink.clientStatus(nanos, (int) p.a);
                if (p.a == ConnectionEvents.STATUS_PERFORM_RESPAWN && serverDead) {
                    serverDead = false;
                    health = 20.0F;
                    nextHitAt = t + 10_000;
                    if (opponentHere) {
                        // PlayerList.moveToWorld: untracked (S13) before the S07, tracked again a tick later.
                        opponentLeaves(t, nanos);
                        opponentAt = t + 50;
                    }
                    sink.serverRespawn(nanos);
                    sink.serverGameMode(nanos, ConnectionEvents.GAME_MODE_SURVIVAL);
                    send(down, t, DOWN_RESPAWN, 0);
                    sink.serverHealth(nanos, health, food);
                    send(down, t, DOWN_HEALTH, Float.floatToIntBits(health));
                    float spawnYaw = cfg.activity == Activity.SPARRING ? 0.0F : yaw;
                    sink.serverPlayerPosLook(nanos, 0.5D, 64.0D, 0.5D, spawnYaw, 8.0F, 0);
                    send(down, t, new Packet(DOWN_TELEPORT, 0, 0, 0, spawnYaw, 8.0F));
                }
                break;
            case UP_CLICK:
                sink.clientClickAction(nanos, (int) p.a);
                sink.clientClickedItem(nanos, p.c);
                sink.clientWindowClick(nanos, 0, p.b, 0, 1);
                break;
            case UP_CLOSE:
                sink.clientCloseWindow(nanos, (int) p.a);
                if (p.a == serverWindow) {
                    serverWindow = 0;
                }
                break;
            case UP_CHEST_OPEN:
                // C08 on the chest's side (Minecraft.rightClickMouse), the swing after it; the server opens at once.
                sink.clientRawFields(nanos, ConnectionEvents.RAW_PLACE, 2, 0, 64, 2, 8 << 16 | 8 << 8);
                sink.clientBlockPlace(nanos, 2);
                sink.placeTarget(nanos, 0, 64, 2, 8, 8, 0);
                sink.clientSwing(nanos);
                openWindow(t, nanos);
                break;
            case UP_ACTION:
                sink.clientRawFields(nanos, ConnectionEvents.RAW_ENTITY_ACTION, (int) p.a, SELF, 0, 0, 0);
                sink.clientEntityAction(nanos, (int) p.a);
                break;
            case UP_ABILITIES:
                sink.clientAbilities(nanos, (int) p.a);
                break;
            case UP_STEER_IDLE:
                sink.clientSteerVehicle(nanos, 0.0F, 0.0F, false, false);
                break;
            case UP_PLACE_RAW:
                // Item use (face 255) at the own block position, cursor 0: the client sends -1, -1, -1 there.
                sink.clientRawFields(nanos, ConnectionEvents.RAW_PLACE, ConnectionEvents.PLACE_FACE_USE_ITEM, 0, 64, 0, 0);
                sink.traceUsedItem(nanos, -1, 0);
                sink.traceItemUse(nanos, ConnectionEvents.USE_NONE);
                sink.clientBlockPlace(nanos, ConnectionEvents.PLACE_FACE_USE_ITEM);
                break;
            case UP_DIG_RAW:
                sink.clientRawFields(nanos, ConnectionEvents.RAW_DIG, ConnectionEvents.DIG_ABORT, 0, 63, 0, 1);
                sink.clientDigging(nanos, ConnectionEvents.DIG_ABORT);
                break;
            case UP_CHEST_CLICK:
                sink.clientClickAction(nanos, (int) p.a);
                sink.clientClickedItem(nanos, p.c);
                sink.clientWindowClick(nanos, serverWindow, p.b, 0, 1);
                break;
            case UP_SWING:
                sink.clientSwing(nanos);
                break;
            case UP_ATTACK:
                sink.clientAttack(nanos, (int) p.a);
                serverHit((int) p.a, t, nanos);
                break;
            case UP_SPECTATE:
                sink.clientRawFields(nanos, ConnectionEvents.RAW_SPECTATE, 0, 0, 0, 0, 0);
                break;
            case UP_SWORD_BLOCK:
                sink.traceUsedItem(nanos, 276, 0);
                sink.traceItemUse(nanos, ConnectionEvents.USE_BLOCK);
                sink.clientBlockPlace(nanos, ConnectionEvents.PLACE_FACE_USE_ITEM);
                break;
            case UP_INTERACT:
                sink.clientInteractEntity(nanos, (int) p.a, false, 0F, 0F, 0F);
                break;
            case UP_BLOCK_CLICK:
                // The top of the floor block two in front (C08 with its cursor).
                sink.clientRawFields(nanos, ConnectionEvents.RAW_PLACE, 1, 2, 63, 0, 8 << 16 | 16 << 8 | 8);
                sink.clientBlockPlace(nanos, 1);
                sink.placeTarget(nanos, 2, 63, 0, 8, 16, 8);
                break;
            case UP_BLOCK_DIG:
                sink.clientRawFields(nanos, ConnectionEvents.RAW_DIG, (int) p.a, 2, 63, 0, 1);
                sink.clientDigging(nanos, (int) p.a);
                if (cfg.module == Module.AUTOTOOL || cfg.module == Module.OLD_ANIMATIONS
                        || cfg.module == Module.BREAKER_AND_BLOCK) {
                    sink.digTarget(nanos, 2, 63, 0, 1, 257, 0); // stone, iron pickaxe
                }
                break;
            case UP_RAW_CLICK:
                sink.clientClickAction(nanos, (int) p.a);
                sink.clientClickedItem(nanos, 0);
                sink.clientWindowClick(nanos, 0, p.b, 0, p.c);
                break;
            case UP_NAN:
                sink.clientFlying(nanos, true, Double.NaN, Double.NaN, Double.NaN, false, 0F, 0F, true);
                break;
            case UP_STEER_MAX:
                sink.clientSteerVehicle(nanos, Float.MAX_VALUE, Float.MAX_VALUE, false, false);
                break;
            case UP_RIDING_JUMP:
                sink.clientRidingJump(nanos, (int) p.a);
                break;
            case UP_STEER:
                sink.clientSteerVehicle(nanos, 0.0F, cfg.module == Module.STEER_BOOST ? 2.0F : 0.98F, p.a != 0, false);
                break;
            default:
                break;
        }
    }

    private void openWindow(long t, long nanos) {
        if (serverWindow == 0) {
            serverWindow = windowCounter % 100 + 1;
            windowCounter = serverWindow;
            sink.serverOpenWindow(nanos, serverWindow);
            sink.serverWindowItems(nanos, serverWindow);
            send(down, t, DOWN_OPEN_WINDOW, serverWindow);
        }
    }

    private void serverUse(Packet p, long t, long nanos) {
        int item = (int) p.a;
        int kind = item == GOLDEN_APPLE || item == SOUP ? ConnectionEvents.USE_CONSUME
                : item == BOW ? ConnectionEvents.USE_BOW : item == SWORD ? ConnectionEvents.USE_BLOCK
                : ConnectionEvents.USE_NONE;
        sink.traceUsedItem(nanos, item, p.b);
        sink.traceItemUse(nanos, kind);
        sink.clientBlockPlace(nanos, ConnectionEvents.PLACE_FACE_USE_ITEM);
        if (serverDead) {
            return;
        }
        if (item == POTION) {
            heals.add(new long[]{t + 50L * (4 + hand.nextInt(5)), 8});
        } else if (item == SOUP) {
            // Kit servers: the soup heals at once and becomes a bowl.
            heal(nanos, t, 7.0F);
            sink.serverSetSlot(nanos, 0, 36 + serverSlot);
        } else if (item == COMPASS) {
            openWindow(t, nanos);
        } else if (item == GOLDEN_APPLE) {
            eatLeft = 32;
            eatSlot = serverSlot;
        } else if (item == ROD) {
            if (!hookOut) {
                hookOut = true;
                biteAt = t + 5_000 + hand.nextInt(15_000);
                biteUntil = -1;
                if (cfg.baits && t >= nextBaitAt) {
                    baitAt = t + 2_000 + hand.nextInt(3_000);
                }
            } else {
                hookOut = false;
                if (biteUntil >= 0 && t <= biteUntil) {
                    sink.serverSetSlot(nanos, 0, 9 + hand.nextInt(27));
                }
                biteAt = -1;
                biteUntil = -1;
                baitAt = -1;
            }
        }
    }

    // ---------------------------------------------------------------- links

    private void send(ArrayDeque<Packet> queue, long t, int kind, long a) {
        send(queue, t, new Packet(kind, a, 0, 0, 0F, 0F));
    }

    private void send(ArrayDeque<Packet> queue, long t, Packet p) {
        double oneWay = cfg.pingMs / 2.0D + (net.nextDouble() - 0.5D) * cfg.jitterMs;
        long at = (queue == up ? Math.max(t, blinkUntil) : t) + Math.max(1L, Math.round(oneWay));
        if (queue == up) {
            at = Math.max(at, upLast);
            upLast = at;
        } else {
            at = Math.max(at, downLast);
            downLast = at;
        }
        p.at = at;
        queue.add(p);
    }

    private void out(long t, int kind, long a, int b, int c) {
        send(up, t, new Packet(kind, a, b, c, 0F, 0F));
    }

    // ---------------------------------------------------------------- client

    private void frame(long t) {
        frameAt = t + 1000.0D / cfg.fps * (0.8D + 0.4D * hand.nextDouble());
        while (!received.isEmpty()) {
            Packet p = received.poll();
            switch (p.kind) {
                case DOWN_TX:
                    send(up, t, UP_TX, p.a);
                    break;
                case DOWN_HEALTH:
                    seeHealth(Float.intBitsToFloat((int) p.a));
                    break;
                case DOWN_DEATH:
                    seeHealth(0.0F);
                    break;
                case DOWN_BITE:
                    biteSeenTick = tick;
                    break;
                case DOWN_OPEN_WINDOW:
                    // NetHandlerPlayClient.handleOpenWindow: the GuiChest is on screen from this frame on.
                    shownWindow = (int) p.a;
                    windowSeenTick = tick;
                    break;
                case DOWN_BAIT:
                    // Only a module reads the hook's motion closely enough to see a one-tick dip.
                    if (cfg.module == Module.AUTOFISH) {
                        biteSeenTick = tick;
                    }
                    break;
                case DOWN_BALL_SPAWN:
                case DOWN_BALL_TELEPORT:
                case DOWN_BALL_MOVE:
                case DOWN_BALL_VELOCITY:
                case DOWN_BALL_DESTROY:
                    seeFireball(p);
                    break;
                case DOWN_OPPONENT_SPAWN:
                case DOWN_OPPONENT_GONE:
                    opponentSeen = p.kind == DOWN_OPPONENT_SPAWN;
                    opponentTick = tick;
                    reaction = opponentSeen ? ticks(300, 800) : ticks(150, 400);
                    break;
                case DOWN_RESPAWN:
                    awaitingRespawn = false;
                    awaitingTeleport = true;
                    dead = false;
                    knownHealth = 20.0F;
                    break;
                case DOWN_TELEPORT:
                    if (cfg.module == Module.NO_TELEPORT && tick > 0) {
                        break;
                    }
                    // NetHandlerPlayClient.handlePlayerPosLook takes the server's rotation and answers at once with it;
                    // the last reported rotation stays, so the next tick sends the new one again.
                    awaitingTeleport = false;
                    x = p.x;
                    if (cfg.module != Module.NO_ROTATE || tick == 0) {
                        yaw = p.yaw;
                        pitch = p.pitch;
                    }
                    send(up, t, new Packet(UP_TELEPORT_ANSWER, 0, 0, 0, yaw, pitch).at(x));
                    break;
                default:
                    break;
            }
        }
        double speed = timerUntilTick > tick ? cfg.useTimer : 1.0D;
        double tickMs = 50.0D / speed;
        long due = (long) ((t - tickBase) / tickMs);
        if (due > 10) {
            tickBase = t - 10 * tickMs;
            due = 10;
        }
        for (long k = 0; k < due; k++) {
            tickBase += tickMs;
            clientTick(t);
        }
    }

    private void seeHealth(float h) {
        if (h <= 0.0F) {
            if (!dead) {
                dead = true;
                deadFlying = 0;
                deadSinceTick = tick + 1;
            }
            knownHealth = 0.0F;
            return;
        }
        if (h < knownHealth) {
            hurtTick = tick;
            if (lowSeenTick < 0) {
                lowSeenTick = tick;
            }
        }
        knownHealth = h;
        if (h >= 20.0F) {
            lowSeenTick = -1;
        }
    }

    private void clientTick(long t) {
        tick++;
        post.clear();
        if (dead || awaitingRespawn || awaitingTeleport) {
            deathTick(t);
            return;
        }
        float sendYaw = yaw;
        float sendPitch;
        switch (cfg.activity) {
            case POTS:
                sendPitch = pots(t);
                break;
            case SOUP:
                soup(t);
                sendPitch = pitch;
                break;
            case REFILL:
                refill(t);
                if (cfg.module == Module.AURA_IN_INVENTORY && step > 0) {
                    blindAura(t);
                }
                sendPitch = pitch;
                break;
            case EAT:
                eat(t);
                sendPitch = pitch;
                break;
            case REGEN:
                regen(t);
                sendPitch = pitch;
                break;
            case BOW:
                sendYaw = bow(t);
                sendPitch = pitch;
                break;
            case FISH:
                fish(t);
                sendPitch = pitch;
                break;
            case HORSE:
                horse(t);
                return;
            case CHEST:
                chest(t);
                sendPitch = pitch;
                break;
            case INVENTORY_WALK:
                inventoryWalk(t);
                sendYaw = yaw;
                sendPitch = pitch;
                break;
            case SPRINT_LANE:
                sprintLane(t);
                sendYaw = yaw;
                sendPitch = pitch;
                break;
            case SPARRING:
                spar(t);
                sendYaw = yaw;
                sendPitch = pitch;
                break;
            case SORT_INVENTORY:
                sortInventory(t);
                sendPitch = pitch;
                break;
            case FIREBALLS:
            case SMALL_FIREBALLS:
                fireball(t);
                sendYaw = Float.isNaN(moduleYaw) ? yaw : moduleYaw;
                sendPitch = Float.isNaN(moduleYaw) ? pitch : modulePitch;
                break;
            case IDLE:
            case TELEPORTS:
                lookAround();
                sendPitch = pitch;
                disabler(t);
                toggled(t);
                if (cfg.module == Module.DERP && t % 60_000 >= 20_000 && t % 60_000 < 40_000) {
                    derpYaw += 30.0F;
                    sendYaw = derpYaw;
                    sendPitch = 180.0F;
                }
                break;
            default:
                sendPitch = pitch;
                break;
        }
        if (!(cfg.module == Module.POTION_SAVER && t % 30_000 >= 15_000
                || cfg.module == Module.FREECAM_CANCEL && t % 90_000 >= 45_000)) {
            flying(t, sendYaw, sendPitch);
        }
        for (Packet p : post) {
            send(up, t, p);
        }
        headYaw = sendYaw;
        for (Ball b : clientBalls) {
            fly(b);
        }
    }

    /**
     * {@code EntityPlayerSP.onUpdateWalkingPlayer} standing still: the position when it moved since it was last sent
     * (a teleport) or every 21st tick ({@code positionUpdateTicks >= 20}), the rotation when it changed since it was
     * last sent (a teleport's answer does not count as sent).
     */
    private void flying(long t, float sendYaw, float sendPitch) {
        boolean hasPos = (x - sentX) * (x - sentX) > 9.0E-4D || positionTicks >= 20;
        boolean hasLook = sendYaw != sentYaw || sendPitch != sentPitch;
        positionTicks++;
        if (hasPos) {
            positionTicks = 0;
            sentX = x;
        }
        if (hasLook) {
            sentYaw = sendYaw;
            sentPitch = sendPitch;
        }
        if (!hasPos && !hasLook && Protocols.skipsTicks(cfg.protocol, tickEnd())) {
            return;
        }
        send(up, t, new Packet(UP_FLYING, 0, (hasPos ? 1 : 0) | (hasLook ? 2 : 0), 0, sendYaw, sendPitch)
                .at(x));
    }

    /** {@code C09} only for another slot ({@code PlayerControllerMP.syncCurrentPlayItem}); a module sends it anyway. */
    private void hold(long t, int newSlot) {
        if (newSlot != slot || cfg.module != Module.NONE) {
            slot = newSlot;
            out(t, UP_HELD, newSlot, 0, 0);
        }
    }

    /** A hotbar slot from 1 to 7 other than the one held. */
    private int otherSlot() {
        int s = 1 + hand.nextInt(6);
        return s >= slot ? s + 1 : s;
    }

    private int ticks(int minMs, int maxMs) {
        return Math.max(1, (minMs + hand.nextInt(maxMs - minMs + 1)) / 50);
    }

    private boolean moduleReady(long t, long defaultDelayMs) {
        long delay = cfg.moduleDelayMs >= 0 ? cfg.moduleDelayMs : defaultDelayMs;
        return t - lastModuleMs >= delay;
    }

    // POTS: returns the pitch the tick's flying packet carries.
    private float pots(long t) {
        if (cfg.module == Module.AUTOPOT) {
            if (step == 1) {
                // After last tick's flying (the module's post event): throw and switch back.
                step = 0;
                return pitch;
            }
            if (knownHealth <= 15.0F && moduleReady(t, 500)) {
                lastModuleMs = t;
                hold(t, otherSlot());
                post.add(new Packet(UP_USE, POTION, HEAL_SPLASH, 0, 0F, 0F));
                post.add(new Packet(UP_HELD, SWORD_SLOT, 0, 0, 0F, 0F));
                slot = SWORD_SLOT;
                step = 1;
                return 90.0F;
            }
            return pitch;
        }
        if (cfg.module == Module.AUTOPOT_SPREAD) {
            switch (step) {
                case 1:
                    out(t, UP_USE, POTION, HEAL_SPLASH, 0);
                    step = 2;
                    return pitch;
                case 2:
                    hold(t, SWORD_SLOT);
                    pitch = 40.0F;
                    step = 3;
                    return pitch;
                case 3:
                    pitch = 8.0F;
                    step = 0;
                    return pitch;
                default:
                    if (knownHealth <= 14.0F && lowSeenTick >= 0 && moduleReady(t, 500)) {
                        lastModuleMs = t;
                        lowSeenTick = -1;
                        hold(t, otherSlot());
                        pitch = 85.0F;
                        step = 1;
                    }
                    return pitch;
            }
        }
        // By hand: notice the low health, switch, turn down over a few ticks, throw, turn back, switch back.
        switch (step) {
            case 0:
                if (lowSeenTick >= 0 && knownHealth <= goal && tick >= nextActionTick) {
                    if (stepTick == 0) {
                        stepTick = tick + ticks(250, 650);
                    }
                    if (tick >= stepTick) {
                        hold(t, otherSlot());
                        targetPitch = 80.0F + hand.nextFloat() * 10.0F;
                        step = 1;
                        stepTick = tick;
                    }
                } else if (goal == 0) {
                    goal = 9 + hand.nextInt(5);
                }
                break;
            case 1:
                if (pitch >= 70.0F && tick > stepTick + 1) {
                    out(t, UP_USE, POTION, HEAL_SPLASH, 0);
                    step = 2;
                    stepTick = tick + 1 + hand.nextInt(3);
                    targetPitch = 4.0F + hand.nextFloat() * 12.0F;
                    count = 2 + hand.nextInt(5);
                }
                break;
            case 2:
                if (tick >= stepTick && --count <= 0) {
                    hold(t, SWORD_SLOT);
                    step = 3;
                }
                break;
            default:
                if (Math.abs(pitch - targetPitch) < 1.0F) {
                    step = 0;
                    stepTick = 0;
                    goal = 9 + hand.nextInt(5);
                    nextActionTick = tick + ticks(300, 900);
                }
                break;
        }
        if (step == 1 || step == 3 || step == 2 && tick >= stepTick) {
            pitch += (targetPitch - pitch) * (0.45F + 0.3F * hand.nextFloat());
        }
        return pitch;
    }

    private void soup(long t) {
        if (cfg.module == Module.AUTOSOUP) {
            if (knownHealth <= 15.0F && moduleReady(t, 150)) {
                lastModuleMs = t;
                hold(t, otherSlot());
                out(t, UP_USE, SOUP, 0, 0);
                out(t, UP_DIG, ConnectionEvents.DIG_DROP_ITEM, 0, 0);
                hold(t, SWORD_SLOT);
            }
            return;
        }
        switch (step) {
            case 0:
                if (lowSeenTick >= 0 && knownHealth <= 13.0F && tick >= nextActionTick) {
                    if (stepTick == 0) {
                        stepTick = tick + ticks(250, 600);
                    }
                    if (tick >= stepTick) {
                        hold(t, otherSlot());
                        step = 1;
                        stepTick = tick + ticks(50, 150);
                    }
                }
                break;
            case 1:
                if (tick >= stepTick) {
                    out(t, UP_USE, SOUP, 0, 0);
                    step = 2;
                    stepTick = tick + ticks(50, 200);
                }
                break;
            case 2:
                if (tick >= stepTick) {
                    out(t, UP_DIG, ConnectionEvents.DIG_DROP_ITEM, 0, 0);
                    step = 3;
                    stepTick = tick + ticks(50, 150);
                }
                break;
            default:
                if (tick >= stepTick) {
                    if (knownHealth <= 13.0F) {
                        hold(t, otherSlot());
                        step = 1;
                        stepTick = tick + ticks(50, 150);
                    } else {
                        hold(t, SWORD_SLOT);
                        step = 0;
                        stepTick = 0;
                        lowSeenTick = -1;
                        nextActionTick = tick + ticks(200, 600);
                    }
                }
                break;
        }
    }

    private void click(long t) {
        out(t, UP_CLICK, cfg.module == Module.REFILL_FIXED_ACTION ? 1 : clickAction++, 9 + hand.nextInt(27), POTION);
        if (cfg.module == Module.CLEANER_MIXED_CLICKS) {
            out(t, UP_RAW_CLICK, clickAction++, 9 + hand.nextInt(27), 0);
        }
    }

    private void refill(long t) {
        boolean module = cfg.module == Module.REFILL_NO_OPEN || cfg.module == Module.REFILL_SIMULATED;
        // The module refills every 6-12 s; the player still opens the inventory by hand now and then (every 4th).
        boolean byHand = !module || count % 4 == 0;
        if (step == 0) {
            if (tick < nextActionTick) {
                return;
            }
            if (byHand) {
                out(t, UP_STATUS, ConnectionEvents.STATUS_OPEN_INVENTORY, 0, 0);
                step = 1;
                stepTick = tick + ticks(250, 500);
                goal = 4 + hand.nextInt(4);
            } else {
                step = 10;
                goal = 4 + hand.nextInt(4);
                lastModuleMs = -1_000_000;
            }
            return;
        }
        if (step == 1) {
            if (tick >= stepTick) {
                click(t);
                if (--goal <= 0) {
                    step = 2;
                    stepTick = tick + ticks(150, 400);
                } else {
                    stepTick = tick + ticks(100, 250);
                }
            }
            return;
        }
        if (step == 2) {
            if (tick >= stepTick) {
                out(t, UP_CLOSE, 0, 0, 0);
                step = 0;
                count++;
                nextActionTick = tick + ticks(6_000, 12_000);
            }
            return;
        }
        // The module.
        if (moduleReady(t, cfg.module == Module.REFILL_SIMULATED ? 150 : 100)) {
            lastModuleMs = t;
            if (cfg.module == Module.REFILL_SIMULATED) {
                out(t, UP_STATUS, ConnectionEvents.STATUS_OPEN_INVENTORY, 0, 0);
                click(t);
                out(t, UP_CLOSE, 0, 0, 0);
            } else {
                click(t);
            }
            if (--goal <= 0) {
                step = 0;
                count++;
                nextActionTick = tick + ticks(6_000, 12_000);
            }
        }
    }

    /** {@code EntityLivingBase.moveEntityWithHeading} on stone: {@code 0.6F * 0.91F}. */
    private static final float GROUND_FRICTION = 0.6F * 0.91F;
    /** {@code moveFlying}'s factor walking on stone: {@code 0.1F * (0.16277136F / (f * f * f))}. */
    private static final float WALK_FACTOR = 0.1F * (0.16277136F / (GROUND_FRICTION * GROUND_FRICTION * GROUND_FRICTION));

    /**
     * INVENTORY_WALK: walks (no sprint) along x, the 1.8.9 ground movement on a flat stone floor: the input (0.98 with W)
     * times the walk factor added, moved, then the friction; motion under 0.005 is zeroed. Opening the inventory
     * ({@code C16}, in the key loop before the player's tick) releases every key, so that tick already coasts.
     */
    private void inventoryWalk(long t) {
        boolean module = cfg.module == Module.INVMOVE || cfg.module == Module.INVMOVE_ROTATE;
        if ((cfg.module == Module.INVMANAGER_SILENT || cfg.module == Module.INVMANAGER_NO_OPEN) && step == 0
                && tick >= moduleTick && tick < nextActionTick) {
            // The module's whole visit to the inventory in this tick's pre-motion event; the keys stay down.
            if (cfg.module == Module.INVMANAGER_SILENT) {
                out(t, UP_STATUS, ConnectionEvents.STATUS_OPEN_INVENTORY, 0, 0);
            }
            for (int i = 1 + hand.nextInt(3); i > 0; i--) {
                click(t);
            }
            if (cfg.module == Module.INVMANAGER_SILENT) {
                out(t, UP_CLOSE, 0, 0, 0);
            }
            moduleTick = tick + ticks(1_500, 3_000);
        }
        if (step == 0) {
            // Walking; at the lane's end the player turns round.
            if ((laneDir > 0 && x > 30.0D) || (laneDir < 0 && x < 1.0D)) {
                laneDir = -laneDir;
                yaw = laneDir > 0 ? -90.0F : 90.0F;
            }
            if (tick >= nextActionTick) {
                out(t, UP_STATUS, ConnectionEvents.STATUS_OPEN_INVENTORY, 0, 0);
                inventoryOpen = true;
                step = 1;
                goal = 1 + hand.nextInt(3);
                stepTick = tick + ticks(300, 700);
            }
        } else if (step == 1) {
            if (tick >= stepTick) {
                click(t);
                if (--goal <= 0) {
                    step = 2;
                    stepTick = tick + ticks(400, 1_800);
                } else {
                    stepTick = tick + ticks(150, 400);
                }
            }
        } else if (step == 2 && tick >= stepTick) {
            out(t, UP_CLOSE, 0, 0, 0);
            inventoryOpen = false;
            step = 3;
            stepTick = tick + ticks(100, 300);
        } else if (step == 3 && tick >= stepTick) {
            step = 0;
            nextActionTick = tick + ticks(1_000, 3_000);
        }
        if (inventoryOpen && cfg.module == Module.INVMOVE_ROTATE) {
            // Arrow keys: a few degrees a tick to one side and back.
            if (turnLeft == 0.0F) {
                turnLeft = (hand.nextBoolean() ? 1.0F : -1.0F) * (10.0F + hand.nextInt(20));
            }
            float turn = Math.signum(turnLeft) * Math.min(Math.abs(turnLeft), 3.0F);
            yaw += turn;
            turnLeft -= turn;
            if (Math.abs(turnLeft) < 1.0E-3F) {
                turnLeft = 0.0F;
            }
        } else if (!inventoryOpen) {
            yaw = laneDir > 0 ? -90.0F : 90.0F;
            turnLeft = 0.0F;
        }
        boolean keys = step == 0 || (inventoryOpen && module);
        float forward = keys ? 0.98F : 0.0F;
        motionX += (double) (forward * WALK_FACTOR) * laneDir;
        x += motionX;
        motionX *= GROUND_FRICTION;
        if (Math.abs(motionX) < 0.005D) {
            motionX = 0.0D;
        }
    }

    /**
     * SPRINT_LANE: {@code EntityPlayerSP.onLivingUpdate} with W and the sprint key held: a screen takes the keys, an item
     * in use scales the input by 0.2, and below 0.8 the sprint stops in that very tick ({@code C0B} before its flying
     * packet). InventoryMove keeps the keys, and with them the sprint.
     */
    private void sprintLane(long t) {
        if (step == 0) {
            if ((laneDir > 0 && x > 30.0D) || (laneDir < 0 && x < 1.0D)) {
                laneDir = -laneDir;
            }
            if (tick >= nextActionTick) {
                int choice = hand.nextInt(3);
                if (choice == 0) {
                    out(t, UP_USE, SWORD, 0, 0);
                    usingItem = true;
                    step = 4;
                    stepTick = tick + ticks(200, 1_500);
                } else if (choice == 1) {
                    out(t, UP_STATUS, ConnectionEvents.STATUS_OPEN_INVENTORY, 0, 0);
                    inventoryOpen = true;
                    step = 1;
                    goal = hand.nextInt(4);
                    stepTick = tick + ticks(300, 700);
                } else {
                    hold(t, 8);
                    step = 5;
                    stepTick = tick + ticks(150, 400);
                }
            }
        } else if (tick >= stepTick) {
            if (step == 1) {
                if (goal-- > 0) {
                    click(t);
                    stepTick = tick + ticks(150, 400);
                } else {
                    out(t, UP_CLOSE, 0, 0, 0);
                    inventoryOpen = false;
                    step = 3;
                    stepTick = tick + ticks(100, 300);
                }
            } else if (step == 4) {
                out(t, UP_DIG, ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0);
                usingItem = false;
                step = 0;
                nextActionTick = tick + ticks(1_000, 3_000);
            } else if (step == 5) {
                out(t, UP_USE, COMPASS, 0, 0);
                shownWindow = 0;
                step = 6;
            } else if (step == 6) {
                // The menu comes a round trip after the click; the player runs on until then.
                if (shownWindow != 0) {
                    inventoryOpen = true;
                    chestAction = 1;
                    goal = 1 + hand.nextInt(2);
                    step = 7;
                    stepTick = tick + ticks(300, 900);
                }
            } else if (step == 7) {
                if (goal-- > 0) {
                    out(t, UP_CHEST_CLICK, chestAction++, hand.nextInt(27), COMPASS);
                    stepTick = tick + ticks(200, 600);
                } else {
                    out(t, UP_CLOSE, shownWindow, 0, 0);
                    inventoryOpen = false;
                    step = 3;
                    stepTick = tick + ticks(100, 300);
                }
            } else {
                if (slot != SWORD_SLOT) {
                    hold(t, SWORD_SLOT);
                }
                step = 0;
                nextActionTick = tick + ticks(1_000, 3_000);
            }
        }
        yaw = laneDir > 0 ? -90.0F : 90.0F;
        // The keys are down unless a screen took them; the hand presses them again a moment after it closed.
        boolean keys = !inventoryOpen && step != 3 || inventoryOpen && cfg.module == Module.INVMOVE;
        float input = !keys ? 0.0F : usingItem ? 0.2F : 1.0F;
        sprinting = input >= 0.8F;
        motionX += (double) (input * 0.98F * moveSpeed * (0.16277136F
                / (GROUND_FRICTION * GROUND_FRICTION * GROUND_FRICTION))) * laneDir;
        x += motionX;
        motionX *= GROUND_FRICTION;
        if (Math.abs(motionX) < 0.005D) {
            motionX = 0.0D;
        }
        // EntityPlayer.onLivingUpdate sets the speed for the next tick, after this one's move.
        moveSpeed = sprinting ? 0.13F : 0.1F;
        if (sprinting != sentSprinting) {
            sentSprinting = sprinting;
            out(t, UP_ACTION, sprinting ? ConnectionEvents.ACTION_START_SPRINTING
                    : ConnectionEvents.ACTION_STOP_SPRINTING, 0, 0);
        }
    }

    // ------------------------------------------------------------- fireballs

    private boolean fireballs() {
        return cfg.activity == Activity.FIREBALLS || cfg.activity == Activity.SMALL_FIREBALLS;
    }

    private static final double EYE_Y = 64.0D + (double) 1.62F;
    /** {@code EntityFireball.getCollisionBorderSize}. */
    private static final double BALL_BORDER = 1.0D;

    private boolean newer() {
        return Protocols.newerThan18(cfg.protocol);
    }

    private boolean tickEnd() {
        return cfg.tickEnd && Protocols.sendsTickEnd(cfg.protocol);
    }

    /**
     * The client's tick of a fireball in its release: {@code EntityFireball.onUpdate}, 1.21-1.21.1 speeding up along the
     * motion after the move, 1.21.2+ before it, stopped by the first block or player in its way
     * ({@code AbstractHurtingProjectile.tick}).
     */
    private void fly(Ball b) {
        int flight = Protocols.fireballFlight(cfg.protocol);
        if (flight == Protocols.FIREBALL_ACCELERATED) {
            b.tick();
            return;
        }
        b.age++;
        if (flight == Protocols.FIREBALL_MOVED_THEN_FASTER) {
            b.x += b.mx;
            b.y += b.my;
            b.z += b.mz;
            b.faster(1.0E-4D);
            return;
        }
        b.faster((double) 1.0E-5F);
        double part = 1.0D;
        double step = b.mx * b.dirX + b.my * b.dirY + b.mz * b.dirZ;
        if (!b.hit && b.flown() + step > b.wall) {
            part = Math.max(0.0D, (b.wall - b.flown()) / step);
        }
        // ProjectileUtil.computeMargin: the player's box grows from the 3rd tick on, up to 0.3.
        double margin = Math.max(0.0D, Math.min(0.3D, (b.age - 2) / 20.0D));
        double speed = Math.sqrt(b.mx * b.mx + b.my * b.my + b.mz * b.mz);
        Aabb body = pickBox.set(0.2D - margin, 64.0D - margin, 0.2D - margin, 0.8D + margin, 65.8D + margin,
                0.8D + margin);
        double entry = speed == 0.0D || Intersections.pointDistance(b.x, b.y, b.z, body) == 0.0D ? Intersections.MISS
                : Intersections.rayEntryDistance(b.x, b.y, b.z, b.mx / speed, b.my / speed, b.mz / speed, body);
        if (entry != Intersections.MISS && entry <= speed * part) {
            part = entry / speed;
        }
        b.x += b.mx * part;
        b.y += b.my * part;
        b.z += b.mz * part;
    }

    /** Along the look the release's mouse-over aims with. */
    private Vec3 pickLook() {
        return newer() ? LookVector.variant(Protocols.lookFormula(cfg.protocol), 0,
                Protocols.picksWithHeadYaw(cfg.protocol) ? headYaw : yaw, pitch, look)
                : LookVector.vanilla(headYaw, pitch, look);
    }

    private double ballSize() {
        return cfg.activity == Activity.FIREBALLS ? 1.0D : (double) 0.3125F;
    }

    private static int fixed(double v) {
        return (int) Math.floor(v * 32.0D);
    }

    /** {@code EntityFireball.onUpdate}, then {@code EntityTrackerEntry} (every 10th tick) for each fireball. */
    private void serverFireballs(long t, long nanos) {
        for (int i = serverBalls.size() - 1; i >= 0; i--) {
            Ball b = serverBalls.get(i);
            b.tick();
            double dx = b.x - 0.5D;
            double dy = b.y - 65.0D;
            double dz = b.z - 0.5D;
            if (dx * dx + dy * dy + dz * dz < 0.8D || b.age > 60 || b.y < 63.5D || b.flown() > b.wall) {
                serverBalls.remove(i);
                sink.serverDestroyEntities(nanos, new int[]{b.id});
                ball(DOWN_BALL_DESTROY, b.id, t, 0, 0, 0);
                postTransaction(t, nanos);
                continue;
            }
            if (b.age % 10 == 0) {
                int nx = fixed(b.x);
                int ny = fixed(b.y);
                int nz = fixed(b.z);
                int mx = nx - b.fx;
                int my = ny - b.fy;
                int mz = nz - b.fz;
                if (Math.max(Math.abs(mx), Math.max(Math.abs(my), Math.abs(mz))) >= 128) {
                    sink.serverEntityTeleport(nanos, b.id, nx, ny, nz, false);
                    ball(DOWN_BALL_TELEPORT, b.id, t, nx, ny, nz);
                } else {
                    sink.serverEntityRelativeMove(nanos, b.id, mx, my, mz, false);
                    ball(DOWN_BALL_MOVE, b.id, t, mx, my, mz);
                }
                b.fx = nx;
                b.fy = ny;
                b.fz = nz;
                postTransaction(t, nanos);
            }
        }
        if (t < nextBallAt) {
            return;
        }
        nextBallAt = t + 3_000 + hand.nextInt(3_000);
        // From 16-28 blocks away, up to 60 degrees beside the camera, aimed at the player's head or a little off.
        double bearing = Math.toRadians(yaw + (hand.nextDouble() - 0.5D) * 120.0D);
        double distance = 16.0D + hand.nextDouble() * 12.0D;
        Ball b = new Ball();
        b.id = nextBall++;
        b.x = 0.5D - Math.sin(bearing) * distance;
        b.y = 65.0D + hand.nextDouble() * 6.0D;
        b.z = 0.5D + Math.cos(bearing) * distance;
        double dx = 0.5D + (hand.nextDouble() - 0.5D) - b.x;
        double dy = EYE_Y - ballSize() / 2.0D + (hand.nextDouble() - 0.5D) - b.y;
        double dz = 0.5D + (hand.nextDouble() - 0.5D) - b.z;
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        b.ax = dx / length * 0.1D;
        b.ay = dy / length * 0.1D;
        b.az = dz / length * 0.1D;
        if (newer() && hand.nextInt(4) == 0) {
            // A block in its way, 1-3 blocks in front of the player: the server's fireball ends there.
            b.aim(dx, dy, dz, length - 1.0D - hand.nextDouble() * 2.0D);
        }
        b.fx = fixed(b.x);
        b.fy = fixed(b.y);
        b.fz = fixed(b.z);
        serverBalls.add(b);
        int[] speed = {(int) (b.ax * 8000.0D), (int) (b.ay * 8000.0D), (int) (b.az * 8000.0D)};
        sink.serverSpawnObject(nanos, b.id, cfg.activity == Activity.FIREBALLS ? 63 : 64, b.fx, b.fy, b.fz, speed[0],
                speed[1], speed[2]);
        Packet spawn = new Packet(DOWN_BALL_SPAWN, b.id, 0, 0, 0F, 0F);
        spawn.ball = new int[]{b.fx, b.fy, b.fz, speed[0], speed[1], speed[2]};
        spawn.x = b.wall;
        send(down, t, spawn);
        if (hand.nextInt(3) == 0) {
            // A plugin's: thrown with a speed of its own (S12 in the same tick).
            double v = 0.3D + hand.nextDouble() * 0.7D;
            serverVelocity(b, b.ax * 10.0D * v, b.ay * 10.0D * v, b.az * 10.0D * v, t, nanos);
        }
        postTransaction(t, nanos);
    }

    private void serverVelocity(Ball b, double vx, double vy, double vz, long t, long nanos) {
        b.mx = vx;
        b.my = vy;
        b.mz = vz;
        int x8 = (int) (vx * 8000.0D);
        int y8 = (int) (vy * 8000.0D);
        int z8 = (int) (vz * 8000.0D);
        sink.serverEntityVelocity(nanos, b.id, x8, y8, z8);
        ball(DOWN_BALL_VELOCITY, b.id, t, x8, y8, z8);
    }

    private void ball(int kind, int id, long t, int a, int b, int c) {
        Packet p = new Packet(kind, id, 0, 0, 0F, 0F);
        p.ball = new int[]{a, b, c};
        send(down, t, p);
    }

    /** {@code PlayerConnection.a(PacketPlayInUseEntity)}: within 6 blocks the fireball flies off along the look. */
    private void serverHit(int id, long t, long nanos) {
        for (Ball b : serverBalls) {
            double dx = b.x - 0.5D;
            double dy = b.y - 64.0D;
            double dz = b.z - 0.5D;
            if (b.id == id && cfg.activity == Activity.FIREBALLS && dx * dx + dy * dy + dz * dz < 36.0D) {
                b.deflect(LookVector.vanilla(serverYaw, serverPitch, look));
                b.wall = Double.POSITIVE_INFINITY;
                serverVelocity(b, b.mx, b.my, b.mz, t, nanos);
                postTransaction(t, nanos);
                return;
            }
        }
    }

    /** {@code NetHandlerPlayClient} for the fireball packets. */
    private void seeFireball(Packet p) {
        int[] v = p.ball;
        if (p.kind == DOWN_BALL_SPAWN) {
            Ball b = new Ball();
            b.id = (int) p.a;
            b.fx = v[0];
            b.fy = v[1];
            b.fz = v[2];
            b.x = v[0] / 32.0D;
            b.y = v[1] / 32.0D;
            b.z = v[2] / 32.0D;
            double ax = v[3] / 8000.0D;
            double ay = v[4] / 8000.0D;
            double az = v[5] / 8000.0D;
            double length = (double) (float) Math.sqrt(ax * ax + ay * ay + az * az);
            b.ax = ax / length * 0.1D;
            b.ay = ay / length * 0.1D;
            b.az = az / length * 0.1D;
            if (Protocols.fireballFlight(cfg.protocol) != Protocols.FIREBALL_ACCELERATED) {
                motion(b, v[3], v[4], v[5]);
            }
            b.aim(ax, ay, az, p.x);
            b.noticedTick = tick + ticks(250, 700);
            // Timed by eye: often a little too early (a miss blocks the next click for 10 ticks) or too late.
            b.clickAt = 2.2D + hand.nextDouble() * 1.6D;
            clientBalls.add(b);
            return;
        }
        for (int i = 0; i < clientBalls.size(); i++) {
            Ball b = clientBalls.get(i);
            if (b.id != p.a) {
                continue;
            }
            if (p.kind == DOWN_BALL_DESTROY) {
                clientBalls.remove(i);
                return;
            }
            if (p.kind == DOWN_BALL_VELOCITY) {
                motion(b, v[0], v[1], v[2]);
                return;
            }
            boolean teleport = p.kind == DOWN_BALL_TELEPORT;
            b.fx = teleport ? v[0] : b.fx + v[0];
            b.fy = teleport ? v[1] : b.fy + v[1];
            b.fz = teleport ? v[2] : b.fz + v[2];
            double nx = b.fx / 32.0D;
            double ny = b.fy / 32.0D;
            double nz = b.fz / 32.0D;
            if (!teleport || !Protocols.nearTeleportStays(cfg.protocol) || Math.abs(b.x - nx) >= 0.03125D || Math.abs(b.y - ny) >= 0.015625D
                    || Math.abs(b.z - nz) >= 0.03125D) {
                b.x = nx;
                b.y = ny;
                b.z = nz;
            }
            if (!newer() && hand.nextInt(5) == 0) {
                // Beside a block: Entity.setPositionAndRotation2 lifts it onto the block (the server's flies on).
                b.y += hand.nextDouble() * 2.0D;
            }
            return;
        }
    }

    /** A packet's speed as the client reads it: 1.21.9+ in 15 bits per axis. */
    private void motion(Ball b, int x8, int y8, int z8) {
        b.mx = x8 / 8000.0D;
        b.my = y8 / 8000.0D;
        b.mz = z8 / 8000.0D;
        if (Protocols.lowPrecisionVelocity(cfg.protocol)) {
            double scale = LowPrecisionVelocity.scale(b.mx, b.my, b.mz);
            b.mx = LowPrecisionVelocity.component(b.mx, scale);
            b.my = LowPrecisionVelocity.component(b.my, scale);
            b.mz = LowPrecisionVelocity.component(b.mz, scale);
        }
    }

    /** Swing and attack in the release's order (1.9+ attacks first). */
    private void hit(long t, Ball target) {
        if (!newer()) {
            out(t, UP_SWING, 0, 0, 0);
        }
        out(t, UP_ATTACK, target.id, 0, 0);
        if (newer()) {
            out(t, UP_SWING, 0, 0, 0);
        }
        target.hit = true;
    }

    /** The box the crosshair picks: the fireball's, grown by its border, {@code ahead} ticks of motion further on. */
    private Aabb pickBox(Ball b, double ahead) {
        double half = ballSize() / 2.0D + BALL_BORDER;
        double bx = b.x + b.mx * ahead;
        double by = b.y + b.my * ahead;
        double bz = b.z + b.mz * ahead;
        return pickBox.set(bx - half, by - BALL_BORDER, bz - half, bx + half, by + ballSize() + BALL_BORDER,
                bz + half);
    }

    /** One tick with fireballs coming: by hand, or AntiFireball does it. */
    private void fireball(long t) {
        boolean module = cfg.module == Module.ANTIFIREBALL || cfg.module == Module.ANTIFIREBALL_NO_ROTATE;
        if (leftClickCounter > 0) {
            leftClickCounter--;
        }
        Ball target = null;
        double nearest = Double.POSITIVE_INFINITY;
        for (Ball b : clientBalls) {
            double d = Intersections.pointDistance(0.5D, EYE_Y, 0.5D, pickBox(b, 0.0D));
            if (!b.hit && d < nearest) {
                nearest = d;
                target = b;
            }
        }
        if (module) {
            antiFireball(t, target, nearest);
            lookAround();
            return;
        }
        if (target == null || tick < target.noticedTick) {
            lookAround();
            return;
        }
        // Turns to it: most of the way each tick, never quite on the centre.
        double dx = target.x - 0.5D + hand.nextGaussian() * 0.15D;
        double dy = target.y + ballSize() / 2.0D - EYE_Y + hand.nextGaussian() * 0.15D;
        double dz = target.z - 0.5D + hand.nextGaussian() * 0.15D;
        float toYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float toPitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        float turn = (toYaw - yaw) % 360.0F;
        turn = turn > 180.0F ? turn - 360.0F : turn < -180.0F ? turn + 360.0F : turn;
        float share = 0.35F + hand.nextFloat() * 0.3F;
        // Clicks before the turn of this tick's frames counts for the yaw: the mouse-over uses the last tick's.
        pitch = Math.max(-90.0F, Math.min(90.0F, pitch + (toPitch - pitch) * share));
        if (!Protocols.picksWithHeadYaw(cfg.protocol)) {
            // 1.11+: the mouse-over aims with the current yaw too.
            yaw += turn * share;
            turn = 0.0F;
        }
        if (nearest <= target.clickAt && leftClickCounter == 0 && tick >= nextClickTick) {
            nextClickTick = tick + ticks(90, 170);
            pickLook();
            if (cfg.activity == Activity.FIREBALLS && look.length() * Intersections.rayEntryDistance(0.5D, EYE_Y, 0.5D,
                    look.x, look.y, look.z, pickBox(target, 0.0D)) <= 3.0D) {
                hit(t, target);
                target.deflect(look);
            } else {
                out(t, UP_SWING, 0, 0, 0);
                // Minecraft.clickMouse: a click on nothing blocks the next ones for 10 ticks.
                leftClickCounter = 10;
            }
        }
        yaw += turn * share;
    }

    /** AntiFireball: hits with the rotation of the last tick once it faces the box in range, then turns further. */
    private void antiFireball(long t, Ball target, double distance) {
        boolean rotates = cfg.module == Module.ANTIFIREBALL;
        float lastYaw = moduleYaw;
        float lastPitch = modulePitch;
        moduleYaw = Float.NaN;
        if (target == null || target.age <= 10) {
            return;
        }
        double next = Intersections.pointDistance(0.5D, EYE_Y, 0.5D, pickBox(target, 1.0D));
        if (next >= distance && next > 0.0D || next > cfg.moduleRange) {
            return;
        }
        Aabb box = pickBox(target, 0.0D);
        boolean faced = rotates ? !Float.isNaN(lastYaw) && Intersections.rayEntryDistance(0.5D, EYE_Y, 0.5D,
                LookVector.vanilla(lastYaw, lastPitch, look).x, look.y, look.z, box) <= cfg.moduleRange
                : distance <= cfg.moduleRange;
        if (faced) {
            hit(t, target);
            target.deflect(LookVector.vanilla(headYaw, pitch, look));
        }
        if (rotates) {
            double dx = Math.max(box.minX, Math.min(box.maxX, 0.5D)) - 0.5D;
            double dy = Math.max(box.minY, Math.min(box.maxY, EYE_Y)) - EYE_Y;
            double dz = Math.max(box.minZ, Math.min(box.maxZ, 0.5D)) - 0.5D;
            if (dx == 0.0D && dz == 0.0D) {
                dx = target.x - 0.5D;
                dz = target.z - 0.5D;
            }
            moduleYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            modulePitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        }
    }

    /** Eight ticks of digging in every 20, during a sword block held from before. */
    private void breakerAndBlock(long t) {
        int at = (int) (tick % 20);
        if (at == 0) {
            out(t, UP_SWORD_BLOCK, 0, 0, 0);
        }
        breaks(t, at, false);
        if (at == 14) {
            out(t, UP_DIG, ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0);
        }
    }

    /** The same block, with two others placed in the middle of it, or a sword block that makes it wait. */
    private void rightClickWhileBreaking(long t) {
        int at = (int) (tick % 20);
        boolean blocks = tick % 40 < 20;
        if (blocks && at == 10) {
            out(t, UP_DIG, ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0);
        }
        breaks(t, at, blocks && at > 7 && at < 10);
        if (blocks && at == 7) {
            out(t, UP_SWORD_BLOCK, 0, 0, 0);
        } else if (!blocks && (at == 7 || at == 11)) {
            out(t, UP_BLOCK_CLICK, 0, 0, 0);
            out(t, UP_SWING, 0, 0, 0);
        }
    }

    private void breaks(long t, int at, boolean waits) {
        if (at >= 4 && at <= 12 && !waits) {
            out(t, UP_SWING, 0, 0, 0);
        }
        if (at == 4 || at == 12) {
            out(t, UP_BLOCK_DIG, at == 4 ? ConnectionEvents.DIG_START : ConnectionEvents.DIG_FINISH, 0, 0);
        }
    }

    /** The Disabler modes: their packets at the start of every tick (the module's pre-motion event). */
    private void disabler(long t) {
        switch (cfg.module) {
            case DISABLER_SPRINT:
                out(t, UP_ACTION, ConnectionEvents.ACTION_START_SPRINTING, 0, 0);
                break;
            case DISABLER_SPRINT_TOGGLE:
                out(t, UP_ACTION, ConnectionEvents.ACTION_STOP_SPRINTING, 0, 0);
                out(t, UP_ACTION, ConnectionEvents.ACTION_START_SPRINTING, 0, 0);
                break;
            case DISABLER_SNEAK:
                out(t, UP_ACTION, ConnectionEvents.ACTION_START_SNEAKING, 0, 0);
                out(t, UP_ACTION, ConnectionEvents.ACTION_STOP_SNEAKING, 0, 0);
                break;
            case DISABLER_ABILITIES:
                out(t, UP_ABILITIES, 2, 0, 0);
                break;
            case DISABLER_VEHICLE:
                out(t, UP_STEER_IDLE, 0, 0, 0);
                break;
            case DISABLER_PLACE:
                out(t, UP_PLACE_RAW, 0, 0, 0);
                break;
            case DISABLER_DIG:
                out(t, UP_DIG_RAW, 0, 0, 0);
                break;
            case DISABLER_SPECTATE:
                out(t, UP_SPECTATE, 0, 0, 0);
                break;
            case DISABLER_KEEPALIVE_FAKE:
                if (tick % 20 == 0) {
                    out(t, UP_KEEPALIVE, 1_000_000_000L + tick, 0, 0);
                }
                break;
            case AURA_THREE_TARGETS:
                long every = cfg.moduleDelayMs < 0 ? 2 : cfg.moduleDelayMs / 50;
                if (tick % every == 0) {
                    out(t, UP_SWING, 0, 0, 0);
                    out(t, UP_ATTACK, VICTIM + tick / every % 3, 0, 0);
                }
                break;
            case AUTOTOOL:
                if (tick % 40 == 0) {
                    hold(t, 1);
                    out(t, UP_SWING, 0, 0, 0);
                    out(t, UP_BLOCK_DIG, ConnectionEvents.DIG_START, 0, 0);
                } else if (tick % 40 <= 8 && tick > 40) {
                    out(t, UP_SWING, 0, 0, 0);
                    if (tick % 40 == 8) {
                        out(t, UP_BLOCK_DIG, ConnectionEvents.DIG_FINISH, 0, 0);
                    }
                } else if (tick % 40 == 10) {
                    hold(t, 0);
                }
                break;
            case AUTOWEAPON:
                if (tick % 10 == 0) {
                    hold(t, (int) (tick / 10 % 2));
                    out(t, UP_SWING, 0, 0, 0);
                    out(t, UP_ATTACK, VICTIM, 0, 0);
                }
                break;
            case DIG_NO_SWING:
                if (tick % 4 == 0) {
                    out(t, UP_BLOCK_DIG, ConnectionEvents.DIG_START, 0, 0);
                    out(t, UP_BLOCK_DIG, ConnectionEvents.DIG_FINISH, 0, 0);
                }
                break;
            case OLD_ANIMATIONS:
                rightClickWhileBreaking(t);
                break;
            case BREAKER_AND_BLOCK:
                breakerAndBlock(t);
                break;
            case AURA_AND_PLACE:
                if (tick % 10 == 0) {
                    out(t, UP_SWING, 0, 0, 0);
                    out(t, UP_ATTACK, VICTIM, 0, 0);
                    out(t, UP_BLOCK_CLICK, 0, 0, 0);
                    out(t, UP_SWING, 0, 0, 0);
                }
                break;
            case AURA_INTERACT:
                if (tick % 10 == 0) {
                    out(t, UP_INTERACT, VICTIM, 0, 0);
                }
                break;
            case AURA_KEPT_TARGET:
                if (tick % 2 == 0) {
                    out(t, UP_SWING, 0, 0, 0);
                    out(t, UP_ATTACK, VICTIM, 0, 0);
                }
                break;
            case NOSLOW_KEEP_SPRINT:
                if (tick == 20) {
                    out(t, UP_ACTION, ConnectionEvents.ACTION_START_SPRINTING, 0, 0);
                }
                if (tick > 20 && tick % 20 == 0) {
                    out(t, UP_SWORD_BLOCK, 0, 0, 0);
                } else if (tick > 20 && tick % 20 == 10) {
                    out(t, UP_DIG, ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0);
                }
                break;
            case CRASHER_FLOOD:
                for (int i = 0; tick > 100 && i < 250; i++) {
                    out(t, UP_SWING, 0, 0, 0);
                }
                break;
            case CRASHER_CLICK:
                if (tick % 20 == 0) {
                    out(t, UP_RAW_CLICK, clickAction++, 5_000, 0);
                }
                break;
            case CRASHER_NAN:
                if (tick % 20 == 0) {
                    out(t, UP_NAN, 0, 0, 0);
                }
                break;
            case AUTOBLOCK_TICK:
                out(t, UP_DIG, ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0);
                out(t, UP_SWORD_BLOCK, 0, 0, 0);
                break;
            default:
                break;
        }
    }

    /** Modules that send packets of their own each time they are switched on or used, every 5-10 s. */
    private void toggled(long t) {
        if (tick < moduleTick) {
            return;
        }
        switch (cfg.module) {
            case FLY:
                moduleOn = !moduleOn;
                out(t, UP_ABILITIES, moduleOn ? 2 : 0, 0, 0);
                break;
            case SPECTATOR_TELEPORT:
                out(t, UP_SPECTATE, 0, 0, 0);
                break;
            case CRASHER_FAR:
                for (int i = 1; i <= 5; i++) {
                    send(up, t, new Packet(UP_FLYING, 0, 1, 0, 0F, 0F).at(1.0E8D * i));
                }
                break;
            default:
                return;
        }
        moduleTick = tick + ticks(5_000, 10_000);
    }

    /** {@code Minecraft.clickMouse} with the crosshair on the opponent: the swing, then the hit. */
    private void hit(long t) {
        out(t, UP_SWING, 0, 0, 0);
        out(t, UP_ATTACK, VICTIM, 0, 0);
    }

    /**
     * SPARRING: by hand a click every 2-5 ticks while the opponent is there (two blocks ahead, the crosshair on it) and
     * for a moment after it is gone, when a click on nothing blocks the next ones for 10 ticks; then the player looks
     * once round. KillAura hits every second tick instead.
     */
    private void spar(long t) {
        if (leftClickCounter > 0) {
            leftClickCounter--;
        }
        long since = tick - opponentTick;
        if (cfg.module == Module.AURA_LETS_GO_LATE) {
            if ((opponentSeen || opponentTick > 0 && since < 40) && tick % 2 == 0) {
                hit(t);
            }
        } else if (cfg.module == Module.WAIT_FOR_HIT) {
            if (!opponentSeen || waitTick <= hurtTick && tick > hurtTick + 30) {
                waitTick = tick;
            } else if (waitTick <= hurtTick && (tick - hurtTick) % 2 == 1) {
                hit(t);
            }
        } else if (cfg.module == Module.BLINK_BLOCK) {
            blinkBlock(t, tick % 40);
        } else if (spinLeft == 0.0F && leftClickCounter == 0 && tick >= nextClickTick
                && (opponentSeen ? since >= reaction : since < reaction)) {
            nextClickTick = tick + 2 + hand.nextInt(4);
            if (opponentSeen && cfg.module == Module.SWING_ONLY && tick < resistedUntil) {
                out(t, UP_SWING, 0, 0, 0);
            } else if (opponentSeen) {
                resistedUntil = tick + 10;
                hit(t);
            } else {
                out(t, UP_SWING, 0, 0, 0);
                leftClickCounter = 10;
            }
        }
        if (!opponentSeen && opponentTick > 0 && since == reaction) {
            // Looks round once: a whole turn to either side.
            spinLeft = hand.nextBoolean() ? 360.0F : -360.0F;
        }
        if (spinLeft != 0.0F) {
            float turn = Math.signum(spinLeft) * Math.min(Math.abs(spinLeft), 20.0F + hand.nextFloat() * 60.0F);
            yaw += turn;
            spinLeft -= turn;
        } else {
            // A hand on the mouse: never still, within 5 degrees of the opponent.
            float front = Math.round(yaw / 360.0F) * 360.0F;
            yaw = Math.max(front - 5.0F, Math.min(front + 5.0F, yaw + (hand.nextFloat() - 0.5F) * 3.0F));
        }
    }

    /** BLINK_BLOCK, tick {@code phase} of its 40: the block, the hold from the next tick on, release and hits in it. */
    private void blinkBlock(long t, long phase) {
        if (!opponentSeen) {
            return;
        }
        if (phase == 0) {
            out(t, UP_SWORD_BLOCK, 0, 0, 0);
        } else if (phase == 2) {
            blinkUntil = t + 700;
            out(t, UP_DIG, ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0);
        } else if (phase > 2 && phase < 16 && phase % 2 == 1) {
            hit(t);
        }
    }

    /**
     * SORT_INVENTORY: a visit's clicks by hand, 100-350 ms apart: shift-clicks, now and then the double click with
     * shift that moves every stack of its kind at once (several mode 1 clicks in one tick); or pickup clicks that take a
     * stack up and put it down, now and then both in one tick.
     */
    private void sortInventory(long t) {
        if (step == 0) {
            if (tick >= nextActionTick) {
                out(t, UP_STATUS, ConnectionEvents.STATUS_OPEN_INVENTORY, 0, 0);
                step = 1;
                shiftHeld = hand.nextBoolean();
                goal = 2 + hand.nextInt(5);
                stepTick = tick + ticks(300, 700);
                moduleTick = tick + 3;
            }
            return;
        }
        if (cfg.module == Module.INVMANAGER_COMPACT && tick == moduleTick) {
            clickMode(t, 6);
            clickMode(t, 1);
        }
        if (tick < stepTick) {
            return;
        }
        if (step == 2) {
            out(t, UP_CLOSE, 0, 0, 0);
            step = 0;
            nextActionTick = tick + ticks(4_000, 9_000);
            return;
        }
        if (pressedSlot >= 0) {
            // The second press on the slot, and the release that moves the others.
            out(t, UP_RAW_CLICK, clickAction++, pressedSlot, 1);
            pressedSlot = -1;
            for (int i = 1 + hand.nextInt(5); i > 0; i--) {
                clickMode(t, 1);
            }
        } else if (shiftHeld && hand.nextInt(4) == 0) {
            pressedSlot = 9 + hand.nextInt(36);
            out(t, UP_RAW_CLICK, clickAction++, pressedSlot, 1);
            stepTick = tick + ticks(100, 200);
            return;
        } else if (shiftHeld) {
            clickMode(t, 1);
        } else {
            for (int i = hand.nextInt(8) == 0 ? 2 : 1; i > 0; i--) {
                clickMode(t, 0);
                carrying = !carrying;
            }
        }
        if (--goal <= 0 && !carrying) {
            step = 2;
            stepTick = tick + ticks(200, 600);
        } else {
            stepTick = tick + ticks(100, 350);
        }
    }

    /** A left click on a slot of the main inventory or the hotbar: mode 0 pickup, 1 shift-click, 6 double click. */
    private void clickMode(long t, int mode) {
        out(t, UP_RAW_CLICK, clickAction++, 9 + hand.nextInt(36), mode);
    }

    /**
     * CHEST: right-clicks the chest (C08 and the swing), then takes {@code goal} items with shift-clicks once the window
     * is on screen and closes it. By hand: the first click 250-600 ms after the window appeared, then one every
     * 120-350 ms, the close 200-600 ms after the last.
     */
    private void chest(long t) {
        if (step == 0) {
            if (tick >= nextActionTick) {
                pitch = 36.8F;
                out(t, UP_CHEST_OPEN, 0, 0, 0);
                step = 1;
                shownWindow = 0;
                windowSeenTick = -1;
            }
            return;
        }
        if (step == 1) {
            if (shownWindow == 0) {
                return;
            }
            for (int i = 0; i < 27; i++) {
                chestSlots[i] = i;
            }
            for (int i = 26; i > 0; i--) {
                int j = hand.nextInt(i + 1);
                int k = chestSlots[i];
                chestSlots[i] = chestSlots[j];
                chestSlots[j] = k;
            }
            chestNext = 0;
            chestAction = 1;
            goal = 5 + hand.nextInt(16);
            step = 2;
            stepTick = cfg.module == Module.NONE ? windowSeenTick + ticks(250, 600) : windowSeenTick + 1;
            return;
        }
        if (step == 2) {
            if (tick < stepTick) {
                return;
            }
            do {
                int slot = chestSlots[chestNext++];
                out(t, UP_CHEST_CLICK, chestAction++, slot, CHEST_ITEMS[hand.nextInt(CHEST_ITEMS.length)]);
            } while (cfg.module == Module.CHESTSTEALER_INSTANT && chestNext < goal);
            if (chestNext >= goal) {
                step = 3;
                stepTick = cfg.module == Module.NONE ? tick + ticks(200, 600) : tick;
            } else {
                stepTick = tick + (cfg.module == Module.NONE ? ticks(120, 350) : ticks(150, 200));
            }
            if (step != 3 || stepTick > tick) {
                return;
            }
        }
        if (step == 3 && tick >= stepTick) {
            out(t, UP_CLOSE, shownWindow, 0, 0);
            shownWindow = 0;
            step = 0;
            nextActionTick = tick + ticks(4_000, 10_000);
        }
    }

    private void eat(long t) {
        if (!usingItem) {
            if (step == 1 && tick >= stepTick) {
                hold(t, SWORD_SLOT);
                step = 0;
                nextActionTick = tick + ticks(10_000, 20_000);
            } else if (step == 0 && tick >= nextActionTick) {
                hold(t, 2);
                step = 2;
                stepTick = tick + ticks(100, 300);
            } else if (step == 2 && tick >= stepTick) {
                out(t, UP_USE, GOLDEN_APPLE, 0, 0);
                usingItem = true;
                useStartTick = tick;
                if (cfg.module == Module.FASTUSE_TIMER) {
                    timerUntilTick = tick + 32;
                }
                if (cfg.module == Module.FASTUSE_INSTANT) {
                    burst(t, cfg.packets >= 0 ? cfg.packets : 35);
                    out(t, UP_DIG, ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0);
                    stopUse(4);
                }
            }
            return;
        }
        long used = tick - useStartTick;
        if (cfg.module == Module.FASTUSE_NCP && used == 15) {
            burst(t, cfg.packets >= 0 ? cfg.packets : 20);
            out(t, UP_DIG, ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0);
            stopUse(4);
            return;
        }
        if (used >= 32) {
            // ItemFood.onItemUseFinish on the client: the use ends by itself, the key is let go.
            stopUse(3 + hand.nextInt(6));
        }
    }

    private void stopUse(int backAfter) {
        usingItem = false;
        step = 1;
        stepTick = tick + backAfter;
    }

    private void burst(long t, int n) {
        for (int i = 0; i < n; i++) {
            out(t, UP_BARE, 0, 0, 0);
        }
    }

    private float derpYaw;

    private void lookAround() {
        if (tick >= nextActionTick) {
            yaw += (hand.nextFloat() - 0.5F) * 40.0F;
            pitch = 4.0F + hand.nextFloat() * 14.0F;
            nextActionTick = tick + ticks(1_000, 4_000);
        } else if (cfg.mouseShare > 0.0D && hand.nextDouble() < cfg.mouseShare) {
            yaw += (hand.nextFloat() - 0.5F) * 2.0F;
        }
    }

    private void regen(long t) {
        if (cfg.module == Module.REGEN && knownHealth < 18.0F && food > 18) {
            burst(t, cfg.packets >= 0 ? cfg.packets : 100);
        }
        if (tick >= nextActionTick) {
            // Looks around a little now and then.
            pitch = 4.0F + hand.nextFloat() * 14.0F;
            nextActionTick = tick + ticks(1_000, 4_000);
        }
    }

    /** Returns the yaw the tick's flying packet carries. */
    private float bow(long t) {
        if (!usingItem) {
            if (step == 1 && tick >= stepTick) {
                hold(t, SWORD_SLOT);
                step = 0;
                nextActionTick = tick + ticks(4_000, 9_000);
            } else if (step == 0 && tick >= nextActionTick) {
                hold(t, 1);
                step = 2;
                stepTick = tick + ticks(100, 300);
            } else if (step == 2 && tick >= stepTick) {
                out(t, UP_USE, BOW, 0, 0);
                usingItem = true;
                useStartTick = tick;
                useEndTick = tick + (cfg.module == Module.FASTBOW ? 6 + hand.nextInt(14) : ticks(800, 1_800));
                targetPitch = (hand.nextFloat() - 0.5F) * 30.0F;
            }
            return yaw;
        }
        if (cfg.module == Module.FASTBOW) {
            // Every tick the bow is held: use, the draw as look packets, release (the use goes on on the client).
            out(t, UP_USE, BOW, 0, 0);
            int n = cfg.packets >= 0 ? cfg.packets : 20;
            for (int i = 0; i < n; i++) {
                send(up, t, new Packet(UP_LOOK, 0, 1, 0, yaw, pitch));
            }
            out(t, UP_DIG, ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0);
        }
        // The aim follows a target slowly.
        yaw += (hand.nextFloat() - 0.5F) * 1.2F;
        pitch += (targetPitch * 0.2F - pitch) * 0.15F + (hand.nextFloat() - 0.5F) * 0.6F;
        if (tick >= useEndTick) {
            out(t, UP_DIG, ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0);
            stopUse(2 + hand.nextInt(6));
            return yaw;
        }
        if (cfg.module == Module.BOWAIMBOT_SILENT && tick == useEndTick - 1) {
            // The tick before the release looks at the target (30-60 degrees off the camera).
            return yaw + (hand.nextBoolean() ? 1 : -1) * (30.0F + hand.nextFloat() * 30.0F);
        }
        return yaw;
    }

    private void fish(long t) {
        if (!cast) {
            if (step == 0) {
                hold(t, 2);
                step = 1;
                stepTick = tick + ticks(200, 400);
            } else if (tick >= stepTick) {
                out(t, UP_USE, ROD, 0, 0);
                cast = true;
                biteSeenTick = -1;
                stepTick = tick + ticks(15_000, 40_000);
            }
            return;
        }
        if (biteSeenTick >= 0) {
            long since = tick - biteSeenTick;
            boolean reel;
            if (cfg.module == Module.AUTOFISH) {
                reel = since >= 1;
            } else {
                if (goal == 0) {
                    goal = ticks(300, 700);
                }
                reel = since >= goal;
            }
            if (reel) {
                out(t, UP_USE, ROD, 0, 0);
                biteSeenTick = -1;
                goal = 0;
                cast = false;
                step = 1;
                stepTick = tick + (cfg.module == Module.AUTOFISH ? 10 : ticks(400, 1_200));
            }
        } else if (cfg.module == Module.NONE && tick >= stepTick) {
            // An impatient reel-in now and then.
            out(t, UP_USE, ROD, 0, 0);
            cast = false;
            step = 1;
            stepTick = tick + ticks(400, 1_200);
        }
    }

    /** A KillAura's hit every other tick, whatever the client's state. */
    private void blindAura(long t) {
        if (tick % 2 == 0) {
            out(t, UP_SWING, 0, 0, 0);
            out(t, UP_ATTACK, 999, 0, 0);
        }
    }

    private void deathTick(long t) {
        if (cfg.module == Module.AURA_WHILE_DEAD) {
            blindAura(t);
        }
        if (awaitingRespawn || awaitingTeleport) {
            return;
        }
        long since = tick - deadSinceTick;
        boolean respawn = deadFlying >= 20 && since >= 20 + goal;
        if (respawn) {
            out(t, UP_STATUS, ConnectionEvents.STATUS_PERFORM_RESPAWN, 0, 0);
            awaitingRespawn = true;
            goal = 0;
            return;
        }
        if (goal == 0) {
            goal = ticks(300, 1_500);
        }
        if (deadFlying < 20) {
            // The dead player ticks on until deathTime reaches 20.
            deadFlying++;
            if (cfg.module == Module.AUTOSOUP) {
                soup(t);
            }
            flying(t, yaw, pitch);
        }
    }

    private void horse(long t) {
        prevJumpKey = jumpKey;
        if (tick >= nextActionTick) {
            jumpKey = !jumpKey;
            nextActionTick = tick + (jumpKey ? 1 + hand.nextInt(25) : 20 + hand.nextInt(40));
        }
        if (cfg.module == Module.PERFECT_HORSE_JUMP) {
            horseCounter = 9;
            horsePower = 1.0F;
        }
        // EntityPlayerSP.onLivingUpdate on a saddled horse.
        if (horseCounter < 0) {
            horseCounter++;
            if (horseCounter == 0) {
                horsePower = 0.0F;
            }
        }
        if (prevJumpKey && !jumpKey) {
            horseCounter = -10;
            out(t, UP_RIDING_JUMP, (int) (horsePower * 100.0F), 0, 0);
        } else if (!prevJumpKey && jumpKey) {
            horseCounter = 0;
            horsePower = 0.0F;
        } else if (prevJumpKey) {
            horseCounter++;
            horsePower = horseCounter < 10 ? horseCounter * 0.1F : 0.8F + 2.0F / (horseCounter - 9) * 0.1F;
        }
        // EntityPlayerSP.onUpdate while riding: C05, then C0C with this tick's jump key.
        send(up, t, new Packet(UP_LOOK, 0, 0, 0, yaw, pitch));
        out(t, UP_STEER, jumpKey ? 1 : 0, 0, 0);
        if (cfg.module == Module.DISABLER_INPUT) {
            out(t, UP_STEER_MAX, 0, 0, 0);
        }
    }
}
