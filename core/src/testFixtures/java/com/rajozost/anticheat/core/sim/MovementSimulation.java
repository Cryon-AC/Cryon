package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.movement.MoveFixTracker;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.util.Angles;

import java.util.Random;

/**
 * Tick-stepped simulation of one 1.8.9 client walking around a small world, for the movement checks end to end
 * (trace format, {@code PlayerContext}, PredictionA's queue and drain): the client's movement is {@link PlayerPhysics}
 * (the 1.8.9 movement code the predictor also uses) with random keys, jumps, sprint, sneak and now and then the
 * inventory open (no keys then); it sends what {@code EntityPlayerSP.onUpdateWalkingPlayer} sends (sprint and sneak
 * actions, the position only after a move over 0.03 or every 20 ticks, the look every tick). The server writes one
 * transaction per tick, which reaches the client after a ping of 50-200 ms with jitter (as does its knockback; the client's packets
 * reach the server after the same), and every cell of the world (air too) as a
 * {@code traceBlock} record.
 * A {@link Cheat} changes what the client does. Deterministic for a seed.
 *
 * <p>The world: a stone floor (y 63) of 48 x 48 blocks with single blocks and low walls on it (y 64), and a raised
 * plateau (y 64-66) with a one-block staircase up to it, so the player falls three blocks when it walks off.
 *
 * <p>{@link #hub}: the server is a lobby with a double-jump plugin. It lets the player fly ({@code S39} allowFlying)
 * while it stands on the ground; the client toggles the flight with a double tap of jump ({@code C13}), and the plugin
 * answers by taking the flight away again ({@code S39} without flying and allowFlying) and launching the player
 * ({@code S12}). Now and then the client toggles the flight first and flies a while before the plugin's answer arrives,
 * and lands while still flying ({@code C13} stop). Even seeds are hungry (food 4): the client sprints only while it holds
 * allowFlying ({@code EntityPlayerSP.onLivingUpdate}: {@code food > 6 || capabilities.allowFlying}).
 */
public final class MovementSimulation {

    public enum Cheat {
        NONE,
        /** 10 % more on the ground (Speed "Ground"). */
        SPEED,
        /** Hovers instead of falling (Fly "AirWalk"/"Glide 0"). */
        FLY,
        /** Reports on-ground in every falling tick (NoFall "Spoof"). */
        NOFALL,
        /** Steps up a full block without a jump (Step 1.0). */
        STEP,
        /** Keeps walking and jumping with the inventory open (InvMove). */
        INVMOVE,
        /** Sprints in every direction (OmniSprint). */
        OMNI_SPRINT,
        /** Jumps 0.5 instead of 0.42 (HighJump). */
        HIGHJUMP,
        /** Walks on water as on a floor (Jesus "Solid"). */
        JESUS,
        /** Climbs ladders at 0.3 per tick instead of 0.2 (FastLadder). */
        FASTLADDER,
        /** Takes no knockback (Velocity 0 %). */
        VELOCITY,
        /** Runs its ticks 10 % fast (Timer 1.1). */
        TIMER,
        /** Runs its ticks 1 % fast (a slow timer). */
        TIMER_SLOW,
        /** Blocks with the sword at full speed and sprinting (NoSlow). */
        NOSLOW,
        /** Ignores cobwebs (NoWeb). */
        NOWEB,
        /** Falls at most 0.05 per tick (Glide). */
        GLIDE,
        /** Jumps again in the air (AirJump). */
        AIRJUMP,
        /** Walks through walls on the ground (Phase). */
        PHASE,
        /** Climbs walls at 0.2 per tick (Spider). */
        SPIDER,
        /** Keeps sprinting with 6 or less food after a double jump took the flight away (a hub's NoHunger/Sprint). */
        HUNGRY_SPRINT,
        /** Turns the sprint off for 1-3 ticks now and then with W held, then on again (Sprint Reset NoStop). */
        NO_STOP
    }

    public static final int SELF = 1;
    /** Places the client walks to now and then: the pool, the ladder, the stairs, the patch of floors. */
    private static final double[] GOALS = {-10.0, -10.0, 8.5, 10.5, 8.5, 12.5, 10.0, -10.0};
    private static final long TICK = 50_000_000L;
    private static final int SIZE = 24;
    private static final int STONE = 1 << 4;
    private static final int WATER = 9 << 4;
    /** A ladder facing west (on the plateau's west face). */
    private static final int LADDER = 65 << 4 | 4;
    private static final int MIN_Y = 60;
    private static final int MAX_Y = 66;

    private final ConnectionEvents sink;
    private final Cheat cheat;
    private final Random r;
    private final int ticks;
    /** Ticks the client spent in water and on the ladder. */
    public int waterTicks;
    public int ladderTicks;
    /** Teleports the client took. */
    public int teleports;
    /** Ticks the client blocked with its sword. */
    public int usingTicks;
    /** Velocity cheat: share of the knockback's horizontal and vertical motion the client takes (1: vanilla). */
    public double velocityHorizontal = 1.0D;
    public double velocityVertical = 1.0D;
    /**
     * Velocity cheat (red team, decided with its own random numbers so the vanilla walk is unchanged): the share above
     * is taken only on this share of the knockbacks ("Chance"), only when the knockback finds the client on the ground
     * ("only ground"), and with a sneak sent for the knockback tick alone without sneaking (the checks cannot judge an
     * edge-sneaking player's horizontal move).
     */
    public double velocityChance = 1.0D;
    public boolean velocityGroundOnly;
    public boolean velocitySneakTap;
    /** Velocity cheat: the share above only when the knockback finds the client in the air. */
    public boolean velocityAirOnly;
    /** Knockbacks the client cut. */
    public int knockbacksCut;
    /**
     * Velocity cheat, delayed (tick, delay and hurt-time modes): the knockback tick takes the whole
     * knockback, and the share above is taken off the motion at the start of the tick this many ticks after it (0: in
     * the knockback tick, as the packet arrives), for {@link #velocityCutTicks} ticks in a row; the vertical share only
     * while the motion still rises.
     */
    public int velocityDelayTicks;
    public int velocityCutTicks = 1;
    /** Knockback Delay: holds the {@code S12} and everything after it this long, on this share of the knockbacks. */
    public double kbHoldMs;
    public double kbHoldChance = 1.0D;
    /**
     * Transaction delay (the transaction modes of 2024-26 clients): the {@code S12} is taken at once (with the cut
     * above), but the transaction answers after it are held this long, on this share of the knockbacks, then sent at
     * once in order; the moves go on meanwhile. The server cannot tell when the knockback arrived.
     */
    public double txHoldMs;
    public double txHoldChance = 1.0D;
    /** Transaction answers held by {@link #txHoldMs}. */
    public int txHeld;
    /**
     * Velocity cheat, turned (Strafe/Reverse modes): in the delayed cut's ticks ({@link #velocityDelayTicks}), the
     * horizontal motion turned this many degrees towards the client's own look (180: reversed), its length kept.
     */
    public double velocityTurn;
    /**
     * Velocity cheat only where a model is least sure: the cut above only for knockbacks that find the client in one of
     * these places ({@link #WHERE_LIQUID}...; 0: everywhere).
     */
    public int velocityWhere;
    public static final int WHERE_LIQUID = 1;
    public static final int WHERE_LADDER = 2;
    public static final int WHERE_WEB = 4;
    /** A solid block next to the feet or the head, or a horizontal collision in the last tick. */
    public static final int WHERE_WALL = 8;
    /** A solid block within two blocks over the head. */
    public static final int WHERE_CEILING = 16;
    /** Knockbacks that found the client where {@link #velocityWhere} cuts. */
    public int whereKnockbacks;
    /**
     * Jump reset module: jumps (W held, sprinting) in the tick the knockback arrives when on the ground, on this share
     * of them; {@link #jumpNoise}: presses jump at random in this share of the ground ticks in a fight (the 30 ticks
     * after a knockback), so that some resets come early.
     */
    public double jumpResetChance;
    public double jumpNoise;
    /**
     * A transaction right before and right after each hit's {@code S12} in the same flush, as the plugin's
     * {@code OutboundBridge} writes them (VelocityE/I place the knockback's tick by them). Off: only the server tick's
     * transaction, as the simulator baseline was recorded.
     */
    public boolean bracketKnockback;

    /**
     * The server finishes a meal at the 32nd flying packet, as it does, and not 32 of its own ticks after it read the
     * {@code C08}. Off, so the seeds the tests kept go on to the same places.
     */
    public boolean mealsByPacket;
    /** Knockbacks taken, those the client was on the ground for, and those it jump-reset. */
    public int knockbacksTaken;
    public int groundKnockbacks;
    public int jumpResets;
    /**
     * Timer around knockback: the {@link #kbTimerTicks} ticks after a knockback run at {@link #kbTimerSpeed} (below 1:
     * slow), then the time lost is made up at {@link #kbTimerCatchUp} (0: never).
     */
    public double kbTimerSpeed = 1.0D;
    public int kbTimerTicks;
    public double kbTimerCatchUp;
    /**
     * The server's knockback ({@code EntityLivingBase.knockBack}: half the motion kept, {@link #kbHorizontal} away,
     * {@link #kbVertical} up, at most {@link #kbVerticalLimit}); a knockback plugin on a kit or HCF server changes the
     * three. {@link #kbFromFront}: the attacker stands where the client looks (a duel), so the knockback points back
     * along its yaw. {@link #kbSprintShare}: share of sprint hits, 0.5 more along the attacker's look and 0.1 up after
     * the limit ({@code EntityPlayer.attackTargetEntityWithCurrentItem}): 0.46 up on the ground.
     */
    public double kbHorizontal = 0.4D;
    public double kbVertical = 0.4D;
    public double kbVerticalLimit = 0.4D;
    public boolean kbFromFront;
    public double kbSprintShare;
    /**
     * Burning: every this many ticks (0: never) a damage tick without an attacker. {@code attackEntityFrom} marks the
     * velocity changed for every damage but drowning, so the tracker sends the server's own motion of the player
     * ({@link #serverMotion}), no knockback.
     */
    public int fireEvery;
    /**
     * A Punch bow shot at itself: every this many ticks (0: never) the arrow lands on the shooter. The knockback has no
     * direction (shooter = target: a random one, {@code attackEntityFrom}), Punch adds {@link #selfPunchLevel} x 0.6
     * along the arrow and 0.1 up; the server keeps that motion (only a melee hit's is taken back).
     */
    public int selfPunchEvery;
    public int selfPunchLevel = 2;
    /** Fire ticks and self-punches sent. */
    public int fireTicks;
    public int selfPunches;
    /**
     * Velocity cheat: on a knockback that lifts it to the jump height or above on the ground, adds up to this much of a
     * sprint jump's 0.2 along the yaw without jumping, where it cuts the knockback (0: off).
     */
    public double velocityPhantomJump;
    /** Phantom jump: knockbacks cut and the sum of the shares of their horizontal knockback taken away. */
    public int phantomCuts;
    public double phantomRemoved;
    private final Random kr;
    private double srvMotionX;
    private double srvMotionY;
    private double srvMotionZ;
    private boolean phantomNow;
    private boolean delayedCut;
    private double txHoldUntil;
    private final short[] heldTx = new short[256];
    private int heldHead;
    private int heldSize;
    /** Ticks a delayed cut was applied in. */
    public int delayedCuts;
    /** Ticks between two hits on the client: {@link #hitMin} plus up to {@link #hitRange} (a duel: about 12-24). */
    public int hitMin = 80;
    public int hitRange = 120;
    /** Sneak cheat: the ground move while sneaking scaled by this (1: vanilla). */
    public double sneakSpeed = 1.0D;
    /** Sneak cheat: sneaks for this share of the time (0: the random walk's own). */
    public double sneakShare;
    /** Speed cheat: the ground move scaled by this every tick (1: vanilla). */
    public double groundSpeed = 1.0D;
    /** Branch cheat: where {@link #branchSpeed} applies (0: nowhere; {@code BRANCH_*}). */
    public int branch;
    /** Branch cheat: the move in {@link #branch} scaled by this (1: vanilla); vertical up a ladder, else horizontal. */
    public double branchSpeed = 1.0D;
    /** Ticks the branch cheat applied in. */
    public int branchTicks;
    /** In water (the tick's start). */
    public static final int BRANCH_WATER = 1;
    /** Climbing a ladder (up only). */
    public static final int BRANCH_LADDER = 2;
    /** Started the tick in a cobweb. */
    public static final int BRANCH_WEB = 3;
    /** On the ground on soul sand. */
    public static final int BRANCH_SOUL_SAND = 4;
    /** On the ground on ice or packed ice. */
    public static final int BRANCH_ICE = 5;
    /** On the ground on slime. */
    public static final int BRANCH_SLIME = 6;
    /** In lava ({@link #lavaPool}). */
    public static final int BRANCH_LAVA = 7;
    /** The pool is still lava instead of water (red team: lava branches). */
    public boolean lavaPool;
    /** The ladder up the plateau is vines instead (red team: FastLadder on vines). */
    public boolean vines;
    /** AntiHunger/NoGround: the share of on-ground ticks reported in the air, position as is (0: vanilla). */
    public double noGroundChance;
    /** Ticks noGroundChance reported in the air. */
    public int noGroundTicks;
    /** Jesus "Solid" on a share of the ticks at the water's surface: held on it, on-ground (0: vanilla). */
    public double jesusChance;
    /** Ticks jesusChance held the client on the water. */
    public int jesusTicks;
    /** Ticks a screen stays open and ticks between two (0: 20-39 and 60-139); 1 and 1: open, close, open, ... */
    public int screenTicks;
    public int screenGap;
    /** Omission cheat: every this many ticks a moved position is sent look-only (0: never). */
    public int omitEvery;
    /** Burst cheat: stops the keys for 4 ticks every this many (0: never), so that the client leaves positions out. */
    public int pauseEvery;
    /** Burst cheat: blocks added along the look to the first position sent after one left out (0: none). */
    public double burst;
    /** Burst cheat: the first position after that one (0), the second (1) and so on. */
    public int burstAt;
    private int sentSince;
    /** Burst cheat: only within a block of water. */
    public boolean burstNearWater;
    /** Burst cheat: only after a tick a wall stopped (pressed into it), and only through the wall (Phase). */
    public boolean burstWall;
    private boolean wallLast;
    /** Bursts sent. */
    public int bursts;
    /**
     * Phase cheats: a row of thin blocks (panes, iron bars, fences, walls, a fence gate, doors) across the open ground
     * north of the spawn. Off: the world is as before.
     */
    public boolean thinWalls;
    /** HClip: on a tick after a block stopped it, moves this far along the look through it, to a clear end (0: never). */
    public double clip;
    /** HClip only through shapes that are not full cubes (panes, bars, fences, gates, doors). */
    public boolean clipThin;
    /** HClip only on the first position after left-out ones (Blink: the positions in between withheld). */
    public boolean clipAfterOmitted;
    /** NoClip creep: on a tick a block stopped the move, this much further into it (0: never). */
    public double creep;
    /**
     * VClip: a stone ceiling over the spawn (y 66), and on the ground under it, this far straight up through it to a
     * clear end, once a run (0: never; no ceiling).
     */
    public double vclip;
    /** Clips (HClip, VClip) and creeps sent. */
    public int clips;
    private final BoxList clipBoxes = new BoxList();
    private boolean vclipped;
    private boolean omittedLast;
    /** A stone ceiling two blocks over every open floor at y 64 (head-hitters everywhere). */
    public boolean ceiling;
    /** With {@link #ceiling}: only over stripes this many blocks wide (along x; 0: everywhere)... */
    public int ceilingStripe;
    /** ...with this many open blocks between them. */
    public int ceilingGap;
    /** Holds the jump key in every tick a screen or pause does not release it. */
    public boolean holdJump;
    /**
     * NoJumpDelay: the held key jumps again at most this many ticks after the last jump ({@code jumpTicks} capped
     * before every tick; 0 or 1: at the first tick on the ground; -1: vanilla).
     */
    public int noJumpDelay = -1;
    /** NoJumpDelay with a random delay: each jump draws the next cap from {@link #noJumpDelay} to this. */
    public int noJumpDelayMax = -1;
    private int jumpCap;
    /**
     * A hand mashing space (0: off): the key up for the one tick after each jump and down again, so every jump comes at
     * the first tick on the ground; after this many jumps the key stays up for {@link #tapPause} ticks.
     */
    public int tapBurst;
    public int tapPause;
    private int tapsDone;
    private int tapPauseLeft;
    private boolean tapRelease;
    /** {@link #tapHand}: ms from press to press (0: off) and how uneven. */
    private double tapMean;
    private double tapCv;
    private Random tapRandom;
    /** When the key goes up and down again, ms. */
    private double tapUp;
    private double tapDown;
    /** NoFall cheat: once per fall of over 3 blocks one tick is sent look-only with on-ground (a packet NoFall). */
    public boolean noFallOmit;
    /** NoFall "Packet": once per fall of over 3 blocks one tick claims on-ground with its position sent as is. */
    public boolean noFallOnce;
    /** The share of falls over 3 blocks noFallOmit/noFallOnce spoof (1: every fall). */
    public double noFallChance = 1.0D;
    /** noFallOmit/noFallOnce: ticks after a spoof before the next fall may be spoofed (0: none; a "smart" NoFall). */
    public int noFallCooldown;
    private int noFallClock;
    private int lastNoFallSpoof = Integer.MIN_VALUE / 2;
    /** Falls over 3 blocks seen by noFallOmit/noFallOnce, spoofed or not. */
    public int noFallFalls;
    /** Spoofed falls (noFallOmit, noFallOnce). */
    public int noFallSpoofs;
    private double fallFrom = Double.NaN;
    private boolean fallSpoofed;
    private final int[] cells = new int[(2 * SIZE) * (2 * SIZE) * (MAX_Y - MIN_Y + 1)];
    /**
     * Motion cheat (red team, ai:claude-2): where {@link #motionBranch} applies at the tick's start, the motion right
     * before the move is scaled by {@link #motionScale} (horizontal; vertical for {@code MOTION_LADDER}), as a cheat
     * that sets the motion does: the move, the collisions and the friction after it stay the 1.8.9 client's.
     */
    public int motionBranch;
    public double motionScale = 1.0D;
    /** Ticks the motion cheat applied in. */
    public int motionTicks;
    /** An item in use (sword block, food, bow): NoSlow. */
    public static final int MOTION_USING = 1;
    /** In the air from start to end (not in a liquid, a web or on a ladder): AirSpeed/Strafe. */
    public static final int MOTION_AIR = 2;
    /** The tick the jump starts on the ground: a bhop boost. */
    public static final int MOTION_JUMP = 3;
    /** Sneaking on the ground: a sneak speed. */
    public static final int MOTION_SNEAK = 4;
    /** Glide: the downward motion right before the move in the air shortened by this share (0: vanilla). */
    public double fallSlow;
    /** HighJump: added to the motion of the jump tick (0: vanilla). */
    public double jumpExtra;
    /** Spider: pressed into a wall (not on a ladder) with a key held, the motion up is at least this (0: vanilla). */
    public double wallClimb;
    /** Jesus/Dolphin: added upwards to the motion in water each tick (0: vanilla). */
    public double waterLift;
    /** Damage boost: added along the keys' direction in the {@link #hurtBoostTicks} ticks from a knockback (0: none). */
    public double hurtBoost;
    public int hurtBoostTicks = 10;
    private int sinceKb = Integer.MAX_VALUE / 2;
    /** Slime bounce: added upwards to the motion of a tick that starts bouncing off slime (0: vanilla). */
    public double slimeBounce;
    /** FastLadder down: added downwards to the motion on a ladder or vine while sliding down (0: vanilla). */
    public double ladderDrop;
    /** Jesus in lava: added upwards to the motion in lava each tick (0: vanilla). */
    public double lavaLift;
    /** Strafe: in the air with a key held, the motion turned towards the keys' direction by up to this many degrees. */
    public double strafeDeg;
    /** Ticks strafeDeg turned the motion in. */
    public int strafeTicks;
    /** LowHop: taken off the motion up of the jump tick (0: vanilla). */
    public double jumpLow;
    /** FastFall/ReverseStep: added downwards to the falling motion in the air each tick (0: vanilla). */
    public double fallFast;
    /** Step: the share of ticks pressed into a 1-block wall on the ground (room above) that step onto it (0: vanilla). */
    public double stepChance;
    /** Wall contacts stepChance could step (stepped or not) and the steps it made. */
    public int stepContacts;
    public int steps;
    private final Random xr;
    /** Sprint while sneaking: the share of sneaking ticks with W held where the sprint stays on (0: vanilla). */
    public double sneakSprint;
    /** Sprint while using an item: the share of ticks with W held and the item in use where the sprint stays on. */
    public double itemSprint;
    /** Ticks with the item in use and the sprint kept on (itemSprint). */
    public int itemSprintTicks;
    /** Sprint while sneaking, toggled: the sprint reported on and off every tick, the modifier kept (red team). */
    public boolean sneakSprintToggle;
    private boolean toggling;
    /** Ticks of sneakSprintToggle. */
    public int toggleTicks;
    /** Ticks sneaking with the sprint kept on (sneakSprint). */
    public int sneakSprintTicks;
    /** Ticks a vertical motion cheat applied in. */
    public int verticalTicks;
    /**
     * Rides (0: none): in its first tick and this many ticks after each ride the server puts the player on a pig
     * somewhere else for 1-4 s and then removes the pig ({@code S13}) without another word, as a 1.8.8 server does when
     * a vehicle dies. The client puts the player on top of it ({@code World.removeEntity}) and walks on from there.
     */
    public int rideEvery;
    /** Rides ended. */
    public int rides;
    /**
     * A fight beside the walk: swings at an opponent next to it and hits every this many ticks (0: nobody there), not
     * with a screen open or an item in use. A hit while sprinting takes 40 % off the motion
     * ({@code EntityPlayer.attackTargetEntityWithCurrentItem}); the sprint key is held, so the sprint goes on.
     */
    public int hitEvery;
    /**
     * KillAura with silent rotations in that fight: the server sees the camera's yaw turned by a sweep of about this many
     * degrees a tick, and by a snap to another target now and then (0: the camera's). The player aims at nothing, so the
     * camera itself turns a tenth as much.
     */
    public double auraTurn;
    /**
     * That aura's "movement fix": the keys turned back to the nearest of the eight directions, so that the client still
     * walks where its camera points.
     */
    public boolean moveFix;
    /**
     * Criticals by mini jumps: on the ground, a motion up of this much instead of a jump, and the hit once it falls (0:
     * none).
     */
    public double hopMotion;
    /** Hits on the opponent, and those out of a mini jump. */
    public int hits;
    public int hopHits;
    private static final int OPPONENT = 7;
    private float auraOffset;
    private boolean hopping;
    private double lastRise;
    private final PlayerPhysics dry = new PlayerPhysics();

    public MovementSimulation(long seed, int ticks, Cheat cheat, ConnectionEvents sink) {
        this(seed, ticks, cheat, false, sink);
    }

    /** {@code hub}: a lobby with a double-jump plugin (see the class comment). */
    public MovementSimulation(long seed, int ticks, Cheat cheat, boolean hub, ConnectionEvents sink) {
        this.sink = sink;
        this.cheat = cheat;
        this.ticks = ticks;
        this.hub = hub;
        this.hungry = hub && seed % 2 == 0;
        this.r = new Random(seed);
        this.cr = new Random(seed * 31L + 17L);
        this.kr = new Random(seed * 13L + 5L);
        this.xr = new Random(seed * 41L + 29L);
        build(new Random(seed * 7 + 3));
    }

    private final boolean hub;
    /** The cheat's own random numbers (red team knobs). */
    private final Random cr;
    private final boolean hungry;
    /** Double jumps the client made (hub), and ticks it flew. */
    public int doubleJumps;
    public int flyingTicks;
    /** Ticks the client sprinted with allowFlying (and 6 or less food when hungry). */
    public int allowedSprintTicks;

    private void build(Random w) {
        for (int x = -SIZE; x < SIZE; x++) {
            for (int z = -SIZE; z < SIZE; z++) {
                for (int y = MIN_Y; y <= 63; y++) {
                    set(x, y, z, STONE);
                }
                if (x >= -14 && x <= -6 && z >= -14 && z <= -6) {
                    // A pool three blocks deep.
                    for (int y = 61; y <= 63; y++) {
                        set(x, y, z, WATER);
                    }
                    continue;
                }
                boolean edge = x == -SIZE || z == -SIZE || x == SIZE - 1 || z == SIZE - 1;
                if (edge) {
                    for (int y = 64; y <= 66; y++) {
                        set(x, y, z, STONE);
                    }
                    continue;
                }
                if (x >= 8 && x <= 16 && z >= 8 && z <= 16) {
                    // The plateau, three blocks high.
                    for (int y = 64; y <= 66; y++) {
                        set(x, y, z, STONE);
                    }
                    continue;
                }
                if (x == 7 && z == 10) {
                    // A ladder up the plateau.
                    for (int y = 64; y <= 66; y++) {
                        set(x, y, z, LADDER);
                    }
                    continue;
                }
                if (z == 12 && x >= 5 && x <= 7) {
                    // A staircase up to it.
                    for (int y = 64; y <= 64 + (x - 5); y++) {
                        set(x, y, z, STONE);
                    }
                    continue;
                }
                if (x >= 6 && x <= 14 && z >= -14 && z <= -6) {
                    // A patch of floors: ice, packed ice, soul sand, slime, and single cobwebs, slabs, stairs, fences.
                    int kind = ((x - 6) / 3) + 3 * ((z + 14) / 3);
                    int[] floors = {79 << 4, 174 << 4, 88 << 4, 165 << 4, 1 << 4, 79 << 4, 88 << 4, 1 << 4, 1 << 4};
                    set(x, 63, z, floors[kind]);
                    if (z <= -12 && x % 2 == 0) {
                        // Head-hitters: a ceiling two blocks above the floor.
                        set(x, 66, z, 1 << 4);
                    }
                    double q = w.nextDouble();
                    if (q < 0.05) {
                        set(x, 64, z, 30 << 4);
                    } else if (q < 0.12) {
                        set(x, 64, z, 44 << 4);
                    } else if (q < 0.17) {
                        set(x, 64, z, 53 << 4 | w.nextInt(4));
                    } else if (q < 0.20) {
                        set(x, 64, z, 85 << 4);
                    } else if (q < 0.23) {
                        set(x, 64, z, 78 << 4 | w.nextInt(3));
                    }
                    continue;
                }
                if (Math.abs(x) <= 2 && Math.abs(z) <= 2) {
                    continue; // the spawn
                }
                double p = w.nextDouble();
                if (p < 0.04) {
                    set(x, 64, z, STONE);
                } else if (p < 0.05) {
                    set(x, 64, z, STONE);
                    set(x, 65, z, STONE);
                }
            }
        }
    }

    /** The {@link #thinWalls} row: z = 4, x -7..7, two high, one kind per column (the doors closed, both halves). */
    private void thinRow() {
        int[] kinds = {102, 101, 85, 113, 139, 107, 64, 160, 102, 101, 85, 139, 71, 107, 102};
        for (int x = -7; x <= 7; x++) {
            int id = kinds[x + 7];
            if (id == 64 || id == 71) {
                set(x, 64, 4, id << 4 | 1);
                set(x, 65, 4, id << 4 | 8);
            } else if (id == 107) {
                set(x, 64, 4, id << 4);
            } else {
                set(x, 64, 4, id << 4);
                set(x, 65, 4, id << 4);
            }
        }
    }

    /** True if the player's box at {@code x, y, z} overlaps no collision box (strictly, as the client collides). */
    private boolean boxClear(double x, double y, double z) {
        return !boxHits(x, y, z, false);
    }

    /**
     * True if the box at {@code x, y, z} overlaps a collision box (only of a non-full block if {@code thin}); with
     * {@code deep}, by at least 0.05 on every axis (a pass through it, not a shaved corner).
     */
    private boolean boxHits(double x, double y, double z, boolean thin) {
        return boxHits(x, y, z, thin, 0.0D);
    }

    private boolean boxHits(double x, double y, double z, boolean thin, double deep) {
        double h = 0.30000001192092896D;
        double minX = x - h;
        double maxX = x + h;
        double maxY = y + 1.7999999523162842D;
        double minZ = z - h;
        double maxZ = z + h;
        for (int bx = fl(minX); bx <= fl(maxX); bx++) {
            for (int by = fl(y) - 1; by <= fl(maxY); by++) {
                for (int bz = fl(minZ); bz <= fl(maxZ); bz++) {
                    int st = world.state(bx, by, bz);
                    if (st <= 0 || thin && BlockShapes.fullCube(st >>> 4)) {
                        continue;
                    }
                    clipBoxes.clear();
                    BlockShapes.collect(world, bx, by, bz, minX, y, minZ, maxX, maxY, maxZ, clipBoxes);
                    for (int k = 0; k < clipBoxes.size(); k++) {
                        if (Math.min(maxX, clipBoxes.maxX(k)) - Math.max(minX, clipBoxes.minX(k)) >= deep
                                && Math.min(maxY, clipBoxes.maxY(k)) - Math.max(y, clipBoxes.minY(k)) >= deep
                                && Math.min(maxZ, clipBoxes.maxZ(k)) - Math.max(minZ, clipBoxes.minZ(k)) >= deep) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * True if a box on the straight line between the two positions (not at either end) goes at least 0.05 into a
     * collision box on every axis: through it, not past a corner within the client's own 0.03 left-out slack.
     */
    private boolean lineHits(double x0, double y0, double z0, double x1, double y1, double z1, boolean thin) {
        for (int k = 1; k < 40; k++) {
            double f = k / 40.0D;
            if (boxHits(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, z0 + (z1 - z0) * f, thin, 0.05D)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True if every way {@code moveEntity} could take the box from {@code x, y, z} to {@code nx, y, nz} in one tick
     * goes through a collision box (by 0.05 or more): x then z, and on the ground each step lift up to 0.6.
     */
    private boolean blocked(double x, double y, double z, double nx, double nz, boolean ground) {
        for (int k = 0; k <= (ground ? 12 : 0); k++) {
            double h = k * 0.05D;
            boolean hit = k > 0 && (lineHits(x, y, z, x, y + h, z, clipThin) || boxHits(x, y + h, z, clipThin, 0.05D))
                    || lineHits(x, y + h, z, nx, y + h, z, clipThin) || boxHits(nx, y + h, z, clipThin, 0.05D)
                    || lineHits(nx, y + h, z, nx, y + h, nz, clipThin) || boxHits(nx, y + h, nz, clipThin, 0.05D)
                    || k > 0 && lineHits(nx, y + h, nz, nx, y, nz, clipThin);
            if (!hit) {
                return false;
            }
        }
        return true;
    }

    /** The places of {@link #velocityWhere} the client is in now (bits). */
    private int where(PlayerPhysics p) {
        int in = 0;
        if (p.inWater || p.inLava) {
            in |= WHERE_LIQUID;
        }
        if (p.onLadder) {
            in |= WHERE_LADDER;
        }
        if (p.inWeb) {
            in |= WHERE_WEB;
        }
        int fx = fl(p.x);
        int fy = fl(p.y);
        int fz = fl(p.z);
        boolean wall = p.collidedHorizontally;
        for (int dx = -1; dx <= 1 && !wall; dx++) {
            for (int dz = -1; dz <= 1 && !wall; dz++) {
                if ((dx != 0 || dz != 0) && (world.state(fx + dx, fy, fz + dz) == STONE
                        || world.state(fx + dx, fy + 1, fz + dz) == STONE)) {
                    wall = true;
                }
            }
        }
        if (wall) {
            in |= WHERE_WALL;
        }
        if (world.state(fx, fy + 2, fz) != 0 || world.state(fx, fy + 3, fz) != 0) {
            in |= WHERE_CEILING;
        }
        return in & velocityWhere;
    }

    /** Once per fall over 3 blocks: true if noFallChance spoofs this one. */
    private boolean spoofThisFall() {
        fallSpoofed = true;
        noFallFalls++;
        if (noFallChance < 1.0D && xr.nextDouble() >= noFallChance
                || noFallClock - lastNoFallSpoof < noFallCooldown) {
            return false;
        }
        lastNoFallSpoof = noFallClock;
        noFallSpoofs++;
        return true;
    }

    /** Space tapped by a hand at its own pace: {@code mean} ms from press to press, log-normal. */
    public void tapHand(double mean, double cv, long seed) {
        tapMean = mean;
        tapCv = cv;
        tapRandom = new Random(seed);
    }

    /** Whether the tapping hand ({@link #tapMean}) has the key down at {@code ms}. It holds it about half the time. */
    private boolean tapped(double ms) {
        while (ms >= tapDown) {
            double sigma = Math.sqrt(Math.log(1.0D + tapCv * tapCv));
            double interval = tapMean * Math.exp(sigma * tapRandom.nextGaussian() - sigma * sigma / 2.0D);
            tapUp = tapDown + interval * (0.35D + 0.2D * tapRandom.nextDouble());
            tapDown += interval;
        }
        return ms < tapUp;
    }

    /** Sets the motion cheats' change to the motion before the move ({@link PlayerPhysics#corrX}), from a dry run. */
    private void motionCheat(PlayerPhysics p, int forward, int strafe, boolean jump, boolean sneak, boolean slowed) {
        boolean h = motionBranch != 0 && motionScale != 1.0D;
        if (!h && fallSlow == 0.0D && jumpExtra == 0.0D && wallClimb == 0.0D && waterLift == 0.0D && strafeDeg == 0.0D
                && jumpLow == 0.0D && fallFast == 0.0D && lavaLift == 0.0D
                && slimeBounce == 0.0D && ladderDrop == 0.0D
                && hurtBoost == 0.0D) {
            return;
        }
        boolean wasGround = p.onGround;
        boolean wasWall = p.collidedHorizontally;
        boolean liquid = p.inWater || p.inLava || p.inWeb || p.onLadder;
        dry.copyFrom(p);
        dry.tick(world, forward, strafe, jump, slowed);
        double wx = dry.wantedX;
        double wy = dry.wantedY;
        double wz = dry.wantedZ;
        boolean jumped = wasGround && wy > 0.4D && !liquid;
        if (h) {
            boolean in;
            switch (motionBranch) {
                case MOTION_USING: in = slowed; break;
                case MOTION_AIR: in = !wasGround && !dry.onGround && !liquid && !dry.inWater && !dry.onLadder; break;
                case MOTION_JUMP: in = jumped; break;
                case MOTION_SNEAK: in = wasGround && sneak; break;
                default: in = false;
            }
            if (in) {
                motionTicks++;
                p.corrX = wx * (motionScale - 1.0D);
                p.corrZ = wz * (motionScale - 1.0D);
            }
        }
        if (strafeDeg > 0.0D && !wasGround && !dry.onGround && !liquid && !dry.inWater && !dry.onLadder
                && (forward != 0 || strafe != 0)) {
            // EntityLivingBase.moveFlying's direction for the keys, the move's length kept.
            double a = Math.toRadians(p.yaw);
            double kx = strafe * Math.cos(a) - forward * Math.sin(a);
            double kz = forward * Math.cos(a) + strafe * Math.sin(a);
            double len = Math.sqrt(wx * wx + wz * wz);
            if (len > 0.01D) {
                double turn = Math.atan2(kz, kx) - Math.atan2(wz, wx);
                turn = Math.atan2(Math.sin(turn), Math.cos(turn));
                double max = Math.toRadians(strafeDeg);
                turn = Math.max(-max, Math.min(max, turn));
                if (turn != 0.0D) {
                    double c = Math.cos(turn);
                    double sn = Math.sin(turn);
                    p.corrX += wx * c - wz * sn - wx;
                    p.corrZ += wx * sn + wz * c - wz;
                    strafeTicks++;
                }
            }
        }
        if (hurtBoost > 0.0D && sinceKb < hurtBoostTicks && (forward != 0 || strafe != 0)) {
            double a = Math.toRadians(p.yaw);
            double kx = strafe * Math.cos(a) - forward * Math.sin(a);
            double kz = forward * Math.cos(a) + strafe * Math.sin(a);
            double len = Math.sqrt(kx * kx + kz * kz);
            p.corrX += kx / len * hurtBoost;
            p.corrZ += kz / len * hurtBoost;
            motionTicks++;
        }
        double cy = 0.0D;
        if (fallFast > 0.0D && !wasGround && !liquid && !dry.inWater && wy < 0.0D) {
            cy = -fallFast;
        }
        if (jumpLow > 0.0D && jumped) {
            cy = -jumpLow;
        }
        if (fallSlow > 0.0D && !wasGround && !liquid && !dry.inWater && wy < 0.0D) {
            cy = -wy * fallSlow;
        }
        if (jumpExtra > 0.0D && jumped) {
            cy = jumpExtra;
        }
        if (wallClimb > 0.0D && wasWall && !liquid && (forward != 0 || strafe != 0) && wy < wallClimb) {
            cy = wallClimb - wy;
        }
        if (waterLift > 0.0D && p.inWater) {
            cy = waterLift;
        }
        if (lavaLift > 0.0D && p.inLava) {
            cy = lavaLift;
        }
        if (slimeBounce > 0.0D && p.motionY > 0.0D && !jumped && !liquid
                && (world.state(fl(p.x), fl(p.y - 0.20000000298023224D), fl(p.z)) >>> 4) == 165) {
            cy = slimeBounce;
        }
        if (ladderDrop > 0.0D && p.onLadder && dry.onLadder && wy < 0.0D) {
            cy = -ladderDrop;
        }
        if (cy != 0.0D) {
            verticalTicks++;
            p.corrY = cy;
        }
    }

    private void set(int x, int y, int z, int s) {
        cells[index(x, y, z)] = s;
    }

    private static int index(int x, int y, int z) {
        return (((y - MIN_Y) * 2 * SIZE + (z + SIZE)) * 2 * SIZE) + (x + SIZE);
    }

    private final BlockStates world = (x, y, z) -> {
        if (x < -SIZE || z < -SIZE || x >= SIZE || z >= SIZE || y < MIN_Y) {
            return STONE;
        }
        if (y > MAX_Y) {
            return 0;
        }
        return cells[index(x, y, z)];
    };

    public void run() {
        long nanos = 1_000_000_000L;
        sink.serverJoinGame(nanos, SELF);
        sink.serverGameMode(nanos, ConnectionEvents.GAME_MODE_SURVIVAL);
        // Hungry enough to eat, full enough to sprint (a hungry hub: only while allowed to fly).
        sink.serverHealth(nanos, 20.0F, hungry ? 4 : 12);
        if (hitEvery > 0) {
            sink.serverSpawnPlayer(nanos, OPPONENT, 2 * 32, 64 * 32, 16);
        }
        if (hub) {
            // The join's S39, handled with the join: may fly.
            sink.serverAbilities(nanos, ALLOW, 0.05F, 0.1F);
            clientAllow = true;
            srvAllow = true;
        }
        if (thinWalls) {
            thinRow();
        }
        if (lavaPool) {
            for (int x = -14; x <= -6; x++) {
                for (int z = -14; z <= -6; z++) {
                    for (int y = 61; y <= 63; y++) {
                        set(x, y, z, 11 << 4);
                    }
                }
            }
        }
        if (vines) {
            // On the plateau's west face (x = 8): the vine's east side (meta 8).
            for (int y = 64; y <= 66; y++) {
                set(7, y, 10, 106 << 4 | 8);
            }
        }
        if (vclip > 0.0D) {
            for (int x = -2; x <= 2; x++) {
                for (int z = -2; z <= 2; z++) {
                    set(x, 66, z, STONE);
                }
            }
        }
        if (ceiling) {
            for (int x = -SIZE + 1; x < SIZE - 1; x++) {
                for (int z = -SIZE + 1; z < SIZE - 1; z++) {
                    if ((ceilingStripe == 0 || Math.floorMod(x, ceilingStripe + ceilingGap) < ceilingStripe)
                            && world.state(x, 63, z) != 0 && world.state(x, 64, z) == 0 && world.state(x, 65, z) == 0
                            && world.state(x, 66, z) == 0) {
                        set(x, 66, z, STONE);
                    }
                }
            }
        }
        jumpCap = noJumpDelay;
        // Two cells of the stone around the world too: a large knockback reaches it.
        for (int x = -SIZE - 2; x < SIZE + 2; x++) {
            for (int z = -SIZE - 2; z < SIZE + 2; z++) {
                // Air too: a cell the trace never named is unknown to the replay.
                for (int y = MIN_Y - 1; y <= MAX_Y + 4; y++) {
                    sink.traceBlock(nanos, x, y, z, world.state(x, y, z));
                }
            }
        }
        PlayerPhysics p = new PlayerPhysics();
        p.x = 0.5;
        p.y = 64.0;
        p.z = 0.5;
        p.onGround = true;
        double sentX = Double.NaN;
        double sentY = 0;
        double sentZ = 0;
        int sinceSent = 0;
        int forward = 0;
        int strafe = 0;
        boolean jump = false;
        boolean sneak = false;
        float yaw = 0;
        float pitch = 10;
        boolean sentSprint = false;
        boolean sentSneak = false;
        // Ping: half of a round trip of 50-200 ms each way, plus up to 30 ms of jitter per packet (kept in order).
        long half = (1 + r.nextInt(4)) * TICK / 2;
        double step = cheat == Cheat.TIMER ? TICK / 1.1D : cheat == Cheat.TIMER_SLOW ? TICK / 1.01D : TICK;
        double clientT = nanos;
        long nextServer = nanos + TICK;
        long lastArrival = nanos;
        long stallUntil = 0;
        int nextHit = hitMin + r.nextInt(hitRange);
        double holdUntil = 0;
        boolean holdDecided = false;
        boolean sneakTap = false;
        int sinceKnockback = Integer.MAX_VALUE / 2;
        int slowLeft = 0;
        double timeDebt = 0;
        boolean blocking = false;
        int blockLeft = 0;
        int goal = 0;
        int goalLeft = 0;
        int screenLeft = 0;
        int nextScreen = 60 + r.nextInt(80);
        float camera = auraTurn > 0.0D ? 0.1F : 1.0F;
        for (int i = 0; i < ticks; i++) {
            double tickStep = step;
            if (slowLeft > 0) {
                slowLeft--;
                tickStep = TICK / kbTimerSpeed;
                timeDebt += tickStep - TICK;
            } else if (timeDebt > 0 && kbTimerCatchUp > 1.0D) {
                tickStep = Math.max(TICK / kbTimerCatchUp, TICK - timeDebt);
                timeDebt -= TICK - tickStep;
            }
            clientT += tickStep;
            boolean resetNow = false;
            sneakTap = false;
            sinceKnockback++;
            long now = (long) clientT;
            // What the client sends this tick reaches the server then; the server's ticks up to it run first.
            if (now >= stallUntil && r.nextInt(1500) == 0) {
                // A stall on the way to the server (a lost TCP segment, Wi-Fi): 0.3-1.5 s of packets arrive at once.
                stallUntil = now + half + (300 + r.nextInt(1200)) * 1_000_000L;
            }
            long at = Math.max(Math.max(lastArrival + 4, now + half + JITTER_STEP * r.nextInt(4)), stallUntil);
            lastArrival = at;
            nextServer = serverUntil(nextServer, at, half);
            // Minecraft.runTick: the packets that arrived are processed before the player's update (a transaction is
            // answered at once, a velocity sets the motion).
            if (heldSize > 0 && now >= txHoldUntil) {
                // The held transaction answers, at once and in order, before what arrived since.
                for (int k = 0; k < heldSize; k++) {
                    sink.clientTransaction(at, 0, heldTx[(heldHead + k) % heldTx.length], true);
                }
                heldHead = (heldHead + heldSize) % heldTx.length;
                heldSize = 0;
            }
            while (qSize > 0 && qTick[qHead] <= now && now >= holdUntil) {
                if (qKind[qHead] == KIND_VELOCITY && kbHoldMs > 0.0D && !holdDecided) {
                    holdDecided = true;
                    if (kbHoldChance >= 1.0D || cr.nextDouble() < kbHoldChance) {
                        // Knockback Delay: the S12 and every packet after it wait (transactions too).
                        holdUntil = now + kbHoldMs * 1_000_000.0D;
                        break;
                    }
                }
                if (qKind[qHead] == KIND_TX) {
                    if ((now < txHoldUntil || heldSize > 0) && heldSize < heldTx.length) {
                        heldTx[(heldHead + heldSize) % heldTx.length] = (short) qA[qHead];
                        heldSize++;
                        txHeld++;
                    } else {
                        sink.clientTransaction(at, 0, (short) qA[qHead], true);
                    }
                } else if (qKind[qHead] == KIND_EFFECT) {
                    // Potion.applyAttributesModifiersToEntity / removeAttributesModifiersFromEntity; Jump Boost is read
                    // from the active effect at the jump.
                    if (qA[qHead] == SPEED) {
                        modAmp = qB[qHead];
                    } else if (qA[qHead] == SLOWNESS) {
                        modSlow = qB[qHead];
                    } else {
                        p.jumpBoost = qB[qHead] + 1;
                    }
                } else if (qKind[qHead] == KIND_EAT_END) {
                    // The server finished the food: S19 status 9 (onItemUseFinish), then the S2F of the eaten stack.
                    eatingClient = false;
                } else if (qKind[qHead] == KIND_TP) {
                    // NetHandlerPlayClient.handlePlayerPosLook (absolute): the position, no motion, and the answer
                    // at once (on-ground false); lastReportedPos stays, so the next tick sends its position again.
                    int t = qA[qHead] * 3;
                    p.x = TELEPORTS[t];
                    p.y = TELEPORTS[t + 1];
                    p.z = TELEPORTS[t + 2];
                    p.motionX = 0.0D;
                    p.motionY = 0.0D;
                    p.motionZ = 0.0D;
                    yaw = qB[qHead];
                    pitch = 0.0F;
                    sink.clientFlying(at, true, p.x, p.y, p.z, true, yaw, pitch, false);
                    serverEats(at);
                    teleports++;
                } else if (qKind[qHead] == KIND_MOUNT) {
                    ridden = qA[qHead];
                } else if (qKind[qHead] == KIND_VEHICLE_GONE) {
                    // Entity.mountEntity(null): on top of the vehicle, with the motion of the last riding tick.
                    p.x = TELEPORTS[ridden * 3];
                    p.y = TELEPORTS[ridden * 3 + 1] + PIG_HEIGHT;
                    p.z = TELEPORTS[ridden * 3 + 2];
                    ridden = -1;
                    rides++;
                } else if (qKind[qHead] == KIND_ABILITIES) {
                    // NetHandlerPlayClient.handlePlayerAbilities.
                    p.flying = (qA[qHead] & FLYING) != 0;
                    clientAllow = (qA[qHead] & ALLOW) != 0;
                } else if (qKind[qHead] == KIND_S20) {
                    // NetHandlerPlayClient.handleEntityProperties: the modifiers become the server's, sprint included.
                    modSprint = qA[qHead] == 1 || toggling;
                    modAmp = qB[qHead];
                    modSlow = qC[qHead];
                } else if (cheat != Cheat.VELOCITY) {
                    holdDecided = false;
                    boolean there = velocityWhere == 0 || where(p) != 0;
                    if (velocityWhere != 0 && there) {
                        whereKnockbacks++;
                    }
                    boolean cut = (velocityHorizontal != 1.0D || velocityVertical != 1.0D || velocityTurn != 0.0D)
                            && (velocityChance >= 1.0D || cr.nextDouble() < velocityChance)
                            && (!velocityGroundOnly || p.onGround) && (!velocityAirOnly || !p.onGround) && there;
                    knockbacksCut += cut ? 1 : 0;
                    if (txHoldMs > 0.0D && (txHoldChance >= 1.0D || cr.nextDouble() < txHoldChance)) {
                        txHoldUntil = now + txHoldMs * 1_000_000.0D;
                    }
                    delayedCut = cut && velocityDelayTicks > 0;
                    if (delayedCut) {
                        cut = false;
                    }
                    p.motionX = qA[qHead] / 8000.0D * (cut ? velocityHorizontal : 1.0D);
                    p.motionY = qB[qHead] / 8000.0D * (cut ? velocityVertical : 1.0D);
                    p.motionZ = qC[qHead] / 8000.0D * (cut ? velocityHorizontal : 1.0D);
                    sneakTap |= cut && velocitySneakTap;
                    phantomNow = velocityPhantomJump > 0.0D && p.onGround && p.motionY >= 0.42D;
                    knockbacksTaken++;
                    if (p.onGround) {
                        groundKnockbacks++;
                        if (jumpResetChance > 0.0D && cr.nextDouble() < jumpResetChance) {
                            resetNow = true;
                        }
                    }
                    sinceKnockback = 0;
                    if (kbTimerTicks > 0 && kbTimerSpeed != 1.0D) {
                        slowLeft = kbTimerTicks;
                    }
                }
                qHead = (qHead + 1) % QUEUE;
                qSize--;
            }
            if (ridden >= 0) {
                rideTick(p, at + 1, forward, strafe, jump, yaw, pitch);
                continue;
            }
            if (r.nextInt(8) == 0) {
                forward = r.nextInt(3) - 1;
                strafe = r.nextInt(3) - 1;
                if (r.nextInt(3) > 0) {
                    forward = 1;
                }
            }
            boolean jumpBefore = jump;
            if (r.nextInt(10) == 0) {
                jump = r.nextInt(3) == 0;
            }
            if (r.nextInt(40) == 0) {
                sneak = !sneak;
            }
            if (sneakShare > 0.0D) {
                sneak = (i / 100) % 100 < sneakShare * 100;
            }
            // The inventory: opened every few seconds for 1-2 s.
            boolean opened = false;
            if (screenLeft > 0) {
                screenLeft--;
                if (screenLeft == 0) {
                    sink.clientCloseWindow(at, 0);
                    nextScreen = screenGap > 0 ? screenGap : 60 + r.nextInt(80);
                }
            } else if (--nextScreen <= 0) {
                screenLeft = screenTicks > 0 ? screenTicks : 20 + r.nextInt(20);
                opened = true;
            }
            boolean screen = screenLeft > 0;
            int keyForward = forward;
            int keyStrafe = strafe;
            boolean keyJump = jump || holdJump;
            if (tapBurst > 0) {
                if (tapPauseLeft > 0) {
                    tapPauseLeft--;
                    keyJump = false;
                } else {
                    keyJump = !tapRelease;
                    tapRelease = false;
                }
            }
            if (tapMean > 0.0D) {
                keyJump = tapped(i * 50.0D);
            }
            if (resetNow) {
                // The module: W, sprint and a jump in the knockback tick.
                keyForward = 1;
                keyStrafe = 0;
                keyJump = true;
            } else if (jumpNoise > 0.0D && sinceKnockback < 30 && p.onGround && cr.nextDouble() < jumpNoise) {
                keyJump = true;
            }
            boolean keySneak = sneak;
            if (pauseEvery > 0 && i % pauseEvery < 4) {
                keyForward = 0;
                keyStrafe = 0;
                keyJump = false;
            }
            if (screen && cheat != Cheat.INVMOVE) {
                // displayGuiScreen releases every key.
                keyForward = 0;
                keyStrafe = 0;
                keyJump = false;
                keySneak = false;
            }
            if (opened) {
                sink.clientStatus(at, ConnectionEvents.STATUS_OPEN_INVENTORY);
            }
            if (hitEvery > 0) {
                hit(p, at, i, blocking || screen);
            }
            if (--goalLeft <= 0) {
                goal = r.nextInt(GOALS.length / 2 + 2);
                goalLeft = 100 + r.nextInt(200);
            }
            if (!screen && goal < GOALS.length / 2) {
                // Walks towards a place (the pool, the ladder, the stairs), with some wobble.
                double gx = GOALS[goal * 2] - p.x;
                double gz = GOALS[goal * 2 + 1] - p.z;
                float want = (float) Math.toDegrees(Math.atan2(-gx, gz));
                float diff = want - yaw;
                diff -= 360.0F * Math.round(diff / 360.0F);
                yaw += (diff * 0.3F + (float) (r.nextGaussian() * 4.0)) * camera;
                if (r.nextInt(4) > 0) {
                    forward = 1;
                    strafe = 0;
                }
            } else if (!screen) {
                yaw += (float) (r.nextGaussian() * 12.0) * camera;
                pitch = Math.max(-30, Math.min(60, pitch + (float) (r.nextGaussian() * 3.0)));
            }
            float seen = yaw;
            if (auraTurn > 0.0D && !screen) {
                auraOffset += (float) (cr.nextGaussian() * (cr.nextInt(12) == 0 ? 120.0D : auraTurn));
                seen = yaw + auraOffset;
                if (moveFix && (keyForward != 0 || keyStrafe != 0)) {
                    int keys = nearestKeys(MoveFixTracker.keyAngle(keyForward, keyStrafe) - auraOffset);
                    keyForward = keys / 3 - 1;
                    keyStrafe = keys % 3 - 1;
                }
            }
            // An item in use now and then, never with a screen open: the sword blocked for 0.5-2 s (C08 use, C07
            // release), or food eaten until the server says it is done (EntityPlayer.onUpdate finishes the use only on
            // the server; the client stops at its S19 status 9 / S2F), now and then let go before.
            if (blocking && (screen || --blockLeft <= 0)) {
                blocking = false;
                eating = false;
                srvEatLeft = 0;
                srvEatTicks = 0;
                sink.clientDigging(at, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            } else if (!blocking && !screen && r.nextInt(150) == 0) {
                blocking = true;
                eating = r.nextBoolean();
                blockLeft = eating ? (r.nextInt(3) == 0 ? 5 + r.nextInt(25) : Integer.MAX_VALUE) : 10 + r.nextInt(30);
                sink.traceItemUse(at, eating ? ConnectionEvents.USE_CONSUME : ConnectionEvents.USE_BLOCK);
                sink.clientBlockPlace(at, ConnectionEvents.PLACE_FACE_USE_ITEM);
                if (eating) {
                    srvEatLeft = 32; // ItemFood.getMaxItemUseDuration
                    srvEatTicks = 33;
                }
            } else if (blocking && eating && !eatingClient) {
                blocking = false;
                eating = false;
            }
            eatingClient = eating;
            if (blocking) {
                usingTicks++;
            }
            boolean slowed = blocking && cheat != Cheat.NOSLOW;
            boolean wall = p.collidedHorizontally;
            // EntityPlayerSP.onLivingUpdate: an item in use makes moveForward < 0.8, which stops the sprint.
            boolean fed = !hungry || clientAllow || cheat == Cheat.HUNGRY_SPRINT;
            if (cheat != Cheat.OMNI_SPRINT && keyForward > 0 && !keySneak && !wall && !slowed && fed
                    && r.nextInt(30) == 0) {
                // A W-tap: the forward key let go for a tick stops the sprint (with W held 1.8.9 stops it only for a
                // reason: a hit, a wall, sneaking, an item, hunger, an echo).
                keyForward = 0;
            }
            boolean sprint = cheat == Cheat.OMNI_SPRINT ? (keyForward != 0 || keyStrafe != 0) && !keySneak
                    : keyForward > 0 && !keySneak && !wall && !slowed && fed;
            if (sneakSprint > 0.0D && keySneak && keyForward > 0 && !wall && !slowed && fed && p.sprinting
                    && cr.nextDouble() < sneakSprint) {
                sprint = true;
                sneakSprintTicks++;
            }
            if (sneakSprintToggle && keySneak && keyForward > 0 && !wall && !slowed && fed
                    && (p.sprinting || toggling)) {
                // Reports the sprint on and off every tick while sneaking and keeps the modifier: the S20 echo of each
                // change leaves the client's modifier open to either value for the server.
                toggling = true;
                sprint = !p.sprinting;
                toggleTicks++;
            } else {
                toggling = false;
            }
            if (itemSprint > 0.0D && slowed && keyForward > 0 && !keySneak && !wall && fed && p.sprinting
                    && cr.nextDouble() < itemSprint) {
                sprint = true;
                itemSprintTicks++;
            }
            if (cheat == Cheat.NO_STOP && sprint) {
                if (noStopOff > 0) {
                    noStopOff--;
                    sprint = false;
                } else if (--noStopNext <= 0) {
                    noStopOff = r.nextInt(3);
                    noStopNext = 30 + r.nextInt(40);
                    sprint = false;
                }
            }
            if (sprint && clientAllow) {
                allowedSprintTicks++;
            }
            // EntityPlayerSP.onLivingUpdate: a double tap of jump toggles the flight while allowFlying, before the move
            // (taken as any fresh press, now and then). The C13 goes out before the tick's flying packet.
            if (hub && clientAllow && keyJump && !jumpBefore && !screen && r.nextInt(3) == 0) {
                p.flying = !p.flying;
                sink.clientAbilities(at, p.flying ? FLYING | ALLOW : ALLOW);
                if (p.flying) {
                    doubleJumps++;
                    toggled = true;
                }
            }
            if (p.flying) {
                flyingTicks++;
            }
            p.yaw = seen;
            p.airSprinting = p.sprinting;
            p.sprinting = sprint;
            p.sneaking = keySneak;
            if (sprint != p.airSprinting) {
                // EntityLivingBase.setSprinting adds or removes the sprint modifier only on a change.
                modSprint = sprint;
            }
            if (toggling) {
                modSprint = true;
            }
            p.moveSpeed = moveSpeed();
            // jumpTicks carries over: holding the jump key waits 10 ticks between jumps (EntityLivingBase.onLivingUpdate).
            double bx = p.x;
            double by = p.y;
            double bz = p.z;
            boolean webBefore = p.inWeb;
            if (cheat == Cheat.NOWEB) {
                p.inWeb = false;
            }
            if (cheat == Cheat.AIRJUMP && keyJump && !p.onGround && p.motionY < -0.1D) {
                p.motionY = 0.42D;
            }
            if (delayedCut && sinceKnockback >= velocityDelayTicks
                    && sinceKnockback < velocityDelayTicks + velocityCutTicks) {
                // The delayed module: the motion it keeps, set before the tick's move (a pre-update event).
                p.motionX *= velocityHorizontal;
                p.motionZ *= velocityHorizontal;
                if (velocityTurn != 0.0D) {
                    // Towards the look: the motion's angle moved by up to velocityTurn degrees to the yaw's.
                    double look = Math.atan2(Math.cos(Math.toRadians(yaw)), -Math.sin(Math.toRadians(yaw)));
                    double was = Math.atan2(p.motionZ, p.motionX);
                    double off = Math.IEEEremainder(look - was, Math.PI * 2.0D);
                    double turn = Math.copySign(Math.min(Math.abs(off), Math.toRadians(velocityTurn)), off);
                    double len = Math.hypot(p.motionX, p.motionZ);
                    p.motionX = Math.cos(was + turn) * len;
                    p.motionZ = Math.sin(was + turn) * len;
                }
                if (p.motionY > 0.0D) {
                    p.motionY *= velocityVertical;
                }
                delayedCuts++;
            }
            if (phantomNow) {
                phantomNow = false;
                double a = Math.toRadians(yaw);
                double fx = -Math.sin(a);
                double fz = Math.cos(a);
                double h = Math.sqrt(p.motionX * p.motionX + p.motionZ * p.motionZ);
                if (h > 0.0D && p.motionX * fx + p.motionZ * fz < 0.0D) {
                    // Along the yaw, where it cuts the knockback; no jump this tick (the height cannot tell one).
                    p.motionX += fx * velocityPhantomJump;
                    p.motionZ += fz * velocityPhantomJump;
                    keyJump = false;
                    phantomCuts++;
                    phantomRemoved += 1.0D - Math.sqrt(p.motionX * p.motionX + p.motionZ * p.motionZ) / h;
                }
            }
            if (hopping && p.onGround) {
                p.motionY = hopMotion;
                keyJump = false;
            }
            sinceKb = sinceKnockback;
            motionCheat(p, keyForward, keyStrafe, keyJump, keySneak, slowed);
            if (noJumpDelay >= 0 && p.jumpTicks > jumpCap) {
                p.jumpTicks = jumpCap;
            }
            p.tick(world, keyForward, keyStrafe, keyJump, slowed);
            if (tapBurst > 0 && p.jumpTicks == 10) {
                tapRelease = true;
                if (++tapsDone >= tapBurst) {
                    tapsDone = 0;
                    tapPauseLeft = tapPause;
                }
            }
            if (noJumpDelay >= 0 && p.jumpTicks == 10) {
                jumpCap = noJumpDelayMax > noJumpDelay ? noJumpDelay + cr.nextInt(noJumpDelayMax - noJumpDelay + 1)
                        : noJumpDelay;
            }
            p.corrX = 0.0D;
            p.corrY = 0.0D;
            p.corrZ = 0.0D;
            if (resetNow && p.y - by > 0.41D) {
                jumpResets++;
            }
            if (p.flying && p.onGround) {
                // EntityPlayerSP.onLivingUpdate after the move: landing stops the flight.
                p.flying = false;
                sink.clientAbilities(at, clientAllow ? ALLOW : 0);
            }
            switch (cheat) {
                case SPEED:
                    if (p.onGround) {
                        p.x = bx + (p.x - bx) * 1.1;
                        p.z = bz + (p.z - bz) * 1.1;
                    }
                    break;
                case FLY:
                    if (!p.onGround && p.motionY < 0) {
                        p.y = by;
                        p.motionY = 0;
                    }
                    break;
                case STEP:
                    if (p.collidedHorizontally && p.onGround && world.state(fl(p.x + Math.signum(p.x - bx)),
                            fl(p.y) + 1, fl(p.z + Math.signum(p.z - bz))) == 0
                            && world.state(fl(p.x), fl(p.y) + 2,
                            fl(p.z)) == 0) {
                        p.y += 1.0;
                    }
                    break;
                case HIGHJUMP:
                    if (p.onGround == false && by == fl(by) && p.motionY > 0.3 && p.y - by > 0.41) {
                        p.y = by + 0.5;
                        p.motionY = (0.5 - 0.08) * 0.98;
                    }
                    break;
                case JESUS:
                    if (world.state(fl(p.x), fl(p.y - 0.01), fl(p.z)) == WATER && p.y < 64.0) {
                        p.y = 64.0;
                        p.motionY = 0.0;
                        p.onGround = true;
                    }
                    break;
                case FASTLADDER:
                    if (p.onLadder && p.y - by > 0.1) {
                        p.y = by + 0.3;
                    }
                    break;
                case GLIDE:
                    if (!p.onGround && p.y - by < -0.05D) {
                        p.y = by - 0.05D;
                        p.motionY = -0.05D;
                    }
                    break;
                case PHASE:
                    if (p.collidedHorizontally && p.onGround) {
                        // Walks into the wall as if it were not there.
                        p.x = bx + p.wantedX;
                        p.z = bz + p.wantedZ;
                    }
                    break;
                case SPIDER:
                    if (p.collidedHorizontally && keyForward != 0) {
                        p.y = by + 0.2;
                        p.motionY = 0.0;
                        p.onGround = false;
                    }
                    break;
                default:
                    break;
            }
            if (clip > 0.0D && wallLast && (!clipAfterOmitted || omittedLast)) {
                double a = Math.toRadians(yaw);
                double nx = p.x - Math.sin(a) * clip;
                double nz = p.z + Math.cos(a) * clip;
                if (boxClear(nx, p.y, nz) && blocked(p.x, p.y, p.z, nx, nz, p.onGround)) {
                    p.x = nx;
                    p.z = nz;
                    clips++;
                }
            }
            if (creep > 0.0D && p.collidedHorizontally) {
                // Into the block that stopped the move: along each axis the client clipped.
                boolean cx = Math.abs(p.wantedX - (p.x - bx)) > 1.0E-9D;
                boolean cz = Math.abs(p.wantedZ - (p.z - bz)) > 1.0E-9D;
                if (cx || cz) {
                    p.x += cx ? Math.signum(p.wantedX) * creep : 0.0D;
                    p.z += cz ? Math.signum(p.wantedZ) * creep : 0.0D;
                    clips++;
                }
            }
            if (vclip > 0.0D && p.onGround && !vclipped && world.state(fl(p.x), fl(p.y) + 2, fl(p.z)) != 0) {
                double ny = p.y + vclip;
                if (boxClear(p.x, ny, p.z) && lineHits(p.x, p.y, p.z, p.x, ny, p.z, false)) {
                    p.y = ny;
                    p.motionY = 0.0D;
                    p.onGround = false;
                    vclipped = true;
                    clips++;
                }
            }
            if (burst > 0.0D && sentSince == burstAt && (burstAt > 0 || omittedLast) && (!burstNearWater || nearWater(p)) && (!burstWall || wallLast)) {
                double a = Math.toRadians(yaw);
                double nx = p.x - Math.sin(a) * burst;
                double nz = p.z + Math.cos(a) * burst;
                double mx = p.x - Math.sin(a) * burst * 0.5D;
                double mz = p.z + Math.cos(a) * burst * 0.5D;
                boolean through = world.state(fl(mx), fl(p.y), fl(mz)) == STONE
                        || world.state(fl(mx), fl(p.y) + 1, fl(mz)) == STONE;
                if (world.state(fl(nx), fl(p.y), fl(nz)) == 0 && world.state(fl(nx), fl(p.y) + 1, fl(nz)) == 0
                        && (!burstWall || through)) {
                    p.x = nx;
                    p.z = nz;
                    bursts++;
                }
            }
            if (branch != 0 && branchSpeed != 1.0D) {
                int under = world.state(fl(bx), fl(by - 0.20000000298023224D), fl(bz)) >>> 4;
                boolean on = p.onGround;
                boolean in;
                switch (branch) {
                    case BRANCH_WATER: in = p.inWater; break;
                    case BRANCH_LADDER: in = p.onLadder && p.y > by; break;
                    case BRANCH_WEB: in = webBefore; break;
                    case BRANCH_SOUL_SAND: in = on && under == 88; break;
                    case BRANCH_ICE: in = on && (under == 79 || under == 174); break;
                    case BRANCH_SLIME: in = on && under == 165; break;
                    case BRANCH_LAVA: in = p.inLava; break;
                    default: in = false;
                }
                if (in) {
                    branchTicks++;
                    if (branch == BRANCH_LADDER) {
                        p.y = by + (p.y - by) * branchSpeed;
                    } else {
                        p.x = bx + (p.x - bx) * branchSpeed;
                        p.z = bz + (p.z - bz) * branchSpeed;
                    }
                }
            }
            if (sneakSpeed != 1.0D && p.onGround && keySneak) {
                p.x = bx + (p.x - bx) * sneakSpeed;
                p.z = bz + (p.z - bz) * sneakSpeed;
            }
            if (groundSpeed != 1.0D && p.onGround) {
                p.x = bx + (p.x - bx) * groundSpeed;
                p.z = bz + (p.z - bz) * groundSpeed;
            }
            if (sprint != sentSprint) {
                sink.clientEntityAction(at, sprint ? ConnectionEvents.ACTION_START_SPRINTING
                        : ConnectionEvents.ACTION_STOP_SPRINTING);
                sentSprint = sprint;
                // The server's setSprinting marks the attribute: its tracker sends the S20 at the end of the tick.
                srvSprint = sprint;
                s20Dirty = true;
            }
            boolean sendSneak = keySneak || sneakTap;
            if (sendSneak != sentSneak) {
                sink.clientEntityAction(at, sendSneak ? ConnectionEvents.ACTION_START_SNEAKING
                        : ConnectionEvents.ACTION_STOP_SNEAKING);
                sentSneak = sendSneak;
            }
            sinceSent++;
            double dx = p.x - sentX;
            double dy = p.y - sentY;
            double dz = p.z - sentZ;
            boolean hasPos = Double.isNaN(sentX) || dx * dx + dy * dy + dz * dz > 9.0E-4D || sinceSent >= 20;
            if (hasPos && omitEvery > 0 && i % omitEvery == 0 && !Double.isNaN(sentX) && sinceSent < 19) {
                hasPos = false;
            }
            double prevX = sentX;
            double prevY = sentY;
            double prevZ = sentZ;
            int prevSince = sinceSent;
            if (hasPos) {
                sentX = p.x;
                sentY = p.y;
                sentZ = p.z;
                sinceSent = 0;
            }
            if (jesusChance > 0.0D && world.state(fl(p.x), fl(p.y - 0.01), fl(p.z)) == WATER && p.y < 64.0D
                    && p.y > 63.0D && xr.nextDouble() < jesusChance) {
                // As Cheat.JESUS, on a share of the ticks at the surface.
                jesusTicks++;
                p.y = 64.0D;
                p.motionY = 0.0D;
                p.onGround = true;
            }
            if (stepChance > 0.0D && p.collidedHorizontally && p.onGround
                    && (p.x != bx + p.wantedX || p.z != bz + p.wantedZ)) {
                int sx = fl(p.x + Math.signum(p.wantedX) * 0.35D);
                int sz = fl(p.z + Math.signum(p.wantedZ) * 0.35D);
                if (world.state(sx, fl(p.y), sz) == STONE && world.state(sx, fl(p.y) + 1, sz) == 0
                        && world.state(sx, fl(p.y) + 2, sz) == 0 && world.state(fl(p.x), fl(p.y) + 2, fl(p.z)) == 0) {
                    stepContacts++;
                    if (xr.nextDouble() < stepChance) {
                        // Step 1.0 in one tick: onto the block, the motion up left at 0 (a Step module's setStepHeight).
                        steps++;
                        p.y = fl(p.y) + 1.0D;
                        p.motionY = 0.0D;
                    }
                }
            }
            omittedLast = !hasPos;
            sentSince = hasPos ? sentSince + 1 : 0;
            wallLast = p.collidedHorizontally;
            if (p.inWater) {
                waterTicks++;
            }
            if (p.onLadder) {
                ladderTicks++;
            }
            boolean ground = p.onGround;
            if (noFallOmit || noFallOnce) {
                noFallClock++;
                if (p.onGround) {
                    fallFrom = Double.NaN;
                    fallSpoofed = false;
                } else if (Double.isNaN(fallFrom) || p.y > fallFrom) {
                    fallFrom = p.y;
                } else if (!fallSpoofed && fallFrom - p.y > 3.0D && p.motionY < 0.0D
                        && spoofThisFall()) {
                    if (noFallOmit && hasPos) {
                        // The position held back: the claim stays the last one sent.
                        sentX = prevX;
                        sentY = prevY;
                        sentZ = prevZ;
                        sinceSent = prevSince;
                        hasPos = false;
                    }
                    ground = true;
                }
            }
            if (noGroundChance > 0.0D && p.onGround && xr.nextDouble() < noGroundChance) {
                noGroundTicks++;
                ground = false;
            }
            if (cheat == Cheat.NOFALL && !p.onGround && p.motionY < 0) {
                ground = true;
            }
            sink.clientFlying(at + 1, hasPos, sentX, sentY, sentZ, true, seen, pitch, ground);
            serverEats(at + 1);
            lastRise = p.y - by;
            if (hub && toggled) {
                // The plugin's PlayerToggleFlightEvent: flight cancelled and taken away, the player launched along
                // its look.
                toggled = false;
                srvAllow = false;
                nextServer = serverUntil(nextServer, at + 2, half);
                sink.serverAbilities(at + 2, 0, 0.05F, 0.1F);
                lastDelivery = queue(KIND_ABILITIES, Math.max(lastDelivery, at + 2 + half), 0, 0, 0);
                double a = Math.toRadians(yaw);
                int velX = (int) (-Math.sin(a) * 1.2D * 8000.0D);
                int velY = (int) (0.9D * 8000.0D);
                int velZ = (int) (Math.cos(a) * 1.2D * 8000.0D);
                sink.serverEntityVelocity(at + 2, SELF, velX, velY, velZ);
                lastDelivery = queue(KIND_VELOCITY, Math.max(lastDelivery, at + 2 + half), velX, velY, velZ);
            } else if (hub && !srvAllow && ground) {
                // On the ground again (the server reads the client's on-ground): may fly again.
                srvAllow = true;
                nextServer = serverUntil(nextServer, at + 2, half);
                sink.serverAbilities(at + 2, ALLOW, 0.05F, 0.1F);
                lastDelivery = queue(KIND_ABILITIES, Math.max(lastDelivery, at + 2 + half), ALLOW, 0, 0);
            }
            if (fireEvery > 0 || selfPunchEvery > 0) {
                serverMotion(ground);
            }
            if (--nextHit <= 0) {
                // A hit: the server's knockback (0.4 away, 0.4 up, half the motion kept), from a random side.
                nextHit = hitMin + r.nextInt(hitRange);
                double a = r.nextDouble() * Math.PI * 2.0D;
                if (kbFromFront) {
                    // From the front: back along the yaw, within half a radian.
                    a = Math.toRadians(yaw) - Math.PI / 2.0D + (a / Math.PI - 1.0D) * 0.5D;
                }
                double vx = p.motionX / 2.0D + Math.cos(a) * kbHorizontal;
                double vy = Math.min(kbVerticalLimit, p.motionY / 2.0D + kbVertical);
                double vz = p.motionZ / 2.0D + Math.sin(a) * kbHorizontal;
                if (kbSprintShare > 0.0D && kr.nextDouble() < kbSprintShare) {
                    vx += Math.cos(a) * 0.5D;
                    vy += 0.1D;
                    vz += Math.sin(a) * 0.5D;
                }
                // EntityHuman.attack sends the S12 and takes the server's motion back: srvMotion stays.
                nextServer = velocity(nextServer, at, half, (int) (vx * 8000.0D), (int) (vy * 8000.0D),
                        (int) (vz * 8000.0D));
            }
            if (fireEvery > 0 && i % fireEvery == fireEvery - 1) {
                fireTicks++;
                nextServer = velocity(nextServer, at, half, (int) (srvMotionX * 8000.0D),
                        (int) (srvMotionY * 8000.0D), (int) (srvMotionZ * 8000.0D));
            }
            if (selfPunchEvery > 0 && i % selfPunchEvery == selfPunchEvery / 2) {
                selfPunches++;
                double a = kr.nextDouble() * Math.PI * 2.0D;
                double b = kr.nextDouble() * Math.PI * 2.0D;
                double punch = selfPunchLevel * 0.6D;
                srvMotionX = srvMotionX / 2.0D - Math.cos(a) * 0.4D + Math.cos(b) * punch;
                srvMotionY = Math.min(0.4000000059604645D, srvMotionY / 2.0D + 0.4D) + 0.1D;
                srvMotionZ = srvMotionZ / 2.0D - Math.sin(a) * 0.4D + Math.sin(b) * punch;
                nextServer = velocity(nextServer, at, half, (int) (srvMotionX * 8000.0D),
                        (int) (srvMotionY * 8000.0D), (int) (srvMotionZ * 8000.0D));
            }
        }
    }

    /** {@code Minecraft.clickMouse} on the opponent, before the tick's move: every {@link #hitEvery} ticks. */
    private void hit(PlayerPhysics p, long at, int i, boolean busy) {
        boolean due = i % hitEvery == 0;
        if (hopMotion > 0.0D) {
            // The module: a mini jump when the hit is due, the hit in the tick after it began to fall.
            hopping = p.onGround ? due && !busy : hopping;
            due = hopping && !p.onGround && lastRise < 0.0D;
        }
        if (!due || busy) {
            return;
        }
        if (hopping) {
            hopping = false;
            hopHits++;
        }
        hits++;
        sink.clientSwing(at);
        sink.clientAttack(at, OPPONENT);
        if (p.sprinting) {
            p.motionX *= 0.6D;
            p.motionZ *= 0.6D;
        }
    }

    /** The keys (forward and strafe, -1 to 1, as {@code (forward + 1) * 3 + strafe + 1}) nearest to an angle. */
    static int nearestKeys(double angle) {
        int nearest = 0;
        double best = Double.MAX_VALUE;
        for (int keys = 0; keys < 9; keys++) {
            double off = keys == 4 ? Double.MAX_VALUE
                    : Math.abs(Angles.wrap(MoveFixTracker.keyAngle(keys / 3 - 1, keys % 3 - 1) - angle));
            if (off < best) {
                best = off;
                nearest = keys;
            }
        }
        return nearest;
    }

    /**
     * {@code Entity.updateRidden} and {@code EntityPlayerSP.onUpdate} on a vehicle: the motion starts at 0 and the move
     * is undone by the seat; only the look and the keys are sent, no position and no sprint or sneak change.
     */
    private void rideTick(PlayerPhysics p, long at, int forward, int strafe, boolean jump, float yaw, float pitch) {
        double x = TELEPORTS[ridden * 3];
        double y = TELEPORTS[ridden * 3 + 1] + PIG_HEIGHT * 0.75D - 0.35D;
        double z = TELEPORTS[ridden * 3 + 2];
        p.x = x;
        p.y = y;
        p.z = z;
        p.motionX = 0.0D;
        p.motionY = 0.0D;
        p.motionZ = 0.0D;
        p.tick(world, forward, strafe, jump, false);
        p.x = x;
        p.y = y;
        p.z = z;
        sink.clientFlying(at, false, 0.0D, 0.0D, 0.0D, true, yaw, pitch, p.onGround);
        serverEats(at);
        sink.clientSteerVehicle(at, strafe * 0.98F, forward * 0.98F, jump, false);
    }

    /** One server tick of {@link #rideEvery}. */
    private void serverRide(long nanos, long half) {
        if (rideLeft > 0) {
            if (--rideLeft == 0) {
                sink.serverDestroyEntities(nanos + 2, new int[]{PIG});
                lastDelivery = queue(KIND_VEHICLE_GONE, Math.max(lastDelivery, nanos + 2 + half), 0, 0, 0);
            }
        } else if (++sinceRide >= rideEvery) {
            sinceRide = 0;
            rideLeft = 20 + kr.nextInt(60);
            int t = kr.nextInt(TELEPORTS.length / 3);
            if (!boxClear(TELEPORTS[t * 3], TELEPORTS[t * 3 + 1] + PIG_HEIGHT, TELEPORTS[t * 3 + 2])) {
                t = 0;
            }
            sink.serverSpawnMob(nanos + 2, PIG, 90, (int) (TELEPORTS[t * 3] * 32.0D),
                    (int) (TELEPORTS[t * 3 + 1] * 32.0D), (int) (TELEPORTS[t * 3 + 2] * 32.0D));
            sink.serverAttachEntity(nanos + 2, SELF, PIG);
            lastDelivery = queue(KIND_MOUNT, Math.max(lastDelivery, nanos + 2 + half), t, 0, 0);
        }
    }

    /** An {@code S12} for the client (with its transactions when {@link #bracketKnockback}); the next server tick. */
    private long velocity(long nextServer, long at, long half, int velX, int velY, int velZ) {
        long next = serverUntil(nextServer, at + 2, half);
        if (bracketKnockback) {
            bracket(at + 2, half);
        }
        sink.serverEntityVelocity(at + 2, SELF, velX, velY, velZ);
        lastDelivery = queue(KIND_VELOCITY, Math.max(lastDelivery, at + 2 + half), velX, velY, velZ);
        if (bracketKnockback) {
            bracket(at + 2, half);
        }
        return next;
    }

    /**
     * The server's own motion of the player: {@code EntityPlayerMP} runs {@code moveEntityWithHeading} without input
     * for every flying packet, so the motion falls by gravity and slows by friction; on the ground the floor stops it
     * and gravity leaves -0.0784.
     */
    private void serverMotion(boolean ground) {
        double friction = ground ? 0.6D * 0.91D : 0.91D;
        srvMotionX *= friction;
        srvMotionZ *= friction;
        srvMotionY = ground ? -0.0784000015258789D : (srvMotionY - 0.08D) * 0.9800000190734863D;
        if (Math.abs(srvMotionX) < 0.005D) {
            srvMotionX = 0.0D;
        }
        if (Math.abs(srvMotionZ) < 0.005D) {
            srvMotionZ = 0.0D;
        }
    }

    /** One transaction in the knockback's flush: delivered with it, no jitter of its own. */
    private void bracket(long at, long half) {
        sink.serverTransaction(at, 0, tx, false);
        lastDelivery = queue(KIND_TX, Math.max(lastDelivery, at + half), tx, 0, 0);
        tx = (short) (tx == -30_000 ? -1 : tx - 1);
    }

    private static final int QUEUE = 64;
    private static final long JITTER_STEP = 10_000_000L;
    private long lastDelivery;
    private short tx = -1;

    /** The server's ticks up to {@code until}: one transaction each, delivered to the client after the ping. */
    private long serverUntil(long next, long until, long half) {
        while (next <= until) {
            sink.serverTransaction(next, 0, tx, false);
            lastDelivery = queue(KIND_TX, Math.max(lastDelivery, next + half + JITTER_STEP * r.nextInt(4)), tx, 0, 0);
            tx = (short) (tx == -30_000 ? -1 : tx - 1);
            serverTick(next, half);
            next += TICK;
        }
        return next;
    }
    private static final int KIND_TX = 0;
    private static final int KIND_VELOCITY = 1;
    private static final int KIND_EFFECT = 2;
    private static final int KIND_S20 = 3;
    private static final int KIND_TP = 4;
    private static final int KIND_EAT_END = 5;
    private static final int KIND_ABILITIES = 6;
    private static final int KIND_MOUNT = 7;
    private static final int KIND_VEHICLE_GONE = 8;
    private static final int PIG = 4_000;
    private static final double PIG_HEIGHT = 0.8999999761581421D;
    /** The {@link #TELEPORTS} place of the pig the client rides, -1 on foot; the server's ticks left on it and since. */
    private int ridden = -1;
    private int rideLeft;
    private int sinceRide = Integer.MAX_VALUE / 2;
    /** S39/C13 flags: flying, allowFlying. */
    private static final int FLYING = 2;
    private static final int ALLOW = 4;
    /** The client's allowFlying (hub), the server's, and a toggle this tick the plugin answers. */
    private boolean clientAllow;
    private boolean srvAllow;
    private boolean toggled;
    /** Food in use on the client; set false when the server's end arrives. */
    private boolean eating;
    private boolean eatingClient;
    /** Flying packets until the server finishes the food (0 none): EntityPlayer.l, which each of them runs, counts it. */
    private int srvEatLeft;
    /** The same in server ticks, without {@link #mealsByPacket}. */
    private int srvEatTicks;
    /** When the last of them came, until the server's next tick reads it (0 none). */
    private long srvEatenAt;
    /** Where the server teleports the player now and then: the spawn, the plateau, the open floor. */
    private static final double[] TELEPORTS = {0.5D, 64.0D, 0.5D, 12.5D, 67.0D, 12.5D, 3.5D, 64.0D, -3.5D};
    private int nextTeleport = 600;
    private static final long SPRINT_MOST = 0x662A6B8DDA3E4C1CL;
    private static final long SPRINT_LEAST = 0x881396EA6097278DL;
    private static final long SPEED_MOST = 0x91AEAA56376B4498L;
    private static final long SPEED_LEAST = 0x935B2F7F68070635L;
    /** The client's movement-speed modifiers: sprint, and the Speed effect's amplifier (-1 none). */
    private boolean modSprint;
    private int noStopNext = 40;
    private int noStopOff;
    private int modAmp = -1;
    private int modSlow = -1;
    private static final int SPEED = 1;
    private static final int SLOWNESS = 2;
    private static final int JUMP_BOOST = 8;
    private static final int[] EFFECTS = {SPEED, SLOWNESS, JUMP_BOOST};
    private static final long SLOW_MOST = 0x7107DE5E7CE84030L;
    private static final long SLOW_LEAST = 0x940E514C1F160890L;
    private int srvEffect;
    private int srvSlow = -1;
    /** What the server holds: the sprint it was told, its Speed effect, an attribute change to send. */
    private boolean srvSprint;
    private int srvAmp = -1;
    private boolean s20Dirty;
    private int effectLeft;
    private int nextEffect = 300;

    /** {@code ModifiableAttributeInstance.computeValue} for the client's modifiers, as {@code getAIMoveSpeed}. */
    private float moveSpeed() {
        double d1 = 0.10000000149011612D;
        if (modAmp >= 0) {
            d1 *= 1.0D + 0.20000000298023224D * (modAmp + 1);
        }
        if (modSlow >= 0) {
            d1 *= 1.0D - 0.15000000596046448D * (modSlow + 1);
        }
        if (modSprint) {
            d1 *= 1.0D + 0.30000001192092896D;
        }
        return (float) d1;
    }

    /** A flying packet that arrived at {@code at}. */
    private void serverEats(long at) {
        if (srvEatLeft > 0 && --srvEatLeft == 0) {
            srvEatenAt = at;
        }
    }

    /** One server tick after its transaction: Speed, Slowness or Jump Boost now and then, and the tracker's S20. */
    private void serverTick(long nanos, long half) {
        boolean ate = srvEatTicks > 0 && --srvEatTicks == 0;
        if (mealsByPacket ? srvEatenAt != 0L && nanos >= srvEatenAt : ate) {
            srvEatenAt = 0L;
            if (mealsByPacket) {
                sink.serverUseDone(nanos + 3); // the S2F of the eaten stack comes 1 to 5 ticks later
            } else {
                sink.serverSetSlot(nanos + 3, 0, 36);
            }
            lastDelivery = queue(KIND_EAT_END, Math.max(lastDelivery, nanos + 3 + half), 0, 0, 0);
        }
        if (rideEvery > 0) {
            serverRide(nanos, half);
        }
        if (rideLeft == 0 && --nextTeleport <= 0) {
            nextTeleport = 600 + r.nextInt(1200);
            int t = r.nextInt(TELEPORTS.length / 3);
            int yaw = r.nextInt(360) - 180;
            sink.serverPlayerPosLook(nanos + 2, TELEPORTS[t * 3], TELEPORTS[t * 3 + 1], TELEPORTS[t * 3 + 2], yaw, 0.0F,
                    0);
            lastDelivery = queue(KIND_TP, Math.max(lastDelivery, nanos + 2 + half), t, yaw, 0);
        }
        if (effectLeft > 0 && --effectLeft == 0) {
            sink.serverRemoveEntityEffect(nanos, SELF, srvEffect);
            setServerEffect(srvEffect, -1);
            lastDelivery = queue(KIND_EFFECT, Math.max(lastDelivery, nanos + half), srvEffect, -1, 0);
        } else if (effectLeft == 0 && --nextEffect <= 0) {
            nextEffect = 400 + r.nextInt(600);
            effectLeft = 100 + r.nextInt(200);
            srvEffect = EFFECTS[r.nextInt(EFFECTS.length)];
            int amp = r.nextInt(2);
            sink.serverEntityEffect(nanos, SELF, srvEffect, amp);
            setServerEffect(srvEffect, amp);
            lastDelivery = queue(KIND_EFFECT, Math.max(lastDelivery, nanos + half), srvEffect, amp, 0);
        }
        if (s20Dirty) {
            s20Dirty = false;
            int n = (srvSprint ? 1 : 0) + (srvAmp >= 0 ? 1 : 0) + (srvSlow >= 0 ? 1 : 0);
            long[] most = new long[n];
            long[] least = new long[n];
            double[] amounts = new double[n];
            int[] ops = new int[n];
            int k = 0;
            if (srvAmp >= 0) {
                most[k] = SPEED_MOST;
                least[k] = SPEED_LEAST;
                amounts[k] = 0.20000000298023224D * (srvAmp + 1);
                ops[k++] = 2;
            }
            if (srvSlow >= 0) {
                most[k] = SLOW_MOST;
                least[k] = SLOW_LEAST;
                amounts[k] = -0.15000000596046448D * (srvSlow + 1);
                ops[k++] = 2;
            }
            if (srvSprint) {
                most[k] = SPRINT_MOST;
                least[k] = SPRINT_LEAST;
                amounts[k] = 0.30000001192092896D;
                ops[k] = 2;
            }
            sink.serverMovementSpeed(nanos + 1, 0.10000000149011612D, most, least, amounts, ops);
            lastDelivery = queue(KIND_S20, Math.max(lastDelivery, nanos + 1 + half), srvSprint ? 1 : 0, srvAmp,
                    srvSlow);
        }
    }

    private void setServerEffect(int id, int amp) {
        if (id == SPEED) {
            srvAmp = amp;
            s20Dirty = true;
        } else if (id == SLOWNESS) {
            srvSlow = amp;
            s20Dirty = true;
        }
    }
    private final int[] qKind = new int[QUEUE];
    private final long[] qTick = new long[QUEUE];
    private final int[] qA = new int[QUEUE];
    private final int[] qB = new int[QUEUE];
    private final int[] qC = new int[QUEUE];
    private int qHead;
    private int qSize;

    private long queue(int kind, long tick, int a, int b, int c) {
        int k = (qHead + qSize) % QUEUE;
        qKind[k] = kind;
        qTick[k] = tick;
        qA[k] = a;
        qB[k] = b;
        qC[k] = c;
        qSize++;
        return tick;
    }

    private boolean nearWater(PlayerPhysics p) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    if (world.state(fl(p.x) + dx, fl(p.y) + dy, fl(p.z) + dz) == WATER) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static int fl(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
