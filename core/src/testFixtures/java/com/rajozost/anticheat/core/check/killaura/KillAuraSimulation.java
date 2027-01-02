package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.sim.HumanClicks;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Frame-level simulation of a 1.8.9 client fighting other players, for the KillAura checks. Produces the server-side
 * wire log of one connection ({@link ConnectionEvents} calls in arrival or write order), following the client's code
 * (docs/reference/client-1.8.9.md):
 * <ul>
 *   <li>A frame first handles every server packet that has arrived (transactions are answered, teleports applied and
 *       answered with a C06 at the new position, a respawn replaces the player and turns it to yaw -180), then runs
 *       the ticks {@code Minecraft.Timer} grants, then renders. Rendering applies the mouse: integer counts times the
 *       sensitivity factor, rounded to float in every frame ({@code EntityRenderer.updateCameraAndRender},
 *       {@code Entity.setAngles}), or the smoothed camera (cinematic, OptiFine zoom) with its {@code MouseFilter}
 *       updated once per tick and scaled by the partial tick in every frame.</li>
 *   <li>A tick computes the mouse-over first (head yaw of the previous tick, live pitch, reach 3), handles the clicks
 *       ({@code C0A} then {@code C02} for each; an attack while sprinting stops the sprint), updates the camera filter,
 *       and sends the sprint change and the flying packet ({@code C03}-{@code C06} by what changed; position at least
 *       every 20 ticks).</li>
 *   <li>Both directions are in-order streams with latency and jitter.</li>
 * </ul>
 * A 1.13+ client turns the way its version's {@code MouseHandler} does ({@link Protocols#mouseTurn}): GLFW cursor events
 * at the mouse's report rate, each turned on its own (1.13-1.20.4, in double up to 1.16.5 and in float from 1.17) or
 * summed and turned once per frame (1.20.5+), with a double sensitivity, the cinematic camera's {@code SmoothDouble} and
 * the spyglass. The player alternates calm periods (looking around) and fights (aiming at the player in front and
 * clicking). An
 * {@link Aura} replaces parts of this the way cheat clients do. The server writes one transaction per tick and the
 * teleports and respawns of the profile.
 */
public final class KillAuraSimulation {

    public enum Aura {
        /** A legitimate client. */
        NONE,
        /** Attacks without the arm swing. */
        NO_SWING,
        /** Attacks after the tick's flying packet ("post" aura). */
        POST,
        /** Sends a sprint stop and start right before every attack (keep-sprint, super knockback). */
        SPRINT_RESET,
        /** Attacks the player in front and the one behind in the same tick. */
        MULTI,
        /**
         * Attacks two players standing in one line in front in the same tick, whenever the crosshair ray passes through
         * both ("piercing"). A vanilla mouse-over picks only the nearer one (T3).
         */
        MULTI_ALIGNED,
        /** Turns the camera exactly onto the target in every tick of a fight and attacks in the movement event. */
        ROTATE_VISIBLE,
        /** Sends the aim rotation in the flying packet only; the camera stays with the mouse. */
        ROTATE_SILENT,
        /** Like {@link #ROTATE_VISIBLE}, but rounds every turn to whole mouse steps ("GCD fix"). */
        ROTATE_GCD,
        /**
         * Smoothing aim (aim assist, "legit" aura): in every fight tick the camera turns a share of the angle left to
         * the target, drawn from [{@code smoothMin}, {@code smoothMax}], plus gaussian noise of {@code smoothNoiseDeg},
         * in whole mouse steps; the hand is off the mouse in fights and the clicks hit what the crosshair hits.
         */
        SMOOTH,
        /**
         * A triggerbot, or a clicker set to "only on entity": the hand aims, and a click goes out only while the
         * crosshair is on a player. {@code triggerMissShare} of them swing without attacking.
         */
        TRIGGER,
        /**
         * Switch aura over two players: attacks the front player and the second one in turn, {@code switchTicks} fight
         * ticks each, with the target's rotation in the flying packet only (silent, like {@link #ROTATE_SILENT}) or,
         * with {@code switchVisible}, on the camera too. The second player stands {@code secondYawDeg} from the front
         * one (behind when unset). Rotations are rounded to whole mouse steps with {@code switchGcd}.
         */
        SWITCH
    }

    /** HAND: ticks from the hit to W let go, 0-7, and W up 1-4 ticks: the spread of the corpus hands. */
    static final double[] HAND_DELAYS = {0.12, 0.13, 0.18, 0.16, 0.13, 0.10, 0.09, 0.09};
    static final double[] HAND_HOLDS = {0.50, 0.30, 0.15, 0.05};

    /** The corpus hands' delays with {@code delay}'s weight set to {@code share}, the others scaled to the rest. */
    public static double[] handDelaysWith(int delay, double share) {
        double[] w = HAND_DELAYS.clone();
        double rest = (1.0D - share) / (1.0D - HAND_DELAYS[delay]);
        for (int i = 0; i < w.length; i++) {
            w[i] = i == delay ? share : w[i] * rest;
        }
        return w;
    }

    /**
     * The sprint reset after a sprinting hit (W-tap), as 1.8.9's {@code onLivingUpdate}
     * plays it out: the hit's {@code setSprinting(false)} is undone in the same tick while the sprint key and W are
     * down, so only W let go (or an item in use, input times 0.2) stops the sprint and sends {@code STOP_SPRINTING}.
     */
    public enum SprintReset {
        /** Sprint key held, W never let go: no reset, the server's sprint stays off after a hit. */
        NONE,
        /** Sprint key held, a hand W-taps after a share of its hits: delay 0-7 ticks, W up 1-4 (the corpus hands). */
        HAND,
        /**
         * No sprint key: every sprinting hit stops the sprint in its tick; the hand double-taps W (up 1-4 ticks after
         * the hit, down, up, down), and {@code onLivingUpdate}'s toggle timer decides when the sprint starts (at the
         * second press, or already at the first while the timer of the last double tap still runs).
         */
        DOUBLE_TAP,
        /** A sprint reset module: W let go {@code resetDelayMin-Max} ticks after the hit, up {@code resetHoldMin-Max}. */
        MODULE,
        /**
         * A blockhit: the sword blocked ({@code C08}) {@code resetDelayMin-Max} ticks after the hit and released after
         * {@code resetHoldMin-Max}: the use stops the sprint, the release starts it (sprint key held).
         */
        BLOCK_HIT
    }

    /** How a {@link Aura#SMOOTH} assist plans each tick's turn from the angle left to the target. */
    public enum SmoothShape {
        /** A share of the angle left, drawn from [{@code smoothMin}, {@code smoothMax}] (exponential easing). */
        SHARE,
        /**
         * A capped constant speed: the angle left, at most [{@code smoothMin}, {@code smoothMax}] degrees per tick along
         * the direction to the target (both axes scaled together), linear easing.
         */
        LINEAR,
        /**
         * An eased path: from the view at the plan's start to the (moving) target along a cubic ease-in-out (the
         * Bezier {@code 3s^2 - 2s^3}), over {@code round(1 / share)} ticks, then planned again.
         */
        EASED,
        /** A share of the angle left plus {@code smoothMomentum} of the last planned turn (a second-order controller). */
        MOMENTUM
    }

    public static final class Profile {
        public String name = "default";
        public double durationMs = 120_000;
        /**
         * The client's protocol: 47 (1.8.9), or a 1.9+ release through ViaVersion, which attacks before its swing and
         * sends no flying packet for a tick without movement or turn (positions at least every 20 ticks).
         */
        public int protocol = 47;
        /**
         * 1.13+ (GLFW): mouse reports per second, each a cursor event with raw input (the default since 1.14); 0: one
         * event per frame (the system cursor, whose moves the window gets coalesced).
         */
        public double pollHz = 1000;
        /**
         * 1.13+: the cursor's resolution in counts: 1 for whole counts (Windows, X11), 1/256 for Wayland's fixed point,
         * 0 for any double (macOS).
         */
        public double mouseResolution = 1.0D;
        /**
         * 1.21.2+: the translator ends every tick with a flying packet ({@link ConnectionEvents#clientTickEnd},
         * ViaVersion 5.13+ on the server): a tick without a move or turn sends one without position or rotation.
         */
        public boolean tickEnd;
        /**
         * The server's protocol: 47 (1.8.8), or a modern server (1.20+), whose teleports carry an id the client
         * confirms and whose entities spawn in blocks.
         */
        public int server = 47;
        public double pingMs = 40;
        public double jitterMs = 10;
        public double fps = 120;
        public double fpsJitter = 0.3;
        /** Chance per second of a frame that takes 100-400 ms (several ticks in one frame). */
        public double stutterPerSecond = 0.05;
        public float sensitivity = 0.5F;
        public double cps = 9;
        /**
         * An autoclicker in place of the hand's clicks: every delay drawn uniformly from [{@code clickMinMs},
         * {@code clickMaxMs}] (a bounded random delay; a fixed delay when they are equal). Off at 0.
         */
        public double clickMinMs;
        public double clickMaxMs;
        /**
         * How long a click holds the button down, ms. While it is down after a click at nothing, the game takes no
         * other for ten ticks ({@code Minecraft.leftClickCounter}; {@code sendClickBlockToController} clears it once
         * the button is up). 0: not modelled, every click counts.
         */
        public double holdMs;
        /**
         * A hand that clicks only while it sees its crosshair on somebody: once it has been off for this long, ms, no
         * click comes until it is back. NaN: it clicks on.
         */
        public double stopsAfterMs = Double.NaN;
        /** And how long the crosshair is back on somebody, ms, before that hand clicks again: it has to see it first. */
        public double resumesAfterMs;
        /** {@link Aura#TRIGGER}: share of the clicks on a player that swing without an attack. */
        public double triggerMissShare;
        /** Each fight lasts between these, uniformly. */
        public double fightMinMs = 2000;
        public double fightMaxMs = 6000;
        public float startYaw;
        public boolean sprint = true;
        /** Cinematic camera (F8) the whole time. */
        public boolean cinematic;
        /** Chance per second, during fights, of switching the cinematic camera on for 0.5-3 s. */
        public double cinematicInFightPerSecond;
        /** Chance per second of an OptiFine zoom (smoothed camera, filters reset on release) for 0.2-2 s. */
        public double zoomPerSecond;
        /**
         * Chance per second of a zoom that scales the mouse by a quarter instead of smoothing it, for 0.2-2 s; on 1.17+
         * the spyglass (the mouse without its factor 8), on 1.13-1.16.5 nothing.
         */
        public double scaledZoomPerSecond;
        /** Chance per minute, outside fights, of opening the options for 1-3 s and picking another sensitivity. */
        public double sensitivityChangesPerMinute;
        /** Chance per second of a server teleport (S08) with a random rotation, absolute or relative. */
        public double teleportPerSecond;
        /** Time of a respawn (S07 then S08), or negative for none. */
        public double respawnAtMs = -1;
        public Aura aura = Aura.NONE;
        /** SMOOTH: the share of the angle left turned per tick, and the noise on each turn (degrees). */
        public double smoothMin = 0.3;
        public double smoothMax = 0.3;
        public double smoothNoiseDeg;
        /** SMOOTH: turn by whole mouse counts through {@code Entity.setAngles}, as the hand does (no "GCD fix"). */
        public boolean smoothMouseCounts;
        /**
         * SMOOTH with {@link #smoothMouseCounts}: spread each tick's counts evenly over the frames of the next 50 ms, as
         * an assist that adds to the mouse delta of every frame does, instead of turning them in one frame.
         */
        public boolean smoothFrames;
        /** SMOOTH: the shape of each tick's planned turn. */
        public SmoothShape smoothShape = SmoothShape.SHARE;
        /** SMOOTH {@link SmoothShape#MOMENTUM}: the share of the last planned turn carried into the next one. */
        public double smoothMomentum;
        /**
         * SMOOTH: correlation of the turn noise from tick to tick (0 = independent, 0.9 = a smooth wander of the same
         * spread), "jitter injection" that drifts instead of shaking.
         */
        public double smoothNoiseCorr;
        /** SMOOTH: whole mouse counts drawn uniformly from [-n, n] added to each tick's turn ("randomised GCD"). */
        public int smoothNoiseCounts;
        /**
         * SMOOTH: turn the yaw only; the pitch keeps the float it had when the fight started, since the hand is off the
         * mouse (a horizontal-only aim assist).
         */
        public boolean smoothYawOnly;
        /** SMOOTH: the turns are sent as computed, not rounded to whole mouse steps. */
        public boolean smoothUnrounded;
        /** SWITCH: fight ticks on one target before switching to the other. */
        public int switchTicks = 4;
        public boolean switchVisible;
        public boolean switchGcd;
        /** Yaw of the second player as seen from the start, in degrees from the front one (NaN: behind, as before). */
        public double secondYawDeg = Double.NaN;
        /** The sprint reset after hits ({@link SprintReset}). */
        public SprintReset sprintReset = SprintReset.NONE;
        /** DOUBLE_TAP: ticks the toggle timer runs (7; 1.21.11's option {@code sprintWindow} allows 0-10). */
        public int sprintWindow = 7;
        /** {@link SprintReset#HAND}, {@link SprintReset#MODULE}, {@link SprintReset#BLOCK_HIT}: share of hits reset. */
        public double resetChance = 1.0D;
        /** MODULE and BLOCK_HIT: ticks from the hit to W let go (or the block), uniform. */
        public int resetDelayMin;
        public int resetDelayMax;
        /** MODULE and BLOCK_HIT: ticks W stays up (or the block is held), uniform. */
        public int resetHoldMin = 1;
        public int resetHoldMax = 1;
        /**
         * HAND: weights of the ticks from the hit to W let go, 0-7 (the corpus hands: 12 % in the hit tick; 7.6 % of all
         * their resets end up locked to it, 27 % at most in one trace). {@link KillAuraSimulation#handDelaysWith}
         * reweights one delay.
         */
        public double[] handDelays = HAND_DELAYS.clone();
        /**
         * HAND: share of the resets that repeat the last reset's delay and hold exactly, a hand in a rhythm (0: each
         * drawn on its own; the corpus hands measure about 0 pooled, 8.1 % locked after a locked reset against 7.6 %
         * after another, and about 0.15 at most in one trace).
         */
        public double resetRepeat;
        /**
         * The stream reports the server's echo of the own flag byte ({@code serverSelfFlags}, live servers from
         * 2026-12-19): after each sprint action the server's next tick sends the flag back. The simulated client does
         * not apply the echo (a key holder's W-tap cancels it in the same tick; the double-tap sprinter's echo start is
         * left out). Off: an old trace, the check guesses the echoes.
         */
        public boolean reportSelfFlags;
        /**
         * HitSelect: every click in the first {@code hitSelectWait} ticks after a landed hit (one 10+ ticks after the
         * last landed one, the module's own count) is dropped whole, no swing (0: off). 10 is the damage pause; more is
         * a module that waits for the server's hurt animation (10 + the round trip) or adds a delay.
         */
        public int hitSelectWait;
        /** HitSelect: share of landed hits after which the module holds the clicks back. */
        public double hitSelectChance = 1.0D;
        /** What the player does every 5 s of a fight ({@link Busy}). */
        public Busy busy = Busy.NONE;
        /** Share of the clicks that attack while the player is {@link #busy} (0: vanilla, every one is swallowed). */
        public double busyAttackChance;
        /** How the aura makes the use look over before it attacks through it ({@link Hide}). */
        public Hide busyHide = Hide.NONE;
        /**
         * {@link Aura#SPRINT_RESET} and {@link Aura#POST}: below 1 the hand clicks as without an aura, and the module puts
         * this share of its hits out of the vanilla order.
         */
        public double disorderShare = 1.0D;
        /**
         * A legit player's hand fitted to a corpus trace ({@link HumanHand}, {@code docs/HUMAN-MODEL.md}): aims in
         * fights in place of the default hand. Null: the default hand.
         */
        public HumanHand.Skill humanHand;
        /** A legit player's clicks fitted to a corpus trace ({@link HumanClicks}) in place of {@code cps}. */
        public HumanClicks.Skill humanClicks;
        /** Fights to play instead of the standing opponents and the strafing player ({@link Track}); null: those. */
        public Track track;
        /**
         * An aim assist on top of {@link #humanHand} (an AimAssist module): in fights it turns this share of
         * the angle left per 50 ms, frame by frame in whole mouse counts, on top of what the hand turns. 0: none.
         */
        public double assistShare;
        /** The assist also pulls the pitch (to the middle of the body). */
        public boolean assistPitch;
        /** The assist turns at most this many degrees per 50 ms ("speed"). */
        public double assistSpeed = Double.POSITIVE_INFINITY;
        /** The assist lets go of the yaw inside this share of the target's half width ("stop on target"). */
        public double assistFree;
        /** The assist aims at where the target was drawn this long ago. */
        public double assistDelayMs;

        /** The hand and clicks of fitted corpus players (either may be null), at the hand's sensitivity. */
        public Profile human(HumanHand.Skill hand, HumanClicks.Skill clicks) {
            humanHand = hand;
            humanClicks = clicks;
            if (hand != null) {
                sensitivity = hand.sensitivity;
            }
            return this;
        }

        public Profile named(String n) {
            name = n;
            return this;
        }

        public Profile aura(Aura a) {
            aura = a;
            return this;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /**
     * Fights as a player had them: where they stood and where they saw the opponent, tick by tick, in fights and on the
     * way between them. The player walks the same way and the server sends moves that put the opponent there, so only
     * the aim and the clicks are the simulation's. Index 0 is the first client tick.
     */
    public static final class Track {
        public final double[] x;
        public final double[] y;
        public final double[] z;
        public final double[] targetX;
        public final double[] targetY;
        public final double[] targetZ;
        public final boolean[] fight;

        public Track(int ticks) {
            x = new double[ticks];
            y = new double[ticks];
            z = new double[ticks];
            targetX = new double[ticks];
            targetY = new double[ticks];
            targetZ = new double[ticks];
            fight = new boolean[ticks];
        }

        public int ticks() {
            return x.length;
        }

        /** The simulated time that plays all of it. */
        public double durationMs() {
            return FIRST_FRAME_MS + 50.0D * ticks();
        }

        private int at(long tick) {
            return (int) Math.max(0L, Math.min(x.length - 1L, tick));
        }
    }

    /** How an aura makes a use look over while the server goes on with it. */
    public enum Hide {
        /** Not at all. */
        NONE,
        /** One click without effect (mode 3 in survival) on the slot in hand, the window closed again. */
        CLICK,
        /** Another slot at the tick's start and back right before the tick's attack: one server tick, so it goes on. */
        SWAP,
        /** The server resends the inventory (a click it rejects): the client's use is over, the server's is not. */
        RESYNC
    }

    /** A use or dig during which a vanilla client sends no attack without ending it first ({@code Minecraft.runTick}). */
    public enum Busy {
        NONE,
        /** Eats a golden apple: C08, over once the server's S2F arrives (32 server ticks and the way back). */
        EAT,
        /** Blocks with an unbreakable sword for 2 s: C08, then C07 RELEASE. */
        BLOCK,
        /**
         * Breaks stone with a wooden pickaxe (23 ticks): C07 START, a swing per tick, C07 FINISH. The crosshair stays on
         * the block, so vanilla clicks hit nobody.
         */
        DIG
    }

    /** What the simulated client did. */
    public static final class Stats {
        public long frames;
        public long ticks;
        public long attacks;
        /** Attacks sent while {@link Profile#busy}. */
        public long busyAttacks;
        public long fightTicks;
        public long smoothedFrames;
        public long scaledFrames;
        public long teleports;
        public long sensitivityChanges;
        public long rotatedTicks;
        /** Ticks a 1.9+ client sent no flying packet for (no move, no turn). */
        public long skippedTicks;
        /** Fight ticks whose crosshair ray entered the front player, and the sum of all fight ticks' yaw errors. */
        public long aimedTicks;
        public double yawErrorSum;
        /** Start of the first fight, in seconds from the join. */
        public double firstFightSeconds;
    }

    public static final int SELF_ID = 1;
    public static final int FRONT_ID = 10;
    public static final int BACK_ID = 11;

    private static final double REACH = 3.0D;
    private static final double EYE = (double) 1.62F;
    private static final double FIRST_FRAME_MS = 100.0D;
    private static final double SPAWN_MS = 300.0D;
    private static final double STRAFE = 0.6D;
    private static final double STRAFE_PERIOD_TICKS = 60.0D;
    private static final int RELATIVE_YAW = 0x08;
    private static final int RELATIVE_PITCH = 0x10;

    private interface WireEvent {
        void apply(ConnectionEvents sink, long nanos);
    }

    private static final class Timed {
        final double t;
        final long order;
        final WireEvent event;

        Timed(double t, long order, WireEvent event) {
            this.t = t;
            this.order = order;
            this.event = event;
        }
    }

    private static final int S_TX = 0;
    private static final int S_POSLOOK = 1;
    private static final int S_RESPAWN = 2;
    private static final int S_SPAWN = 3;
    private static final int S_MOVE = 4;

    private static final class Down {
        final double arrival;
        final int type;
        final short txId;
        final int entityId;
        final double x;
        final double y;
        final double z;
        final float yaw;
        final float pitch;
        final int flags;

        Down(double arrival, int type, short txId, int entityId, double x, double y, double z, float yaw, float pitch,
             int flags) {
            this.arrival = arrival;
            this.type = type;
            this.txId = txId;
            this.entityId = entityId;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.flags = flags;
        }
    }

    /** {@code SmoothDouble}, 1.14.4-1.21.11 (the 1.13.2 {@code MouseSmoother} is the same). */
    private static final class SmoothDouble {
        private double targetValue;
        private double remainingValue;
        private double lastAmount;

        double getNewDeltaValue(double in, double dt) {
            targetValue += in;
            double d = targetValue - remainingValue;
            double lerp = lastAmount + 0.5D * (d - lastAmount);
            double sign = Math.signum(d);
            if (sign * d > sign * lastAmount) {
                d = lerp;
            }
            lastAmount = lerp;
            remainingValue += d * dt;
            return d * dt;
        }

        void reset() {
            targetValue = 0.0D;
            remainingValue = 0.0D;
            lastAmount = 0.0D;
        }
    }

    private static final class MouseFilter {
        private float a;
        private float b;
        private float c;

        /** {@code MouseFilter.smooth}, 1.8.9. */
        float smooth(float in, float k) {
            a += in;
            in = (a - b) * k;
            c += (in - c) * 0.5F;
            if (in > 0.0F && in > c || in < 0.0F && in < c) {
                in = c;
            }
            b += in;
            return in;
        }
    }

    private final Profile p;
    private final Random rnd;
    /** Draws of the SMOOTH aura (keeps the other profiles' draws as they were). */
    private final Random auraRnd;
    private final Stats stats = new Stats();
    private final List<Timed> wire = new ArrayList<>();
    private final List<Down> down = new ArrayList<>();
    private long order;
    private double lastDown;
    /** Track: the packets of one server tick travel together. */
    private double flushAt = Double.NaN;
    private double flushWay;
    private double lastUp;

    // Fights and clicks, generated up front: [start, end) in ms, click times in ms.
    private final List<double[]> fights = new ArrayList<>();
    private final List<Double> clicks = new ArrayList<>();
    /** When the button of each click is up again, and of the last one pressed; {@code Minecraft.leftClickCounter}. */
    private final List<Double> releases = new ArrayList<>();
    private double buttonUp;
    private int leftClickCounter;
    private final Random holdRnd;
    /** Since when the crosshair is on nobody, or NaN. */
    private double offSince = Double.NaN;
    private double resumesAt = Double.NEGATIVE_INFINITY;
    private int nextClick;
    private double currentFrame;

    // Client player.
    private double x;
    private double y = 64.0D;
    private double z;
    private double strafeCenterX;
    private float yaw;
    private float pitch;
    private float yawHead;
    private boolean sprinting;
    private boolean serverSprintState;
    // Sprint reset: drawn from their own random stream so profiles without one replay as before.
    private final Random resetRnd;
    /** W up (MODULE, HAND) or the item in use (BLOCK_HIT) in ticks [resetFrom, resetUntil). */
    private long resetFrom = -1;
    private long resetUntil = -1;
    /** DOUBLE_TAP: W is up in ticks tapUp and tapUp + 2 (a double tap), the toggle timer, W down last tick. */
    private long tapUp = 2;
    /** HAND: the last reset's delay and hold. */
    private int lastHandDelay;
    private int lastHandHold;
    private int toggleTimer;
    private boolean forwardBefore = true;
    /** HitSelect: the tick of the last landed hit in the module's own count, and the first tick it lets clicks through. */
    private long landedTick = Long.MIN_VALUE / 2;
    private long holdUntil = Long.MIN_VALUE / 2;
    /** Busy: the clicks kept, from their own random stream; since and until which tick. */
    private final Random busyRnd;
    private long busySince = -1;
    /** {@link Hide}: from when on the use looks over (NaN: not yet asked for). */
    private double hiddenAt;
    /** When the server ends the use of the item ({@link #selfFlags}). */
    private double serverUseUntil;
    private long busyUntil = -1;
    /** EAT: when the client has the server's S2F. */
    private double eatenAt;
    private long nextBusy = 100;
    private int digX;
    private double lastReportedX;
    private double lastReportedY;
    private double lastReportedZ;
    private float lastReportedYaw;
    private float lastReportedPitch;
    private int positionUpdateTicks;
    private long tickIndex;
    private int presses;
    private float sensitivity;
    /** 1.13+: {@code options.sensitivity}, a double. */
    private double sensitivityD;
    private double guiUntil = -1;

    // Client view of the other players: FRONT and BACK, null until spawned.
    private final double[][] view = new double[2][];
    private final double[][] serverPositions = new double[2][];
    // Track: the front player's position a tick earlier, where its last move leads, the steps left of the client's
    // interpolation (otherPlayerMPPosRotationIncrements), the player's own position a tick earlier.
    private final double[] viewBefore = new double[3];
    private final double[] viewGoal = new double[3];
    private int viewSteps;
    private double xBefore;
    private double yBefore;
    private double zBefore;
    /** Track: the front player's position as last sent (1/32 blocks). */
    private final int[] sentFixed = new int[3];
    private final HandAssist assist;

    // Camera.
    private boolean cinematicKey;
    private double cinematicUntil = -1;
    private boolean zoom;
    private double zoomUntil = -1;
    private boolean scaledZoom;
    private double scaledZoomUntil = -1;
    private MouseFilter filterX = new MouseFilter();
    private MouseFilter filterY = new MouseFilter();
    private float smoothCamYaw;
    private float smoothCamPitch;
    private float smoothCamPartialTicks;
    private float smoothCamFilterX;
    private float smoothCamFilterY;
    // 1.13+ mouse: Protocols.mouseTurn, the cinematic camera's smoothers, the last turnPlayer (ms), counts not yet
    // reported by the mouse, and the last poll of the events.
    private final int mouse;
    private final SmoothDouble smoothTurnX = new SmoothDouble();
    private final SmoothDouble smoothTurnY = new SmoothDouble();
    private double lastTurnMs = Double.NaN;
    private double unreportedX;
    private double unreportedY;
    private double lastPollMs;

    // Timer.
    private float elapsedPartialTicks;
    private double lastTimerMs;

    // Hand: mouse position in counts, driven towards a desired view.
    private double handX;
    private double handY;
    private double desiredYaw;
    private double desiredPitch;
    private double nextGlance;
    private double aimNoiseYaw;
    private double aimNoisePitch;
    private float auraYawNoise;
    private float auraPitchNoise;
    // SMOOTH spread over frames: the last tick's turn in counts, its time, and the counts already rendered.
    private int auraTurnX;
    private int auraTurnY;
    private double auraTurnAt;
    private int auraDoneX;
    private int auraDoneY;
    // SMOOTH shapes: correlated noise, the last planned turn, the eased path's start and progress.
    private double auraNoiseYaw;
    private double auraNoisePitch;
    private float auraLastYaw;
    private float auraLastPitch;
    private float easeStartYaw;
    private float easePitchStart;
    private int easeTick = Integer.MAX_VALUE;
    // SWITCH: the player attacked now (0 front, 1 second) and the fight ticks left on it.
    private int switchTarget;
    private int switchLeft;
    // Fitted human hand and clicks (own random streams, so the default profiles draw exactly as before).
    private final HumanHand human;
    private final HumanClicks humanClicks;
    private final int[] humanCounts = new int[2];
    private boolean humanFight;

    private final Aabb box = new Aabb();
    private final Vec3 look = new Vec3();

    public KillAuraSimulation(Profile profile, long seed) {
        this.p = profile;
        this.rnd = new Random(seed);
        this.auraRnd = new Random(seed * 31L + 5);
        this.resetRnd = new Random(seed * 31L + 11);
        this.busyRnd = new Random(seed * 31L + 13);
        this.holdRnd = new Random(seed * 31L + 23);
        this.sensitivity = profile.sensitivity;
        this.sensitivityD = profile.sensitivity;
        this.mouse = Protocols.mouseTurn(profile.protocol);
        this.assist = new HandAssist(profile);
        this.human = profile.humanHand == null ? null : new HumanHand(profile.humanHand, new Random(seed * 31L + 17));
        this.humanClicks = profile.humanClicks == null ? null
                : new HumanClicks(profile.humanClicks, new Random(seed * 31L + 19));
    }

    public Stats stats() {
        return stats;
    }

    /** Runs the simulation and replays the server-side wire log into {@code sink}. */
    public void run(ConnectionEvents sink) {
        boolean aligned = p.aura == Aura.MULTI_ALIGNED;
        serverPositions[0] = new double[]{0.0D, 64.0D, aligned ? 1.6D : 2.2D};
        serverPositions[1] = new double[]{0.0D, 64.0D, aligned ? 2.5D : -2.2D};
        if (!Double.isNaN(p.secondYawDeg)) {
            double a = Math.toRadians(p.secondYawDeg);
            serverPositions[1] = new double[]{-2.2D * Math.sin(a), 64.0D, 2.2D * Math.cos(a)};
        }
        if (p.track != null) {
            serverPositions[0] = trackGoal(trackTick(SPAWN_MS));
            serverPositions[1] = new double[]{0.0D, 64.0D, -200.0D};
        }
        schedule();
        server();
        client();
        wire.sort((a, b) -> a.t != b.t ? Double.compare(a.t, b.t) : Long.compare(a.order, b.order));
        for (Timed e : wire) {
            e.event.apply(sink, (long) (e.t * 1_000_000.0D));
        }
    }

    // ---- schedule -------------------------------------------------------------------------------------------------

    private void schedule() {
        if (p.track != null) {
            boolean[] fight = p.track.fight;
            for (int i = 0; i < fight.length; i++) {
                int from = i;
                while (i < fight.length && fight[i]) {
                    i++;
                }
                if (i > from) {
                    fight(FIRST_FRAME_MS + 50.0D * from, FIRST_FRAME_MS + 50.0D * i);
                }
            }
            return;
        }
        double t = 4000.0D + rnd.nextDouble() * 2000.0D;
        while (t < p.durationMs - 3000.0D) {
            double end = t + p.fightMinMs + rnd.nextDouble() * (p.fightMaxMs - p.fightMinMs);
            fight(t, end);
            t = end + 1500.0D + rnd.nextDouble() * 2500.0D;
        }
    }

    /** A fight and its clicks. */
    private void fight(double t, double end) {
        if (fights.isEmpty()) {
            stats.firstFightSeconds = t / 1000.0D;
        }
        fights.add(new double[]{t, end});
        double c = t + rnd.nextDouble() * 150.0D;
        if (humanClicks != null) {
            humanClicks.start(c);
        }
        while (c < end) {
            clicks.add(c);
            releases.add(c + p.holdMs * (0.6D + 0.8D * holdRnd.nextDouble()));
            c += humanClicks != null ? humanClicks.interval()
                    : p.clickMaxMs > 0.0D ? p.clickMinMs + rnd.nextDouble() * (p.clickMaxMs - p.clickMinMs)
                    : Math.max(40.0D, -Math.log(1.0D - rnd.nextDouble()) * 1000.0D / p.cps);
        }
        if (humanClicks != null) {
            humanClicks.stop(end);
        }
    }

    private boolean fighting(double t) {
        for (double[] f : fights) {
            if (t >= f[0] && t < f[1]) {
                return true;
            }
        }
        return false;
    }

    // ---- server ---------------------------------------------------------------------------------------------------

    private void server() {
        if (p.server != 47) {
            write(0.0D, (s, n) -> s.serverVersion(n, p.server));
        }
        if (p.protocol != 47) {
            int protocol = p.protocol;
            write(0.0D, (s, n) -> s.clientVersion(n, protocol));
            if (p.tickEnd && Protocols.sendsTickEnd(protocol)) {
                write(0.0D, (s, n) -> s.clientTickEnd(n));
            }
        }
        write(0.0D, (s, n) -> {
            s.serverJoinGame(n, SELF_ID);
            s.serverGameMode(n, ConnectionEvents.GAME_MODE_SURVIVAL);
        });
        posLook(0.0D, 0.0D, 64.0D, 0.0D, p.startYaw, 0.0F, 0);
        if (p.reportSelfFlags) {
            write(0.0D, (sink, n) -> sink.serverSelfFlags(n, -1));
        }
        int k = 0;
        boolean respawned = false;
        double spawnAt = SPAWN_MS;
        double nextTeleport = p.teleportPerSecond > 0 ? 3000.0D + exp(1000.0D / p.teleportPerSecond) : Double.MAX_VALUE;
        for (double s = 50.0D; s < p.durationMs; s += 50.0D) {
            tx(s, k++);
            if (p.track != null && s > spawnAt && ((long) (s / 50.0D) & 1L) == 0L) {
                // Between two transactions, as the plugin's own pings enclose the server's entity moves.
                trackMove(s);
                tx(s, k++);
            }
            if (s == spawnAt) {
                for (int i = 0; i < 2; i++) {
                    spawn(s, i);
                }
                tx(s, k++);
            }
            if (p.respawnAtMs >= 0 && !respawned && s >= p.respawnAtMs) {
                respawned = true;
                write(s, (sink, n) -> {
                    sink.serverRespawn(n);
                    sink.serverGameMode(n, ConnectionEvents.GAME_MODE_SURVIVAL);
                });
                down(s, S_RESPAWN, (short) 0, 0, 0, 0, 0, 0, 0, 0);
                posLook(s, 0.5D, 64.0D, 0.0D, (float) (rnd.nextDouble() * 360.0D - 180.0D), 0.0F, 0);
                spawnAt = s + 300.0D;
            }
            if (s >= nextTeleport) {
                nextTeleport = s + exp(1000.0D / p.teleportPerSecond);
                double tx = 0.5D * (rnd.nextDouble() - 0.5D);
                if (rnd.nextBoolean()) {
                    // Rotation relative, e.g. a setback that keeps where the player looks (or turns it a little).
                    float dYaw = rnd.nextBoolean() ? 0.0F : (float) (rnd.nextGaussian() * 30.0D);
                    posLook(s, tx, 64.0D, 0.0D, dYaw, 0.0F, RELATIVE_YAW | RELATIVE_PITCH);
                } else {
                    posLook(s, tx, 64.0D, 0.0D, (float) (rnd.nextDouble() * 360.0D - 180.0D),
                            (float) (rnd.nextDouble() * 60.0D - 30.0D), 0);
                }
            }
        }
    }

    private void tx(double t, int k) {
        short id = (short) -(1 + k % 32767);
        write(t, (s, n) -> s.serverTransaction(n, 0, id, false));
        down(t, S_TX, id, 0, 0, 0, 0, 0, 0, 0);
    }

    private void spawn(double t, int i) {
        int id = i == 0 ? FRONT_ID : BACK_ID;
        double[] pos = serverPositions[i];
        int fx = (int) Math.floor(pos[0] * 32.0D);
        int fy = (int) Math.floor(pos[1] * 32.0D);
        int fz = (int) Math.floor(pos[2] * 32.0D);
        if (i == 0) {
            sentFixed[0] = fx;
            sentFixed[1] = fy;
            sentFixed[2] = fz;
        }
        if (p.server != 47) {
            write(t, (s, n) -> s.serverEntitySpawn(n, id, -1, fx / 32.0D, fy / 32.0D, fz / 32.0D));
        } else {
            write(t, (s, n) -> s.serverSpawnPlayer(n, id, fx, fy, fz));
        }
        down(t, S_SPAWN, (short) 0, id, fx / 32.0D, fy / 32.0D, fz / 32.0D, 0, 0, 0);
    }

    /** The client tick that plays a move sent at {@code t} (sent every other tick, on the way half the ping). */
    private int trackTick(double t) {
        return p.track.at(Math.round((t + p.pingMs / 2.0D + p.jitterMs / 2.0D - FIRST_FRAME_MS) / 50.0D + 0.5D));
    }

    /**
     * Where the server must say the front player is for the client to see it where the track has it after client ticks
     * {@code i} and {@code i + 1}: the client moves a third of the way there in the first and half the rest in the
     * second ({@code EntityOtherPlayerMP.onLivingUpdate}).
     */
    private double[] trackGoal(int i) {
        Track a = p.track;
        int from = a.at(i - 1L);
        int to = a.at(i + 1L);
        return new double[]{a.targetX[from] + 1.5D * (a.targetX[to] - a.targetX[from]),
                a.targetY[from] + 1.5D * (a.targetY[to] - a.targetY[from]),
                a.targetZ[from] + 1.5D * (a.targetZ[to] - a.targetZ[from])};
    }

    /** EntityTrackerEntry: a relative move in 1/32 blocks (a teleport from 4 blocks) every other tick. */
    private void trackMove(double t) {
        double[] goal = trackGoal(trackTick(t));
        int fx = (int) Math.floor(goal[0] * 32.0D);
        int fy = (int) Math.floor(goal[1] * 32.0D);
        int fz = (int) Math.floor(goal[2] * 32.0D);
        int dx = fx - sentFixed[0];
        int dy = fy - sentFixed[1];
        int dz = fz - sentFixed[2];
        if (dx == 0 && dy == 0 && dz == 0) {
            return;
        }
        sentFixed[0] = fx;
        sentFixed[1] = fy;
        sentFixed[2] = fz;
        if (Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))) < 128) {
            write(t, (s, n) -> s.serverEntityRelativeMove(n, FRONT_ID, dx, dy, dz, true));
        } else {
            write(t, (s, n) -> s.serverEntityTeleport(n, FRONT_ID, fx, fy, fz, true));
        }
        down(t, S_MOVE, (short) 0, FRONT_ID, fx / 32.0D, fy / 32.0D, fz / 32.0D, 0, 0, 0);
    }

    private int teleportId;

    private void posLook(double t, double px, double py, double pz, float pyaw, float ppitch, int flags) {
        int id = p.server != 47 ? ++teleportId : 0;
        if (id != 0) {
            write(t, (s, n) -> s.serverTeleport(n, id, px, py, pz, 0.0D, 0.0D, 0.0D, pyaw, ppitch, flags));
        } else {
            write(t, (s, n) -> s.serverPlayerPosLook(n, px, py, pz, pyaw, ppitch, flags));
        }
        down(t, S_POSLOOK, (short) 0, id, px, py, pz, pyaw, ppitch, flags);
    }

    private void write(double t, WireEvent e) {
        wire.add(new Timed(t, order++, e));
    }

    private void down(double t, int type, short txId, int entityId, double px, double py, double pz, float pyaw,
                      float ppitch, int flags) {
        if (p.track == null || t != flushAt) {
            flushAt = t;
            flushWay = oneWay();
        }
        double arrival = Math.max(lastDown, t + flushWay);
        lastDown = arrival;
        down.add(new Down(arrival, type, txId, entityId, px, py, pz, pyaw, ppitch, flags));
    }

    private void up(double t, WireEvent e) {
        double arrival = Math.max(lastUp, t + oneWay());
        lastUp = arrival;
        wire.add(new Timed(arrival, order++, e));
    }

    private double oneWay() {
        return p.pingMs / 2.0D + rnd.nextDouble() * p.jitterMs;
    }

    private double exp(double meanMs) {
        return -Math.log(1.0D - rnd.nextDouble()) * meanMs;
    }

    // ---- client: frames -------------------------------------------------------------------------------------------

    private void client() {
        double t = FIRST_FRAME_MS;
        lastTimerMs = t;
        int next = 0;
        cinematicKey = p.cinematic;
        yaw = p.startYaw;
        desiredYaw = yaw;
        double lastFrame = t;
        while (t < p.durationMs) {
            stats.frames++;
            currentFrame = t;
            // Packet handlers run first (scheduled tasks), before the frame's ticks.
            while (next < down.size() && down.get(next).arrival <= t) {
                handle(down.get(next++), t);
            }
            double elapsed = Math.min(1.0D, Math.max(0.0D, (t - lastTimerMs) / 1000.0D));
            lastTimerMs = t;
            elapsedPartialTicks = (float) ((double) elapsedPartialTicks + elapsed * 20.0D);
            int ticks = (int) elapsedPartialTicks;
            elapsedPartialTicks -= (float) ticks;
            ticks = Math.min(ticks, 10);
            while (nextClick < clicks.size() && clicks.get(nextClick) <= t) {
                if (t >= guiUntil) {
                    presses++;
                    buttonUp = releases.get(nextClick);
                }
                nextClick++;
            }
            for (int i = 0; i < ticks; i++) {
                tick(t);
            }
            render(t, t - lastFrame, elapsedPartialTicks);
            lastFrame = t;
            double frame = 1000.0D / p.fps * (1.0D + (rnd.nextDouble() * 2.0D - 1.0D) * p.fpsJitter);
            if (rnd.nextDouble() < p.stutterPerSecond * frame / 1000.0D) {
                frame = 100.0D + rnd.nextDouble() * 300.0D;
            }
            t += frame;
        }
    }

    private void handle(Down d, double t) {
        switch (d.type) {
            case S_TX:
                up(t, (s, n) -> s.clientTransaction(n, 0, d.txId, true));
                break;
            case S_POSLOOK: {
                // NetHandlerPlayClient.handlePlayerPosLook: position absolute here, rotation absolute or relative,
                // then setRotation wraps it (% 360), and the answer is sent at once with onGround false. The
                // lastReported fields are not touched, so the next tick reports the change again.
                stats.teleports++;
                x = d.x;
                y = d.y;
                z = d.z;
                strafeCenterX = x - STRAFE * Math.sin(2.0D * Math.PI * tickIndex / STRAFE_PERIOD_TICKS);
                float newYaw = (d.flags & RELATIVE_YAW) != 0 ? d.yaw + yaw : d.yaw;
                float newPitch = (d.flags & RELATIVE_PITCH) != 0 ? d.pitch + pitch : d.pitch;
                yaw = newYaw % 360.0F;
                pitch = newPitch % 360.0F;
                double ax = x;
                double ay = y;
                double az = z;
                float ayaw = yaw;
                float apitch = pitch;
                up(t, (s, n) -> {
                    if (d.entityId != 0) {
                        s.clientTeleportConfirm(n, d.entityId);
                    }
                    s.clientFlying(n, true, ax, ay, az, true, ayaw, apitch, false);
                });
                break;
            }
            case S_RESPAWN:
                // Minecraft.setDimensionAndSpawnPlayer: a new player entity, turned by flipPlayer, all entities gone.
                yaw = -180.0F;
                pitch = 0.0F;
                yawHead = 0.0F;
                sprinting = false;
                serverSprintState = false;
                lastReportedX = 0.0D;
                lastReportedY = 0.0D;
                lastReportedZ = 0.0D;
                lastReportedYaw = 0.0F;
                lastReportedPitch = 0.0F;
                positionUpdateTicks = 0;
                view[0] = null;
                view[1] = null;
                break;
            case S_SPAWN:
                view[d.entityId == FRONT_ID ? 0 : 1] = new double[]{d.x, d.y, d.z};
                if (d.entityId == FRONT_ID) {
                    viewBefore[0] = d.x;
                    viewBefore[1] = d.y;
                    viewBefore[2] = d.z;
                    viewSteps = 0;
                }
                break;
            case S_MOVE:
                viewGoal[0] = d.x;
                viewGoal[1] = d.y;
                viewGoal[2] = d.z;
                viewSteps = 3;
                break;
            default:
                throw new IllegalStateException();
        }
    }

    // ---- client: tick ---------------------------------------------------------------------------------------------

    private void tick(double t) {
        stats.ticks++;
        tickIndex++;
        boolean fight = fighting(t);
        if (fight) {
            stats.fightTicks++;
        }
        updateKeys(t, fight);
        if (fight && view[0] != null) {
            double error = Math.toDegrees(Math.atan2(x - view[0][0], view[0][2] - z)) - yaw;
            stats.yawErrorSum += Math.abs(error - 360.0D * Math.round(error / 360.0D));
            if (rayEntry(0) != Intersections.MISS) {
                stats.aimedTicks++;
            }
        }

        // Minecraft.runTick: mouse-over first, with the head yaw of the previous tick.
        int hit = mouseOver();
        int n = presses;
        presses = 0;
        if (leftClickCounter > 0) {
            leftClickCounter--;
        }
        if (stopped(t, hit != -1)) {
            n = 0;
        }
        int auraClicks = 0;
        boolean busy = busyTick(t);
        for (int i = 0; i < n; i++) {
            if (busy) {
                if (hit != -1 && busySince >= 0 && busyRnd.nextDouble() < p.busyAttackChance && hidden(t, hit)) {
                    stats.busyAttacks++;
                    click(hit);
                }
                continue;
            }
            if (tickIndex < holdUntil) {
                // The module drops the whole click while the target cannot take damage (and its extra wait).
                continue;
            }
            if (p.sprintReset == SprintReset.BLOCK_HIT && tickIndex > resetFrom && tickIndex <= resetUntil) {
                // Minecraft.runTick while an item is in use (up to the tick that releases it): clicks are swallowed.
                continue;
            }
            switch (p.aura) {
                case NONE:
                case SMOOTH:
                    handClick(hit);
                    break;
                case TRIGGER:
                    if (hit != -1 && auraRnd.nextDouble() < p.triggerMissShare) {
                        swing();
                    } else if (hit != -1) {
                        click(hit);
                    }
                    break;
                case NO_SWING:
                    if (hit != -1) {
                        attack(hit);
                    }
                    break;
                case SPRINT_RESET:
                case POST:
                    if (p.disorderShare < 1.0D && (hit != FRONT_ID || auraRnd.nextDouble() >= p.disorderShare)) {
                        handClick(hit);
                    } else if (p.aura == Aura.POST) {
                        auraClicks++;
                    } else {
                        up(t, (s, nn) -> s.clientEntityAction(nn, ConnectionEvents.ACTION_STOP_SPRINTING));
                        up(t, (s, nn) -> s.clientEntityAction(nn, ConnectionEvents.ACTION_START_SPRINTING));
                        click(FRONT_ID);
                    }
                    break;
                case MULTI:
                    click(FRONT_ID);
                    click(BACK_ID);
                    break;
                case MULTI_ALIGNED:
                    if (hit == FRONT_ID && rayEntry(1) <= REACH) {
                        click(FRONT_ID);
                        click(BACK_ID);
                    } else if (hit != -1) {
                        click(hit);
                    } else {
                        swing();
                    }
                    break;
                default:
                    // The rotation auras attack from the movement event.
                    auraClicks++;
                    break;
            }
        }

        if (t >= buttonUp) {
            leftClickCounter = 0;
        }

        // EntityRenderer.updateRenderer: the smoothed camera's filter, once per tick (up to 1.12.2).
        if (legacyMouse() && smoothCamera()) {
            float f = sensitivity * 0.6F + 0.2F;
            float f1 = f * f * f * 8.0F;
            smoothCamFilterX = filterX.smooth(smoothCamYaw, 0.05F * f1);
            smoothCamFilterY = filterY.smooth(smoothCamPitch, 0.05F * f1);
            smoothCamPartialTicks = 0.0F;
            smoothCamYaw = 0.0F;
            smoothCamPitch = 0.0F;
        }

        startBusy(t, fight, n);
        // Minecraft.runTick: the use key (rightClickMouse: C08 before the player tick), its release (C07).
        if (p.sprintReset == SprintReset.BLOCK_HIT) {
            if (tickIndex == resetFrom) {
                up(t, (s, nn) -> s.traceItemUse(nn, ConnectionEvents.USE_BLOCK));
                up(t, (s, nn) -> s.clientBlockPlace(nn, 255));
            } else if (tickIndex == resetUntil) {
                up(t, (s, nn) -> s.clientDigging(nn, ConnectionEvents.DIG_RELEASE_USE_ITEM));
            }
        }

        // World.updateEntities -> EntityPlayerSP.onUpdate: onLivingUpdate, then onUpdateWalkingPlayer.
        if (p.track == null) {
            x = strafeCenterX + STRAFE * Math.sin(2.0D * Math.PI * tickIndex / STRAFE_PERIOD_TICKS);
        } else {
            walkTrack();
        }
        // W up or an item in use: forward input under 0.8, the sprint stops and does not start.
        boolean slowed = tickIndex >= resetFrom && tickIndex < resetUntil
                || busySince >= 0 && p.busy != Busy.DIG;
        if (p.sprintReset == SprintReset.DOUBLE_TAP) {
            // EntityPlayerSP.onLivingUpdate without the sprint key (on the ground, not sneaking, fed). Not sprinting and
            // no double tap under way: the hand starts another one.
            if (!sprinting && tickIndex > tapUp + 3) {
                tapUp = tickIndex + 1 + resetRnd.nextInt(4);
            }
            boolean forward = tickIndex != tapUp && tickIndex != tapUp + 2;
            if (toggleTimer > 0) {
                toggleTimer--;
            }
            if (!sprinting && forward && !forwardBefore && t >= guiUntil) {
                if (toggleTimer <= 0) {
                    toggleTimer = p.sprintWindow;
                } else {
                    sprinting = true;
                }
            }
            if (sprinting && !forward) {
                sprinting = false;
            }
            forwardBefore = forward;
        } else if (slowed) {
            sprinting = false;
        } else if (p.sprint && !sprinting && t >= guiUntil) {
            sprinting = true;
        }
        yawHead = yaw;

        float sendYaw = yaw;
        float sendPitch = pitch;
        if (p.aura == Aura.SWITCH && fight && --switchLeft <= 0) {
            switchLeft = p.switchTicks;
            switchTarget = view[1 - switchTarget] != null ? 1 - switchTarget : 0;
        }
        boolean rotating = fight && view[0] != null && (p.aura == Aura.ROTATE_VISIBLE || p.aura == Aura.ROTATE_SILENT
                || p.aura == Aura.ROTATE_GCD || p.aura == Aura.SMOOTH || p.aura == Aura.SWITCH);
        if (!rotating) {
            auraLastYaw = 0.0F;
            auraLastPitch = 0.0F;
            easeTick = Integer.MAX_VALUE;
        }
        if (rotating) {
            stats.rotatedTicks++;
            float[] aim = aim(p.aura == Aura.SWITCH ? switchTarget : 0);
            if (p.aura == Aura.SWITCH) {
                float gcd = auraGcd();
                float dYaw = aim[0] - yaw;
                float dPitch = aim[1] - pitch;
                if (p.switchGcd) {
                    dYaw -= dYaw % gcd;
                    dPitch -= dPitch % gcd;
                }
                sendYaw = yaw + dYaw;
                sendPitch = Math.max(-90.0F, Math.min(90.0F, pitch + dPitch));
                if (p.switchVisible) {
                    yaw = sendYaw;
                    pitch = sendPitch;
                }
            } else if (p.aura == Aura.ROTATE_SILENT) {
                sendYaw = aim[0];
                sendPitch = aim[1];
            } else if (p.aura == Aura.SMOOTH) {
                float f = sensitivity * 0.6F + 0.2F;
                float gcd = auraGcd();
                float share = (float) (p.smoothMin + auraRnd.nextDouble() * (p.smoothMax - p.smoothMin));
                float dYaw;
                float dPitch;
                if (p.smoothShape == SmoothShape.SHARE && p.smoothNoiseCorr == 0.0D) {
                    dYaw = (aim[0] - yaw) * share + (float) (auraRnd.nextGaussian() * p.smoothNoiseDeg);
                    dPitch = (aim[1] - pitch) * share + (float) (auraRnd.nextGaussian() * p.smoothNoiseDeg * 0.5D);
                } else {
                    float[] turn = smoothTurn(aim, share);
                    double gYaw = auraRnd.nextGaussian();
                    double gPitch = auraRnd.nextGaussian();
                    if (p.smoothNoiseCorr > 0.0D) {
                        double rho = p.smoothNoiseCorr;
                        double k = Math.sqrt(1.0D - rho * rho);
                        auraNoiseYaw = rho * auraNoiseYaw + k * gYaw;
                        auraNoisePitch = rho * auraNoisePitch + k * gPitch;
                        gYaw = auraNoiseYaw;
                        gPitch = auraNoisePitch;
                    }
                    dYaw = turn[0] + (float) (gYaw * p.smoothNoiseDeg);
                    dPitch = turn[1] + (float) (gPitch * p.smoothNoiseDeg * 0.5D);
                }
                int extraX = 0;
                int extraY = 0;
                if (p.smoothNoiseCounts > 0) {
                    extraX = auraRnd.nextInt(2 * p.smoothNoiseCounts + 1) - p.smoothNoiseCounts;
                    extraY = auraRnd.nextInt(2 * p.smoothNoiseCounts + 1) - p.smoothNoiseCounts;
                }
                if (p.smoothYawOnly) {
                    dPitch = 0.0F;
                    extraY = 0;
                }
                if (p.smoothMouseCounts && p.smoothFrames) {
                    float f1 = f * f * f * 8.0F;
                    float step = legacyMouse() ? f1 * 0.15F : (float) mouseStep();
                    auraTurnX = Math.round(dYaw / step) + extraX;
                    auraTurnY = Math.round(-dPitch / step) + extraY;
                    auraTurnAt = t;
                    auraDoneX = 0;
                    auraDoneY = 0;
                } else if (p.smoothMouseCounts && legacyMouse()) {
                    float f1 = f * f * f * 8.0F;
                    setAngles((Math.round(dYaw / (f1 * 0.15F)) + extraX) * f1,
                            (Math.round(-dPitch / (f1 * 0.15F)) + extraY) * f1);
                } else if (p.smoothMouseCounts) {
                    // The assist's counts go through Entity.turn as one mouse event would (1.13+: y down).
                    float step = (float) mouseStep();
                    double d1 = mouseFactor();
                    turn((Math.round(dYaw / step) + extraX) * d1, -(Math.round(-dPitch / step) + extraY) * d1);
                } else if (p.smoothUnrounded) {
                    yaw += dYaw;
                    pitch = Math.max(-90.0F, Math.min(90.0F, pitch + dPitch));
                } else {
                    yaw = yaw + (dYaw - dYaw % gcd) + extraX * gcd;
                    pitch = Math.max(-90.0F, Math.min(90.0F, pitch + (dPitch - dPitch % gcd) - extraY * gcd));
                }
                sendYaw = yaw;
                sendPitch = pitch;
            } else if (p.aura == Aura.ROTATE_GCD) {
                float gcd = auraGcd();
                float dYaw = aim[0] - yaw;
                float dPitch = aim[1] - pitch;
                yaw = yaw + (dYaw - dYaw % gcd);
                pitch = pitch + (dPitch - dPitch % gcd);
                sendYaw = yaw;
                sendPitch = pitch;
            } else {
                yaw = aim[0];
                pitch = aim[1];
                sendYaw = yaw;
                sendPitch = pitch;
            }
        }
        if (p.aura != Aura.POST) {
            int target = p.aura == Aura.SWITCH && switchTarget == 1 ? BACK_ID : FRONT_ID;
            for (int i = 0; i < auraClicks; i++) {
                click(target);
            }
        }
        if (sprinting != serverSprintState) {
            int action = sprinting ? ConnectionEvents.ACTION_START_SPRINTING : ConnectionEvents.ACTION_STOP_SPRINTING;
            up(t, (s, nn) -> s.clientEntityAction(nn, action));
            serverSprintState = sprinting;
            // The server's tick after the action's arrival sends the flag byte back, after that tick's transaction.
            selfFlags((Math.floor(lastUp / 50.0D) + 1.0D) * 50.0D);
        }
        double dx = x - lastReportedX;
        double dy = y - lastReportedY;
        double dz = z - lastReportedZ;
        double d3 = (double) (sendYaw - lastReportedYaw);
        double d4 = (double) (sendPitch - lastReportedPitch);
        boolean moved = dx * dx + dy * dy + dz * dz > Protocols.movementThresholdSquared(p.protocol)
                || positionUpdateTicks >= 20;
        boolean looked = d3 != 0.0D || d4 != 0.0D;
        double fx = x;
        double fy = y;
        double fz = z;
        float fyaw = sendYaw;
        float fpitch = sendPitch;
        if (moved || looked || !modern()) {
            up(t, (s, nn) -> s.clientFlying(nn, moved, moved ? fx : 0.0D, moved ? fy : 0.0D, moved ? fz : 0.0D,
                    looked, looked ? fyaw : 0.0F, looked ? fpitch : 0.0F, true));
        } else if (p.tickEnd && Protocols.sendsTickEnd(p.protocol)) {
            // The translator's flying packet for CLIENT_TICK_END: no position, no rotation.
            up(t, (s, nn) -> s.clientFlying(nn, false, 0.0D, 0.0D, 0.0D, false, 0.0F, 0.0F, true));
        } else {
            stats.skippedTicks++;
        }
        positionUpdateTicks++;
        if (moved) {
            lastReportedX = x;
            lastReportedY = y;
            lastReportedZ = z;
            positionUpdateTicks = 0;
        }
        if (looked) {
            lastReportedYaw = sendYaw;
            lastReportedPitch = sendPitch;
        }
        if (p.aura == Aura.POST) {
            for (int i = 0; i < auraClicks; i++) {
                click(FRONT_ID);
            }
        }
    }

    /** Track: this tick's own position, and the front player's next step towards its last move. */
    private void walkTrack() {
        xBefore = x;
        yBefore = y;
        zBefore = z;
        int i = p.track.at(tickIndex);
        x = p.track.x[i];
        y = p.track.y[i];
        z = p.track.z[i];
        double[] v = view[0];
        if (v == null) {
            return;
        }
        System.arraycopy(v, 0, viewBefore, 0, 3);
        if (viewSteps > 0) {
            for (int a = 0; a < 3; a++) {
                v[a] += (viewGoal[a] - v[a]) / viewSteps;
            }
            viewSteps--;
        }
    }

    /** Whether the use looks over, so the aura attacks; {@link Hide#SWAP} attacks {@code hit} itself the first time. */
    private boolean hidden(double t, int hit) {
        if (p.busyHide == Hide.NONE || t >= hiddenAt) {
            return true;
        }
        if (!Double.isNaN(hiddenAt)) {
            return false;
        }
        switch (p.busyHide) {
            case CLICK:
                up(t, (s, n) -> s.clientWindowClick(n, 0, 36, 2, 3));
                up(t, (s, n) -> s.clientCloseWindow(n, 0));
                hiddenAt = t + 1.0D;
                return false;
            case SWAP:
                up(t, (s, n) -> s.clientHeldItemChange(n, 1));
                if (!modern()) {
                    swing();
                }
                up(t, (s, n) -> s.clientHeldItemChange(n, 0));
                attack(hit);
                if (modern()) {
                    swing();
                }
                stats.busyAttacks++;
                hiddenAt = t + 1.0D;
                return false;
            default:
                double resent = (Math.floor(lastUp / 50.0D) + 1.0D) * 50.0D;
                write(resent + 0.001D, (s, n) -> s.serverWindowItems(n, 0));
                hiddenAt = resent + p.pingMs / 2.0D + p.jitterMs + 50.0D;
                return false;
        }
    }

    /** The own flag byte as the server sends it back: sprint and item use. */
    private void selfFlags(double t) {
        if (p.reportSelfFlags) {
            int flags = (serverSprintState ? 8 : 0) | (t < serverUseUntil ? 16 : 0);
            write(t, (s, n) -> s.serverSelfFlags(n, flags));
        }
    }

    /** {@link Profile#stopsAfterMs}: the hand has seen its crosshair off everybody, and not yet back on one. */
    private boolean stopped(double t, boolean on) {
        if (!on) {
            offSince = offSince == offSince ? offSince : t;
        } else if (offSince == offSince) {
            resumesAt = t - offSince >= p.stopsAfterMs ? t + p.resumesAfterMs : resumesAt;
            offSince = Double.NaN;
        }
        return t - offSince >= p.stopsAfterMs || t < resumesAt;
    }

    /** Whether the tick's clicks are swallowed: {@link Profile#busy} since an earlier tick. Ends what is over. */
    private boolean busyTick(double t) {
        if (busySince < 0) {
            return false;
        }
        if (p.busy == Busy.EAT ? t < eatenAt : tickIndex < busyUntil) {
            return true;
        }
        busySince = -1;
        if (p.busy == Busy.EAT) {
            return false;
        }
        // The tick of the release or of the FINISH swallows its clicks too.
        if (p.busy == Busy.BLOCK) {
            up(t, (s, n) -> s.clientDigging(n, ConnectionEvents.DIG_RELEASE_USE_ITEM));
            serverUseUntil = (Math.floor(lastUp / 50.0D) + 1.0D) * 50.0D;
            selfFlags(serverUseUntil);
        } else {
            dig(t, ConnectionEvents.DIG_FINISH);
            swing();
        }
        return true;
    }

    /** After the tick's clicks: the right click that starts a use, a dig's START and its swing per tick. */
    private void startBusy(double t, boolean fight, int clicked) {
        if (p.busy == Busy.NONE) {
            return;
        }
        if (busySince >= 0) {
            if (p.busy == Busy.DIG) {
                swing(); // sendClickBlockToController
            }
            return;
        }
        if (!fight || tickIndex < nextBusy || t < guiUntil || view[0] == null || p.busy == Busy.DIG && clicked > 0) {
            return;
        }
        nextBusy = tickIndex + 100;
        busySince = tickIndex;
        if (p.busy == Busy.DIG) {
            // The button held onto the block: START without damage in this tick, then 23 ticks of it.
            busyUntil = tickIndex + 23;
            digX++;
            dig(t, ConnectionEvents.DIG_START);
            swing();
            return;
        }
        busyUntil = tickIndex + 40; // BLOCK
        int kind = p.busy == Busy.EAT ? ConnectionEvents.USE_CONSUME : ConnectionEvents.USE_BLOCK;
        up(t, (s, n) -> s.traceItemUse(n, kind));
        up(t, (s, n) -> s.clientBlockPlace(n, 255));
        hiddenAt = Double.NaN;
        serverUseUntil = Double.POSITIVE_INFINITY;
        selfFlags((Math.floor(lastUp / 50.0D) + 1.0D) * 50.0D);
        if (p.busy == Busy.EAT) {
            double finished = (Math.floor(lastUp / 50.0D) + 33.0D) * 50.0D;
            write(finished + 0.001D, (s, n) -> s.serverSetSlot(n, 0, 36));
            serverUseUntil = finished;
            selfFlags(finished + 0.0015D);
            eatenAt = finished + p.pingMs / 2.0D + p.jitterMs;
        }
    }

    private void dig(double t, int action) {
        int bx = digX;
        up(t, (s, n) -> s.clientDigging(n, action));
        up(t, (s, n) -> s.digTarget(n, bx, 63, 1, 1, 270, 0));
    }

    /** {@code clickMouse}: hits what the crosshair holds, or swings at nothing. */
    private void handClick(int hit) {
        if (leftClickCounter > 0) {
            return;
        }
        if (hit == -1) {
            swing();
            leftClickCounter = p.holdMs > 0.0D ? 10 : 0;
        } else {
            click(hit);
        }
    }

    private void swing() {
        up(currentFrame, (s, n) -> s.clientSwing(n));
    }

    /** A 1.9+ client (ViaVersion): attacks before its swing, skips idle ticks. */
    private boolean modern() {
        return Protocols.swingsAfterAttack(p.protocol);
    }

    /** One click on {@code id}: swing then attack (1.8), attack then swing (1.9+). */
    private void click(int id) {
        if (modern()) {
            attack(id);
            swing();
        } else {
            swing();
            attack(id);
        }
    }

    private void attack(int id) {
        stats.attacks++;
        up(currentFrame, (s, n) -> s.clientAttack(n, id));
        if (tickIndex - landedTick >= 10) {
            landedTick = tickIndex;
            if (p.hitSelectWait > 0 && resetRnd.nextDouble() < p.hitSelectChance) {
                holdUntil = tickIndex + p.hitSelectWait;
            }
        }
        // EntityPlayer.attackTargetEntityWithCurrentItem: knockback from sprinting stops the sprint (client side too).
        boolean sprintingHit = sprinting;
        sprinting = false;
        if (sprintingHit && tickIndex >= resetUntil) {
            planReset();
        }
    }

    /** The reset after a sprinting hit with none under way, from this tick on. */
    private void planReset() {
        switch (p.sprintReset) {
            case DOUBLE_TAP:
                // W let go 1-4 ticks after the hit (after its tick), the double tap follows.
                tapUp = tickIndex + 1 + resetRnd.nextInt(4);
                break;
            case HAND: {
                if (resetRnd.nextDouble() >= p.resetChance) {
                    break;
                }
                int delay;
                int hold;
                if (p.resetRepeat > 0 && lastHandHold > 0 && resetRnd.nextDouble() < p.resetRepeat) {
                    delay = lastHandDelay;
                    hold = lastHandHold;
                } else {
                    // Delay 0-7 (12 % in the hit tick), W up 1-4 ticks (half of them 1): the spread of the corpus hands.
                    delay = draw(p.handDelays);
                    hold = 1 + draw(HAND_HOLDS);
                }
                lastHandDelay = delay;
                lastHandHold = hold;
                resetFrom = tickIndex + delay;
                resetUntil = resetFrom + hold;
                break;
            }
            case MODULE:
            case BLOCK_HIT:
                if (resetRnd.nextDouble() >= p.resetChance) {
                    break;
                }
                resetFrom = tickIndex + p.resetDelayMin + resetRnd.nextInt(p.resetDelayMax - p.resetDelayMin + 1);
                resetUntil = resetFrom + p.resetHoldMin + resetRnd.nextInt(p.resetHoldMax - p.resetHoldMin + 1);
                break;
            default:
                break;
        }
    }

    private int draw(double[] weights) {
        double u = resetRnd.nextDouble();
        for (int i = 0; i < weights.length; i++) {
            u -= weights[i];
            if (u < 0) {
                return i;
            }
        }
        return weights.length - 1;
    }

    private void updateKeys(double t, boolean fight) {
        if (p.cinematicInFightPerSecond > 0 && !p.cinematic) {
            if (cinematicKey && t >= cinematicUntil) {
                cinematicKey = false;
            } else if (!cinematicKey && fight && rnd.nextDouble() < p.cinematicInFightPerSecond / 20.0D) {
                cinematicKey = true;
                cinematicUntil = t + 500.0D + rnd.nextDouble() * 2500.0D;
            }
        }
        if (p.zoomPerSecond > 0) {
            if (zoom && t >= zoomUntil) {
                // OptiFine restores the camera setting and replaces the filters when the zoom key is released.
                zoom = false;
                filterX = new MouseFilter();
                filterY = new MouseFilter();
            } else if (!zoom && rnd.nextDouble() < p.zoomPerSecond / 20.0D) {
                zoom = true;
                zoomUntil = t + 200.0D + rnd.nextDouble() * 1800.0D;
            }
        }
        if (p.scaledZoomPerSecond > 0) {
            if (scaledZoom && t >= scaledZoomUntil) {
                scaledZoom = false;
            } else if (!scaledZoom && rnd.nextDouble() < p.scaledZoomPerSecond / 20.0D) {
                scaledZoom = true;
                scaledZoomUntil = t + 200.0D + rnd.nextDouble() * 1800.0D;
            }
        }
        if (p.sensitivityChangesPerMinute > 0 && !fight && t >= guiUntil
                && rnd.nextDouble() < p.sensitivityChangesPerMinute / 1200.0D && !fighting(t + 3500.0D)) {
            // Options screen: no mouse turning and no clicks while it is open; the new value applies when closed.
            stats.sensitivityChanges++;
            guiUntil = t + 1000.0D + rnd.nextDouble() * 2000.0D;
            float next;
            double drawn;
            do {
                drawn = 0.1D + rnd.nextDouble() * 0.8D;
                next = (float) drawn;
            } while (Math.abs(next - sensitivity) < 0.05F);
            sensitivity = next;
            // 1.13+: the slider's double, from the mouse position (any value).
            sensitivityD = legacyMouse() ? next : drawn;
        }
    }

    private boolean smoothCamera() {
        return cinematicKey || zoom;
    }

    /** {@code EntityRenderer.getMouseOver(1.0F)}: the nearest other player the look ray enters within reach. */
    private int mouseOver() {
        double best = Double.POSITIVE_INFINITY;
        int hit = -1;
        for (int i = 0; i < 2; i++) {
            double d = rayEntry(i);
            if (d < best) {
                best = d;
                hit = i == 0 ? FRONT_ID : BACK_ID;
            }
        }
        return best <= REACH ? hit : -1;
    }

    /** Where the crosshair ray (head yaw of the previous tick, live pitch) enters player {@code i}, in blocks, or MISS. */
    private double rayEntry(int i) {
        if (view[i] == null) {
            return Intersections.MISS;
        }
        // 1.11+ pick with the yaw, not the head yaw; 1.13+ with their own look formula; 1.9+ without the border.
        LookVector.variant(Protocols.lookFormula(p.protocol), 0, Protocols.picksWithHeadYaw(p.protocol) ? yawHead : yaw,
                pitch, look);
        box.setPlayer(view[i][0], view[i][1], view[i][2]).expand(Protocols.pickBorder(p.protocol));
        return look.length() * Intersections.rayEntryDistance(x, y + EYE, z, look.x, look.y, look.z, box);
    }

    /** SMOOTH: this tick's planned turn (yaw, pitch) towards {@code aim} by {@link Profile#smoothShape}. */
    private float[] smoothTurn(float[] aim, float share) {
        float errYaw = aim[0] - yaw;
        float errPitch = aim[1] - pitch;
        float tYaw;
        float tPitch;
        switch (p.smoothShape) {
            case LINEAR: {
                float dist = (float) Math.sqrt(errYaw * errYaw + errPitch * errPitch);
                float scale = dist > share ? share / dist : 1.0F;
                tYaw = errYaw * scale;
                tPitch = errPitch * scale;
                break;
            }
            case EASED: {
                int ticks = Math.max(1, Math.round(1.0F / share));
                if (easeTick >= ticks) {
                    easeTick = 0;
                    easeStartYaw = yaw;
                    easePitchStart = pitch;
                }
                easeTick++;
                float s = (float) easeTick / ticks;
                float e = s * s * (3.0F - 2.0F * s);
                tYaw = easeStartYaw + (aim[0] - easeStartYaw) * e - yaw;
                tPitch = easePitchStart + (aim[1] - easePitchStart) * e - pitch;
                break;
            }
            case MOMENTUM:
                tYaw = (float) (p.smoothMomentum * auraLastYaw) + errYaw * share;
                tPitch = (float) (p.smoothMomentum * auraLastPitch) + errPitch * share;
                break;
            default:
                tYaw = errYaw * share;
                tPitch = errPitch * share;
        }
        auraLastYaw = tYaw;
        auraLastPitch = tPitch;
        return new float[]{tYaw, tPitch};
    }

    /** The rotation that looks at player {@code i}'s body (0 front, 1 the second one). */
    private float[] aim(int i) {
        double[] target = view[i];
        double dx = target[0] - x;
        double dy = target[1] + 1.2D - (y + EYE);
        double dz = target[2] - z;
        float aimYaw = (float) Math.toDegrees(Math.atan2(-dx, dz)) + auraYawNoise;
        float aimPitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))) + auraPitchNoise;
        auraYawNoise = (float) (rnd.nextGaussian() * 0.8D);
        auraPitchNoise = (float) (rnd.nextGaussian() * 0.5D);
        // Keep the yaw continuous with the current one (auras wrap the difference to +-180).
        float diff = aimYaw - yaw;
        diff = diff - 360.0F * Math.round(diff / 360.0F);
        return new float[]{yaw + diff, aimPitch};
    }

    // ---- client: render -------------------------------------------------------------------------------------------

    private void render(double t, double dtMs, float partialTicks) {
        double[] counts = hand(t, dtMs, partialTicks);
        if (!legacyMouse()) {
            renderModern(t, counts);
            return;
        }
        if (t < guiUntil) {
            return;
        }
        float f = sensitivity * 0.6F + 0.2F;
        float f1 = f * f * f * 8.0F;
        if (scaledZoom) {
            f1 *= 0.25F;
            stats.scaledFrames++;
        }
        float f2 = (float) counts[0] * f1;
        float f3 = (float) counts[1] * f1;
        if (smoothCamera()) {
            stats.smoothedFrames++;
            smoothCamYaw += f2;
            smoothCamPitch += f3;
            float f4 = partialTicks - smoothCamPartialTicks;
            smoothCamPartialTicks = partialTicks;
            f2 = smoothCamFilterX * f4;
            f3 = smoothCamFilterY * f4;
        } else {
            smoothCamYaw = 0.0F;
            smoothCamPitch = 0.0F;
        }
        setAngles(f2, f3);
    }

    /**
     * 1.13+: the frame's mouse. 1.13-1.20.4: {@code Minecraft.runTick} calls {@code MouseHandler.turnPlayer} once
     * after the ticks (nothing accumulated; the cinematic camera's smoothers move on), then {@code glfwPollEvents} in
     * {@code updateDisplay} runs {@code onMove} and {@code turnPlayer} for every cursor event since the last poll (the
     * mouse's reports, {@link Profile#pollHz}; microseconds apart). 1.20.5+: {@code onMove} only accumulates and
     * {@code handleAccumulatedMovement} turns once per frame. The window grabs no mouse while a screen is open.
     */
    private void renderModern(double t, double[] counts) {
        boolean grabbed = t >= guiUntil;
        double dt = (t - (Double.isNaN(lastTurnMs) ? 0.0D : lastTurnMs)) / 1000.0D;
        lastTurnMs = t;
        if (grabbed && smoothCamera()) {
            stats.smoothedFrames++;
        }
        if (grabbed && scaledZoom && spyglass()) {
            stats.scaledFrames++;
        }
        // GLFW: y grows downwards.
        if (mouse == Protocols.MOUSE_FRAME_FLOAT) {
            if (grabbed) {
                turnPlayer(counts[0], -counts[1], dt);
            }
            return;
        }
        if (grabbed) {
            turnPlayer(0.0D, 0.0D, dt);
        }
        if (!grabbed) {
            unreportedX = 0.0D;
            unreportedY = 0.0D;
            lastPollMs = t;
            return;
        }
        unreportedX += counts[0];
        unreportedY -= counts[1];
        long events = p.pollHz > 0.0D
                ? (long) Math.floor(t * p.pollHz / 1000.0D) - (long) Math.floor(lastPollMs * p.pollHz / 1000.0D) : 1L;
        lastPollMs = t;
        if (events <= 0L || unreportedX == 0.0D && unreportedY == 0.0D) {
            return;
        }
        double r = p.mouseResolution;
        long unitsX = r > 0.0D ? Math.round(unreportedX / r) : 0L;
        long unitsY = r > 0.0D ? Math.round(unreportedY / r) : 0L;
        for (long k = 0; k < events; k++) {
            double ex;
            double ey;
            if (r > 0.0D) {
                ex = (Math.floorDiv(unitsX * (k + 1), events) - Math.floorDiv(unitsX * k, events)) * r;
                ey = (Math.floorDiv(unitsY * (k + 1), events) - Math.floorDiv(unitsY * k, events)) * r;
            } else {
                ex = unreportedX / events;
                ey = unreportedY / events;
            }
            if (ex != 0.0D || ey != 0.0D) {
                turnPlayer(ex, ey, 0.0D);
            }
        }
        unreportedX = 0.0D;
        unreportedY = 0.0D;
    }

    /** 1.13+ {@code MouseHandler.turnPlayer}: the accumulated cursor delta, {@code dt} seconds after the last call. */
    private void turnPlayer(double dx, double dy, double dt) {
        double d = sensitivityD * (double) 0.6F + (double) 0.2F;
        double d1 = d * d * d;
        double d2 = d1 * 8.0D;
        double tx;
        double ty;
        if (smoothCamera()) {
            tx = smoothTurnX.getNewDeltaValue(dx * d2, dt * d2);
            ty = smoothTurnY.getNewDeltaValue(dy * d2, dt * d2);
        } else if (scaledZoom && spyglass()) {
            smoothTurnX.reset();
            smoothTurnY.reset();
            tx = dx * d1;
            ty = dy * d1;
        } else {
            smoothTurnX.reset();
            smoothTurnY.reset();
            tx = dx * d2;
            ty = dy * d2;
        }
        turn(tx, ty);
    }

    /** 1.13+ {@code Entity.turn}: in double up to 1.16.5, in float from 1.17. */
    private void turn(double dx, double dy) {
        if (mouse == Protocols.MOUSE_EVENT_DOUBLE) {
            double dp = dy * 0.15D;
            double dyaw = dx * 0.15D;
            pitch = (float) ((double) pitch + dp);
            yaw = (float) ((double) yaw + dyaw);
        } else {
            float dp = (float) dy * 0.15F;
            float dyaw = (float) dx * 0.15F;
            pitch = pitch + dp;
            yaw = yaw + dyaw;
        }
        pitch = Math.max(-90.0F, Math.min(90.0F, pitch));
    }

    /** Up to 1.12.2: LWJGL 2 counts, turned once per frame in float ({@code EntityRenderer}). */
    private boolean legacyMouse() {
        return mouse == Protocols.MOUSE_FRAME_FLOAT_F1;
    }

    /** 1.17+: the scaled zoom is the spyglass. */
    private boolean spyglass() {
        return p.protocol >= Protocols.V1_17;
    }

    /** How much of the mouse step a count turns now: a zoom mod's quarter, the spyglass's eighth, nothing in between. */
    private double zoomed() {
        return !scaledZoom ? 1.0D : legacyMouse() ? 0.25D : spyglass() ? 0.125D : 1.0D;
    }

    /** 1.13+: {@code turnPlayer}'s factor per count. */
    private double mouseFactor() {
        double d = sensitivityD * (double) 0.6F + (double) 0.2F;
        return d * d * d * 8.0D;
    }

    /** 1.13+: degrees per count. */
    private double mouseStep() {
        return mouseFactor() * 0.15D;
    }

    /** The step an aura rounds its turns to: 1.8's float, or the 1.13+ double computed from the options. */
    private float auraGcd() {
        if (legacyMouse()) {
            float f = sensitivity * 0.6F + 0.2F;
            return f * f * f * 1.2F;
        }
        return (float) mouseStep();
    }

    /** {@code Entity.setAngles}. */
    private void setAngles(float yawIn, float pitchIn) {
        yaw = (float) ((double) yaw + (double) yawIn * 0.15D);
        pitch = (float) ((double) pitch - (double) pitchIn * 0.15D);
        pitch = Math.max(-90.0F, Math.min(90.0F, pitch));
    }

    /**
     * The player's hand: moves the mouse towards the desired view (the front player in a fight, places nearby
     * otherwise), with tremor, and returns this frame's counts (whole, or at {@link Profile#mouseResolution} on 1.13+).
     */
    private double[] hand(double t, double dtMs, float partialTicks) {
        boolean fight = fighting(t);
        if (fight && view[0] != null && p.aura == Aura.SMOOTH) {
            if (!p.smoothFrames || !p.smoothMouseCounts) {
                return new double[]{0, 0};
            }
            // The last tick's turn, evenly over the frames of the 50 ms after it.
            double share = Math.min(1.0D, (t - auraTurnAt) / 50.0D);
            int wantX = (int) Math.round(auraTurnX * share);
            int wantY = (int) Math.round(auraTurnY * share);
            double[] counts = {wantX - auraDoneX, wantY - auraDoneY};
            auraDoneX = wantX;
            auraDoneY = wantY;
            return counts;
        }
        if (human != null && fight && view[0] != null) {
            if (!humanFight) {
                humanFight = true;
                human.reset();
            }
            // The fit's aim point: the middle of the body (HumanModelTest).
            double[] target = view[0];
            double dx = target[0] - x;
            double dy = target[1] + 0.9D - (y + EYE);
            double dz = target[2] - z;
            if (p.track != null) {
                // Both players where the frame draws them.
                double back = 1.0D - partialTicks;
                dx -= back * (target[0] - viewBefore[0] - (x - xBefore));
                dy -= back * (target[1] - viewBefore[1] - (y - yBefore));
                dz -= back * (target[2] - viewBefore[2] - (z - zBefore));
            }
            double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
            targetYaw += 360.0D * Math.round((yaw - targetYaw) / 360.0D);
            double targetPitch = -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
            float f = sensitivity * 0.6F + 0.2F;
            double step = 0.15D * f * f * f * 8.0D * zoomed();
            human.frame(t, dtMs, targetYaw, targetPitch, yaw, pitch, step, humanCounts);
            if (p.assistShare > 0.0D) {
                assist.frame(t, dtMs, targetYaw, targetPitch, Math.sqrt(dx * dx + dz * dz), yaw, pitch, step,
                        humanCounts);
            }
            return new double[]{humanCounts[0], humanCounts[1]};
        }
        humanFight = false;
        if (fight && view[0] != null) {
            double[] target = view[0];
            double dx = target[0] - x;
            double dy = target[1] + 1.0D - (y + EYE);
            double dz = target[2] - z;
            aimNoiseYaw += (-aimNoiseYaw * 0.002D + rnd.nextGaussian() * 0.05D) * dtMs;
            aimNoisePitch += (-aimNoisePitch * 0.002D + rnd.nextGaussian() * 0.03D) * dtMs;
            aimNoiseYaw = Math.max(-6.0D, Math.min(6.0D, aimNoiseYaw));
            aimNoisePitch = Math.max(-4.0D, Math.min(4.0D, aimNoisePitch));
            double targetYaw = Math.toDegrees(Math.atan2(-dx, dz)) + aimNoiseYaw;
            desiredYaw = targetYaw + 360.0D * Math.round((yaw - targetYaw) / 360.0D);
            desiredPitch = -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))) + aimNoisePitch;
        } else if (t >= nextGlance) {
            nextGlance = t + 400.0D + rnd.nextDouble() * 1600.0D;
            desiredYaw = yaw + (rnd.nextDouble() * 2.0D - 1.0D) * 70.0D;
            desiredPitch = Math.max(-50.0D, Math.min(50.0D, pitch + (rnd.nextDouble() * 2.0D - 1.0D) * 25.0D));
        }
        double step;
        if (legacyMouse()) {
            float f = sensitivity * 0.6F + 0.2F;
            step = 0.15D * f * f * f * 8.0D * zoomed();
        } else {
            step = mouseStep() * zoomed();
        }
        double tau = smoothCamera() ? 600.0D : (fight ? 90.0D : 160.0D);
        double vYaw = (desiredYaw - yaw) / tau + rnd.nextGaussian() * 0.01D;
        double vPitch = (desiredPitch - pitch) / tau + rnd.nextGaussian() * 0.006D;
        vYaw = Math.max(-1.5D, Math.min(1.5D, vYaw));
        vPitch = Math.max(-1.0D, Math.min(1.0D, vPitch));
        double oldX = handX;
        double oldY = handY;
        handX += vYaw / step * dtMs;
        handY -= vPitch / step * dtMs;
        double r = legacyMouse() ? 1.0D : p.mouseResolution;
        if (r <= 0.0D) {
            return new double[]{handX - oldX, handY - oldY};
        }
        return new double[]{(Math.floor(handX / r) - Math.floor(oldX / r)) * r,
                (Math.floor(handY / r) - Math.floor(oldY / r)) * r};
    }
}
