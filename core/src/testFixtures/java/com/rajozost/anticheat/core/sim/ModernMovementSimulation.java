package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.movement.MoveFixTracker;
import com.rajozost.anticheat.core.movement.OwnTraits;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.sim.ModernClientSimulation.Arena;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.LowPrecisionVelocity;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwordBlocking;
import com.rajozost.anticheat.geometry.VanillaMath;

import java.util.ArrayDeque;
import java.util.Random;

/**
 * A 1.9+ client of one release on a 1.8.8 server (ViaVersion), end to end through {@link ConnectionEvents}: the
 * release's movement code ({@link PlayerPhysics} through {@link ModernBlocks}) over an {@link Arena} of blocks the
 * version branches model, with the release's sprint rules ({@code LocalPlayer.aiStep}: the 1.8 rules up to 1.13.2, the
 * forward impulse from 1.14, minor walls from 1.18, {@code shouldStopSprinting} in 1.21.4), the 1.14+ crouching pose of
 * the tick before, the jump delay, and {@code LocalPlayer.sendPosition}: sprint and shift (shift first from 1.21.2), a
 * position past the release's threshold or every 20 ticks, a rotation if it turned, the on-ground alone if it changed
 * (1.21.2+ also the wall), nothing in an idle tick unless the translator ends every tick. The server sends a transaction
 * every tick, knockback and hunger now and then; a ceiling over one side makes head hitters; the network has a ping of 50-200 ms with jitter and kept order.
 * With {@link #itemUse} it also draws bows, eats and blocks with a sword, by the keys and by the flag byte ViaVersion
 * turns into its hand state; with {@link #clicks} it also attacks and right-clicks a player and breaks blocks. A
 * {@link Cheat} changes what the client does. Deterministic for a seed.
 */
public final class ModernMovementSimulation {

    public enum Cheat {
        NONE,
        /** On-ground claimed while falling (NoFall): GroundSpoofA. */
        NOFALL,
        /** Off-ground claimed on half the ground ticks (AntiHunger/NoGround): GroundSpoofB. */
        NO_GROUND,
        /** Sprints with any movement key and never stops for the missing forward key (OmniSprint): PredictionA. */
        OMNI_SPRINT,
        /** Keeps the sprint after a wall the release stops it for (KeepSprint on walls): PredictionA. */
        WALL_SPRINT,
        /** Sprints crouched: starts it 1.14+, keeps it where sneaking stops it (1.8 rules, 1.21.4): PredictionA. */
        SNEAK_SPRINT,
        /** Jumps again as soon as it lands while the key is held (NoJumpDelay): PredictionA. */
        NO_JUMP_DELAY,
        /** Walks on into a wall that stopped it on the ground, as if it were not there (Phase/NoClip): PhaseA/B. */
        PHASE,
        /** Walks and sprints 35 % faster on the ground (Speed): PredictionA. */
        SPEED,
        /** Turns its whole motion towards the keys in the air (Strafe/Bhop): PredictionA. */
        STRAFE,
        /** Moves at sprint speed while it tells the server it walks (NoStop): PredictionA. */
        SILENT_SPRINT,
        /** Stops falling for some ticks in the air (Fly/Hover): PredictionA. */
        HOVER,
        /** As {@link #HOVER}, claiming to stand on the ground (Fly with ground spoof): PredictionA. */
        AIR_GROUND,
        /** Steps up a whole block in one tick (Step): PredictionA. */
        STEP,
        /** Is on the floor a block below in the tick it walks off an edge (ReverseStep): PredictionA. */
        FAST_FALL,
        /** Turns the sprint off for 1-3 ticks every 1.5-3.5 s with the forward key down (NoStop): PredictionA. */
        NO_STOP,
        /** Sprints with the forward key alone, without the sprint key (AutoSprint): PredictionA, where keys are reported. */
        AUTO_SPRINT,
        /** Walks to the other side than its keys for half a second (Target strafe): PredictionA, where keys are reported. */
        WRONG_KEYS,
        /** Walks at full speed while it uses an item, with {@link #itemUse} (NoSlow): PredictionA. */
        NO_SLOW,
        /** Attacks while it uses an item, with {@link #clicks} (KillAura): AutoBlockC. */
        HIT_USING,
        /** Attacks only in the tick it lets go of an item, with {@link #clicks} (AutoBlock): AutoBlockC. */
        HIT_RELEASING,
        /** Goes on breaking its block while it attacks, with {@link #clicks} (KillAura and Nuker): KillAuraA. */
        HIT_DIGGING,
        /**
         * {@link #fallHeight} up two ticks before each hit of {@link #fights} and back in the next, one move a tick
         * (MaceKill): PredictionA.
         */
        FAKE_FALL,
        /** In the air by its word in the tick it lands, so the falls of its jumps add up for a smash: GroundSpoofB. */
        KEEP_FALL
    }

    public static final int SELF = 1;
    public static final int TARGET = 2;
    private static final long TICK = 50_000_000L;
    private static final long JITTER_STEP = 10_000_000L;
    private static final int KIND_TX = 0;
    private static final int KIND_VELOCITY = 1;
    private static final int KIND_FOOD = 2;
    /** The own flag byte ({@code S1C}): the sprint flag and ViaVersion's hand state. */
    private static final int KIND_FLAGS = 3;
    /** The server finished the food ({@code S19} status 9). */
    private static final int KIND_EATEN = 4;
    /** ViaVersion's own packet for the off hand: 1 the shield for a sword block, 0 none. */
    private static final int KIND_SHIELD = 5;
    /** The server wrote a new stack for the slot (a sword worn by a hit). */
    private static final int KIND_STACK = 6;
    /** The player is not full any more ({@code S06}). */
    private static final int KIND_HUNGRY = 10;
    private static final int IN_USE = 0;
    private static final int IN_END = 1;
    private static final int IN_SPRINT = 2;
    private static final int IN_HIT = 3;
    private static final int EAT_TICKS = 32;
    private static final int[] HOTBAR = {ConnectionEvents.USE_BOW, ConnectionEvents.USE_CONSUME,
        ConnectionEvents.USE_BLOCK};
    private static final int FLAG_SPRINT = 8;
    private static final int FLAG_USE = 16;
    private static final int KIND_EXPLOSION = 7;
    /** What a fishing rod reeled in adds to the motion of the client it holds. */
    private static final int KIND_PULL = 8;
    /** The shield's cooldown, in ticks; 0 ends it. */
    private static final int KIND_COOLDOWN = 9;
    private static final int COOLDOWN = 20;
    private static final int SHIELD = 442;
    private static final int OFFHAND_SLOT = 45;
    private static final int HOVER_TICKS = 8;
    /** Ticks from hit to hit of {@link #fights}. */
    private static final int HIT_EVERY = 10;

    public final Arena arena;
    /** Holds the jump key all the time (bunny hops; under the ceiling the jump delay sets the pace). */
    public boolean holdJump;
    /** Mostly stands still: a few steps, then 3-10 s without a key but a jump now and then. */
    public boolean stands;
    /** A poor line: now and then a packet, either way, is 100-400 ms late, and those after it wait for it. */
    public boolean stalls;
    /** The ceiling over every open cell of the arena, not only one side. */
    public boolean ceilingAll;
    /**
     * The client uses the items in its hotbar ({@code Minecraft.handleKeybinds}: {@code C08}, {@code C07}, {@code C09}) and
     * the server answers with its flag byte. Otherwise an item only slows the movement, without a packet.
     */
    public boolean itemUse;
    /**
     * With {@link #itemUse}, on a modern server: a sword in the hand and a shield in the other, which hits wear and an
     * axe puts on cooldown ({@code ItemCooldowns}): its use is sent all the same, and starts at neither side.
     */
    public boolean guards;
    /**
     * With {@link #itemUse}, on a modern server: every meal fills the player for a while, and it goes on clicking: the
     * click after a meal starts at neither side, before the server's flags of the meal are cleared.
     */
    public boolean fills;
    /** What the shield leaves of the keys, in percent: a data pack's {@code use_effects}. */
    public int usePace = 20;
    /** Uses of the shield that the client did not start, for it was on cooldown. */
    public int refused;
    private int clientCooldown;
    private int serverCooldown;
    /**
     * With {@link #itemUse}: the left button and right clicks on a player ({@code Minecraft.handleKeybinds}: no click
     * while an item is in use, else the attacks before the uses, then {@code continueAttack}, which aborts a dig in the
     * tick of an attack), drops, and the server's new stack for a sword worn by a hit.
     */
    public boolean clicks;
    /**
     * With {@link #itemUse}: opens its own inventory now and then (the keys let go, so an item in use is released, but
     * the flag byte may start it again behind the screen) and clicks in it: other slots, the stack in hand away and
     * back, a double click that collects the food, the off hand, a middle click without effect.
     */
    public boolean screens;
    /** Hits a player every half second it does not sprint (a sprint hit would slow it), for the checks of a fight. */
    public boolean fights;
    /** The blocks {@link Cheat#FAKE_FALL} makes up. A mace smashes from more than 1.5. */
    public double fallHeight = 9.0D;
    /** A silent aura: the sent yaw walks away from the camera's by a Gaussian of this many degrees a tick, and jumps. */
    public double auraTurn;
    /** With {@link #auraTurn}: Movement fix, the keys nearest to where the camera's would walk. */
    public boolean moveFix;
    private float auraOffset;
    /** The server's own protocol, 0 for 1.8.8 behind ViaVersion: from 1.20.5 it tells a use in a byte of its own. */
    public int server;
    /** With {@link #itemUse}: ViaVersion on the server gives the client sword blocks ({@code SwordBlocking} bits). */
    public int swordBlocks = SwordBlocking.SHIELD_PATCH | SwordBlocking.SWORD_ITEM;
    /** Ticks that ended with an item in use, uses sent, and uses the flag byte stopped or started. */
    public long usingTicks;
    public long uses;
    public long flagStops;
    public long flagStarts;
    public long ticks;
    public long packets;
    public long idle;
    public long sprintTicks;
    public long crouchedSprintTicks;
    public long wallStops;
    public long minorWallKeeps;
    public long jumps;
    public long knockbacks;
    public long hungryTicks;
    /** Attacks, right clicks on the player and digs of {@link #clicks}. */
    public long attacks;
    public long interacts;
    public long digs;
    /** Ticks the cheat changed something. */
    public long cheatTicks;

    // ---- pushes (all off by default: the runs before them are unchanged) -----------------------------------------
    /** A fight: a knockback about every this many server ticks (0: every 40-120). */
    public int velocityEvery;
    /**
     * An explosion ({@code S27}, which the client adds to its motion on every release) about every this many server
     * ticks (0: none): TNT, fireballs, creepers next to the player.
     */
    public int explosionEvery;
    /** On a modern server: a fishing rod that holds the client reeled in about every this many server ticks (0: none). */
    public int rodEvery;
    private int rodIn = 40;
    /**
     * Share of the pushes that come with a second one in the same server tick, so the client takes both before one
     * tick: another attacker's velocity (it replaces the first) or an explosion (it adds).
     */
    public double pairShare;
    /**
     * A transaction right before and right after each {@code S12} and right after each explosion, in the same flush, as
     * the plugin's {@code OutboundBridge} writes them (VelocityE/I place the knockback's tick by them). Off: only the
     * server tick's transaction, as the runs before it.
     */
    public boolean bracketKnockback;
    /** Velocity cheat: share of a knockback's horizontal and vertical motion the client keeps (1: vanilla). */
    public double velocityHorizontal = 1.0D;
    public double velocityVertical = 1.0D;
    /** The share above on this share of the knockbacks only ("Chance"), only those that find it on the ground. */
    public double velocityChance = 1.0D;
    public boolean velocityGroundOnly;
    /**
     * Delayed modes: the knockback tick takes the whole push, and the share above is taken off the motion at the start
     * of the tick this many ticks after it (0: as the packet arrives), for {@link #velocityCutTicks} ticks in a row;
     * the vertical share only while the motion still rises.
     */
    public int velocityDelayTicks;
    public int velocityCutTicks = 1;
    /** The cut above applies to explosions (their share of what they add), and to knockbacks ({@code S12}). */
    public boolean velocityExplosions;
    public boolean velocityKnockbacks = true;
    /** Knockback Delay: the velocity and every packet after it (transactions too) held this long, on this share. */
    public double kbHoldMs;
    public double kbHoldChance = 1.0D;
    /** Transaction delay: the velocity taken at once (with the cut), the transaction answers after it held this long. */
    public double txHoldMs;
    public double txHoldChance = 1.0D;
    /** Jump reset module: W, sprint and jump in the tick a knockback finds the client on the ground, on this share. */
    public double jumpResetChance;
    /** Pushes taken (velocities and explosions), velocities that found the client on the ground, jump resets made. */
    public long knockbacksTaken;
    public long explosionsTaken;
    public long groundKnockbacks;
    public long jumpResets;
    /** With {@link #jumpResetChance}: the module calls the jump itself, without the jump key. */
    public boolean jumpResetCalls;
    /**
     * A 1.21.2+ client's keys and the ends of its ticks reach the server ({@code PLAYER_INPUT}, {@code
     * CLIENT_TICK_END}); false: ViaVersion runs on the proxy.
     */
    public boolean keysReported = true;
    private int sentKeys;
    private final SprintTap tap;
    /** Sprints a double tap of the forward key started ({@link #keysReported}). */
    public long tapSprints;
    /** Never holds the sprint key and lets go of the forward key for a tick now and then: it double taps. */
    public boolean doubleTaps;
    private int strafeIn = 20;
    /** Pushes the cheat cut, transaction answers it held. */
    public long cuts;
    public long txHeld;

    private final int protocol;
    private final long seed;
    private final int tickCount;
    private final int via;
    private final Cheat cheat;
    private final boolean tickEnd;
    private final ConnectionEvents sink;
    private final Random r;
    private final Random cr;
    /** The pushes' own random numbers: a run without them draws the same {@link #r} as before. */
    private final Random pr;
    /** The velocity cheat's own random numbers. */
    private final Random vr;
    /** The poor connection's and the standing victim's own random numbers. */
    private final Random or;
    /** Nanos the way to the server stands still for, every 5-25 s; then everything it held arrives at once. 0: never. */
    public long uplinkStall;
    private final Random sr;
    /**
     * A line of 300 ms with 80 ms of jitter that loses 3 % of the packets, each way: what follows a lost one waits for
     * it to be sent again. The delay on the way up may then fall by a tick just as the one on the way down rises.
     */
    public boolean lossyLine;
    /** The server hears that it sneaks some ticks late, and not of every short tap ({@code SelfState.sneakLate}). */
    public Random lateSneaks;
    private boolean sneakTold;
    /**
     * A frame every so many nanos, 15 % more or less, on a line without jitter: a tick runs in the first frame after it
     * is due, so a frame may run two of them, and they are sent together. 0: every tick runs when it is due.
     */
    public long frameNanos;
    private long frameAt;
    private long stallStart = -1;
    private long stallEnd = -1;
    /** Server packets on their way to the client: {deliver nanos, kind, a, b, c}. */
    private final ArrayDeque<long[]> toClient = new ArrayDeque<>();
    private long nextServer;
    private long lastDelivery;
    private short tx = -1;
    private int velocityIn = 60;
    private int explosionIn = 30;
    private int hungerIn = 400;
    private int hungerLeft;
    /** PHASE: moves into walls left (each is set back by nothing here, so a few keep it inside the arena). */
    private int phaseLeft = 40;
    /** HOVER, AIR_GROUND: ticks of this fall still held in the air (-1: none until the next landing). */
    private int hoverLeft = HOVER_TICKS;
    private long half;
    /** Random numbers of {@link #itemUse}, apart from the movement's. */
    private final Random ur;
    /** Client packets on their way through the server's queue: {arrival nanos, kind, value}. */
    private final ArrayDeque<long[]> toServer = new ArrayDeque<>();
    // The client's hand.
    private boolean using;
    private boolean usingShield;
    private boolean shield;
    private boolean useKey;
    private boolean useClick;
    private boolean useTap;
    private int useDelay;
    private int slot;
    private int usingSlot;
    private int lastSlot;
    private int sentSlot;
    /** Random numbers of {@link #clicks}. */
    private final Random cl;
    private boolean leftKey;
    private int leftClicks;
    /** What the crosshair is on: nothing, the player or a block. */
    private int crosshair;
    private int missTime;
    private boolean digging;
    private int digTicks;
    private boolean handReplaced;
    private int screenLeft;
    /** The stack in hand is on the cursor of the open inventory. */
    private boolean handEmpty;
    private double eyeX;
    private double eyeY;
    private double eyeZ;
    private float eyeYaw;
    private boolean eyeGround;
    // The server's flags of the player.
    private int serverUse = ConnectionEvents.USE_NONE;
    private int serverEating;
    /** Server ticks until it tells the end of a meal. */
    private int serverEaten;
    /** {@link #fills}: ticks until the server's player is hungry again, and whether the client's is full. */
    private int serverFull;
    private boolean full;
    private boolean serverSprint;
    private int serverFlags;

    public ModernMovementSimulation(int protocol, long seed, int ticks, Cheat cheat, boolean tickEnd,
                                    ConnectionEvents sink) {
        this(protocol, seed, ticks, cheat, tickEnd, 0, 0, sink);
    }

    /** {@code features}: the {@link Arena}'s; {@code via}: what is known of ViaVersion ({@link ModernBlocks#of}). */
    public ModernMovementSimulation(int protocol, long seed, int ticks, Cheat cheat, boolean tickEnd, int features,
                                    int via, ConnectionEvents sink) {
        this.protocol = protocol;
        this.seed = seed;
        this.tickCount = ticks;
        this.cheat = cheat;
        this.tickEnd = tickEnd && Protocols.sendsTickEnd(protocol);
        this.sink = sink;
        this.r = new Random(seed * 1_000_003L + protocol);
        this.cr = new Random(seed * 7_919L + protocol);
        this.ur = new Random(seed * 104_729L + protocol);
        this.pr = new Random(seed * 104_729L + protocol);
        this.vr = new Random(seed * 1_299_709L + protocol);
        this.or = new Random(seed * 15_485_863L + protocol);
        this.cl = new Random(seed * 15_485_863L + protocol);
        this.sr = new Random(seed * 32_452_843L + protocol);
        this.via = via;
        this.arena = new Arena(seed, features);
        this.tap = new SprintTap(protocol);
    }

    /**
     * The blocks a run plays in: the {@link Arena} of the seed and features, with the run's head hitters (two blocks of
     * room under a ceiling over one side, or all of it with {@code ceilingAll}). A replay of a run's trace judges in it.
     */
    public static Arena arena(long seed, int features, boolean ceilingAll) {
        Arena arena = new Arena(seed, features);
        headHitters(arena, ceilingAll);
        return arena;
    }

    private static void headHitters(Arena arena, boolean ceilingAll) {
        for (int x = 1; x <= 22; x++) {
            for (int z = 1; z <= 22; z++) {
                if ((ceilingAll || x >= 2 && x <= 8 && z >= 2 && z <= 21) && arena.state(x, 1, z) == 0
                        && arena.state(x, 2, z) == 0) {
                    arena.set(x, 3, z, 1 << 4);
                }
            }
        }
    }

    public void run() {
        // Head hitters: two blocks of room under a ceiling over one side (or all of it), where the jump delay matters.
        headHitters(arena, ceilingAll);
        long nanos = 1_000_000_000L;
        if (server != 0) {
            sink.serverVersion(nanos, server);
        }
        sink.clientVersion(nanos, protocol);
        if (tickEnd) {
            sink.clientTickEnd(nanos);
        }
        if (reportsKeys()) {
            sink.clientInput(nanos, InputKeys.STATE);
        }
        sink.serverJoinGame(nanos, SELF);
        sink.serverGameMode(nanos, ConnectionEvents.GAME_MODE_SURVIVAL);
        sink.serverHealth(nanos, 20.0F, 12);
        shield = guards;
        if (itemUse) {
            sink.clientHeldItemChange(nanos, slot);
            sink.serverSelfFlags(nanos, -1);
        }
        if (clicks || fights) {
            sink.serverSpawnPlayer(nanos, TARGET, 15 * 32, 32, 15 * 32);
        }
        ModernBlocks w = new ModernBlocks().of(arena, protocol, via);
        PlayerPhysics client = new PlayerPhysics();
        if (usePace != 20) {
            client.own = new OwnTraits();
            client.own.usePace = usePace / 100.0F;
        }
        client.x = 12.0;
        client.y = 1.0;
        client.z = 12.0;
        client.onGround = true;
        client.fallDistance = 0.0F;
        client.trig = (int) Math.floorMod(seed, 3L);
        boolean pose = Protocols.sneakSlowsByPose(protocol);
        boolean shiftFirst = protocol >= Protocols.V1_21_2;
        double threshold = Protocols.movementThreshold(protocol);
        boolean skips = Protocols.skipsTicks(protocol, tickEnd);
        half = (1 + r.nextInt(4)) * TICK / 2;
        if (fills) {
            half = 0L; // near enough to answer a packet before the server's next tick
        }
        nextServer = nanos + TICK;
        lastDelivery = nanos;
        long due = nanos;
        long clientT;
        long lastArrival = nanos;
        double sentX = Double.NaN;
        double sentY = 0;
        double sentZ = 0;
        float sentYaw = Float.NaN;
        boolean sentGround = true;
        boolean sentWall = false;
        boolean sentSprint = false;
        boolean sentSneak = false;
        int sinceSent = 0;
        int forward = 0;
        int strafe = 0;
        boolean jump = false;
        boolean sneak = false;
        boolean prevSneak = false;
        boolean item = false;
        boolean sentItem = false;
        boolean sprintKey = true;
        boolean sprint = false;
        boolean prevSprint = false;
        // The sprint modifier: setSprinting sets it with the flag, the server's flag byte only overwrites the flag.
        boolean fast = false;
        boolean minorLast = false;
        int food = 12;
        float yaw = r.nextFloat() * 360.0F;
        float pitch = 10.0F;
        int idleLeft = 0;
        double fallFrom = Double.NaN;
        int resetIn = 40;
        int resetLeft = 0;
        short[] answers = new short[64];
        boolean cheatsVelocity = velocityHorizontal != 1.0D || velocityVertical != 1.0D;
        int sinceKnockback = Integer.MAX_VALUE / 2;
        boolean delayedCut = false;
        long holdUntil = Long.MIN_VALUE;
        boolean holdDecided = false;
        long txHoldUntil = Long.MIN_VALUE;
        short[] held = new short[256];
        int heldSize = 0;
        for (int i = 0; i < tickCount; i++) {
            due += TICK;
            clientT = frameNanos == 0 ? due : frame(due);
            sinceKnockback++;
            boolean resetNow = false;
            // Minecraft.runTick: the packets that arrived are handled before the player's tick (a transaction is
            // answered at once, a velocity sets the motion, an explosion adds to it, a health packet the food).
            int answerCount = 0;
            if (heldSize > 0 && clientT >= txHoldUntil) {
                // The held answers first, at once and in order, before what arrived since.
                for (int k = 0; k < heldSize && answerCount < answers.length; k++) {
                    answers[answerCount++] = held[k];
                }
                heldSize = 0;
            }
            while (!toClient.isEmpty() && toClient.peek()[0] <= clientT && clientT >= holdUntil) {
                long[] p = toClient.peek();
                if (p[1] == KIND_VELOCITY && kbHoldMs > 0.0D && !holdDecided) {
                    holdDecided = true;
                    if (kbHoldChance >= 1.0D || vr.nextDouble() < kbHoldChance) {
                        // Knockback Delay: the velocity and every packet after it wait (transactions too).
                        holdUntil = clientT + (long) (kbHoldMs * 1_000_000.0D);
                        break;
                    }
                }
                toClient.poll();
                if (p[1] == KIND_TX) {
                    if ((clientT < txHoldUntil || heldSize > 0) && heldSize < held.length) {
                        held[heldSize++] = (short) p[2];
                        txHeld++;
                    } else if (answerCount < answers.length) {
                        answers[answerCount++] = (short) p[2];
                    }
                } else if (p[1] == KIND_VELOCITY) {
                    holdDecided = false;
                    double vx = p[2] / 8000.0D;
                    double vy = p[3] / 8000.0D;
                    double vz = p[4] / 8000.0D;
                    if (Protocols.lowPrecisionVelocity(protocol)) {
                        double[] v = rounded(vx, vy, vz);
                        vx = v[0];
                        vy = v[1];
                        vz = v[2];
                    }
                    boolean cut = cheatsVelocity && velocityKnockbacks
                            && (velocityChance >= 1.0D || vr.nextDouble() < velocityChance)
                            && (!velocityGroundOnly || client.onGround);
                    if (txHoldMs > 0.0D && (txHoldChance >= 1.0D || vr.nextDouble() < txHoldChance)) {
                        txHoldUntil = clientT + (long) (txHoldMs * 1_000_000.0D);
                    }
                    delayedCut = cut && velocityDelayTicks > 0;
                    if (delayedCut) {
                        cut = false;
                    }
                    client.motionX = vx * (cut ? velocityHorizontal : 1.0D);
                    client.motionY = vy * (cut ? velocityVertical : 1.0D);
                    client.motionZ = vz * (cut ? velocityHorizontal : 1.0D);
                    if (cut) {
                        cuts++;
                    }
                    knockbacks++;
                    knockbacksTaken++;
                    if (client.onGround) {
                        groundKnockbacks++;
                        if (jumpResetChance > 0.0D && vr.nextDouble() < jumpResetChance) {
                            resetNow = true;
                        }
                    }
                    sinceKnockback = 0;
                } else if (p[1] == KIND_FLAGS) {
                    if ((p[3] & FLAG_SPRINT) != 0) {
                        sprint = (p[2] & FLAG_SPRINT) != 0;
                    }
                    if ((p[3] & FLAG_USE) != 0) {
                        handState((p[2] & FLAG_USE) != 0);
                        usingShield |= guards;
                    }
                } else if (p[1] == KIND_EATEN) {
                    using = false;
                    full = fills;
                } else if (p[1] == KIND_HUNGRY) {
                    full = false;
                } else if (p[1] == KIND_STACK) {
                    // The use goes on with the same item from 1.13, only with the same stack before.
                    handReplaced |= protocol < Protocols.V1_13 && p[2] == slot;
                } else if (p[1] == KIND_COOLDOWN) {
                    clientCooldown = (int) p[2];
                } else if (p[1] == KIND_SHIELD) {
                    shield = p[2] == 1;
                    using &= shield || !usingShield;
                } else if (p[1] == KIND_EXPLOSION) {
                    // handleExplosion: the push the packet carries is added (three floats; 1.21.2+ doubles of them).
                    double ex = Float.intBitsToFloat((int) p[2]);
                    double ey = Float.intBitsToFloat((int) p[3]);
                    double ez = Float.intBitsToFloat((int) p[4]);
                    if (protocol >= Protocols.V26_4 && server < Protocols.V26_4) {
                        double[] v = rounded(ex, ey, ez); // ViaVersion's ADD_ENTITY_MOTION
                        ex = v[0];
                        ey = v[1];
                        ez = v[2];
                    }
                    boolean cut = cheatsVelocity && velocityExplosions
                            && (velocityChance >= 1.0D || vr.nextDouble() < velocityChance)
                            && (!velocityGroundOnly || client.onGround);
                    if (cut && velocityDelayTicks > 0) {
                        delayedCut = true;
                        sinceKnockback = 0;
                        cut = false;
                    }
                    client.motionX += ex * (cut ? velocityHorizontal : 1.0D);
                    client.motionY += ey * (cut ? velocityVertical : 1.0D);
                    client.motionZ += ez * (cut ? velocityHorizontal : 1.0D);
                    if (cut) {
                        cuts++;
                    }
                    explosionsTaken++;
                    knockbacksTaken++;
                } else if (p[1] == KIND_PULL) {
                    client.motionX += p[2] / 8000.0D;
                    client.motionY += p[3] / 8000.0D;
                    client.motionZ += p[4] / 8000.0D;
                } else {
                    food = (int) p[2];
                }
            }
            long at = Math.max(lastArrival + 4, clientT + half + jitter(4) + stall());
            at = Math.max(Math.max(at, held(clientT)), clientT + lossy());
            serverUntil(at);
            for (int a = 0; a < answerCount; a++) {
                sink.clientTransaction(at, 0, answers[a], true);
            }
            if (answerCount > 0) {
                lastArrival = at;
            }
            if (idleLeft > 0) {
                idleLeft--;
                forward = 0;
                strafe = 0;
                jump = stands && or.nextInt(25) == 0;
            } else {
                if (r.nextInt(8) == 0) {
                    forward = r.nextInt(4) == 0 ? r.nextInt(3) - 1 : 1;
                    strafe = r.nextInt(3) - 1;
                }
                if (r.nextInt(10) == 0) {
                    jump = r.nextInt(3) == 0;
                }
                if (r.nextInt(30) == 0) {
                    sneak = !sneak;
                }
                if (r.nextInt(25) == 0) {
                    item = !item;
                }
                useKeys();
                if (r.nextInt(40) == 0) {
                    sprintKey = !sprintKey || r.nextInt(3) != 0;
                }
                if (r.nextInt(stands ? 12 : 60) == 0) {
                    // Stands still without turning: the ticks a 1.9+ client sends nothing.
                    idleLeft = 5 + r.nextInt(30) + (stands ? 55 + or.nextInt(120) : 0);
                    sneak = false;
                }
                yaw += (float) (r.nextGaussian() * 10.0);
            }
            if (screenLeft > 0) {
                forward = 0;
                strafe = 0;
                jump = false;
                sneak = false;
            }
            if (holdJump || cheat == Cheat.NO_JUMP_DELAY) {
                jump = true;
            }
            // The jump reset module: W, sprint and a jump in the knockback tick (the keys are back after it).
            int keptForward = forward;
            int keptStrafe = strafe;
            boolean keptJump = jump;
            boolean keptSprintKey = sprintKey;
            if (resetNow) {
                forward = 1;
                strafe = 0;
                jump = true;
                sprintKey = true;
            }
            boolean lettingGo = doubleTaps && or.nextInt(12) == 0;
            forward = lettingGo ? 0 : forward;
            sprintKey &= !doubleTaps;
            // The attack comes before the tick: what slows it is the sprint of the tick before.
            boolean hits = fights && ticks % HIT_EVERY == 0 && !prevSprint;
            if (auraTurn > 0.0D) {
                float turn = (float) (cr.nextGaussian() * (cr.nextInt(12) == 0 ? 120.0D : auraTurn));
                auraOffset += turn;
                yaw += turn;
                if (moveFix && (forward != 0 || strafe != 0)) {
                    int keys = MovementSimulation.nearestKeys(MoveFixTracker.keyAngle(forward, strafe) - auraOffset);
                    forward = keys / 3 - 1;
                    strafe = keys % 3 - 1;
                }
            }
            boolean fed = food > 6;
            if (!fed) {
                hungryTicks++;
            }
            if (itemUse) {
                eyeX = client.x;
                eyeY = client.y;
                eyeZ = client.z;
                eyeYaw = yaw;
                eyeGround = client.onGround;
                item = use(at) && cheat != Cheat.NO_SLOW;
                if (using) {
                    usingTicks++;
                    if (cheat == Cheat.NO_SLOW && (forward != 0 || strafe != 0)) {
                        cheatTicks++;
                    }
                }
            }
            // LocalPlayer.aiStep: the crouching pose is the shift key of the tick before (1.14+); the input is scaled
            // by it (or the key itself up to 1.13.2) and by an item in use.
            boolean slow = pose ? prevSneak : sneak;
            float impulse = forward;
            if (protocol == Protocols.V1_21_4 && sprint && (slow || item)) {
                // shouldStopSprinting: the crouching pose or an item in use, before the input is scaled.
                sprint = false;
                fast = false;
            }
            if (item) {
                impulse *= usePace / 100.0F;
            }
            if (slow) {
                impulse *= 0.3F;
            }
            boolean wall = client.collidedHorizontally;
            boolean canStart = !sprint && impulse >= 0.8F && fed && !item;
            boolean tapped = reportsKeys() && tap.tick(canStart, client.onGround, prevSneak, item, sprintKey, forward,
                    impulse);
            if (canStart && (sprintKey || tapped)) {
                sprint = true;
                fast = true;
                tapSprints += sprintKey ? 0 : 1;
            }
            if (sprint) {
                boolean stop;
                if (pose) {
                    // 1.14+: any forward impulse keeps it; a wall only if the move it left was not minor (1.18+).
                    boolean minorKeeps = Protocols.minorWallKeepsSprint(protocol) && minorLast;
                    stop = !(impulse > 1.0E-5F) || !fed || wall && !minorKeeps;
                    if (wall && minorKeeps && impulse > 1.0E-5F && fed) {
                        minorWallKeeps++;
                    }
                } else {
                    // 1.9-1.13.2 as 1.8: moveForward < 0.8 after the sneak and the item, a wall, hunger.
                    stop = impulse < 0.8F || wall || !fed;
                }
                if (stop) {
                    if (wall && impulse >= 0.8F && fed) {
                        wallStops++;
                    }
                    sprint = false;
                    fast = false;
                }
            }
            switch (cheat) {
                case OMNI_SPRINT:
                    if ((forward != 0 || strafe != 0) && !sneak && !item && fed && sprintKey && !wall) {
                        cheatTicks += sprint ? 0 : 1;
                        sprint = true;
                    }
                    break;
                case WALL_SPRINT:
                    if (wall && prevSprint && !sprint && forward > 0 && fed && (pose ? true : !slow && !item)) {
                        cheatTicks++;
                        sprint = true;
                    }
                    break;
                case SNEAK_SPRINT:
                    if (slow && forward > 0 && fed && !item && !wall && !sprint && sprintKey) {
                        cheatTicks++;
                        sprint = true;
                    }
                    break;
                case AUTO_SPRINT:
                    if (canStart && !sprint && !sprintKey && !wall) {
                        cheatTicks++;
                        sprint = true;
                        fast = true;
                    }
                    break;
                case NO_STOP:
                    resetIn--;
                    if (resetLeft == 0 && resetIn <= 0 && sprint && prevSprint) {
                        resetLeft = 1 + cr.nextInt(3);
                        resetIn = 30 + cr.nextInt(41);
                        cheatTicks++;
                    }
                    if (resetLeft > 0) {
                        resetLeft--;
                        sprint = false;
                    }
                    break;
                default:
                    break;
            }
            if (sprint) {
                sprintTicks++;
                if (slow) {
                    crouchedSprintTicks++;
                }
            }
            client.yaw = yaw;
            client.airSprinting = prevSprint;
            client.sprinting = sprint;
            client.crouched = prevSneak;
            client.sneaking = sneak;
            client.moveSpeed = (itemUse ? fast : sprint) ? (float) (0.1D * 1.3D) : 0.1F;
            if (cheat == Cheat.NO_JUMP_DELAY && jump && client.jumpTicks > 0) {
                client.jumpTicks = 0;
                cheatTicks++;
            }
            double bx = client.x;
            double bz = client.z;
            boolean grounded = client.onGround;
            boolean hover = beforeMove(client, forward, strafe, sprint, slow || item);
            if (delayedCut && sinceKnockback >= velocityDelayTicks
                    && sinceKnockback < velocityDelayTicks + velocityCutTicks) {
                // The delayed module: the motion it keeps, set before the tick's move (a pre-update event).
                client.motionX *= velocityHorizontal;
                client.motionZ *= velocityHorizontal;
                if (client.motionY > 0.0D) {
                    client.motionY *= velocityVertical;
                }
                cuts++;
            }
            double yBefore = client.y;
            int keys = keys(forward, strafe, jump && !(resetNow && jumpResetCalls && !keptJump), sneak, sprintKey);
            int heldStrafe = strafe;
            if (cheat == Cheat.WRONG_KEYS && --strafeIn <= 10) {
                strafe = strafe > 0 ? -1 : 1;
                strafeIn = strafeIn == 0 ? 30 + cr.nextInt(40) : strafeIn;
                cheatTicks++;
            }
            client.tick(w, forward, strafe, jump, item);
            client.endPose(w);
            if (resetNow) {
                if (client.y - yBefore > 0.41D) {
                    jumpResets++;
                }
            }
            if (cheat == Cheat.STEP && grounded && client.collidedHorizontally) {
                step(client, bx, bz);
            } else if (cheat == Cheat.FAST_FALL && grounded && !client.onGround && client.motionY < 0.0D) {
                fastFall(client);
            }
            if (cheat == Cheat.PHASE && client.collidedHorizontally && client.onGround && phaseLeft-- > 0) {
                // Into the wall: the move it asked for, without the clip.
                client.x = bx + client.wantedX;
                client.z = bz + client.wantedZ;
                cheatTicks++;
            }
            if (client.jumpTicks == 10) {
                jumps++;
            }
            minorLast = client.collidedHorizontally
                    && minor(yaw, strafe, forward, client.x - bx, client.z - bz);
            strafe = heldStrafe;
            if (moveFix || lettingGo) {
                forward = keptForward;
                strafe = keptStrafe;
            }
            if (resetNow) {
                // Only now: the wall is minor or not by the keys of the move it took.
                forward = keptForward;
                strafe = keptStrafe;
                jump = keptJump;
                sprintKey = keptSprintKey;
            }
            prevSneak = sneak;
            prevSprint = sprint;
            ticks++;
            boolean ground = client.onGround;
            if (client.onGround) {
                fallFrom = Double.NaN;
            } else if (Double.isNaN(fallFrom) || client.y > fallFrom) {
                fallFrom = client.y;
            }
            if (cheat == Cheat.AIR_GROUND && hover) {
                ground = true;
            }
            if (cheat == Cheat.NOFALL && !client.onGround && client.motionY < 0.0D && fallFrom - client.y > 1.0D) {
                ground = true;
                cheatTicks++;
            } else if (cheat == Cheat.NO_GROUND && client.onGround && cr.nextBoolean()) {
                ground = false;
                cheatTicks++;
            } else if (cheat == Cheat.KEEP_FALL && client.onGround && !grounded) {
                ground = false;
                cheatTicks++;
            }
            double madeUp = 0.0D;
            if (cheat == Cheat.FAKE_FALL && (ticks + 1) % HIT_EVERY < 2) {
                // Up in the first tick, down in the second; the hit is at the start of the third.
                madeUp = ticks % HIT_EVERY != 0 ? fallHeight : 0.0D;
                ground = false;
                cheatTicks += madeUp > 0.0D ? 1 : 0;
            }
            // Minecraft.handleKeybinds, before the tick: the item in use starts or is let go (itemUse sends its own).
            if (item != sentItem && !itemUse) {
                if (item) {
                    sink.clientBlockPlace(at, ConnectionEvents.PLACE_FACE_USE_ITEM);
                } else {
                    sink.clientDigging(at, ConnectionEvents.DIG_RELEASE_USE_ITEM);
                }
                sentItem = item;
            }
            if (hits) {
                sink.clientAttack(at, TARGET);
                sink.clientSwing(at);
            }
            // LocalPlayer.tick/sendPosition: the shift key and the sprint, then the movement packet.
            if (shiftFirst) {
                sentSneak = sendSneak(at, sneak, sentSneak);
                sendKeys(at, keys);
                sentSprint = sendSprint(at, sprint, sentSprint);
            } else {
                sentSprint = sendSprint(at, sprint, sentSprint);
                sentSneak = sendSneak(at, sneak, sentSneak);
            }
            sinceSent++;
            double dx = client.x - sentX;
            double y = client.y + madeUp;
            double dy = y - sentY;
            double dz = client.z - sentZ;
            boolean pos = Double.isNaN(sentX) || dx * dx + dy * dy + dz * dz > threshold * threshold
                    || sinceSent >= 20;
            boolean look = yaw != sentYaw;
            boolean status = ground != sentGround
                    || protocol >= Protocols.V1_21_2 && client.collidedHorizontally != sentWall;
            sentGround = ground;
            sentWall = client.collidedHorizontally;
            if (!pos && !look && !status && skips) {
                idle++;
                continue;
            }
            if (pos) {
                sentX = client.x;
                sentY = y;
                sentZ = client.z;
                sinceSent = 0;
            }
            if (look) {
                sentYaw = yaw;
            }
            packets++;
            lastArrival = at;
            sink.clientFlying(at, pos, client.x, y, client.z, look, yaw, pitch, ground);
            if (reportsKeys()) {
                sink.clientTickDone(at);
            }
        }
    }

    /** {@code LocalPlayer.tick}: the keys of the tick's movement, when they changed. */
    private void sendKeys(long at, int keys) {
        if (reportsKeys() && keys != sentKeys) {
            sink.clientInput(at, keys);
            sentKeys = keys;
        }
    }

    private boolean reportsKeys() {
        return keysReported && tickEnd && Protocols.playerInputPacketId(protocol) >= 0;
    }

    private static int keys(int forward, int strafe, boolean jump, boolean sneak, boolean sprint) {
        return (forward > 0 ? InputKeys.FORWARD : forward < 0 ? InputKeys.BACKWARD : 0)
                | (strafe > 0 ? InputKeys.LEFT : strafe < 0 ? InputKeys.RIGHT : 0)
                | (jump ? InputKeys.JUMP : 0) | (sneak ? InputKeys.SHIFT : 0) | (sprint ? InputKeys.SPRINT : 0);
    }

    /** The keys of {@link #itemUse}: the use key held, let go and tapped, another slot now and then. */
    private void useKeys() {
        if (!itemUse) {
            return;
        }
        if (useKey ? ur.nextInt(fills ? 300 : 30) == 0 : ur.nextInt(12) == 0) {
            useKey = !useKey;
            useClick = useKey;
        } else if (useKey && !fills && ur.nextInt(25) == 0) {
            useTap = true;
        }
        if (ur.nextInt(120) == 0) {
            slot = ur.nextInt(3);
        }
    }

    /** {@code LocalPlayer.onSyncedDataUpdated}: the flag byte starts or stops the use, with the main hand. */
    private void handState(boolean flag) {
        if (flag && !using) {
            using = true;
            usingShield = false;
            usingSlot = slot;
            flagStarts++;
        } else if (!flag && using) {
            using = false;
            flagStops++;
        }
    }

    /**
     * {@code Minecraft.tick} up to the player's move: the slot the last tick changed to is sent, then a release or a use by
     * the keys; a use in the main hand ends with a changed slot ({@code LivingEntity.updatingUsingItem}). True while an
     * item is in use.
     */
    private boolean use(long at) {
        if (sentSlot != lastSlot) {
            sendSlot(at, lastSlot);
        }
        lastSlot = slot;
        if (useDelay > 0) {
            useDelay--;
        }
        if (clientCooldown > 0) {
            clientCooldown--;
        }
        if (screens) {
            if (screenLeft > 0) {
                screen(at);
                using &= usingShield ? shield : usingSlot == slot && !handEmpty && !handReplaced;
                handReplaced = false;
                return using;
            }
            if (cl.nextInt(150) == 0) {
                // The inventory key comes before the clicks and lets every key go: the use ends in this tick.
                screenLeft = 5 + cl.nextInt(25);
                if (Protocols.announcesInventory(protocol)) {
                    sink.clientStatus(at, ConnectionEvents.STATUS_OPEN_INVENTORY);
                }
                useKey = false;
                useClick = false;
                useTap = false;
                leftKey = false;
                leftClicks = 0;
            }
        }
        boolean tap = useTap;
        useTap = false;
        boolean dropped = clicks && leftButton(at);
        if (using) {
            useClick = tap;
            boolean release = tap || !useKey;
            if (cheat == Cheat.HIT_USING && cl.nextInt(3) == 0 || cheat == Cheat.HIT_RELEASING && release) {
                attack(at);
                cheatTicks++;
            }
            leftClicks = 0;
            if (release) {
                sendSlot(at, slot);
                sink.clientDigging(at, ConnectionEvents.DIG_RELEASE_USE_ITEM);
                toServer.add(new long[] {at, IN_END, 0});
                if (!guards) {
                    deliver(at, KIND_SHIELD, 0, 0, 0);
                }
                using = false;
            }
        } else {
            for (; leftClicks > 0; leftClicks--) {
                startAttack(at);
            }
            if (!dropped && (useClick || useKey && useDelay == 0)) {
                startUse(at);
            }
        }
        if (clicks) {
            continueAttack(at);
        }
        using &= usingShield || usingSlot == slot && !dropped && !handReplaced;
        handReplaced = false;
        return using;
    }

    /** One tick behind the inventory screen. */
    private void screen(long at) {
        useKey = false;
        useClick = false;
        useTap = false;
        if (--screenLeft == 0 && !handEmpty) {
            sink.clientCloseWindow(at, 0);
            return;
        }
        screenLeft = Math.max(1, screenLeft);
        if (handEmpty) {
            handEmpty = false;
            sink.clientWindowClick(at, 0, 36 + slot, 0, 0);
            return;
        }
        switch (cl.nextInt(16)) {
            case 0:
                handEmpty = true;
                sink.clientWindowClick(at, 0, 36 + slot, 0, 0);
                toServer.add(new long[] {at, IN_END, 0});
                break;
            case 1:
                sink.clientWindowClick(at, 0, 9 + cl.nextInt(27), 0, 6);
                if (HOTBAR[slot] == ConnectionEvents.USE_CONSUME) {
                    handEmpty = true;
                    toServer.add(new long[] {at, IN_END, 0});
                }
                break;
            case 2:
                // ViaVersion: a throw outside the window instead of the off-hand slot.
                shield = guards && !shield;
                sink.clientWindowClick(at, 0, guards ? OFFHAND_SLOT : -999, 0, 0);
                if (guards) {
                    toServer.add(new long[] {at, IN_END, 0});
                }
                break;
            case 3:
                sink.clientWindowClick(at, 0, 36 + slot, 2, 3);
                break;
            case 4:
            case 5:
                sink.clientWindowClick(at, 0, 9 + cl.nextInt(27), 0, cl.nextInt(2));
                break;
            default:
                break;
        }
    }

    /** {@code Minecraft.startUseItem}: on the player its two packets first, which it leaves to the item. */
    private void startUse(long at) {
        useClick = false;
        useDelay = 4;
        sendSlot(at, slot);
        int item = HOTBAR[slot];
        int sword = SwordBlocking.of(protocol, swordBlocks);
        if (clicks) {
            if (crosshair == ON_PLAYER) {
                interacts++;
                sink.clientInteractEntity(at, TARGET, true, 0.3F, cl.nextFloat() * 1.5F, cl.nextFloat() * 0.6F - 0.3F);
                sink.clientInteractEntity(at, TARGET, false, Float.NaN, Float.NaN, Float.NaN);
            }
            if (Protocols.useSendsPosition(protocol) && item == ConnectionEvents.USE_BLOCK
                    && sword == SwordBlocking.VIA_SHIELD) {
                // The main hand's use, which ViaVersion cancels; the off hand's becomes the C08.
                sink.clientFlying(at, true, eyeX, eyeY, eyeZ, true, eyeYaw, 10.0F, eyeGround);
            }
            if (Protocols.useSendsPosition(protocol) || Protocols.useCarriesRotation(protocol)) {
                sink.clientUseRotation(at, eyeX, eyeY, eyeZ, eyeYaw, 10.0F, eyeGround);
            }
        }
        uses++;
        if (guards) {
            guard(at);
            return;
        }
        boolean meal = fills && item == ConnectionEvents.USE_CONSUME;
        sink.traceItemUse(at, !meal ? item : serverFull > 0 ? ConnectionEvents.USE_NONE : ConnectionEvents.USE_HELD);
        sink.clientBlockPlace(at, ConnectionEvents.PLACE_FACE_USE_ITEM);
        if (!meal || serverFull == 0) {
            toServer.add(new long[] {at, IN_USE, item});
        }
        usingShield = item == ConnectionEvents.USE_BLOCK && sword == SwordBlocking.VIA_SHIELD;
        usingSlot = slot;
        // A stack replaced before the use began is the one it uses.
        handReplaced = false;
        using = item != ConnectionEvents.USE_BLOCK && !(meal && full) || sword == SwordBlocking.VIA_SWORD
                || usingShield && shield;
        if (usingShield && !shield) {
            deliver(at, KIND_SHIELD, 1, 0, 0);
        }
    }

    /** {@code Minecraft.startUseItem}: the sword has no use, so the other hand gets the click. */
    private void guard(long at) {
        sink.traceItemUse(at, ConnectionEvents.USE_NONE);
        sink.clientBlockPlace(at, ConnectionEvents.PLACE_FACE_USE_ITEM);
        if (!shield) {
            return;
        }
        sink.clientOffhand(at, ConnectionEvents.OFFHAND_USE, SHIELD, usePace == 20 ? ConnectionEvents.USE_HELD
                : ConnectionEvents.USE_PACE + usePace, 0, 0, 0, 0);
        toServer.add(new long[] {at, IN_USE, ConnectionEvents.USE_HELD});
        using = clientCooldown == 0;
        refused += using ? 0 : 1;
        usingShield = using;
    }

    private static final int ON_PLAYER = 1;
    private static final int ON_BLOCK = 2;

    /** The left button, the crosshair and the drop key of {@link #clicks}; true if it threw the stack in hand away. */
    private boolean leftButton(long at) {
        if (missTime > 0) {
            missTime--;
        }
        if (cl.nextInt(5) == 0) {
            crosshair = cl.nextInt(3);
        }
        // Clicks of a fight, some of them held for a dig; a butterfly click lets go and presses within a tick.
        if (!leftKey ? cl.nextInt(3) == 0 : crosshair != ON_BLOCK && cl.nextInt(2) == 0 || cl.nextInt(12) == 0) {
            leftKey = !leftKey;
            leftClicks += leftKey ? 1 : 0;
        } else if (cl.nextInt(4) == 0) {
            leftClicks++;
        }
        if (cl.nextInt(400) != 0) {
            return false;
        }
        sink.clientDigging(at, ConnectionEvents.DIG_DROP_STACK);
        handChanged(at);
        return true;
    }

    /** {@code Minecraft.startAttack}. */
    private void startAttack(long at) {
        if (missTime > 0) {
            return;
        }
        if (crosshair == ON_PLAYER) {
            attack(at);
        } else if (crosshair == ON_BLOCK) {
            startDig(at);
            sink.clientSwing(at);
        } else {
            missTime = 10;
            sink.clientSwing(at);
        }
    }

    private void attack(long at) {
        sendSlot(at, slot);
        attacks++;
        sink.clientAttack(at, TARGET);
        sink.clientSwing(at);
        if (HOTBAR[slot] == ConnectionEvents.USE_BLOCK) {
            toServer.add(new long[] {at, IN_HIT, slot});
        }
    }

    /** {@code MultiPlayerGameMode.startDestroyBlock} on the block it does not hit yet. */
    private void startDig(long at) {
        if (digging) {
            return;
        }
        sendSlot(at, slot);
        digs++;
        digging = true;
        digTicks = 0;
        sink.clientDigging(at, ConnectionEvents.DIG_START);
        sink.digTarget(at, 12, 0, 14, 1, 0, 0);
    }

    /** {@code Minecraft.continueAttack}. */
    private void continueAttack(long at) {
        if (!leftKey) {
            missTime = 0;
        }
        if (missTime > 0 || using) {
            return;
        }
        if (leftKey && crosshair == ON_BLOCK) {
            startDig(at);
            sink.clientSwing(at);
            if (++digTicks > 40) {
                digging = false;
                sink.clientDigging(at, ConnectionEvents.DIG_FINISH);
            }
        } else if (digging && cheat != Cheat.HIT_DIGGING) {
            digging = false;
            sink.clientDigging(at, ConnectionEvents.DIG_ABORT);
        } else if (digging && ++digTicks > 40) {
            digging = false;
            cheatTicks++;
            sink.clientDigging(at, ConnectionEvents.DIG_FINISH);
        }
    }

    /** {@code MultiPlayerGameMode.ensureHasSentCarriedItem}. */
    private void sendSlot(long at, int selected) {
        if (sentSlot != selected) {
            sentSlot = selected;
            sink.clientHeldItemChange(at, selected);
            handChanged(at);
        }
    }

    /** Which ends the server's use of what is in that hand, and with it ViaVersion's shield in the other. */
    private void handChanged(long at) {
        if (!guards) {
            toServer.add(new long[] {at, IN_END, 0});
            deliver(at, KIND_SHIELD, 0, 0, 0);
        }
    }

    /** What the cheat changes before the move; true while it holds the player in the air. */
    private boolean beforeMove(PlayerPhysics client, int forward, int strafe, boolean sprint, boolean slowed) {
        boolean keys = forward != 0 || strafe != 0;
        if (client.onGround) {
            hoverLeft = HOVER_TICKS;
        }
        switch (cheat) {
            case SPEED:
                if (keys && client.onGround) {
                    client.moveSpeed *= 1.35F;
                    cheatTicks++;
                }
                return false;
            case STRAFE:
                if (keys && !client.onGround) {
                    float f = client.yaw * ((float) Math.PI / 180.0F);
                    double sin = VanillaMath.sin(f);
                    double cos = VanillaMath.cos(f);
                    double ix = strafe * cos - forward * sin;
                    double iz = forward * cos + strafe * sin;
                    double speed = Math.sqrt((client.motionX * client.motionX + client.motionZ * client.motionZ)
                            / (ix * ix + iz * iz));
                    client.motionX = ix * speed;
                    client.motionZ = iz * speed;
                    cheatTicks++;
                }
                return false;
            case SILENT_SPRINT:
                if (forward > 0 && !sprint && !slowed && client.onGround) {
                    client.moveSpeed = (float) (0.1D * 1.3D);
                    cheatTicks++;
                }
                return false;
            case HOVER:
            case AIR_GROUND:
                if (!client.onGround && client.motionY < 0.0D && hoverLeft > 0) {
                    hoverLeft--;
                    client.motionY = 0.0D;
                    cheatTicks++;
                    return true;
                }
                return false;
            default:
                return false;
        }
    }

    /** Onto the full block that stopped the move, if there is room above it. */
    private void step(PlayerPhysics client, double bx, double bz) {
        double x = bx + client.wantedX;
        double z = bz + client.wantedZ;
        double y = client.y + 1.0D;
        int cy = (int) Math.floor(y);
        // The cell of the wall: past the box's side in the direction of the move.
        int wx = (int) Math.floor(x + Math.signum(client.wantedX) * 0.3D);
        int wz = (int) Math.floor(z + Math.signum(client.wantedZ) * 0.3D);
        if (y != Math.floor(y) || arena.state(wx, cy - 1, wz) != 1 << 4 || arena.state(wx, cy, wz) != 0
                || arena.state(wx, cy + 1, wz) != 0) {
            return;
        }
        client.x = x;
        client.y = y;
        client.z = z;
        client.onGround = true;
        cheatTicks++;
    }

    /** Down to the floor a block below, at once. */
    private void fastFall(PlayerPhysics client) {
        int cx = (int) Math.floor(client.x);
        int cy = (int) Math.floor(client.y);
        int cz = (int) Math.floor(client.z);
        if (client.y - cy > 0.5D && arena.state(cx, cy, cz) == 0 && arena.state(cx, cy - 1, cz) == 1 << 4) {
            client.y = cy;
            client.onGround = true;
            cheatTicks++;
        }
    }

    private boolean sendSprint(long at, boolean sprint, boolean sent) {
        if (sprint != sent) {
            sink.clientEntityAction(at, sprint ? ConnectionEvents.ACTION_START_SPRINTING
                    : ConnectionEvents.ACTION_STOP_SPRINTING);
            toServer.add(new long[] {at, IN_SPRINT, sprint ? 1 : 0});
        }
        return sprint;
    }

    private boolean sendSneak(long at, boolean sneak, boolean sent) {
        if (lateSneaks == null ? sneak != sent : sneak != sneakTold && lateSneaks.nextInt(3) == 0) {
            sneakTold = sneak;
            sink.clientEntityAction(at, sneak ? ConnectionEvents.ACTION_START_SNEAKING
                    : ConnectionEvents.ACTION_STOP_SNEAKING);
        }
        return sneak;
    }

    /**
     * {@code Entity.isHorizontalCollisionMinor} (1.18+): the move a wall left is within 8 degrees of the keys' direction
     * (both at least {@code 1.0E-5F} squared).
     */
    private static boolean minor(float yaw, int strafe, int forward, double mx, double mz) {
        float f = yaw * ((float) Math.PI / 180.0F);
        double sin = VanillaMath.sin(f);
        double cos = VanillaMath.cos(f);
        double ix = strafe * cos - forward * sin;
        double iz = forward * cos + strafe * sin;
        double inputSq = ix * ix + iz * iz;
        double moveSq = mx * mx + mz * mz;
        if (inputSq < (double) 1.0E-5F || moveSq < (double) 1.0E-5F) {
            return false;
        }
        return Math.acos((ix * mx + iz * mz) / Math.sqrt(inputSq * moveSq)) < (double) 0.13962634F;
    }

    /** The server's ticks up to {@code at}: a transaction each, knockback and hunger now and then. */
    private void serverUntil(long at) {
        while (nextServer <= at) {
            long t = nextServer;
            nextServer += TICK;
            if (--velocityIn <= 0) {
                velocityIn = velocityEvery > 0 ? velocityEvery / 2 + pr.nextInt(velocityEvery) : 40 + r.nextInt(80);
                int vx = (int) (r.nextGaussian() * 0.4D * 8000.0D);
                int vy = (int) (0.36D * 8000.0D);
                int vz = (int) (r.nextGaussian() * 0.4D * 8000.0D);
                velocity(t, vx, vy, vz);
                if (pairShare > 0.0D && pr.nextDouble() < pairShare) {
                    // A second push in the same tick: another attacker's knockback, or an explosion.
                    if (pr.nextBoolean()) {
                        velocity(t);
                    } else {
                        explosion(t);
                    }
                }
            }
            if (explosionEvery > 0 && --explosionIn <= 0) {
                explosionIn = explosionEvery / 2 + pr.nextInt(explosionEvery);
                explosion(t);
                if (pairShare > 0.0D && pr.nextDouble() < pairShare) {
                    if (pr.nextBoolean()) {
                        velocity(t);
                    } else {
                        explosion(t);
                    }
                }
            }
            if (rodEvery > 0 && --rodIn <= 0) {
                rodIn = rodEvery / 2 + pr.nextInt(rodEvery);
                sink.serverRodPull(t);
                // An angler up to 15 blocks away along either axis, a few higher or lower.
                deliver(t, KIND_PULL, pr.nextInt(24_000) - 12_000, pr.nextInt(6_000) - 2_000, pr.nextInt(24_000) - 12_000);
            }
            if (hungerLeft > 0 && --hungerLeft == 0) {
                sink.serverHealth(t, 20.0F, 12);
                deliver(t, KIND_FOOD, 12, 0, 0);
                hungerIn = 300 + r.nextInt(400);
            } else if (hungerLeft == 0 && --hungerIn <= 0) {
                hungerLeft = 60 + r.nextInt(100);
                sink.serverHealth(t, 20.0F, 4);
                deliver(t, KIND_FOOD, 4, 0, 0);
            }
            if (itemUse) {
                serverUse(t);
            }
            short id = tx;
            tx = (short) (tx == Short.MIN_VALUE ? -1 : tx - 1);
            sink.serverTransaction(t, 0, id, false);
            deliver(t, KIND_TX, id, 0, 0);
        }
    }

    /** The server's item use ({@code EntityPlayer.setItemInUse}) and its flag byte, sent when it changed. */
    private void serverUse(long t) {
        while (!toServer.isEmpty() && toServer.peek()[0] < t) {
            long[] p = toServer.poll();
            if (p[1] == IN_SPRINT) {
                serverSprint = p[2] == 1;
            } else if (p[1] == IN_HIT) {
                sink.serverSetSlot(t, 0, 36 + (int) p[2]);
                deliver(t, KIND_STACK, p[2], 0, 0);
            } else if (!guards || p[1] == IN_END || serverCooldown == 0) {
                serverUse = p[1] == IN_USE ? (int) p[2] : ConnectionEvents.USE_NONE;
                serverEating = EAT_TICKS;
            }
        }
        if (guards) {
            wearShield(t);
        }
        // The server ticks its players after it has told what their flags and slots are: those come a tick later. Both
        // sides tick at the same instant here, the client first: another tick lets its next click come in between.
        boolean ate = serverEaten > 0 && --serverEaten == 0;
        if (serverFull > 0 && --serverFull == 0) {
            deliver(t, KIND_HUNGRY, 0, 0, 0);
        }
        if (serverUse == ConnectionEvents.USE_CONSUME && --serverEating < 0) {
            serverEaten = fills ? 2 : 1;
            serverFull = fills ? 15 : 0;
            serverUse = ConnectionEvents.USE_NONE;
            deliver(t, KIND_EATEN, 0, 0, 0);
            sink.serverUseDone(t);
        }
        boolean uses = serverEaten > 0 || serverUse != ConnectionEvents.USE_NONE;
        int flags = (serverSprint ? FLAG_SPRINT : 0) | (uses ? FLAG_USE : 0);
        if (flags != serverFlags) {
            int told = server == 0 ? FLAG_SPRINT | FLAG_USE : flags ^ serverFlags;
            serverFlags = flags;
            if ((told & FLAG_SPRINT) != 0) {
                sink.serverSelfFlags(t, server == 0 ? flags : flags & FLAG_SPRINT);
            }
            if (server != 0 && (told & FLAG_USE) != 0) {
                sink.serverSelfUse(t, (flags & FLAG_USE) != 0 ? ConnectionEvents.USE_FLAG_USING : 0);
            }
            deliver(t, KIND_FLAGS, flags, told, 0);
        }
        if (ate) {
            sink.serverSetSlot(t, 0, 36 + 1);
        }
    }

    /** The shield takes a hit now and then, some of them with an axe. */
    private void wearShield(long t) {
        if (serverCooldown > 0 && --serverCooldown == 0) {
            deliver(t, KIND_COOLDOWN, 0, 0, 0);
        }
        if (serverUse != ConnectionEvents.USE_HELD || cl.nextInt(20) != 0) {
            return;
        }
        sink.serverSlotItem(t, 0, OFFHAND_SLOT, SHIELD << 16);
        sink.serverSetSlot(t, 0, OFFHAND_SLOT);
        if (cl.nextInt(4) == 0) {
            serverUse = ConnectionEvents.USE_NONE;
            serverCooldown = COOLDOWN;
            deliver(t, KIND_COOLDOWN, COOLDOWN, 0, 0);
        }
    }

    /** Another attacker's knockback in this server tick (its own direction, a sprint hit now and then). */
    private void velocity(long t) {
        double h = pr.nextInt(3) == 0 ? 0.6D : 0.4D;
        int vx = (int) (pr.nextGaussian() * h * 8000.0D);
        int vy = (int) ((pr.nextInt(3) == 0 ? 0.46D : 0.36D) * 8000.0D);
        int vz = (int) (pr.nextGaussian() * h * 8000.0D);
        velocity(t, vx, vy, vz);
    }

    /**
     * An {@code S12} for the client, between its transactions when {@link #bracketKnockback}: one flush, so they arrive
     * together (as {@code MovementSimulation} delivers them).
     */
    private void velocity(long t, int vx, int vy, int vz) {
        if (!bracketKnockback) {
            writeVelocity(t, vx, vy, vz);
            deliver(t, KIND_VELOCITY, vx, vy, vz);
            return;
        }
        long when = arrival(t);
        bracket(t, when);
        writeVelocity(t, vx, vy, vz);
        toClient.add(new long[] {when, KIND_VELOCITY, vx, vy, vz});
        bracket(t, when);
    }

    /** A 1.21.9+ server writes it rounded, as the client reads it. */
    private void writeVelocity(long t, int vx, int vy, int vz) {
        if (Protocols.lowPrecisionVelocity(server)) {
            double[] v = rounded(vx / 8000.0D, vy / 8000.0D, vz / 8000.0D);
            sink.serverOwnMotion(t, false, v[0], v[1], v[2]);
        } else {
            sink.serverEntityVelocity(t, SELF, vx, vy, vz);
        }
    }

    private static double[] rounded(double x, double y, double z) {
        double scale = LowPrecisionVelocity.scale(x, y, z);
        return new double[] {LowPrecisionVelocity.component(x, scale), LowPrecisionVelocity.component(y, scale),
            LowPrecisionVelocity.component(z, scale)};
    }

    private void bracket(long t, long when) {
        short id = tx;
        tx = (short) (tx == Short.MIN_VALUE ? -1 : tx - 1);
        sink.serverTransaction(t, 0, id, false);
        toClient.add(new long[] {when, KIND_TX, id, 0, 0});
    }

    /** An explosion's push on the player (TNT or a fireball a few blocks away): up and away, as floats. */
    private void explosion(long t) {
        float ex = (float) (pr.nextGaussian() * 0.5D);
        float ey = (float) (0.1D + pr.nextDouble() * 0.6D);
        float ez = (float) (pr.nextGaussian() * 0.5D);
        sink.serverExplosion(t, ex, ey, ez);
        long when = arrival(t);
        toClient.add(new long[] {when, KIND_EXPLOSION, Float.floatToIntBits(ex), Float.floatToIntBits(ey),
            Float.floatToIntBits(ez)});
        if (bracketKnockback) {
            // OutboundBridge: a transaction after the explosion.
            bracket(t, when);
        }
    }

    /** The end of the uplink stall running at {@code now}, or 0. */
    private long held(long now) {
        if (uplinkStall == 0) {
            return 0;
        }
        if (now >= stallEnd) {
            stallStart = now + (5 + sr.nextInt(20)) * 1_000_000_000L;
            stallEnd = stallStart + uplinkStall;
        }
        return now >= stallStart ? stallEnd : 0;
    }

    private void deliver(long sent, int kind, long a, long b, long c) {
        toClient.add(new long[] {arrival(sent), kind, a, b, c});
    }

    /** When a packet written at {@code sent} reaches the client: after the ping and some jitter, in order. */
    private long arrival(long sent) {
        long when = Math.max(lastDelivery, sent + Math.max(half + jitter(3) + stall(), lossy()));
        lastDelivery = when;
        return when;
    }

    private long jitter(int steps) {
        long jitter = JITTER_STEP * r.nextInt(steps);
        return frameNanos == 0 && !fills ? jitter : 0L;
    }

    /** The first frame at or after {@code due}. */
    private long frame(long due) {
        frameAt = Math.max(frameAt, due - TICK);
        while (frameAt < due) {
            frameAt += (long) (frameNanos * (0.85D + 0.3D * sr.nextDouble()));
        }
        return frameAt;
    }

    /** The delay of a packet on {@link #lossyLine}, or 0. */
    private long lossy() {
        if (!lossyLine) {
            return 0L;
        }
        return (110_000L + sr.nextInt(80_000) + (sr.nextInt(100) < 3 ? 450_000L : 0L)) * 1_000L;
    }

    private long stall() {
        return stalls && or.nextInt(80) == 0 ? (100 + or.nextInt(300)) * 1_000_000L : 0L;
    }
}
