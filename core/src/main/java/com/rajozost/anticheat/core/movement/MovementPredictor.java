package com.rajozost.anticheat.core.movement;

import java.util.Arrays;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * Predicts one player's movement tick by tick with {@link PlayerPhysics} and compares it with the position the client
 * sent. Every input the client could have had is tried (the keys, jump, an item in use, a sprinting hit's slowdown, a
 * velocity it may have applied, OptiFine's Fast Math); the closest prediction is the client's tick, and its distance
 * to the sent position is the offset. A legit client is reproduced to rounding (about 1e-12), so the offset of any
 * movement cheat that changes the position is visible from the first tick.
 *
 * <h2>Following the client</h2>
 * After each tick the prediction is corrected to the sent position: the chosen tick is run again with the difference
 * added to the motion before the move, which reproduces the client's own post-move motion whatever input it had
 * (the motion after a free move is the move times the friction). So each tick is judged on its own, starting where
 * the client really was, and a cheat in one tick does not spill into the next.
 *
 * <h2>Uncertainty</h2>
 * A position the client did not send (it moved less than 0.03 since the last one it sent) is only known to within
 * 0.03 of that one: the prediction carries a slack ({@link #posSlack}, {@link #motionSlack}) that is added to the
 * tolerance until a correction from an exactly known start removes it, and a tick whose move touched a block while
 * the slack is not zero is not judged (a step or an edge turns a small difference into a large one). Ticks the model
 * does not reproduce (unknown blocks, a push out of a block, flight, pushes from entities) are not judged; the
 * prediction still follows the client through them.
 *
 * <p>No allocation per tick. Not thread-safe: one predictor per player, used by one thread at a time.
 */
public final class MovementPredictor {

    /** Rounding: a legit tick is reproduced to about 1e-12; the client sends doubles. */
    public static final double EPSILON = 1.0E-5D;
    /** {@code EntityPlayerSP.onUpdateWalkingPlayer} sends a position only after a move of more than this. */
    public static final double OMIT_RADIUS = 0.03D;
    /** A correction landed on the sent position when it is this close. */
    private static final double LANDED = 1.0E-9D;
    /** The vertical motions a player standing still on a floor starts a tick with: none, or one tick of gravity. */
    private static final double[] GROUND_PHASES = {0.0D, -0.0784000015258789D};
    /** A jump's 0.42 is far beyond this: a tick this close to its jump prediction certainly jumped. */
    static final double JUMP_LANDED = 1.0E-5D;
    /** Farther than this from the client, a start not yet settled is not decided by the sine table (its error per tick
     * is about 2E-4). */
    static final double TRIG_GAP = 1.0E-3D;
    /** Tie-break for the client's on-ground: above {@link #LANDED}, far below {@link #EPSILON}. */
    private static final double GROUND_TIE = 1.0E-8D;
    /** Slack beyond which the motion is taken as unknown: nothing is judged until it is learned again. */
    private static final double MAX_SLACK = 0.5D;
    /**
     * Landed exact positions in a row after which the state is known exactly: the 1st fixes the position, the 2nd the
     * motion (the post-move motion follows from the move and the start's friction), the 3rd the start's on-ground
     * that the 2nd's friction came from.
     */
    static final int SETTLED = 3;
    /** Extra tolerance while not {@link #SETTLED}: only plain cheats are judged then. */
    static final double LOOSE = 0.01D;
    /**
     * Largest motion a sneaking player held at an edge can build along that axis: the input 0.1 x 0.98 x 0.3 x
     * 0.16277136 / 0.546^3 over 1 - 0.546, with room for a Speed effect.
     */
    private static final double EDGE_SLACK = 0.15D;
    /**
     * The same for a 1.13+ client that swims along the bottom: neither slowed nor stopped from sprinting by the key.
     * The most is Depth Strider I: 0.98 x (0.02 + (0.13 - 0.02) / 3) x 0.782 over 1 - 0.782.
     */
    private static final double SWIM_EDGE_SLACK = 0.2D;
    /** How much farther a fall is followed to see whether a floor stops it on the sent position. */
    private static final double INTO_FLOOR = 0.001D;
    /** Motion a wrong Depth Strider level can leave in one water tick: friction 0.8 to 0.546, speed 0.02 to 0.13. */
    private static final double STRIDER_SLACK = 0.2D;
    /** The most of a move that is left as motion after it: the drag up and down, more than any friction. */
    private static final double DRAG = 0.98D;
    /** The friction on a floor of plain blocks, 0.6 x 0.91. */
    private static final double PLAIN_FRICTION = 0.6D * 0.91D;
    /** 0.91 - 0.6 x 0.91: how much a wrong on-ground changes the friction of a move. */
    private static final double GROUND_FRICTION_GAP = 0.91D - 0.6D * 0.91D;
    /** Motion slack decay per tick (the largest friction or drag that keeps a motion error alive). */
    private static final double SLACK_DECAY = 0.98D;
    /**
     * Longest move the prediction follows the client through, in blocks: the server sends a player back that moves this
     * far beyond its own motion ({@code NetHandlerPlayServer.processPlayer}, "moved too quickly"). A longer one is
     * judged like any other, but the next tick starts from the motion predicted without it: a followed motion is tried
     * with every input through every block on its way, so the client would decide what a tick costs.
     */
    static final double MAX_FOLLOW = 10.0D;
    /** A sprinting hit multiplies the motion by 0.6 (EntityPlayer.attackTargetEntityWithCurrentItem). */
    private static final double HIT_SLOWDOWN = 0.6D;
    /**
     * Hits in one tick that may each have cut the motion: every hit with knockback (sprint or a Knockback sword) runs
     * {@code motion *= 0.6}, and the client handles all clicks counted since the last tick before it moves.
     */
    private static final int MAX_SLOWDOWNS = 8;

    /** Ticks after an applied velocity in which a cut motion is still traced back to the knockback. */
    public static final int KNOCKBACK_TICKS = 10;
    /** A position moves less than this between share 0 and 1 on an axis: that axis does not tell the share. */
    private static final double SHARE_BLIND = 1.0E-4D;
    /** A share this close to 0.6 or 0.36 after the velocity tick is taken for a sprinting hit. */
    private static final double SHARE_HIT = 1.0E-3D;
    /** Step of a share when testing which coordinates it moves at a solution. */
    private static final double SHARE_STEP = 0.05D;

    private static final int[] FORWARD = {0, 1, 1, 1, 0, 0, -1, -1, -1};
    private static final int[] STRAFE = {0, 0, 1, -1, 1, -1, 0, 1, -1};

    /** {@link Tick#resetDoubt}: the answer was confirmed by its id. */
    public static final int ANSWER_SURE = 0;
    /** {@link Tick#resetDoubt}: the answer may have been the tick after the last one. */
    public static final int ANSWER_OR_TICK = 1;
    /** {@link Tick#resetDoubt}: the answer may have been the tick after an earlier answer at the same place. */
    public static final int ANSWER_OR_NEXT_TICK = 2;
    /** {@link Tick#setbackGround}: the setback target was in the air. */
    public static final int SETBACK_AIR = 1;
    /** {@link Tick#setbackGround}: the setback target was on the ground. */
    public static final int SETBACK_GROUND = 2;

    /** Most older velocity alternatives one tick tries besides the newest ({@link Tick#velAlts}). */
    public static final int MAX_VELOCITY_ALTS = 7;

    /** What the server knows about one client tick; filled by the caller and reused. */
    public static final class Tick {
        /** The player cannot be predicted (flight, creative, riding, dead, ...): forget the state. */
        public boolean unknown;
        /**
         * A teleport is on its way: the server drops the client's moves until it stands there, and the packet that
         * answers may not have been recognised. Followed, not judged.
         */
        public boolean pending;
        /** A teleport was answered before this tick: the client stands at {@code resetX..Z}. */
        public boolean reset;
        /**
         * With {@link #reset}: the axes (x 1, y 2, z 4) whose motion the teleport left alone, those with a relative
         * coordinate; it cleared the others' ({@code NetHandlerPlayClient.handlePlayerPosLook}).
         */
        public int resetKeeps;
        public double resetX;
        public double resetY;
        public double resetZ;
        /**
         * With {@link #reset}: the position the client last reported in a tick before the teleport. Its answer
         * ({@code C06} from {@code handlePlayerPosLook}) leaves {@code EntityPlayerSP.lastReportedPos} alone, so a
         * position omitted after it is within 0.03 of this one, not of the teleport's.
         */
        public double resetSentX;
        public double resetSentY;
        public double resetSentZ;
        /**
         * With {@link #reset}: the packet taken for the answer may have been a tick's that ended at the same place, and
         * the answer is still to come ({@link #ANSWER_SURE}, {@link #ANSWER_OR_TICK}, {@link #ANSWER_OR_NEXT_TICK}).
         */
        public int resetDoubt;
        /**
         * The client may have been put back at {@code backX..Z} before this tick, motion and all else kept ({@code
         * ClientLevel.syncBlockState}); {@link #backLikely}: this fits its move at least as well as going on.
         */
        public boolean back;
        public boolean backLikely;
        public double backX;
        public double backY;
        public double backZ;
        /** This tick's packet may have been the answer to the last teleport instead, and the one before it a tick's. */
        public boolean maybeAnswer;
        /**
         * With {@link #reset}, the answer to the check's own setback: {@link #SETBACK_AIR} (the target was in the air:
         * no jump, so a setback never gives one; a client that last reported the ground may still move and slow down as
         * on it, as the S08 leaves its on-ground alone) or
         * {@link #SETBACK_GROUND} (on the ground: the client's flag may be either, both are tried, the jump with
         * them); 0 for any other tick.
         */
        public int setbackGround;
        /** Follow the client but do not judge this tick (a push from an entity, an effect in transition, ...). */
        public boolean noJudge;
        /** The flying packet held a position. */
        public boolean exact;
        public double x;
        public double y;
        public double z;
        public float yaw;
        public float pitch;
        public boolean onGround;
        public boolean sprinting;
        public boolean sneaking;
        /** 0 no item in use, 1 in use, 2 either (started or stopped around this tick). */
        public int itemUse;
        /**
         * The client surely uses its item in this tick (a judged kind, no server end in flight, no slot switch after
         * the move, no window open): {@link InputRule#ITEM}. The search still tries {@link #itemUse}.
         */
        public boolean itemSure;
        /**
         * A window was certainly on the client's screen for the whole tick, so it read no movement key
         * (displayGuiScreen releases them all): {@link InputRule#WINDOW}.
         */
        public boolean windowSure;
        /**
         * The client sent {@code STOP_SPRINTING} in this tick and nothing outside the move explains it (no hit, food
         * above 6, no echo of the server's flags, sprint younger than 600 ticks): {@link InputRule#STOP}.
         */
        public boolean stopJudged;
        /** The next tick is a {@link #stopJudged} one, so this tick's move is checked for walls. */
        public boolean nextStop;
        /** One of {@link #attacks} certainly slowed the client: {@link InputRule#HIT}. */
        public boolean hitSure;
        /** A sneaking tick cannot sprint on this client ({@link InputRule#SNEAK}): 1.14+ go by the crouching pose. */
        public boolean sneakStops = true;
        public int attacks;
        /** The movement speed attribute without and with the sprint modifier. */
        public float walkSpeed = 0.1F;
        public float sprintSpeed = (float) (0.1D * 1.3D);
        /** The attribute may hold the other sprint state (the server's S20 replaced the client's modifiers). */
        public boolean speedEither;
        public int jumpBoost;
        /**
         * The client may have handled an attribute snapshot or a Jump Boost change in this tick or not: both are tried,
         * the other with {@link #altWalkSpeed}, {@link #altSprintSpeed} and {@link #altJumpBoost}.
         */
        public boolean effectAlt;
        /**
         * With {@link #effectAlt}: the attribute and the Jump Boost may each be the other one independently (an
         * {@code S20} and an {@code S1D} both maybe handled): the 4 combinations are tried.
         */
        public boolean effectMix;
        public float altWalkSpeed;
        public float altSprintSpeed;
        public int altJumpBoost;
        /** Level on the boots; -1 if not known: each of {@link #striders} is tried. */
        public int depthStrider;
        /** With {@link #depthStrider} -1: the levels the client may have, one bit each (0 always). */
        public int striders = 0xF;
        /** 0 none, 1 the velocity may have been applied before this tick, 2 it certainly was (if not already). */
        public int velocity;
        /** True for an explosion (added to the motion), false for S12 (sets it). */
        public boolean velocityAdds;
        public double velX;
        public double velY;
        public double velZ;
        /**
         * Older alternatives to {@code vel*} ({@code alt*[0, velAlts)}): with several velocities pending the client
         * applied some first ones of them in write order (an {@code S12} sets the motion, an {@code S27} adds to it),
         * so each alternative is the motion one such prefix leaves; {@code vel*} is the longest. With {@link #velocity}
         * 2 one of them must be applied.
         */
        public int velAlts;
        /** Behind those, prefixes that only an idle tick before this one may have taken ({@link #ghosts}). */
        public int idleAlts;
        public final boolean[] altAdds = new boolean[MAX_VELOCITY_ALTS];
        public final double[] altX = new double[MAX_VELOCITY_ALTS];
        public final double[] altY = new double[MAX_VELOCITY_ALTS];
        public final double[] altZ = new double[MAX_VELOCITY_ALTS];
        /** {@link ClientFlight#WALKING}, {@link ClientFlight#FLYING}, {@link ClientFlight#LANDING}: how it may have moved. */
        public int fly = ClientFlight.WALKING;
        /**
         * The flight the tick began with, where the client changed it itself ({@link ClientFlight#toggle()}): 0 the one
         * it moved with, {@link PlayerPhysics#TOGGLE_START} walking, {@link PlayerPhysics#TOGGLE_STOP} flying.
         */
        public int flyToggle;
        /** The fly speed ({@code capabilities.getFlySpeed()}). */
        public float flySpeed = ClientFlight.DEFAULT_SPEED;
        /** The client's protocol ({@code Protocols}): the radius a left-out position may stray by, and the pose rule. */
        public int protocol = Protocols.V1_8;
        /**
         * Ticks a client that skips idle ticks ({@code Protocols.skipsTicks}) may have run since the last one without a
         * flying packet: each moved less than the movement threshold from the last sent position, kept its rotation
         * and its on-ground (else it would have sent one). 0 for a client that ends every tick with one.
         */
        public int ghosts;
        /**
         * The client changed its sneak (sprint) at least twice since the last flying packet: a skipped tick may have
         * run with the other state than both this tick's and the last one's.
         */
        public boolean ghostSneakEither;
        public boolean ghostSprintEither;
    }

    /** Most idle ticks played before one tick ({@link Tick#ghosts}): a 1.9+ client sends a position every 20 ticks. */
    public static final int MAX_GHOSTS = 20;
    /**
     * Most idle ticks played after a hit: a sprinting player's motion, cut by the hit, stays under the threshold only
     * against the opposite key, which moves the player past it in the second or third tick.
     */
    private static final int MAX_HIT_GHOSTS = 2;
    /** {@link #motionSlack} after idle ticks on a ladder: a climb against a slide, after gravity and drag. */
    static final double CLIMB_SLACK = (0.2D + 0.15D + 0.08D) * 0.98D;
    /** {@link #curStart} of a start after idle ticks ({@link #ghostSearch}). */
    private static final int GHOST_START = -1;
    private final PlayerPhysics ghost = new PlayerPhysics();
    private final PlayerPhysics ghostBest = new PlayerPhysics();
    private final PlayerPhysics ghostPrev = new PlayerPhysics();
    private final PlayerPhysics ghostOther = new PlayerPhysics();
    private final PlayerPhysics idleFirst = new PlayerPhysics();
    /** {@link #start} of the chosen tick while {@link #judgeInput} tries the others. */
    private final PlayerPhysics chosenStart = new PlayerPhysics();
    private final PlayerPhysics idleBefore = new PlayerPhysics();
    /**
     * Farther off than this many movement thresholds no change of keys between idle ticks explains a tick: each moves
     * less than one, and so does the motion it leaves.
     */
    private static final double IDLE_GAP = 5.0D;
    /**
     * As far apart as two sine tables leave idle ticks: they turn a push by up to a 4,096th of a circle, and the ticks
     * move the client less than twice the largest threshold.
     */
    private static final double IDLE_TRIG_GAP = 1.0E-4D;
    /** The sprint of the idle run in {@link #ghost} and of the one kept in {@link #ghostBest}. */
    private boolean ghostRunSprint;
    private boolean ghostBestSprint;
    private boolean lastSneaking;
    /** The radius around the last sent position a left-out position may have strayed by (this tick's client). */
    private double omit = OMIT_RADIUS;
    private long ghostTicks;
    /** This tick, an idle tick may have run before it ({@link #ghostPossible}, or a run {@link #ghostSearch} tried). */
    private boolean ghostSeen;
    /**
     * Idle ticks the client may have run without a packet before the last tick ({@link Tick#ghosts}), or 0 when the
     * search proved none could have: the tick was tried from the last one's end and no idle tick stays within the
     * threshold of the sent position with the reported ground ({@link #ghostPossible}, {@link #ghostSearch}).
     */
    private int idleBound;

    private final PlayerPhysics state = new PlayerPhysics();
    private final PlayerPhysics start = new PlayerPhysics();
    private final PlayerPhysics trial = new PlayerPhysics();
    /** The tick from the middle of the starts {@link #shiftedStart} tries. */
    private final PlayerPhysics middle = new PlayerPhysics();
    /** 1.18+, InputRule.WALL: the other keys tried for a minor wall ({@link #minorWallPossible}). */
    private final PlayerPhysics minorTrial = new PlayerPhysics();
    private final PlayerPhysics phase = new PlayerPhysics();
    private final PlayerPhysics best = new PlayerPhysics();
    private final PlayerPhysics explained = new PlayerPhysics();
    // Flying or not both possible: the closest tick of each (see tick()).
    private final PlayerPhysics flyBest = new PlayerPhysics();
    private final PlayerPhysics walkBest = new PlayerPhysics();
    private boolean trackFlight;
    private double flyScore;
    private double walkScore;
    private boolean known;
    /** Consecutive sent positions the prediction landed on exactly: from {@link #SETTLED} on, all is known. */
    private int settle;
    /** This tick starts from a teleport answer with an on-ground and a cobweb not exactly known. */
    private boolean resetUnsure;
    /** The last tick ended in a cobweb the client may not have had ({@link BlockStates#twoStates}). */
    private boolean webUnsure;
    /**
     * The last tick ended with another on-ground than the client's, and an input that touched a block not known may have
     * ended there with its (a jump under a ceiling steps back down, in the air).
     */
    private boolean groundUnsure;
    /**
     * What else the last tick may have left where the client stands against a wall, from a start only known to within
     * the slack or a wall that is not known: no motion into it along x (bit 0) or z (bit 1), and {@link #OTHER_LIFT}. The position does not show it,
     * so the next tick is tried from each of them too.
     */
    private int otherStart;
    /** {@link #otherStart} as the tick began. */
    private int startOthers;
    /** The vertical motion {@link #liftedY}: in a liquid or on a ladder a move against the wall is lifted after it. */
    private static final int OTHER_LIFT = 4;
    private double liftedY;
    /** Another start's inputs may end farther from its own by the motion under 0.005 a tick begins with zeroing. */
    private static final double OTHER_REACH = 0.01D;
    private double posSlack;
    private double motionSlack;
    private double sentX;
    private double sentY;
    private double sentZ;
    /**
     * How far from {@link #sentX} the tick's teleport put the client, when the packet taken for its answer may have been
     * a tick's instead ({@link Tick#resetDoubt}): that one reported the place, so a position left out after it is
     * within the threshold of there. 0: only {@link #sentX}.
     */
    private double answerGap;
    /** {@link #score} of a tick near the teleport's place alone: less than any other difference. */
    private static final double ANSWER_TIE = 1.0E-9D;
    private double answerX;
    private double answerY;
    private double answerZ;
    private boolean lastReportedGround;
    private boolean lastSprinting;
    /** The last tick's chosen flight: tried first when the client may have moved either way. */
    private boolean lastFlying;
    private int lastKeys;
    /** The last tick with a movement key was explained by an item in use: tried first where either may be. */
    private boolean lastItem;
    private int preferTrig;
    /** {@link #preferTrig} before this tick: what the client's legit ticks showed, for the searches after a miss. */
    private int trigBefore;
    /** The sine tables {@link #search} tries: positions in the order preferred first, then the others. */
    private int trigFrom;
    private int trigTo;

    // Result of the last tick.
    private boolean judged;
    private double offset;
    private double tolerance;
    /** The last tick was the client's own: the on-ground it told is the one this tick starts with. */
    private boolean groundShown;
    /** {@link #groundShown} for the next tick. */
    private boolean ownTick;
    private boolean usedVelocity;
    /** An idle tick before the chosen one took the velocity {@link #usedCand} ({@link #idlePush}). */
    private boolean idleTook;
    /**
     * The velocity choices ({@code 1 << v}: v 0 none, 1 the newest, 2 and on {@link Tick#velAlts}) of the tried ticks
     * that ended where the chosen one did, the chosen one's included ({@link #velocityTies}).
     */
    private int tieMask;
    /** The closest score of each velocity choice ({@link #tieMask}'s) of this tick. */
    private final double[] velScores = new double[2 + MAX_VELOCITY_ALTS];
    /** How far a possible end of this tick may be from the sent position: {@link #LANDED}, or the start's slack. */
    private double looseSlack;
    /** The velocity the chosen tick applied: 0 the newest ({@code Tick.vel*}), from 1 {@code Tick.alt*[k - 1]}. */
    private int usedCand;
    /** The velocity the trial being run applies, as {@link #usedCand}. */
    private int velCand;
    /** Most other states a tick that ended alike with several inputs keeps as the next tick's starts. */
    static final int MAX_TIE_STARTS = 2;
    /** As {@link #MAX_TIE_STARTS} where the Depth Strider level is not known (two levels of three states). */
    private static final int MAX_LEVEL_STARTS = 5;
    /** The most of this tick. */
    private int mostStarts;
    /** This tick's tried ticks that ended where the chosen one did with another state (search). */
    private final PlayerPhysics[] tieEnds = new PlayerPhysics[MAX_LEVEL_STARTS];
    private int tieEndCount;
    /** More such states than {@link #tieEnds} holds: not every one is kept. */
    private boolean tieOverflow;
    /**
     * The other states the last tick may have left (it ended alike with inputs that leave different states, from an
     * exact start): the next tick is searched from each of them besides {@link #state}, and judged as strictly.
     */
    private final PlayerPhysics[] altStarts = new PlayerPhysics[MAX_LEVEL_STARTS];
    private int altStartCount;
    /** {@link #altStarts} are the other Depth Strider levels of a motion still being learned: judged as loosely. */
    private boolean altLearning;
    /**
     * In water with the Depth Strider level not known, a tick left more states than were kept, of different poses: not
     * learned from the moves, so nothing is until a tick lands exactly.
     */
    private boolean poseLost;
    /** The ticks that ended where a teleport's answer was ({@link Tick#resetDoubt}). */
    private final PlayerPhysics[] passing = {new PlayerPhysics(), new PlayerPhysics()};
    private int passingCount;
    private final PlayerPhysics passer = new PlayerPhysics();
    /** {@link #altStartCount} before this tick: its start is one of them. */
    private int startsKept;
    /** Tests: tries every input on the floor too ({@link #floorDecides} never stops the search). */
    boolean everyInput;
    /** The start being searched (0 {@link #state}, k {@code altStarts[k - 1]}) and the one the chosen tick came from. */
    private int curStart;
    private int bestStartIdx;
    /** Piston moves the client may be playing ({@link PistonHypotheses}); the variant being searched and the best. */
    private final PistonHypotheses pistons = new PistonHypotheses();
    private int curVariant;
    private int bestVariant;
    private boolean lastPistonUnknown;
    private boolean lastHeadSensitive;
    private boolean lastUncertain;
    private boolean groundMismatch;
    /** Distance to the sent position of the closest tried tick that ends with the client's on-ground (exact ticks). */
    private double groundOffset;
    private double groundTie = GROUND_TIE;
    private int bestKeys;
    private boolean bestJump;
    /** The chosen tick's jump key: {@link #NO_JUMP}, {@link #JUMP} or {@link #HELD}. */
    private int bestJumpKey;
    /** {@link #HELD} is tried as well in this tick. */
    private boolean jumpHeld;
    private static final int NO_JUMP = 0;
    private static final int JUMP = 1;
    /** The jump key down within 10 ticks of the last jump: no jump, but 1.14+ still climbs with it. */
    private static final int HELD = 2;
    /** Exact ticks since the last jump from the ground, -1 once landed or before any (names Bhop misses). */
    private int jumpArc = -1;
    /** Ticks after a jump that a miss is named for the jump (a 1.8.9 sprint jump lands after 11-12). */
    static final int JUMP_ARC_TICKS = 12;
    private boolean groundJump;
    private boolean bestItem;
    /** {@link #best} was played with the item in use; {@link #bestItem} is also set if the same tick with one ends alike. */
    private boolean playedItem;
    private int bestSlowdowns;
    private boolean bestSprintSpeed;
    /** The combination of attribute and Jump Boost the trial being run uses ({@link #effects}, 0 the certain ones). */
    private int effCombo;
    private int bestEffCombo;
    private boolean bestStartGround;
    private boolean bestStartWeb;
    private int bestStartBody;
    private boolean bestStartSprint;
    private boolean bestStartCrouched;
    private double bestMotionX;
    private double bestMotionY;
    private double bestMotionZ;
    private boolean bestPastX;
    private boolean bestPastZ;
    private int bestStrider;
    private double predictedX;
    private double predictedY;
    private double predictedZ;
    private long judgedTicks;
    private long strictTicks;
    private long simulations;
    private boolean strict;
    // search() state
    private double bestScore;
    private double spread;
    private boolean found;
    /** An input tried for this tick touched a block not known ({@link PlayerPhysics#uncertain}). */
    private boolean anyUncertain;
    /** An input was left out as too far off ({@link PlayerPhysics#cut}): what it would have touched is not known. */
    private boolean cutAny;
    /** Tests play every input to its end with false. */
    boolean cutsMoves = true;
    /** What {@link #search} adds to the largest tolerance of a tick before it leaves an input out. */
    private static final double CUT_MARGIN = 0.03D;
    /** An input that ends as close as {@link #best} was uncertain. */
    private boolean tieUncertain;
    /** With a two-state block as its other one the tick ends here too, with a motion not known ({@link #otherBlock}). */
    private boolean otherUncertain;
    /** The closest such an input may have ended to the sent position ({@link #reach}). */
    private double uncertainScore;
    /** An input's motion depends on a block not known ({@link PlayerPhysics#unsureMotion}). */
    private boolean unsureInput;
    /** Where a block, whatever it is, may have stopped the client on the sent position ({@link PlayerPhysics#faces}). */
    private int faces;
    /** The closest any input came since {@link #searchIdle} began ({@link #uncertainScore} counts as well). */
    private double searchScore;
    /** The longest horizontal move any input tried this tick wanted before blocks shortened it. */
    private double maxFreeH;
    private boolean bestAir;
    /** {@link DigView#pack} of the chest and anvil bounds the best input used. */
    private int bestShared;
    /** Chests and anvils of two kinds touched and no variant landed: not every mix was tried. */
    private boolean mixedShared;
    private final DigView dig = new DigView();
    // Knockback share: run() scales the applied velocity, or with scaleStart the start's motion.
    private double scaleH = 1.0D;
    private double scaleV = 1.0D;
    private boolean scaleStart;
    /** Ticks since the last tick that applied an S12 (0 = this one); above {@link #KNOCKBACK_TICKS} = none. */
    private int sinceVelocity = Integer.MAX_VALUE;
    private boolean knockbackFound;
    private boolean knockbackExplosion;
    private boolean knockbackIgnored;
    /** The {@link InputRule}s the last tick was held to by where it ended, as bits. Cleared first in every tick. */
    private int rules;
    /** The rule the last tick broke, null none, and how far the closest input that keeps every rule ends from it. */
    private InputRule broken;
    private double brokenBy;
    /** With {@link #broken}: the closest tick that keeps every rule. */
    private final PlayerPhysics allowed = new PlayerPhysics();
    /** 1.13+ in water, or the tick that leaves it: the sprint follows a swim's rules, not the walk's. */
    private boolean swimRules;
    // InputRule.WALL: the last judged tick certainly ended against a wall (no input that did not hit one lands there).
    private boolean wallCertain;
    private double wallCertainClip;
    // Closest any input that did not hit a wall ended this tick (InputRule.WALL's "certainly").
    private double minFreeScore;
    // KillAuraH: the last tick's keys are the only ones that explain it.
    private boolean keysCertain;
    // InputRule.STOP: the last tick (asked for with Tick#nextStop) certainly hit no wall: strict, landed, and no block
    // anywhere along the box it swept, so isCollidedHorizontally was false for every input that ends there.
    private boolean wallFree;
    /**
     * InputRule.STOP: how far beyond the swept box a block still counts as a wall that may have been touched (the sent
     * position is exact; this covers rounding of the client's box and the tolerance of the inputs that end there).
     */
    static final double WALL_MARGIN = 1.0E-4D;
    /**
     * A clip this small is not judged: the 1.8.9 test is {@code x != wanted}, and a clip near rounding could fall
     * either way between the model and the client.
     */
    static final double WALL_CLIP = 1.0E-6D;
    /**
     * After a tick on the ground whose position the client left out: the longest its move can have been, for the first
     * sent position after it (the floor is only looked at then, not in every tick of a player who stands); else -1.
     */
    private double leftOutMove = -1.0D;
    /** The tick was explained from another start within the slack ({@link #shiftedStart}). */
    private boolean shifted;
    private double knockbackH;
    private double knockbackV;
    private int knockbackTick;

    /** The height of a tick alone, for a start known only to within a slack. */
    private final OpenHeight height = new OpenHeight();

    /** Forgets the player (world change, respawn): the next exact position starts a new prediction. */
    public void forget() {
        known = false;
        height.forget();
        pistons.forget();
        altStartCount = 0;
        otherStart = 0;
        sinceVelocity = Integer.MAX_VALUE;
    }

    /**
     * The client answered an S08 before this tick ({@code NetHandlerPlayClient.handlePlayerPosLook}): it stands at the
     * answer's position, and an absolute axis cleared its motion. The rest goes on: its on-ground and cobweb from the
     * last move, the motion of a relative axis ({@code /tp ~ ~1 ~}), and with them what is known about them.
     */
    private void teleport(BlockStates w, Tick t) {
        boolean setback = t.setbackGround != 0 && t.resetKeeps == 0;
        // Settled, or one of a few exactly known states: so are the on-ground and the cobweb the client keeps.
        boolean exactBefore = known && (settle >= SETTLED || altStartCount > 0 && !altLearning);
        resetUnsure = !setback && !(known && t.resetKeeps != 0) && !exactBefore;
        boolean doubt = exactBefore && t.resetDoubt != ANSWER_SURE;
        passingCount = 0;
        if (doubt && t.resetDoubt == ANSWER_OR_TICK) {
            passing(w, t);
        }
        sinceVelocity = Integer.MAX_VALUE;
        sentX = t.resetSentX;
        sentY = t.resetSentY;
        sentZ = t.resetSentZ;
        if (known && t.resetKeeps != 0 && posSlack > 0.0D) {
            // Kept from a position the client left out, which may have been in a cobweb that near or out of it.
            webUnsure |= state.webNear(w, posSlack + LANDED);
        }
        posSlack = 0.0D;
        if (!known) {
            altStartCount = 0;
            state.motionX = 0.0D;
            state.motionY = 0.0D;
            state.motionZ = 0.0D;
            state.inWeb = false;
            state.onGround = false;
        }
        place(state, t);
        int kept = 0;
        for (int k = 0; k < altStartCount; k++) {
            PlayerPhysics a = altStarts[k];
            place(a, t);
            boolean same = t.resetKeeps == 0 && sameKept(a, state);
            for (int o = 0; o < kept && !same; o++) {
                same = t.resetKeeps == 0 && sameKept(a, altStarts[o]);
            }
            if (!same) {
                altStarts[k] = altStarts[kept];
                altStarts[kept++] = a;
            }
        }
        altStartCount = kept;
        // An absolute axis cleared the motion along it, whichever it was.
        otherStart = known ? otherStart & (t.resetKeeps & 1 | t.resetKeeps >> 1 & 2 | t.resetKeeps << 1 & OTHER_LIFT) : 0;
        if (t.resetKeeps != 0) {
            if (!known) {
                motionSlack = MAX_SLACK;
                settle = 0;
            }
        } else {
            motionSlack = 0.0D;
            // The answer to the check's own setback starts from a state the server set itself: the position (S08),
            // the motion (0, then the S12 sent after it, tried both ways until the transaction after it is answered)
            // and an on-ground that is tried both ways (SETBACK_GROUND) or in the air (SETBACK_AIR). Nothing is left
            // to learn, so it is strict from its first tick: learning it loosely let a cheat keep up to LOOSE + slack
            // a tick for the first SETTLED ticks after every setback, and the next setback started from there (#78).
            settle = setback || exactBefore && kept == 0 ? SETTLED : 0;
        }
        known = true;
        if (doubt && t.resetDoubt == ANSWER_OR_NEXT_TICK) {
            passing(w, t);
            // Or an earlier answer was that tick's: the client is then off the ground.
            passer.copyFrom(state);
            passer.onGround = false;
            keepStart(passer);
        }
        for (int i = 0; i < passingCount; i++) {
            keepStart(passing[i]);
        }
        if (t.resetDoubt != ANSWER_SURE && (!exactBefore || passingCount > 0)) {
            answerX = t.resetX;
            answerY = t.resetY;
            answerZ = t.resetZ;
            answerGap = Math.sqrt(toAnswer(sentX, sentY, sentZ));
        }
    }

    /** The square of the distance to where {@link #answerGap} says the client may have reported itself. */
    private double toAnswer(double x, double y, double z) {
        double dx = x - answerX;
        double dy = y - answerY;
        double dz = z - answerZ;
        return dx * dx + dy * dy + dz * dz;
    }

    /** The square of the distance to the nearest position the client may have reported last. */
    private double fromSent(double x, double y, double z) {
        double dx = x - sentX;
        double dy = y - sentY;
        double dz = z - sentZ;
        double d = dx * dx + dy * dy + dz * dz;
        return answerGap > 0.0D ? Math.min(d, toAnswer(x, y, z)) : d;
    }

    /** {@link #reach} of the nearest position the client may have reported last. */
    private double reachSent(PlayerPhysics p, int faces) {
        double d = reach(p, sentX, sentY, sentZ, faces);
        return answerGap > 0.0D ? Math.min(d, reach(p, answerX, answerY, answerZ, faces)) : d;
    }

    /**
     * The ticks from {@link #state} and {@link #altStarts} that end exactly where the teleport put the client, off the
     * ground as an answer says: standing still after an earlier answer there, or a jump on the spot back at a height it
     * passed before. No key moves the client there, so none is tried.
     */
    private void passing(BlockStates w, Tick t) {
        for (int i = 0; i <= altStartCount; i++) {
            PlayerPhysics from = i == 0 ? state : altStarts[i - 1];
            if (Math.abs(from.x - t.resetX) > LANDED || Math.abs(from.z - t.resetZ) > LANDED) {
                continue;
            }
            for (int jump = from.onGround ? 1 : 0; jump >= 0 && passingCount < passing.length; jump--) {
                passer.copyFrom(from);
                prepareIdle(passer, t, false, lastSneaking, preferTrig);
                passer.crouched = from.sneaking;
                passer.jumpTicks = 0;
                passer.dry = false;
                passer.tick(w, 0, 0, jump == 1, false);
                passer.endPose(w);
                simulations++;
                if (!passer.uncertain && Math.abs(passer.y - t.resetY) <= LANDED
                        && Math.abs(passer.x - t.resetX) <= LANDED && Math.abs(passer.z - t.resetZ) <= LANDED
                        && (!passer.onGround || Protocols.legacy(t.protocol))) {
                    passer.x = t.resetX;
                    passer.y = t.resetY;
                    passer.z = t.resetZ;
                    passing[passingCount++].copyFrom(passer);
                }
            }
        }
    }

    /** Another state the client may be in ({@link #altStarts}), as exactly known as {@link #state}. */
    private void keepStart(PlayerPhysics p) {
        double d = divergence(state, p);
        boolean same = d == 0.0D;
        for (int i = 0; i < altStartCount && !same; i++) {
            same = divergence(altStarts[i], p) == 0.0D;
        }
        if (same) {
            return;
        }
        settle = 0;
        motionSlack = Math.max(motionSlack, Math.min(d, MAX_SLACK));
        if (altStartCount == altStarts.length) {
            altStartCount = 0;
            motionSlack = MAX_SLACK;
            return;
        }
        altStart(altStartCount++).copyFrom(p);
    }

    /**
     * The pose the tick leaves {@code p} in. Where that hangs on a block the client may hold either way (its own dig),
     * the pose with the other one is another start.
     */
    private void endPose(BlockStates w, PlayerPhysics p) {
        int before = p.body;
        int touched = dig.touched;
        dig.touched = 0;
        p.endPose(w);
        if (dig.touched > 0) {
            int body = p.body;
            p.body = before;
            dig.air = !dig.air;
            p.endPose(w);
            dig.air = !dig.air;
            int other = p.body;
            p.body = body;
            if (!PlayerPhysics.sameBody(body, other)) {
                boolean exact = settle >= SETTLED || altStartCount > 0 && !altLearning;
                if (!exact && settle == 0 || altStartCount == altStarts.length) {
                    p.body |= PlayerPhysics.BODY_UNSURE;
                } else {
                    PlayerPhysics a = altStart(altStartCount++);
                    a.copyFrom(p);
                    a.body = other;
                    if (exact) {
                        settle = 0;
                    } else {
                        altLearning = true;
                    }
                }
            }
        }
        dig.touched = touched;
    }

    /**
     * The client may stand at {@link Tick#backX} now, or where it was: each state it may be in is a start at both.
     */
    private void putBack(Tick t) {
        boolean exact = settle >= SETTLED || altStartCount > 0 && !altLearning;
        int n = altStartCount;
        if (2 * n + 1 > altStarts.length) {
            // Too many states (the Depth Strider level not known): the place its move fits.
            if (t.backLikely) {
                state.place(t.backX, t.backY, t.backZ);
                for (int i = 0; i < n; i++) {
                    altStarts[i].place(t.backX, t.backY, t.backZ);
                }
            }
            return;
        }
        for (int i = 0; i <= n; i++) {
            PlayerPhysics p = altStart(altStartCount++);
            p.copyFrom(i == 0 ? state : altStarts[i - 1]);
            p.place(t.backX, t.backY, t.backZ);
        }
        if (exact) {
            settle = 0;
        } else {
            altLearning = true;
        }
    }

    /**
     * After a tick whose packet may have been the last teleport's answer ({@link Tick#maybeAnswer}): the client then
     * stands there without motion, and the tick was the packet taken for that answer before. If no tick ends there as
     * the client reported it, it was the answer.
     */
    private void maybeAnswered(Tick t) {
        boolean ticked = offset <= tolerance && best.onGround == t.onGround;
        if (!ticked) {
            judged = false;
            groundMismatch = false;
            altStartCount = 0;
            altLearning = false;
            settle = SETTLED;
            motionSlack = 0.0D;
            stand(state, t);
            return;
        }
        if (settle >= SETTLED || altStartCount > 0 && !altLearning) {
            stand(passer, t);
            keepStart(passer);
        } else {
            motionSlack = Math.max(motionSlack, Math.min(MAX_SLACK, Math.sqrt(state.motionX * state.motionX
                    + state.motionY * state.motionY + state.motionZ * state.motionZ)));
        }
    }

    /** {@code p} is {@link #state} right after a teleport there. */
    private void stand(PlayerPhysics p, Tick t) {
        if (p != state) {
            p.copyFrom(state);
        }
        p.placed();
        p.motionX = 0.0D;
        p.motionY = 0.0D;
        p.motionZ = 0.0D;
        p.onGround = t.onGround;
        p.ySize = 0.0F;
        p.fallDistance = Float.NaN;
    }

    /** Two states a teleport that cleared the motion leaves alike. */
    private static boolean sameKept(PlayerPhysics a, PlayerPhysics b) {
        return a.onGround == b.onGround && a.inWeb == b.inWeb && PlayerPhysics.sameBody(a.body, b.body);
    }

    private static void place(PlayerPhysics s, Tick t) {
        s.place(t.resetX, t.resetY, t.resetZ);
        if ((t.resetKeeps & 1) == 0) {
            s.motionX = 0.0D;
        }
        if ((t.resetKeeps & 2) == 0) {
            s.motionY = 0.0D;
        }
        if ((t.resetKeeps & 4) == 0) {
            s.motionZ = 0.0D;
        }
        if (t.setbackGround == SETBACK_AIR) {
            s.onGround = false;
        }
        if (t.resetKeeps == 0) {
            // 1.7.10's setPositionAndRotation (the S08) clears ySize.
            s.ySize = 0.0F;
            s.fallDistance = Float.NaN;
        }
    }

    /**
     * Runs one client tick. Afterwards {@link #judged()} tells whether it was compared, {@link #offset()} by how
     * much the sent position differs from the closest legit prediction.
     */
    public void tick(BlockStates world, Tick t) {
        if (t.unknown || t.reset || t.maybeAnswer) {
            height.forget();
        }
        shiftRuns = Math.min(SHIFT_RUNS, shiftRuns + SHIFT_RUNS_PER_TICK);
        capped = false;
        dig.reads = 0;
        ranBefore = simulations;
        int inside = state.inside();
        run(world, t);
        if (capped) {
            giveUp(t);
        }
        dig.world = world;
        dig.either = true;
        heightAlone(world, t, inside | state.inside());
        // The move out of a cobweb leaves no motion, whatever its height was.
        height.next(dig, t, state.onGround, known && (state.inWeb || bestStartWeb || state.bounced || state.inWater
                || state.inLava), known && state.onLadder);
        dig.either = false;
    }

    /**
     * Most blocks the inputs of one tick may read (about 2 ms): each input is a move among the blocks around the
     * player, and every start, pending knockback, unsure item and unsure speed multiplies them. An ordinary tick reads
     * some hundreds; a crowd's knockbacks beside stairs, or a client that asks for it, tens of thousands.
     */
    static final int MAX_READS = 40_000;
    /** {@link #MAX_READS}; tests play every input with more. */
    int readCap = MAX_READS;
    /**
     * Most inputs one tick may play (about 2 ms), where they read hardly a block: in open water, after ticks the client
     * may have left out, each of them with every Depth Strider level and every one of eight hits. A legit fight there
     * plays some thousands.
     */
    static final int MAX_RUNS = 20_000;
    /** {@link #MAX_RUNS}; tests play every input with more. */
    int runCap = MAX_RUNS;
    /** {@link #simulations} before this tick. */
    private long ranBefore;
    /** The tick reached {@link #MAX_READS} or {@link #MAX_RUNS}: the likeliest inputs were tried, not all. */
    private boolean capped;

    /** Whether no more inputs are played in this tick; the first one always is, and the chosen one's follow-up. */
    private boolean spent() {
        if (dig.reads < readCap && simulations - ranBefore < runCap || !found) {
            return false;
        }
        capped = true;
        return true;
    }

    /**
     * After a {@link #capped} tick: nothing was proved, any of its knockbacks may have been taken, and
     * the client's motion is learned from its next moves.
     */
    private void giveUp(Tick t) {
        if (judged) {
            judged = false;
            judgedTicks--;
            strictTicks -= strict ? 1 : 0;
        }
        broken = null;
        rules = 0;
        wallCertain = false;
        keysCertain = false;
        wallFree = false;
        groundJump = false;
        knockbackFound = false;
        altStartCount = 0;
        settle = 0;
        motionSlack = MAX_SLACK;
        tieMask = t.velocity == 2 ? 0 : 1;
        for (int v = 1; v <= 1 + t.velAlts && t.velocity != 0; v++) {
            tieMask |= 1 << v;
        }
    }

    /** Whether the last tick reached {@link #MAX_READS} or {@link #MAX_RUNS}. */
    public boolean capped() {
        return capped;
    }

    /** Blocks the last tick's inputs read. */
    int reads() {
        return dig.reads;
    }

    /**
     * A tick no input was proved to miss, because its start is only known to within the slack of the positions the
     * client left out: its height alone may still be one no client in the air reaches ({@link OpenHeight}).
     */
    private void heightAlone(BlockStates world, Tick t, int inside) {
        if (t.unknown || t.velocity != 0 || t.setbackGround != 0 || t.fly != ClientFlight.WALKING
                || world instanceof PredictionWorld && ((PredictionWorld) world).pistonMoves() > 0) {
            height.calm(OpenHeight.CALM_TICKS);
        } else if (t.noJudge) {
            height.calm(2);
        }
        double miss = height.miss(dig, t, EPSILON);
        if (miss == 0.0D) {
            miss = height.climbed(dig, t, EPSILON, inside);
        }
        if (miss == 0.0D || judged && offset > tolerance) {
            return;
        }
        if (!judged) {
            judged = true;
            judgedTicks++;
        }
        tolerance = EPSILON;
        offset = Math.abs(miss);
        predictedY = t.y - miss;
    }

    private void run(BlockStates world, Tick t) {
        dig.world = world;
        dig.air = false;
        BlockStates w = dig;
        judged = false;
        answerGap = 0.0D;
        usedVelocity = false;
        idleTook = false;
        usedCand = 0;
        velCand = 0;
        tieMask = 0;
        groundJump = false;
        idleBound = t.ghosts;
        groundShown = ownTick;
        ownTick = false;
        boolean wallBefore = wallCertain;
        double clipBefore = wallCertainClip;
        wallCertain = false;
        rules = 0;
        broken = null;
        brokenBy = 0.0D;
        keysCertain = false;
        boolean freeBefore = wallFree;
        wallFree = false;
        if (leftOutMove >= 0.0D) {
            if (t.exact && known && !t.unknown && !t.reset && plainFloorUnder(w)) {
                motionSlack = Math.min(motionSlack, PLAIN_FRICTION * leftOutMove);
            }
            leftOutMove = -1.0D;
        }
        double startSlack = posSlack;
        double motionSlackBefore = motionSlack;
        knockbackFound = false;
        offset = 0.0D;
        if (sinceVelocity <= KNOCKBACK_TICKS) {
            sinceVelocity++;
        }
        omit = Protocols.movementThreshold(t.protocol);
        curVariant = -1;
        bestVariant = -1;
        if (t.unknown) {
            if (t.exact) {
                state.x = t.x;
                state.y = t.y;
                state.z = t.z;
            }
            lastReportedGround = t.onGround;
            known = false;
            pistons.lose(world);
            altStartCount = 0;
            sinceVelocity = Integer.MAX_VALUE;
            if (Protocols.newerThan18(t.protocol)) {
                // What the client takes from this tick into the next: a teleport keeps its on-ground, keys, pose and
                // the cobweb or lava it touched.
                lastReportedGround = t.onGround;
                lastSprinting = t.sprinting;
                lastSneaking = t.sneaking;
                state.skipped(w, t.x, t.y, t.z, t.sneaking, t.sprinting);
            }
            return;
        }
        resetUnsure = false;
        if (t.reset) {
            teleport(w, t);
        }
        if (!known) {
            if (!t.exact) {
                return;
            }
            begin(w, t);
            pistons.lose(world);
            return;
        }

        if (t.back && !t.reset) {
            putBack(t);
        }

        int keysBefore = lastKeys;
        int others = otherStart;
        startOthers = others;
        double otherY = liftedY;
        otherStart = 0;
        // Piston moves the client may be playing: each variant is searched as a world of its own (from each start).
        boolean webUnsure = this.webUnsure;
        this.webUnsure = false;
        int pistonVariants = pistons.begin(world, state.x, state.y, state.z);
        boolean pistonsLost = pistonVariants < 0;
        int variantCount = Math.max(1, pistonVariants);

        if (t.depthStrider < 0 && altStartCount > 0 && Math.min(t.attacks, MAX_SLOWDOWNS) > 1) {
            // Each start with each level and each number of slowdowns: more time than a client that sends attacks by the
            // dozen may take. It is followed from one of them, within the slack.
            altStartCount = 0;
            altLearning = false;
            settle = 0;
            motionSlack = Math.max(motionSlack, STRIDER_SLACK);
        }
        // After a tick that ended alike with inputs that leave different states, each of them is a start (all exact).
        boolean pinned = altStartCount > 0 && !altLearning;
        altLearning = false;
        int starts = altStartCount;
        startsKept = starts;
        mostStarts = t.depthStrider < 0 ? MAX_LEVEL_STARTS : MAX_TIE_STARTS;
        altStartCount = 0;
        boolean mayFly = (t.fly & (ClientFlight.FLYING | ClientFlight.LANDING)) != 0;
        boolean mayWalk = (t.fly & ClientFlight.WALKING) != 0;
        boolean flyFirst = mayFly && (!mayWalk || lastFlying);
        boolean fuzzy = settle < SETTLED && !pinned;
        // The last tick's on-ground is not certain: the reported one is tried as well.
        boolean groundOpen = fuzzy || groundUnsure;
        groundUnsure = false;
        looseSlack = fuzzy ? EPSILON + LOOSE + posSlack + motionSlack : LANDED;
        Arrays.fill(velScores, Double.MAX_VALUE);
        boolean airSetback = t.setbackGround == SETBACK_AIR;
        boolean groundSetback = t.setbackGround == SETBACK_GROUND;
        // While the start is only known to within the slack, the client's on-ground decides between ticks that end
        // within that slack of each other (a step and a jump onto the same slab).
        groundTie = fuzzy ? Math.max(GROUND_TIE, posSlack) : GROUND_TIE;
        bestScore = Double.MAX_VALUE;
        minFreeScore = Double.MAX_VALUE;
        groundOffset = Double.MAX_VALUE;
        spread = 0.0D;
        found = false;
        tieMask = 0;
        tieEndCount = 0;
        tieOverflow = false;
        anyUncertain = false;
        cutAny = false;
        tieUncertain = false;
        otherUncertain = false;
        uncertainScore = Double.MAX_VALUE;
        unsureInput = false;
        faces = t.exact ? start.faces(t.x, t.y, t.z) : PlayerPhysics.ALL_FACES;
        maxFreeH = 0.0D;
        bestAir = false;
        bestEffCombo = 0;
        effCombo = 0;
        dig.air = false;
        dig.touched = 0;
        dig.shared = 0;
        bestShared = dig.pack();
        int sharedDefault = bestShared;
        mixedShared = false;
        // Flying or not (a C13 that stops the flight, an S39 maybe processed): both are tried, so that two that end in
        // the same place with different motions (a stop in the air with the jump and sneak keys) leave the spread.
        boolean landed = false;
        trackFlight = mayFly && mayWalk && (t.fly & ClientFlight.FLYING) != 0;
        flyScore = Double.MAX_VALUE;
        walkScore = Double.MAX_VALUE;
        bestStartIdx = 0;
        boolean mayJump = false;
        boolean stateGround = false;
        boolean otherGround = false;
        boolean anyStrider = false;
        int striderFrom = 0;
        int striderTo = 0;
        for (int si = 0; si <= starts; si++) {
        for (int vi = 0; vi < variantCount; vi++) {
        curStart = si;
        prepareStart(si == 0 ? state : altStarts[si - 1], t, flyFirst);
        if (pistonVariants > 0) {
            curVariant = vi;
            dig.world = pistons.apply(vi, start);
            if (pistonVariants > 1 && pistons.aliasOf(vi, start) >= 0) {
                // The same world and the same pushed start as an earlier variant: it ends where that one does.
                continue;
            }
        }
        dig.air = false;
        dig.unpack(sharedDefault);
        // The jump key only matters on the ground or in a liquid, which this tick's start decides (the water test
        // runs at its beginning): tried unless the player is clearly in the air.
        boolean liquid = start.inWater || start.inLava || nearLiquid(w, start);
        start.dry = !liquid;
        // Flying, the jump key lifts the player anywhere.
        mayJump = start.onGround || liquid || (groundOpen && lastReportedGround && !airSetback) || groundSetback
                || mayFly || climbJump(w, start, t);
        jumpHeld = heldClimbs(w);
        // While not settled the start's on-ground may be wrong: the client's report is tried as well.
        stateGround = start.onGround;
        otherGround = (groundOpen || airSetback) && lastReportedGround != stateGround || groundSetback;
        // Depth Strider only matters in water; not knowing the boots, every level is tried there.
        anyStrider = t.depthStrider < 0 && liquid;
        striderFrom = anyStrider ? 0 : Math.max(0, t.depthStrider);
        striderTo = anyStrider ? 3 : striderFrom;
        for (int f = 0; f < (mayFly && mayWalk ? 2 : 1); f++) {
            start.flying = f == 0 ? flyFirst : !flyFirst;
            trigFrom = 0;
            trigTo = 1;
            boolean here = search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
            landed |= here;
            if (!here && this.bestScore > EPSILON && (!fuzzy || this.bestScore < TRIG_GAP)) {
                // The least likely sine table only when the two likeliest explain nothing, and only as near as the
                // tables differ.
                trigFrom = 2;
                trigTo = 2;
                landed |= search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
                trigFrom = 0;
            }
        }
        if (dig.touched > 0 && (!landed || heldWithoutIt(w, t))) {
            // A block the client may have broken itself (its own dig, maybe refused): the same inputs with it gone.
            dig.air = true;
            for (int f = 0; f < (mayFly && mayWalk ? 2 : 1); f++) {
                start.flying = f == 0 ? flyFirst : !flyFirst;
                landed |= search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
            }
            dig.air = bestAir;
        }
        if (!landed && fuzzy && resetUnsure) {
            // The first tick of a new player entity: the sprint its air speed comes from is not the last one's.
            landed = searchAfter(!start.airSprinting, start.crouched, w, t, striderFrom, striderTo, otherGround, stateGround,
                    mayJump, mayFly && mayWalk);
        }
        if (!landed && t.reset && t.ghosts > 0) {
            // An idle tick between two teleport answers: the last one cleared its move, not the sprint or the pose.
            landed = afterHiddenTick(w, t, mayFly && mayWalk, striderFrom, striderTo, otherGround, stateGround, mayJump);
        }
        if (!landed && (webUnsure || fuzzy && (resetUnsure
                || posSlack > 0.0D && start.webNear(w, posSlack + LANDED)))) {
            // The start is only known to within the slack and a cobweb is that near: the client's own position may
            // have been in it or out of it (Entity.isInWeb comes from where the last move ended). A teleport keeps
            // the cobweb of the move before it, wherever that ended. The last move may also have ended in a cobweb
            // the client may not have had.
            boolean web = start.inWeb;
            start.inWeb = !web;
            for (int f = 0; f < (mayFly && mayWalk ? 2 : 1); f++) {
                start.flying = f == 0 ? flyFirst : !flyFirst;
                landed |= search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
            }
            start.inWeb = web;
        }
        if (!landed && PlayerPhysics.otherBody(start.body) != start.body) {
            int body = start.body;
            start.body = PlayerPhysics.otherBody(body);
            landed |= search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
            start.body = body;
        }
        if (others != 0 && si == 0 && this.bestScore > looseSlack) {
            double mx = start.motionX;
            double my = start.motionY;
            double mz = start.motionZ;
            for (int o = 1; o <= others && !landed; o++) {
                if ((o & ~others) != 0) {
                    continue;
                }
                double cx = (o & 1) != 0 ? mx : 0.0D;
                double cy = (o & OTHER_LIFT) != 0 ? my - otherY : 0.0D;
                double cz = (o & 2) != 0 ? mz : 0.0D;
                if (this.bestScore > Math.sqrt(cx * cx + cy * cy + cz * cz) + looseSlack + OTHER_REACH) {
                    // Farther than the same input ends from the other start.
                    continue;
                }
                start.motionX = mx - cx;
                start.motionY = (o & OTHER_LIFT) != 0 ? otherY : my;
                start.motionZ = mz - cz;
                for (int f = 0; f < (mayFly && mayWalk ? 2 : 1); f++) {
                    start.flying = f == 0 ? flyFirst : !flyFirst;
                    landed |= search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
                }
            }
            start.motionX = mx;
            start.motionY = my;
            start.motionZ = mz;
        }
        int slips = start.slips();
        if (slips != 0 && this.bestScore > LANDED) {
            // The last move's clip may have rounded an ulp past the face it ended on (PlayerPhysics#slips), and the
            // client goes through a face it is past.
            for (int past = 1; past <= slips; past++) {
                if ((past & ~slips) != 0) {
                    continue;
                }
                start.pastX = (past & 1) != 0;
                start.pastZ = (past & 2) != 0;
                for (int f = 0; f < (mayFly && mayWalk ? 2 : 1); f++) {
                    start.flying = f == 0 ? flyFirst : !flyFirst;
                    landed |= search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
                }
            }
            start.pastX = false;
            start.pastZ = false;
        }
        if (dig.shared != 0 && this.bestScore > LANDED) {
            // 1.8 chests and anvils collide with the bounds of the last one the client ray-traced or rendered
            // (BlockStates#sharedBounds): the other variants, one block kind at a time, while nothing landed exactly.
            int touched = dig.shared;
            for (int g = 0; g < DigView.KINDS && this.bestScore > LANDED; g++) {
                if ((touched & 1 << g) == 0) {
                    continue;
                }
                int keep = dig.bounds[g];
                for (int v = 0; v < DigView.VARIANTS[g] && this.bestScore > LANDED; v++) {
                    if (v == keep) {
                        continue;
                    }
                    dig.bounds[g] = v;
                    for (int f = 0; f < (mayFly && mayWalk ? 2 : 1); f++) {
                        start.flying = f == 0 ? flyFirst : !flyFirst;
                        landed |= search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
                    }
                }
                dig.bounds[g] = keep;
            }
            if (Integer.bitCount(touched) > 1) {
                // Two kinds each with another variant: only one kind at a time was tried.
                mixedShared = this.bestScore > LANDED;
            }
            dig.unpack(bestShared);
        }
        }
        if (pistonVariants > 1) {
            pistons.resolveAliases();
        }
        }
        boolean ghostUsed = false;
        ghostSeen = false;
        boolean ghostTried = false;
        // From a start only known to within the slack, an idle run that ends a little nearer proves nothing, unless it
        // passed the wall this one met.
        double enough = fuzzy && !best.collidedHorizontally ? Math.min(looseSlack, omit) : LANDED;
        if (t.ghosts > 0 && t.exact && pistonVariants == 0 && this.bestScore <= enough) {
            // Landed without idle ticks; one may still have run unseen (held at an edge, or at rest with a motion
            // too small to move it past the threshold), leaving another motion than the one followed.
            // From a start only known to within the slack: the motion that lands may be one the skipped ticks left.
            ghostSeen = fuzzy && this.bestScore > LANDED && !mayFly;
            boolean air = dig.air;
            for (int a = 0; a < (dig.touched > 0 ? 2 : 1); a++) {
                // With a block the client may have broken itself there, and gone.
                dig.air = air != (a == 1);
                for (int si = 0; si <= starts && !ghostSeen; si++) {
                    ghostSeen = ghostPossible(si == 0 ? state : altStarts[si - 1], w, t, mayFly);
                }
            }
            dig.air = bestAir;
            ghostTried = !mayFly;
        }
        if (t.ghosts > 0 && pistonVariants == 0 && this.bestScore > enough) {
            // A client that skips idle ticks may have run some since its last flying packet: the tick from each idle
            // run that stays as the client would have to (ghostSearch), from each start (after a tie, each state it
            // left). Without one the tick is judged as it is. Also before a tick that sent only a look: within 0.0002 of
            // the last position (1.18.2+) it is judged nearly as exactly.
            boolean air = dig.air;
            for (int a = 0; a < (dig.touched > 0 ? 2 : 1) && this.bestScore > LANDED; a++) {
                // A block the client may have broken itself before them: with it there, and gone.
                dig.air = air != (a == 1);
                ghostUsed |= idleSearch(w, t, starts, keysBefore, flyFirst, groundSetback, mayFly);
                if (t.velocity != 0 && !mayFly && this.bestScore > LANDED) {
                    ghostUsed |= idlePush(w, t, starts, flyFirst, groundSetback);
                }
            }
            dig.air = bestAir;
            ghostTried = !mayFly;
            if (ghostUsed) {
                curStart = GHOST_START;
                prepareStart(ghostBest, t, flyFirst);
                boolean liquid = start.inWater || start.inLava || nearLiquid(w, start);
                start.dry = !liquid;
                mayJump = start.onGround || liquid || groundOpen && lastReportedGround && !airSetback || groundSetback
                        || mayFly || climbJump(w, start, t);
                jumpHeld = heldClimbs(w);
                stateGround = start.onGround;
                otherGround = (groundOpen || airSetback) && lastReportedGround != stateGround || groundSetback;
                anyStrider = t.depthStrider < 0 && liquid;
                striderFrom = anyStrider ? 0 : Math.max(0, t.depthStrider);
                striderTo = anyStrider ? 3 : striderFrom;
                dig.unpack(bestShared);
            } else {
                curStart = 0;
                prepareStart(state, t, flyFirst);
                dig.unpack(bestShared);
            }
        }
        if (pistonVariants > 1 && starts == 0 && bestVariant >= 0) {
            // The chosen variant's pushes and world (the loop left the last one's).
            curStart = 0;
            curVariant = bestVariant;
            prepareStart(state, t, flyFirst);
            dig.world = pistons.apply(bestVariant, start);
            boolean liquid = start.inWater || start.inLava || nearLiquid(w, start);
            start.dry = !liquid;
            mayJump = start.onGround || liquid || (groundOpen && lastReportedGround && !airSetback) || groundSetback
                    || mayFly || climbJump(w, start, t);
            jumpHeld = heldClimbs(w);
            stateGround = start.onGround;
            otherGround = (groundOpen || airSetback) && lastReportedGround != stateGround || groundSetback;
            anyStrider = t.depthStrider < 0 && liquid;
            striderFrom = anyStrider ? 0 : Math.max(0, t.depthStrider);
            striderTo = anyStrider ? 3 : striderFrom;
            dig.unpack(bestShared);
        }
        if (starts > 0 && !ghostUsed) {
            // Continue from the start the chosen tick came from.
            curStart = bestStartIdx;
            prepareStart(bestStartIdx == 0 ? state : altStarts[bestStartIdx - 1], t, flyFirst);
            if (pistonVariants > 0 && bestVariant >= 0) {
                curVariant = bestVariant;
                dig.world = pistons.apply(bestVariant, start);
            }
            boolean liquid = start.inWater || start.inLava || nearLiquid(w, start);
            start.dry = !liquid;
            mayJump = start.onGround || liquid || groundSetback || mayFly || climbJump(w, start, t);
            jumpHeld = heldClimbs(w);
            stateGround = start.onGround;
            otherGround = airSetback && lastReportedGround != stateGround || groundSetback;
            anyStrider = t.depthStrider < 0 && liquid;
            striderFrom = anyStrider ? 0 : Math.max(0, t.depthStrider);
            striderTo = anyStrider ? 3 : striderFrom;
            dig.unpack(bestShared);
        }
        if (trackFlight && flyScore < Double.MAX_VALUE && walkScore < Double.MAX_VALUE) {
            // Flying or not, both possible: the closest of each, if both end as near the client, leave different
            // motions (a flight keeps 0.6 of it, a fall adds gravity), and either may be what the client did.
            double near = EPSILON + (fuzzy ? LOOSE + posSlack + motionSlack : 0.0D);
            if (Math.max(flyScore, walkScore) <= this.bestScore + near) {
                double d = divergence(flyBest, walkBest);
                if (Math.max(flyScore, walkScore) > LANDED) {
                    // Not kept as starts (only the closest of each was), and the correction that follows the client
                    // moves them apart: a flight keeps 0.6 of it, a fall 0.98.
                    tieOverflow |= d > 0.0D;
                    d = Math.max(d, correctedFlightGap(w, t));
                }
                this.spread = Math.max(this.spread, d);
            }
        }
        trackFlight = false;
        // Two such blocks may each be either: only the all-or-nothing pairs were tried.
        boolean mixedDigs = dig.touched > 1 || mixedShared;
        dig.air = bestAir;
        // The follow-up runs (the input rules, knockback, the chosen tick) use the chosen attribute and Jump Boost.
        effCombo = bestEffCombo;
        double bestScore = this.bestScore;
        double spread = this.spread;
        boolean found = this.found;
        if (!found) {
            known = false;
            pistons.lose(world);
            altStartCount = 0;
            return;
        }
        // The follow-up runs below search no variant (their scores are not the variants').
        curVariant = -1;
        start.onGround = bestStartGround;
        start.inWeb = bestStartWeb;
        start.body = bestStartBody;
        start.start = null;
        start.airSprinting = bestStartSprint;
        start.crouched = bestStartCrouched;
        start.motionX = bestMotionX;
        start.motionY = bestMotionY;
        start.motionZ = bestMotionZ;
        start.pastX = bestPastX;
        start.pastZ = bestPastZ;
        start.depthStrider = bestStrider;
        start.flying = best.flying;
        lastFlying = best.flying;
        lastKeys = bestKeys;
        lastItem = bestItem && bestKeys != 0 || lastItem && bestKeys == 0;
        trigBefore = preferTrig;
        if (t.exact && this.bestScore <= (fuzzy ? LANDED : EPSILON)) {
            // Only a tick that lands shows the sine table: within a slack, and in a cheat's move no input explains,
            // the closest input may be any table's.
            preferTrig = best.trig;
        }
        predictedX = best.x;
        predictedY = best.y;
        predictedZ = best.z;

        strict = settle >= SETTLED;
        double slack = posSlack + motionSlack;
        // After a teleport from a state not exactly known the on-ground and the cobweb are guessed.
        boolean unjudged = t.noJudge || resetUnsure;
        // From every state the last tick may have left (pinned): judged as strictly as from a settled one.
        tolerance = strict || pinned ? EPSILON : EPSILON + LOOSE + slack;
        if (t.velocity != 0 && fuzzy) {
            // From a start known to within the slack, every choice that ends within it may be the client's (two
            // knockbacks in a cobweb, which keeps a quarter of either).
            for (int v = 0; v <= 1 + t.velAlts; v++) {
                if (velScores[v] <= tolerance) {
                    tieMask |= 1 << v;
                }
            }
        }
        // The chosen variant's moves could not be modelled exactly (a moved block with its own shared bounds near the
        // player, more moving blocks than the capacity), or the moves could not be followed in this tick.
        boolean pistonUnknown = pistonsLost || pistonVariants > 0 && bestVariant >= 0 && pistons.uncertain(bestVariant);
        judged = !unjudged && !best.uncertain && !pistonUnknown && !landedUnseen(t)
                && (pinned || motionSlack < MAX_SLACK && (strict || !best.bumped));
        if (!judged && !strict && best.floorOnly && !unjudged && !best.uncertain && motionSlack < MAX_SLACK
                && openFloor(w)) {
            // Only the floor stopped the fall, on flat open ground: every start within the slack lands on the same
            // floor, which only clips (a step, a wall or an edge would turn a small difference into a large one).
            judged = true;
        }
        shifted = false;
        boolean maybeTaken = false;
        if (!strict && !pinned && !unjudged && motionSlack < MAX_SLACK
                && (bestScore > tolerance || t.exact && t.velocity == 1 && !usedVelocity && bestScore > LANDED)
                && (!alike(w, t) || dig.touched > 0)) {
            // The start or its motion is only known to within the slack, and from the other side of a block's edge
            // there the client's move may be a legit one (a wall, a ceiling or a step it met, or did not).
            maybeTaken = bestScore <= tolerance;
            int cap = readCap;
            boolean cappedBefore = capped;
            if (maybeTaken) {
                // Explained without the knockback on its way, but maybe also with it from there: not owed any more. The
                // tick is no miss either way, so the search has a small part of the reads only.
                t.velocity = 2;
                readCap = Math.min(cap, dig.reads + MAX_READS / 4);
            }
            shifted = shiftedStart(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
            if (shifted) {
                spread = 0.0D;
                bestScore = t.exact ? bestScore : gap(t, best);
            }
            if (maybeTaken) {
                t.velocity = 1;
                maybeTaken = shifted;
                readCap = cap;
                capped = cappedBefore;
            } else {
                // Out of runs (not every start was tried), or a block that is not known in the way of one: a miss is no
                // proof.
                shifted |= shiftRuns <= 0 || capped || shiftUnknown;
            }
            judged &= !shifted;
        }
        // 1.13+ in water the sprint follows other rules (a swim keeps it without the forward key, and against a wall), and
        // so it does in the tick that leaves it (the client goes by the eyes of the tick before).
        swimRules = Protocols.modernCollision(t.protocol)
                && (best.inWater || (bestStartBody & (PlayerPhysics.SWIMS | PlayerPhysics.EYES_WET)) != 0);
        if (!ghostUsed && !ghostSeen && pistonVariants == 0) {
            // After idle ticks that may have run, their unknown keys and this tick's can make up for each other. Beside a
            // moving piston only the chosen of its places would be tried again.
            judgeInput(w, t, bestScore, striderFrom, striderTo, otherGround, stateGround, mayJump, mayFly, mixedDigs,
                    freeBefore, starts, flyFirst, groundSetback);
        }
        if (t.exact) {
            spread = follow(w, t, spread, slack, motionSlackBefore, pinned, mayJump, mayFly, mayFly && mayWalk, mixedDigs,
                    anyStrider);
            if (maybeTaken) {
                // Followed as taken, which it may not be.
                motionSlack = MAX_SLACK;
            }
            double beside = t.ghosts > 0 ? Math.max(startSlack, omit) : startSlack;
            if (beside > 0.0D && bestStartGround && !strict && !pinned) {
                // From a start known to within the slack (or idle ticks) at the edge of ice: which of the two it slid on
                // is not known, nor how much of its move it keeps.
                double keeps = start.frictionBeside(w, beside);
                if (keeps > 0.0D) {
                    double mx = t.x - start.x;
                    double mz = t.z - start.z;
                    motionSlack = Math.max(motionSlack, keeps * (Math.sqrt(mx * mx + mz * mz) + beside));
                    settle = Math.min(settle, SETTLED - 1);
                }
            }
        } else {
            followLeftOut(w, t, bestScore, startSlack, pistonVariants != 0);
            // The client may have ended in a cobweb this near, which can be gone before its next tick, or out of it.
            this.webUnsure |= state.webNear(w, posSlack + LANDED);
        }
        if (!judged && !shifted && t.exact && !unjudged && !best.uncertain && !anyUncertain && !pistonUnknown
                && motionSlackBefore < MAX_SLACK) {
            // Not judged because a block clipped a tick whose start is only known to within the slack (a step or an
            // edge turns a small difference into a large one). Blocks only shorten a move along the ground, so no
            // start within the slack ends farther from it than the longest move any input wanted plus the slack: a
            // move past that went through the blocks (a Phase after a stop against a wall), or is plain speed.
            double hx = t.x - start.x;
            double hz = t.z - start.z;
            double beyond = Math.sqrt(hx * hx + hz * hz) - maxFreeH - startSlack - motionSlackBefore;
            if (beyond > EPSILON + LOOSE && !(cutAny && meetsUnknown(w, t, Double.MAX_VALUE, striderFrom, striderTo,
                    otherGround, stateGround, mayJump))) {
                judged = true;
                tolerance = EPSILON + LOOSE;
                offset = beyond;
            }
        }
        if (judged && !strict && !pinned && t.exact && offset > tolerance
                && start.ceilingEdge(w, Math.max(t.y, best.y) - start.y, startSlack + LANDED)) {
            // The start is only known to within the slack, and a ceiling ends inside it: the client's head may have
            // missed the ceiling the closest tick hit, or hit the one it missed (a jump of 0.42 against 0.2). Only a
            // hit on the way down or against a wall counts as bumped above.
            judged = false;
        }
        if (mixedDigs && offset > tolerance) {
            // One of two dug blocks broken and the other not: not tried, so a miss is no proof.
            judged = false;
        }
        if (judged && offset > tolerance && t.exact && anyUncertain
                && meetsUnknown(w, t, tolerance + LANDED, striderFrom, striderTo, otherGround, stateGround, mayJump)) {
            // An input that ends no nearer met a block that is not known, which may be what stopped the client there or
            // what it stepped up from.
            judged = false;
        }
        if (judged && offset > tolerance && !strict && !pinned && startSlack > 0.0D
                && Protocols.newerThan18(w.protocol()) && edgeWithinSlack(w, startSlack)) {
            // 1.9+: the start is only known within the slack (a position left out), and a block's side lies within it
            // of the start box's: from another start the move is clipped there or not (1.14+ also moves the longer
            // horizontal axis first), so a miss may be the start's.
            judged = false;
        }
        lastPistonUnknown = pistonUnknown;
        lastUncertain = best.uncertain;
        lastHeadSensitive = pistonVariants > 0 && pistons.headSensitive();
        if (pistonVariants > 0) {
            if (offset > tolerance && pistons.headSensitive()) {
                // A moving head's box depended on its shared bounds, which the client may hold otherwise.
                judged = false;
            }
            if (pistonUnknown) {
                settle = 0;
                motionSlack = MAX_SLACK;
            }
            // The variants that explain the client's position stay hypotheses for the next tick.
            pistons.end(Math.max(tolerance, bestScore) + LANDED, bestVariant);
        } else if (pistonsLost) {
            judged = false;
            settle = 0;
            motionSlack = MAX_SLACK;
        }
        if (uncertainScore <= tolerance && !best.uncertain && offset > LANDED
                && (unsureInput || faces != PlayerPhysics.FACE_FEET || !best.onGround || offset > tolerance)) {
            // The closest input missed (or only came near, from a start not exactly known), but another touched a
            // block not known (taken as air) that may have stopped it on the sent position (a wall the server just
            // resent after a click on it). No proof, and the followed motion may be the wrong input's, as may the
            // states of the inputs that ended with it.
            judged &= offset <= tolerance;
            settle = 0;
            motionSlack = MAX_SLACK;
            altStartCount = 0;
        }
        if (!judged && t.exact && offset > tolerance) {
            // A miss that proves nothing: the client did what was not tried, so its motion is not the followed one's.
            settle = 0;
            motionSlack = MAX_SLACK;
            altStartCount = 0;
        }
        // InputRule.WALL: EntityPlayerSP.onLivingUpdate stops the sprint before the move when the last move hit a wall
        // (isCollidedHorizontally), after any start, so a tick reported sprinting had no wall clip the tick before.
        // "Hit a wall" only when the last tick was strict, landed exactly, and no input that missed every wall ends
        // there (pressing into a wall and walking along it can end in the same place). 1.9+: not after idle ticks the
        // client may have run without a packet (the last of them sets the collision the stop reads).
        keysCertain = judged && strict && t.exact && offset <= tolerance && !best.bumped && spread == 0.0D
                && !best.inWater && !best.inLava && !best.onLadder && !mixedDigs;
        if (wallBefore && broken == null && t.ghosts == 0 && judged && strict && t.exact && t.sprinting
                && offset <= tolerance) {
            broken = InputRule.WALL;
            brokenBy = clipBefore;
        }
        if (judged && strict && t.exact && offset <= tolerance && spread == 0.0D && !best.uncertain && !mixedDigs
                && !swimRules && state.collidedHorizontally && state.clipH > WALL_CLIP && minFreeScore > tolerance
                && !(Protocols.minorWallKeepsSprint(t.protocol) && minorWallPossible(w, t))) {
            wallCertain = true;
            wallCertainClip = state.clipH;
        }
        if (judged) {
            judgedTicks++;
            if (strict) {
                strictTicks++;
            }
            if (strict && t.exact && offset > tolerance
                    && (t.velocity != 0 || sinceVelocity <= KNOCKBACK_TICKS)) {
                // Only what became of the knockback: the tick is a miss already, also if the cap ends the search.
                boolean before = capped;
                trial.recall();
                knockback(w, t, mayJump);
                trial.forget();
                capped = before;
            }
        }
        if (usedVelocity) {
            // The ticks after are traced back to it only if it was taken in full: after a miss the followed motion
            // is the correction's, not the client's (a speed cheat's position moved without its motion).
            boolean adds = usedCand == 0 ? t.velocityAdds : t.altAdds[usedCand - 1];
            sinceVelocity = adds || offset > tolerance ? Integer.MAX_VALUE : 0;
        } else if (t.exact && offset > tolerance && !knockbackFound) {
            sinceVelocity = Integer.MAX_VALUE;
        }
        state.corrX = 0.0D;
        state.corrY = 0.0D;
        state.corrZ = 0.0D;
        if (t.nextStop && judged && strict && t.exact && offset <= tolerance && !best.uncertain && !mixedDigs) {
            // InputRule.STOP: isCollidedHorizontally for the next tick's stop test comes from this move. A clipped
            // input ends flush against a block inside the box swept from the start to where it ends (y, then x, then
            // z, each monotone; a step is only tried after a clip), so with no block there no input that ends here hit
            // one.
            wallFree = start.sweepFree(w, t.x, t.y, t.z, WALL_MARGIN + startSlack + tolerance);
        }
        if (ghostUsed) {
            ghostTicks++;
        }
        if (ghostTried && !ghostUsed && !ghostSeen) {
            idleBound = 0;
        }
        if (ghostUsed || ghostSeen) {
            addFallSlack(omit);
            // Idle ticks may have run before it (one run of several that end alike, or none): the motion is not
            // certain, and states tied from this start are not all it may have left.
            altStartCount = 0;
            settle = 0;
            motionSlack = Math.max(motionSlack, Math.min(MAX_SLACK, 2.0D * omit));
        }
        if (t.ghosts > 0 && (best.onLadder || best.endsOnLadder(w))) {
            // On a ladder or vine after ticks that may have been skipped: the lift after the move (0.2) depends on a
            // wall or the jump key in each of them, so runs that end alike may leave a climb or a slide.
            settle = 0;
            motionSlack = Math.max(motionSlack, CLIMB_SLACK);
        }
        for (int i = altStartCount; i >= 0; i--) {
            endPose(w, i == 0 ? state : altStarts[i - 1]);
        }
        if (altLearning && settle == 0) {
            altLearning = false;
            altStartCount = 0;
        }
        if (t.maybeAnswer && t.exact) {
            maybeAnswered(t);
        }
        ownTick = !t.reset && !t.maybeAnswer && !best.uncertain;
        lastReportedGround = t.onGround;
        lastSprinting = t.sprinting;
        lastSneaking = t.sneaking;
    }

    /**
     * A tick that landed, but by an input the client's own code does not allow in it ({@link InputRule}): the closest
     * input that keeps every rule it was held to is looked for, over every start, velocity and attack {@link #search}
     * tries. If none ends within the tolerance, the tick broke the rule.
     */
    private void judgeInput(BlockStates w, Tick t, double bestScore, int striderFrom, int striderTo,
                            boolean otherGround, boolean stateGround, boolean mayJump, boolean mayFly,
                            boolean mixedDigs, boolean freeBefore, int starts, boolean flyFirst,
                            boolean groundSetback) {
        if (!judged || !strict || !t.exact || !(bestScore <= tolerance)) {
            return;
        }
        boolean forward = FORWARD[bestKeys] == 1;
        InputRule first = null;
        if (t.itemSure && !mayFly) {
            // EntityPlayerSP.onLivingUpdate multiplies both inputs by 0.2 while the item is in use.
            rules |= InputRule.ITEM.bit();
            first = bestItem ? null : InputRule.ITEM;
        }
        if (t.windowSure && !mayFly) {
            // With a screen open the client reads no movement key and no jump.
            rules |= InputRule.WINDOW.bit();
            first = first == null && (bestKeys != 0 || bestJump) ? InputRule.WINDOW : first;
        }
        if (t.sprinting && !swimRules && !t.speedEither) {
            // EntityPlayerSP.onLivingUpdate stops the sprint before the move when moveForward < 0.8: with the forward
            // key up, or sneaking (MovementInputFromOptions scales the input by 0.3; a tick reported sprinting and
            // sneaking moved at walk speed).
            if (!t.sneaking) {
                rules |= InputRule.FORWARD.bit();
                first = first == null && !forward ? InputRule.FORWARD : first;
            } else if (t.sneakStops && !mayFly && !mixedDigs) {
                // Two dug blocks of which one may be broken were only tried all-or-nothing: no proof then (as STOP).
                rules |= InputRule.SNEAK.bit();
                first = first == null ? InputRule.SNEAK : first;
            }
        }
        if (t.hitSure && t.attacks > 0) {
            // EntityPlayer.attackTargetEntityWithCurrentItem: motionX and motionZ x0.6, then setSprinting(false).
            rules |= InputRule.HIT.bit();
            first = first == null && bestSlowdowns == 0 ? InputRule.HIT : first;
        }
        // 1.9+ ticks always try both item states; the caller asks only where the client surely uses none.
        if (t.stopJudged && freeBefore && (t.itemUse == 0 || Protocols.newerThan18(t.protocol) && !bestItem)
                && !t.sneaking && !mayFly && !swimRules
                && !(t.protocol == Protocols.V1_21_4 && PlayerPhysics.slowPose(bestStartBody)) && !best.uncertain
                && !best.inWater && !best.inLava && !best.onLadder && !mixedDigs) {
            // The sprint stops only when moveForward < 0.8, the last move hit a wall, or the food is 6 or less. With
            // the tick before wall-free and the rest excluded by the caller, the forward key must have been up. A swim
            // has its own stops, and 1.21.4 stops one whose pose crouches or crawls (LocalPlayer.isMovingSlowly).
            rules |= InputRule.STOP.bit();
            first = first == null && forward ? InputRule.STOP : first;
        }
        if (first == null) {
            return;
        }
        double closest = allowedOnly(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
        if (starts > 0 && closest > tolerance) {
            chosenStart.copyFrom(start);
            for (int si = 0; si <= starts && closest > tolerance; si++) {
                if (si == bestStartIdx) {
                    continue;
                }
                prepareStart(si == 0 ? state : altStarts[si - 1], t, flyFirst);
                boolean liquid = start.inWater || start.inLava || nearLiquid(w, start);
                jumpHeld = heldClimbs(w);
                closest = Math.min(closest, allowedOnly(w, t, striderFrom, striderTo, groundSetback, start.onGround,
                        start.onGround || liquid || groundSetback || mayFly || climbJump(w, start, t)));
            }
            start.copyFrom(chosenStart);
            jumpHeld = heldClimbs(w);
        }
        if (closest > tolerance) {
            broken = first;
            brokenBy = Math.min(closest, 1.0D);
        }
    }

    /**
     * After a tick with a position: {@link #state} becomes the chosen tick, corrected to end where the client did, with
     * what is known of its motion ({@link #settle}, {@link #motionSlack}, {@link #altStarts}). Returns {@code spread},
     * how far the motions of the inputs that end alike lie apart. {@code flightOpen}: flying and not were both possible.
     */
    private double follow(BlockStates w, Tick t, double spread, double slack, double motionSlackBefore, boolean pinned,
                          boolean mayJump, boolean mayFly, boolean flightOpen, boolean mixedDigs,
                          boolean anyStrider) {
        double dx = t.x - best.x;
        double dy = t.y - best.y;
        double dz = t.z - best.z;
        offset = Math.sqrt(dx * dx + dy * dy + dz * dz);
        groundMismatch = best.onGround != t.onGround;
        groundJump = bestJump && bestStartGround && !best.uncertain && !best.inWater && !best.inLava
                && offset <= JUMP_LANDED;
        if (bestJump && bestStartGround) {
            jumpArc = 0;
        } else if (t.onGround) {
            jumpArc = -1;
        } else if (jumpArc >= 0) {
            jumpArc++;
        }
        // Follow the client: the same tick with the difference added to the motion before the move.
        boolean exactStart = posSlack == 0.0D;
        boolean missed = false;
        boolean plainLanded = false;
        // Flying in a cobweb the move is the motion x 0.25 / x 0.05 (Entity.moveEntity), and the vertical motion
        // outlives the web (moveEntityWithHeading keeps 0.6 of it): the correction is aimed through the web.
        boolean webFlight = best.flying && start.inWeb;
        double fh = webFlight ? 1.0D / 0.25D : 1.0D;
        double fv = webFlight ? 1.0D / 0.05000000074505806D : 1.0D;
        // An axis that landed to within LANDED needs no correction: the rest is rounding (the client derives its
        // position from its bounding box, an ulp from ours), and an ulp of motion into a wall the box touches
        // would hit it (isCollidedHorizontally: a ladder climb, a sprint stop) where the client's did not.
        trial.copyFrom(start);
        trial.corrX = Math.abs(dx) <= LANDED ? 0.0D : dx * fh;
        trial.corrY = Math.abs(dy) <= LANDED ? 0.0D : dy * fv;
        trial.corrZ = Math.abs(dz) <= LANDED ? 0.0D : dz * fh;
        // In a web flight the motion behind the move counts, which is the longer one.
        boolean followed = within((t.x - start.x) * fh, (t.y - start.y) * fv, (t.z - start.z) * fh, MAX_FOLLOW);
        if (followed) {
            runChosen(w, t, trial);
        } else {
            trial.copyFrom(best);
        }
        double ex = t.x - trial.x;
        double ey = t.y - trial.y;
        double ez = t.z - trial.z;
        double clipX = best.x - start.x - best.wantedX;
        double clipY = best.y - start.y - best.wantedY;
        double clipZ = best.z - start.z - best.wantedZ;
        if (followed && Math.sqrt(ex * ex + ey * ey + ez * ez) > LANDED
                && (clipX != 0.0D || clipY != 0.0D || clipZ != 0.0D)) {
            // A block clipped the closest tick, but the client did not end against it: the difference to the client
            // is the clipped end's, not the motion's. Aimed at the client's move from the unclipped one instead (a
            // ladder touched or not decides a climb; a flight keeps a wrong vertical motion for good). An axis that
            // landed keeps its block: without the floor under it the tick would end in the air.
            trial.copyFrom(start);
            trial.corrX = Math.abs(dx) <= LANDED ? 0.0D : (dx + clipX) * fh;
            trial.corrY = Math.abs(dy) <= LANDED ? 0.0D : (dy + clipY) * fv;
            trial.corrZ = Math.abs(dz) <= LANDED ? 0.0D : (dz + clipZ) * fh;
            runChosen(w, t, trial);
            ex = t.x - trial.x;
            ey = t.y - trial.y;
            ez = t.z - trial.z;
        }
        // A sneaking tick the prediction missed may have been held at an edge the corrected tick no longer reaches (the
        // correction aims at the held position), 1.16.2+ also in the air: the motion behind it is not known either.
        boolean maybeEdged = trial.edged || t.sneaking && offset > LANDED && (start.onGround || edgeMayHold(w, t));
        if (Math.sqrt(ex * ex + ey * ey + ez * ez) <= LANDED
                && (trial.ceilingHeld || trial.flying && (trial.touchesCeiling(w) || start.touchesCeiling(w)))) {
            // Flying against a ceiling (at the start: the vertical move comes first; or at the end): the vertical
            // motion goes on behind a position that does not show it.
            state.copyFrom(trial);
            settle = 0;
            motionSlack = Math.max(motionSlack * SLACK_DECAY, Math.max(EDGE_SLACK, 6.0D * t.flySpeed));
        } else if (Math.sqrt(ex * ex + ey * ey + ez * ez) <= LANDED && maybeEdged) {
            // Held at an edge by sneaking: the motion keeps growing behind a position that does not move.
            state.copyFrom(trial);
            settle = 0;
            motionSlack = Math.max(motionSlack * SLACK_DECAY, start.inWater && Protocols.swims(t.protocol)
                    ? SWIM_EDGE_SLACK * Math.max(1.0D, t.sprintSpeed / 0.13D) : EDGE_SLACK);
            if (offset > LANDED) {
                // The closest tick stayed clear of the edge: its motion may go on behind it, a knockback's too. An edge
                // only holds back: nothing is hidden where the client went farther than that tick.
                double hiddenX = heldBack(t.x - start.x, best.x - start.x) ? best.motionX - trial.motionX : 0.0D;
                double hiddenZ = heldBack(t.z - start.z, best.z - start.z) ? best.motionZ - trial.motionZ : 0.0D;
                motionSlack = Math.min(MAX_SLACK,
                        Math.max(motionSlack, Math.sqrt(hiddenX * hiddenX + hiddenZ * hiddenZ) + EDGE_SLACK));
            }
            if (!exactStart && mayJump && offset > LANDED && jumpHidden(t, trial, mayFly)) {
                // From a start the client left out: a jump the slack hid leaves up to 0.42 more (as below).
                motionSlack = MAX_SLACK;
            }
            if (offset > LANDED && !strict && !pinned) {
                wallUnsure(w);
            }
        } else if (Math.sqrt(ex * ex + ey * ey + ez * ez) <= LANDED) {
            plainLanded = true;
            if (settle < SETTLED && !pinned && trial.onGround != t.onGround && !best.flying) {
                // Still learning, and the followed tick ends with the other on-ground than the client's: its
                // vertical motion may be the wrong one of two that end alike (on slime the client is on the
                // ground every other tick, after a bounce of 0.0784 or after none).
                groundPhase(w, t);
                if (t.onGround && !trial.onGround) {
                    if (t.y < start.y) {
                        landing(w, t);
                    } else if (t.y > start.y) {
                        stepUp(w, t);
                    }
                }
            }
            if (settle < SETTLED && !pinned && trial.corrY > 0.0D && t.y > start.y && !best.flying) {
                underCeiling(w, t);
            }
            // Slime turns a fall around with its whole speed, of which the sent position hides what the floor took
            // (and slows the walk by the speed): not known unless the tick before was followed as well.
            boolean bounce = trial.bounced && settle <= 1 && !pinned;
            state.copyFrom(trial);
            boolean shown = settle < SETTLED && offset <= tolerance && !mayFly && !mixedDigs && dig.touched == 0
                    && movedFreely(w, t);
            // From one of the states the last tick may have left, exactly: as known as before that tick.
            settle = bounce ? 0 : exactStart && (pinned || shown) ? SETTLED : exactStart ? settle + 1 : 1;
            if (settle >= SETTLED) {
                motionSlack = 0.0D;
            } else if (shown) {
                // Where it started is known to within the slack, so the move is, and the friction takes some of that.
                motionSlack = posSlack;
            } else {
                // The start's on-ground (friction, a jump) may still be wrong: the post-move motion is the move
                // times 0.546 or 0.91, and a ground flip changes the vertical motion by up to 0.08.
                double mx = t.x - start.x;
                double mz = t.z - start.z;
                // A jump the slack hid (a jump onto a slab ends where the step does) leaves up to 0.42 more.
                // A client that stands where it last sent (a reminder) hid none: a jump that ends there hit a ceiling at
                // once, which cleared it (not in flight). The jump key of a flight only adds to the motion followed.
                boolean leaps = !mayFly || lastReportedGround || start.onGround || start.inWater || start.inLava
                        || climbJump(w, start, t);
                double vertical = mayJump && jumpHidden(t, trial, mayFly) && (posSlack > 0.0D && (mayFly || Math.abs(t.x - sentX) > LANDED
                        || Math.abs(t.y - sentY) > LANDED || Math.abs(t.z - sentZ) > LANDED)
                        || !strict && leaps && Math.abs(dy) > LANDED && offset <= tolerance) ? MAX_SLACK : 0.08D;
                if (offset > LANDED && Protocols.newerThan18(w.protocol())
                        && (trial.onLadder || trial.endsOnLadder(w))) {
                    // 1.9+ on a ladder or vine (idle ticks before made the start loose): the lift after the move
                    // replaced the corrected vertical motion, so it is still not known.
                    vertical = Math.max(vertical, CLIMB_SLACK);
                }
                if (offset > LANDED && Protocols.modernCollision(t.protocol) && (start.inWater || start.inLava)) {
                    // The same in a liquid, where the closest input against a wall climbs out (0.3 up after the
                    // move) and the client's own may have stayed clear, or the other way round.
                    vertical = Math.max(vertical, 0.30000001192092896D + 0.08D);
                }
                motionSlack = Math.max(posSlack, GROUND_FRICTION_GAP * Math.sqrt(mx * mx + mz * mz) + vertical);
                if (bounce) {
                    motionSlack = Math.min(MAX_SLACK, motionSlack + motionSlackBefore);
                }
            }
            if ((offset > LANDED || shifted || startOthers != 0) && !strict && !pinned) {
                wallUnsure(w);
                ceilingUnsure(w, t);
            }
            if (trial.liftEither) {
                otherStart |= OTHER_LIFT;
                liftedY = trial.otherMotionY;
            }
        } else {
            state.copyFrom(best);
            settle = 0;
            // Judged and not followed: the motion is the predicted one, known well enough to judge the next tick
            // loosely, so a client that moves on like that fails every tick.
            motionSlack = Math.max(motionSlack * SLACK_DECAY,
                    !followed && judged ? MAX_SLACK * SLACK_DECAY : offset + posSlack);
            if (followed && !strict && !pinned && offset <= tolerance) {
                // A block stopped the closest tick, but the client got past it, from beside it in the slack: with the
                // motion the block took.
                double lostX = clipX != 0.0D && Math.abs(ex) > LANDED ? best.wantedX : 0.0D;
                double lostY = clipY != 0.0D && Math.abs(ey) > LANDED ? best.wantedY : 0.0D;
                double lostZ = clipZ != 0.0D && Math.abs(ez) > LANDED ? best.wantedZ : 0.0D;
                motionSlack = Math.min(MAX_SLACK, motionSlack
                        + Math.sqrt(lostX * lostX + lostY * lostY + lostZ * lostZ));
            }
            if (followed && !exactStart && mayJump && jumpHidden(t, best, mayFly)) {
                // From a start the client left out, against a step: a jump and a step end alike, and the one
                // followed may be the wrong one (as when the correction lands, see above).
                motionSlack = MAX_SLACK;
            }
            if (!strict && !pinned && (best.movedInLiquid() || best.onLadder || best.endsOnLadder(w))
                    && best.touchedWall(w, start)) {
                // The closest input was lifted at a wall, or was not: the client may have done the other.
                otherStart = OTHER_LIFT;
                liftedY = best.otherMotionY;
            } else if (!strict && !pinned) {
                ceilingUnsure(w, t);
            }
            missed = true;
        }
        if (plainLanded && !best.uncertain && best.onGround != t.onGround && uncertainScore <= LANDED + slack) {
            groundUnsure = true;
        }
        int sides = faces & (PlayerPhysics.FACE_X | PlayerPhysics.FACE_Z);
        if (plainLanded && !best.uncertain && sides != 0) {
            if (uncertainScore <= LANDED + slack) {
                // Another input may have been stopped here by a block not known: without its motion that way, and
                // lifted by it in a liquid or on a ladder.
                otherStart = sides;
                if (start.inWater || start.inLava || best.movedInLiquid() || best.onLadder || best.endsOnLadder(w)) {
                    otherStart |= OTHER_LIFT;
                    liftedY = best.otherMotionY;
                }
            }
            int graze = best.grazes(w, start.x, start.z) & sides;
            for (int g = 1; g <= graze; g++) {
                if ((g & ~graze) != 0) {
                    continue;
                }
                phase.corrX = 0.0D;
                phase.corrY = 0.0D;
                phase.corrZ = 0.0D;
                start.grazed = g;
                runChosen(w, t, phase);
                start.grazed = 0;
                double d = divergence(best, phase);
                if (d > 0.0D && distance(t, phase) <= LANDED) {
                    spread = Math.max(spread, d);
                    keepTie(phase);
                }
            }
        }
        if (spread > 0.0D) {
            if (plainLanded && (strict || pinned) && exactStart && tieEndCount > 0 && !tieOverflow
                    && !best.uncertain && !mixedDigs) {
                // Inputs that end alike and leave different states (a jump and a step onto a slab, keys against
                // a wall in water): all of them were tried and kept, so the next tick starts from each of them
                // and is judged at once (before 2026-12-20 it learned the motion again over three ticks).
                for (int i = 0; i < tieEndCount; i++) {
                    setStart(i, tieEnds[i], t);
                }
                altStartCount = tieEndCount;
            }
            settle = 0;
            motionSlack = Math.max(motionSlack, Math.min(spread, MAX_SLACK));
        }
        if (anyStrider && best.inWater && !best.flying) {
            // Boots not known in water: each Depth Strider level has its own friction. From an exact start the levels
            // that land are the ones the client may have (kept above if they differ). A correction ends in the same
            // place with every level: each leaves its own motion, all of them starts of the next tick.
            boolean landed = plainLanded && exactStart && offset <= LANDED;
            poseLost = landed ? spread > 0.0D && (poseLost || tieOverflow && spread >= MAX_SLACK) : poseLost;
            if (landed ? spread > 0.0D && (tieOverflow || !strict && !pinned)
                    : poseLost || !plainLanded || !exactStart || spread > 0.0D || settle == 0 || otherStart != 0
                    || !striderStarts(w, t)) {
                altStartCount = 0;
                settle = 0;
                motionSlack = Math.max(motionSlack, STRIDER_SLACK);
            } else if (!landed && altStartCount > 0) {
                altLearning = settle < SETTLED;
                if (!altLearning) {
                    settle = 0;
                    motionSlack = STRIDER_SLACK;
                }
            }
        } else {
            poseLost = false;
        }
        if (best.uncertain || otherUncertain || tieUncertain && Protocols.cornerKeepsX(t.protocol)) {
            // Something the model does not reproduce touched the tick (a moving piston, a block not known): it may
            // have moved the player without its motion, which the correction would then learn as motion.
            settle = 0;
            motionSlack = MAX_SLACK;
        }
        state.x = t.x;
        state.y = t.y;
        state.z = t.z;
        if (missed) {
            // The client's own move ended at the sent position, which decides its cobweb for the next tick.
            int web = state.webAt(w);
            if (web >= 0) {
                state.inWeb = web == 1;
            }
        }
        if (dig.touched > 0 && altStartCount == 0) {
            dig.air = !bestAir;
            int other = state.webAt(w);
            dig.air = bestAir;
            this.webUnsure = other >= 0 && (other == 1) != state.inWeb;
        }
        if (dig.touched > 0 && t.protocol >= Protocols.V1_20 && state.onGround) {
            state.splitSupport(w, dig);
            for (int i = 0; i < altStartCount; i++) {
                altStart(i).splitSupport(w, dig);
            }
        }
        if (flightOpen) {
            // A cobweb does not catch a flying player (EntityPlayer.setInWeb), and whether it flew is not known.
            state.flying = false;
            this.webUnsure |= state.webAt(w) != 0;
            state.flying = best.flying;
        }
        posSlack = 0.0D;
        sentX = t.x;
        sentY = t.y;
        sentZ = t.z;
        return spread;
    }

    /**
     * The followed tick again with each other Depth Strider level the client may have, corrected to the same place: a
     * start of the next tick where it leaves another motion. False if one ends elsewhere, or there are too many.
     */
    private boolean striderStarts(BlockStates w, Tick t) {
        int level = start.depthStrider;
        altStartCount = 0;
        boolean all = true;
        for (int ds = 0; ds <= 3 && all; ds++) {
            if (ds == level || otherStrider(t, ds)) {
                continue;
            }
            start.depthStrider = ds;
            phase.corrX = 0.0D;
            phase.corrY = 0.0D;
            phase.corrZ = 0.0D;
            runChosen(w, t, phase);
            double dx = t.x - phase.x;
            double dy = t.y - phase.y;
            double dz = t.z - phase.z;
            phase.corrX = Math.abs(dx) <= LANDED ? 0.0D : dx;
            phase.corrY = Math.abs(dy) <= LANDED ? 0.0D : dy;
            phase.corrZ = Math.abs(dz) <= LANDED ? 0.0D : dz;
            runChosen(w, t, phase);
            all = distance(t, phase) <= LANDED;
            if (all && divergence(state, phase) > 0.0D) {
                all = altStartCount < mostStarts;
                if (all) {
                    setStart(altStartCount++, phase, t);
                }
            }
        }
        start.depthStrider = level;
        return all;
    }

    /** {@code altStarts[i]}, made at its first use. */
    private PlayerPhysics altStart(int i) {
        if (altStarts[i] == null) {
            altStarts[i] = new PlayerPhysics();
        }
        return altStarts[i];
    }

    /** {@code p} at the sent position as {@code altStarts[i]}. */
    private void setStart(int i, PlayerPhysics p, Tick t) {
        PlayerPhysics a = altStart(i);
        a.copyFrom(p);
        a.x = t.x;
        a.y = t.y;
        a.z = t.z;
        a.corrX = 0.0D;
        a.corrY = 0.0D;
        a.corrZ = 0.0D;
    }

    /**
     * Whether the tick that ended as {@code end} may have been a jump that ended as another input: never on the ground,
     * which only a move down ends on ({@code Entity.moveEntity}).
     */
    private static boolean jumpHidden(Tick t, PlayerPhysics end, boolean mayFly) {
        return mayFly || !t.onGround || !end.onGround || end.bounced;
    }

    /**
     * Followed by a correction to a place against a wall, or against one it passed on the way: the client may have run into
     * it there (its motion that way is then 0), which the closest input, from a wrong motion, did not reach. In a liquid or on a ladder the wall also lifts
     * it after the move, or did not. Two starts can also both land on the position, one lifted and one not.
     */
    private void wallUnsure(BlockStates w) {
        otherStart = trial.wallsAhead(w, start);
        if ((start.inWater || start.inLava || trial.movedInLiquid() || trial.onLadder || trial.endsOnLadder(w))
                && trial.touchedWall(w, start)) {
            otherStart |= OTHER_LIFT;
            liftedY = trial.otherMotionY;
        }
    }

    /**
     * The same for a ceiling whose edge lies within the slack of the start: the client's head met it, which ended the
     * rise, or passed beside it, and a knockback of 0.36 ends within 0.01 of a 1.65 high sneaker's ceiling either way.
     */
    private void ceilingUnsure(BlockStates w, Tick t) {
        double beside = t.ghosts > 0 ? Math.max(posSlack, omit) : posSlack;
        double rise = best.wantedY;
        if (rise <= 0.0D || beside == 0.0D || best.flying || start.flying || start.inWeb || best.inWeb || start.inWater
                || start.inLava || best.inWater || best.inLava || best.onLadder || best.endsOnLadder(w)
                || !start.ceilingEdge(w, rise, beside + LANDED)) {
            return;
        }
        otherStart |= OTHER_LIFT;
        liftedY = state.motionY > 0.0D ? -0.08D * DRAG : (rise - 0.08D) * DRAG;
    }

    /** In the air: the client may have fallen up to {@code by} more or less than {@link #state} did. */
    private void addFallSlack(double by) {
        if (!state.onGround) {
            state.fallSlack += by;
        }
    }

    /** After a tick whose position the client left out: {@link #state} becomes the chosen tick, within {@link #posSlack}. */
    private void followLeftOut(BlockStates w, Tick t, double bestScore, double startSlack, boolean pistonsNear) {
        // Judged as how far beyond the 0.03 sphere around the last sent position the closest tick ends.
        offset = Math.max(0.0D, bestScore - (best.onGround == t.onGround ? 0.0D : groundTie));
        groundMismatch = best.onGround != t.onGround;
        state.copyFrom(best);
        settle = 0;
        double unsure = 0.0D;
        if (answerGap > 0.0D) {
            // The position this one is near is the one it was left out after; near the last sent one, a client whose
            // tick passed the teleport's place may still have been there.
            if (within(best.x - sentX, best.y - sentY, best.z - sentZ, omit)) {
                unsure = passingCount > 0 ? answerGap : 0.0D;
            } else if (toAnswer(best.x, best.y, best.z) <= omit * omit) {
                sentX = answerX;
                sentY = answerY;
                sentZ = answerZ;
            }
        }
        double slack = motionSlack * SLACK_DECAY;
        if (!pistonsNear && startedAtSent(startSlack) && shownMotion(w, t, startSlack)) {
            // Whatever the motion was before: after the tick it is its move times the friction (0 on an axis a block
            // stopped). The client moved from within the slack of the last sent position to within the threshold of
            // it, so that is the start, with no motion but what the move can hide. 1.9+: ticks before it may have
            // been left out too, and others push the player after the move.
            state.x = sentX;
            state.y = sentY;
            state.z = sentZ;
            state.motionX = 0.0D;
            state.motionY = -0.08D * DRAG;
            state.motionZ = 0.0D;
            posSlack = omit + unsure;
            boolean pushed = Protocols.newerThan18(t.protocol);
            double longest = omit + unsure + (t.ghosts > 0 ? Math.max(startSlack, omit) : startSlack);
            // A sneak that holds the player at an edge keeps the motion behind it. The floor is looked at now: a block
            // placed before the next position hides the edge (bridging), and a block that may be dug is one or none.
            boolean atEdge = (t.sneaking || start.sneaking) && (!plainFloorUnder(w) || dig.touched > 0);
            double edge = best.onGround && atEdge ? EDGE_SLACK : 0.0D;
            if (edge > 0.0D && best.edged) {
                // A knockback behind it is far more than the keys' motion.
                state.motionX = best.motionX;
                state.motionZ = best.motionZ;
            }
            motionSlack = DRAG * longest + edge;
            if (t.velocity != 0 && bestStartGround && atEdge) {
                // A knockback or explosion it may have taken in this very tick is held there whole.
                motionSlack = MAX_SLACK;
            }
            if (pushed) {
                motionSlack = Math.max(motionSlack, 2.0D * omit + 0.08D);
            }
            // The friction is that of the ground before the tick, the bound is used where it is still the same floor.
            leftOutMove = bestStartGround && best.onGround && !pushed && edge == 0.0D ? longest : -1.0D;
            addFallSlack(posSlack);
            return;
        }
        double mx = best.x - start.x;
        double my = best.y - start.y;
        double mz = best.z - start.z;
        if (offset > 0.0D) {
            // No legit tick ends where the client must be: continue from the last sent position.
            state.x = sentX;
            state.y = sentY;
            state.z = sentZ;
        }
        double dx = state.x - sentX;
        double dy = state.y - sentY;
        double dz = state.z - sentZ;
        posSlack = omit + unsure + Math.sqrt(dx * dx + dy * dy + dz * dz);
        addFallSlack(posSlack);
        motionSlack = Math.max(slack, 2.0D * omit + unsure + 0.08D + Math.sqrt(mx * mx + my * my + mz * mz));
        if (start.inWater || start.inLava || liquidWithin(w, start, startSlack)) {
            // In a liquid an input against a wall climbs out (0.3 up after the move), one that stays clear does
            // not: within the 0.03 the client may have done either. Only from a start that may have been in one
            // (EntityLivingBase.moveEntityWithHeading tests isInWater before the move), not merely beside one.
            otherStart = OTHER_LIFT;
            liftedY = start.inWater || start.inLava ? best.otherMotionY : PlayerPhysics.LIFT;
        } else if ((best.onLadder || best.endsOnLadder(w))
                && !start.sweepFree(w, best.x, best.y, best.z, startSlack + 2.0D * omit)) {
            // On a ladder too: a wall within reach of the inputs that stay within the 0.03 climbs, or not.
            otherStart = OTHER_LIFT;
            liftedY = best.otherMotionY;
        }
        if (best.flying && start.inWeb) {
            // Flying in a cobweb a position shows 0.05 of the vertical motion, which outlives the web: up to the
            // whole fly lift (flySpeed x 3 / 0.4) is hidden in the 0.03 a position may be left out for.
            motionSlack = Math.max(motionSlack, 7.5D * t.flySpeed + 2.0D * omit);
        }
    }

    /**
     * True unless a teleport moved the client since the last position it sent: 1.8.9 measures the 0.03 from that
     * position, so a tick that walked back from the teleport to it is left out too, however far it went.
     */
    private boolean startedAtSent(double startSlack) {
        return within(start.x - sentX, start.y - sentY, start.z - sentZ, startSlack + LANDED);
    }

    /**
     * True if a tick's move shows the motion behind it: no liquid, ladder, cobweb, slime or flight on either end, and
     * no block not known. Nor a sneak that may have held it at an edge in the air (1.16.2+): a knockback goes on behind
     * it.
     */
    private boolean shownMotion(BlockStates w, Tick t, double startSlack) {
        return !best.uncertain && !best.bounced && !best.flying && !start.flying && !start.inWeb && !best.inWeb
                && !start.inWater && !start.inLava && !best.inWater && !best.inLava && !best.onLadder
                && !best.endsOnLadder(w) && !liquidWithin(w, start, startSlack) && !liftsNear(w, startSlack + omit)
                && (best.onGround || !edgeMayHold(w, t));
    }

    /**
     * True if the move of a tick with a position shows the motion behind it, whatever it was before: the move times the
     * friction of its start, which is known ({@link #groundShown}). {@link #trial} ends there, and nothing but the floor
     * stopped it or may have stopped the client on its way from within {@link #posSlack} of its start.
     */
    private boolean movedFreely(BlockStates w, Tick t) {
        if (!groundShown || t.ghosts != 0 || start.onGround != lastReportedGround || trial.onGround != t.onGround
                || trial.uncertain || trial.bounced || trial.bumped && !trial.floorOnly || trial.flying || start.flying
                || start.inWeb || trial.inWeb || start.inWater || start.inLava || trial.inWater || trial.inLava
                || trial.onLadder || trial.endsOnLadder(w) || liquidWithin(w, start, posSlack)
                || liftsNear(w, posSlack) || trial.wallsAhead(w, start) != 0
                || start.sneaking && (edgeMayHold(w, t) || posSlack > 0.0D && !openFloor(w))) {
            return false;
        }
        return (trial.wantedY <= 0.0D || !trial.touchesCeiling(w))
                && start.sweepFree(w, trial.x, trial.y, trial.z, posSlack);
    }

    private static final int SLIME = 165;

    /**
     * A ladder or vine at the feet, or slime under them, within {@code margin} of the last sent position: a client that
     * reached it climbs or bounces, and the closest tick, which did not, does not show that motion.
     */
    private boolean liftsNear(BlockStates w, double margin) {
        int x1 = PlayerPhysics.floor(sentX + margin);
        int y1 = PlayerPhysics.floor(sentY + margin);
        int z1 = PlayerPhysics.floor(sentZ + margin);
        for (int x = PlayerPhysics.floor(sentX - margin); x <= x1; x++) {
            for (int z = PlayerPhysics.floor(sentZ - margin); z <= z1; z++) {
                for (int y = PlayerPhysics.floor(sentY - 0.2D - margin); y <= y1; y++) {
                    int s = w.state(x, y, z);
                    // Also a block the client may not have, or have as another one.
                    if (s >>> 12 != 0 || PlayerPhysics.ladder(s >>> 4) || s >>> 4 == SLIME) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** A new start: the position is the client's, the motion is learned from the next tick. */
    private void begin(BlockStates w, Tick t) {
        state.x = t.x;
        state.y = t.y;
        state.z = t.z;
        state.motionX = 0.0D;
        state.motionY = 0.0D;
        state.motionZ = 0.0D;
        state.onGround = t.onGround;
        state.inWeb = false;
        state.inWater = false;
        state.inLava = false;
        // 1.7.10's ySize after this tick's move: 0.2 x 0.4 while sneaking, at most 0.032 (taken as 0) otherwise.
        state.ySize = t.sneaking ? 0.2F * 0.4F : 0.0F;
        state.sneaking = t.sneaking;
        state.fallDistance = t.onGround ? 0.0D : Double.NaN;
        sentX = t.x;
        sentY = t.y;
        sentZ = t.z;
        posSlack = 0.0D;
        motionSlack = MAX_SLACK;
        settle = 0;
        known = true;
        if (Protocols.newerThan18(t.protocol)) {
            // The pose it may have, the cobweb or lava it touched, a swim that may have begun.
            state.skipped(w, t.x, t.y, t.z, t.sneaking, t.sprinting);
        }
        lastReportedGround = t.onGround;
        lastSprinting = t.sprinting;
        lastSneaking = t.sneaking;
    }

    /** {@link #ghostSearch} from {@link #state} and the {@code starts} others: which keys, in the order they are likely. */
    private boolean idleSearch(BlockStates w, Tick t, int starts, int keysBefore, boolean flyFirst,
            boolean groundSetback, boolean mayFly) {
        boolean used = false;
        for (int si = 0; si <= starts && bestScore > LANDED; si++) {
            used |= ghostSearch(si == 0 ? state : altStarts[si - 1], w, t, flyFirst, preferTrig,
                    groundSetback, mayFly, -1);
        }
        for (int trig = 0; trig < 3 && bestScore > looseSlack && bestScore < IDLE_TRIG_GAP; trig++) {
            // As near as the sine tables differ: the idle ticks with the other ones, as in the tick itself.
            for (int si = 0; si <= starts && trig != preferTrig && bestScore > LANDED; si++) {
                used |= ghostSearch(si == 0 ? state : altStarts[si - 1], w, t, flyFirst, trig,
                        groundSetback, mayFly, -1);
            }
        }
        if (t.ghosts > 1) {
            // The keys changed between the idle ticks: none or the last tick's before the ones held to the end.
            for (int si = 0; si <= starts && bestScore > looseSlack && bestScore < IDLE_GAP * omit; si++) {
                PlayerPhysics from = si == 0 ? state : altStarts[si - 1];
                used |= ghostSearch(from, w, t, flyFirst, preferTrig, groundSetback, mayFly, 0);
                if (keysBefore != 0 && bestScore > LANDED) {
                    used |= ghostSearch(from, w, t, flyFirst, preferTrig, groundSetback, mayFly, keysBefore);
                }
            }
            // Or a key pressed in the first of them only (walked back, tapped forward and let go).
            for (int first = 1; first < 9 && bestScore > looseSlack && bestScore < IDLE_GAP * omit; first++) {
                for (int si = 0; si <= starts && first != keysBefore && bestScore > LANDED; si++) {
                    used |= ghostSearch(si == 0 ? state : altStarts[si - 1], w, t, flyFirst, preferTrig, groundSetback,
                            mayFly, first);
                }
            }
            // The same with a sprint or a sneak that began and ended between the packets.
            int tapped = (t.ghostSprintEither ? 1 : 0) | (t.ghostSneakEither ? 2 : 0);
            for (int tap = 1; tap <= tapped; tap++) {
                for (int first = 1; first < 9 && bestScore > looseSlack && bestScore < IDLE_GAP * omit; first++) {
                    for (int si = 0; si <= starts && (tap & ~tapped) == 0 && bestScore > LANDED; si++) {
                        used |= ghostSearch(si == 0 ? state : altStarts[si - 1], w, t, flyFirst, preferTrig,
                                groundSetback, mayFly, first, tap);
                    }
                }
            }
        }
        return used;
    }

    /**
     * {@link #ghostSearch} with a velocity taken in an idle tick: a push smaller than the movement threshold (an
     * explosion far away), one that stops a fall, or one up against a ceiling. The idle ticks before it had no key; the
     * ones after it go on without a velocity, or the next push comes with the tick itself.
     */
    private boolean idlePush(BlockStates w, Tick t, int starts, boolean flyFirst, boolean groundSetback) {
        boolean used = false;
        int most = Math.min(t.ghosts, MAX_GHOSTS);
        for (int si = 0; si <= starts && this.bestScore > LANDED; si++) {
            idleBefore.copyFrom(si == 0 ? state : altStarts[si - 1]);
            boolean sprint = lastSprinting;
            for (int n = most; n > 0 && this.bestScore > LANDED; n--) {
                used |= idlePushNow(idleBefore, w, t, flyFirst, groundSetback, n, sprint);
                ghostPrev.copyFrom(idleBefore);
                prepareIdle(idleBefore, t, false, lastSneaking, preferTrig);
                idleBefore.airSprinting = sprint;
                idleBefore.crouched = ghostPrev.sneaking;
                idleBefore.tick(w, 0, 0, false, false);
                idleBefore.endPose(w);
                simulations++;
                sprint = false;
                if (!idles(idleBefore) || sameState(idleBefore, ghostPrev)) {
                    break;
                }
            }
        }
        return used;
    }

    /** {@link #idlePush} in the first of {@code most} idle ticks from {@code from}. */
    private boolean idlePushNow(PlayerPhysics from, BlockStates w, Tick t, boolean flyFirst, boolean groundSetback,
                                int most, boolean sprintBefore) {
        int pending = t.velocity;
        boolean used = false;
        int last = t.velAlts + t.idleAlts;
        PlayerPhysics p = idleFirst;
        for (int c = 0; c <= last && this.bestScore > LANDED; c++) {
            p.copyFrom(from);
            push(p, t, c, 1.0D, 1.0D);
            // Less than 0.003 is no motion (LivingEntity.aiStep).
            double hidden = Math.max(omit, 0.003D);
            if (p.motionY > hidden && !p.touchesCeiling(w) || p.motionY < -hidden && !p.onGround) {
                continue;
            }
            if (c <= t.velAlts) {
                t.velocity = 0;
                boolean here = idleRuns(p, w, t, flyFirst, preferTrig, groundSetback, most, -1, sprintBefore);
                t.velocity = pending;
                if (here) {
                    used = true;
                    idleTook = true;
                    usedCand = c;
                    tieMask = 1 << (c + 1);
                }
            }
            if (c > 0 && this.bestScore > LANDED) {
                p.copyFrom(from);
                push(p, t, c, 1.0D, 1.0D);
                int alts = t.velAlts;
                after(t, c);
                used |= idleRuns(p, w, t, flyFirst, preferTrig, groundSetback, most, -1, sprintBefore);
                if (this.bestScore <= LANDED) {
                    // The tick's velocities are the ones left from here on.
                    return true;
                }
                t.velocity = pending;
                restore(t, alts);
            }
        }
        return used;
    }

    private final double[] pushes = new double[3 * (MAX_VELOCITY_ALTS + 1)];

    /** Leaves {@code t} the velocities that came after its choice {@code c}: the longer prefixes, without its own. */
    private void after(Tick t, int c) {
        t.velocity = 2;
        double x = t.altX[c - 1];
        double y = t.altY[c - 1];
        double z = t.altZ[c - 1];
        int left = Math.min(c - 1, t.velAlts);
        for (int d = 0; d <= left; d++) {
            pushes[3 * d] = d == 0 ? t.velX : t.altX[d - 1];
            pushes[3 * d + 1] = d == 0 ? t.velY : t.altY[d - 1];
            pushes[3 * d + 2] = d == 0 ? t.velZ : t.altZ[d - 1];
            if (t.altAdds[c - 1] && (d == 0 ? t.velocityAdds : t.altAdds[d - 1])) {
                velocity(t, d, pushes[3 * d] - x, pushes[3 * d + 1] - y, pushes[3 * d + 2] - z);
            }
        }
        t.velAlts = left;
    }

    private void restore(Tick t, int alts) {
        for (int d = 0; d <= t.velAlts; d++) {
            velocity(t, d, pushes[3 * d], pushes[3 * d + 1], pushes[3 * d + 2]);
        }
        t.velAlts = alts;
    }

    private static void velocity(Tick t, int d, double x, double y, double z) {
        if (d == 0) {
            t.velX = x;
            t.velY = y;
            t.velZ = z;
        } else {
            t.altX[d - 1] = x;
            t.altY[d - 1] = y;
            t.altZ[d - 1] = z;
        }
    }

    /**
     * Idle ticks before a tick ({@link Tick#ghosts}): from {@link #state}, runs of one input held for 1 to
     * {@code ghosts} ticks (the last tick's rotation, no jump: no packet means no rotation and the same on-ground; the
     * sneak, sprint and item of the last tick or this one), each tick staying within the movement threshold of the
     * last sent position with the last sent on-ground. From the end of every such run the tick's inputs are searched
     * as from {@link #state}; true if one of them is closer than everything before ({@link #ghostBest} its start). A
     * run stops at a fixed point (longer runs end there too). A velocity comes with the tick itself here: a knockback
     * moves the client farther than the threshold in the tick it takes it, which then sends a position (the few that do
     * not: {@link #idlePush}). A hit may have come with the first idle tick: S-tapping a sprint hit moves about 0.02
     * (found by the live test's bots).
     * With {@code first} (keys, not -1) the runs start after each number of idle ticks with those keys.
     */
    private boolean ghostSearch(PlayerPhysics from, BlockStates w, Tick t, boolean flyFirst, int trig,
                                boolean groundSetback, boolean mayFly, int first) {
        return ghostSearch(from, w, t, flyFirst, trig, groundSetback, mayFly, first, 0);
    }

    /** With the other sprint (1), sneak (2) or both (3) than the last tick's in those first ticks. */
    private boolean ghostSearch(PlayerPhysics from, BlockStates w, Tick t, boolean flyFirst, int trig,
                                boolean groundSetback, boolean mayFly, int first, int tap) {
        if (mayFly) {
            return false;
        }
        int most = Math.min(t.ghosts, MAX_GHOSTS);
        if (first < 0) {
            return idleRuns(from, w, t, flyFirst, trig, groundSetback, most, -1, lastSprinting);
        }
        boolean improved = false;
        idleFirst.copyFrom(from);
        for (int n = 1; n < most && this.bestScore > LANDED; n++) {
            ghostPrev.copyFrom(idleFirst);
            boolean sprint = lastSprinting != ((tap & 1) != 0) && FORWARD[first] == 1;
            prepareIdle(idleFirst, t, sprint, lastSneaking != ((tap & 2) != 0), trig);
            idleFirst.airSprinting = n == 1 ? lastSprinting : sprint;
            idleFirst.crouched = ghostPrev.sneaking;
            idleFirst.tick(w, FORWARD[first], STRAFE[first], false, t.itemUse == 1);
            idleFirst.endPose(w);
            simulations++;
            if (!idles(idleFirst) || sameState(idleFirst, ghostPrev)) {
                break;
            }
            improved |= idleRuns(idleFirst, w, t, flyFirst, trig, groundSetback, most - n, tap == 0 ? first : -1, sprint);
        }
        return improved;
    }

    /**
     * {@link #search} from the same start after an idle tick that ran with this tick's sprint or sneak key, or passed
     * through the other one ({@link Tick#ghosts}): air speed and pose come from the tick before.
     */
    private boolean afterHiddenTick(BlockStates w, Tick t, boolean flyEither, int striderFrom, int striderTo,
                                    boolean otherGround, boolean stateGround, boolean mayJump) {
        boolean sprinted = start.airSprinting;
        boolean crouched = start.crouched;
        int other = (sprinted != t.sprinting || t.ghostSprintEither ? 1 : 0)
                | (crouched != t.sneaking || t.ghostSneakEither ? 2 : 0);
        boolean landed = false;
        for (int o = 1; o <= other && !landed; o++) {
            if ((o & ~other) != 0) {
                continue;
            }
            landed = searchAfter(sprinted ^ (o & 1) != 0, crouched ^ (o & 2) != 0, w, t, striderFrom, striderTo,
                    otherGround, stateGround, mayJump, flyEither);
        }
        return landed;
    }

    /** Whether {@code p} is where the client sends nothing: within the threshold of the last sent position. */
    private boolean idles(PlayerPhysics p) {
        return !p.uncertain && fromSent(p.x, p.y, p.z) <= omit * omit && p.onGround == lastReportedGround;
    }

    private static boolean sameState(PlayerPhysics a, PlayerPhysics b) {
        return a.x == b.x && a.y == b.y && a.z == b.z && a.motionX == b.motionX && a.motionY == b.motionY
                && a.motionZ == b.motionZ && a.onGround == b.onGround;
    }

    private void prepareIdle(PlayerPhysics p, Tick t, boolean sprint, boolean sneak, int trig) {
        p.sprinting = sprint;
        p.airSprinting = lastSprinting;
        p.sneaking = sneak;
        p.flying = false;
        p.moveSpeed = sprint ? t.sprintSpeed : t.walkSpeed;
        p.jumpBoost = t.jumpBoost;
        p.trig = trig;
        p.toldGround = lastReportedGround ? 1 : -1;
        p.corrX = 0.0D;
        p.corrY = 0.0D;
        p.corrZ = 0.0D;
    }

    /**
     * The runs of {@link #ghostSearch} from {@code from}, at most {@code most} idle ticks; {@code before}: the keys
     * that led there (-1 none), of which the same ones on are a run tried already, and {@code sprintBefore} their sprint.
     */
    private boolean idleRuns(PlayerPhysics from, BlockStates w, Tick t, boolean flyFirst, int trig,
                             boolean groundSetback, int most, int before, boolean sprintBefore) {
        boolean improved = false;
        boolean itemEither = t.itemUse == 2;
        boolean wet = from.inWater || from.inLava || nearLiquid(w, from);
        boolean climbs = climbJump(w, from, t);
        // A swimmer on the bottom (or with the shift key) keeps its sprint without the forward key.
        boolean swims = (from.body & PlayerPhysics.SWIMS) != 0;
        for (int sn = 0; sn <= (lastSneaking != t.sneaking || t.ghostSneakEither ? 1 : 0); sn++) {
            boolean sneak = sn == 0 ? lastSneaking : !lastSneaking;
            for (int sp = 0; sp <= (lastSprinting != t.sprinting || t.ghostSprintEither ? 1 : 0); sp++) {
                boolean sprint = sp == 0 ? lastSprinting : !lastSprinting;
                for (int u = 0; u <= (itemEither ? 1 : 0); u++) {
                    boolean item = itemEither ? u == 1 : t.itemUse == 1;
                    // A hit since the last packet may have cut the motion in the idle tick already; it ended the sprint.
                    // In a liquid the jump key may be held too: it lifts by less than the threshold. 1.14+: by a ladder
                    // it climbs after the move, which only the next tick shows.
                    int inputs = wet || climbs ? 18 : 9;
                    int runs = sprint ? inputs : inputs * (1 + Math.min(t.attacks, MAX_SLOWDOWNS));
                    for (int run = 0; run < runs; run++) {
                        int in = run % inputs;
                        int keys = in % 9;
                        boolean jump = in >= 9;
                        if (sprint && FORWARD[keys] != 1 && !swims) {
                            // A sprint without the forward key stops before the move; the stop shows in this tick.
                            continue;
                        }
                        if (u == 1 && FORWARD[keys] == 0 && STRAFE[keys] == 0) {
                            // An item in use only scales the keys: without keys the run is the one without the item.
                            continue;
                        }
                        if (run == before && sn == 0 && sp == 0 && u == 0) {
                            continue;
                        }
                        ghost.copyFrom(from);
                        for (int k = run / inputs; k > 0; k--) {
                            ghost.motionX *= HIT_SLOWDOWN;
                            ghost.motionZ *= HIT_SLOWDOWN;
                        }
                        prepareIdle(ghost, t, sprint, sneak, trig);
                        // The run with a block of its own dig the other way too, until one ends elsewhere.
                        boolean either = dig.touched > 0 && before < 0;
                        boolean apart = false;
                        for (int n = 1; n <= (run < inputs ? most : Math.min(most, MAX_HIT_GHOSTS)); n++) {
                            if (spent()) {
                                return improved;
                            }
                            ghostPrev.copyFrom(ghost);
                            // The key of the tick before the run counts in its first tick: that one is not slowed yet.
                            ghost.crouched = n == 1 ? from.sneaking : sneak;
                            ghost.airSprinting = n == 1 ? sprintBefore : sprint;
                            ghost.dry = !wet;
                            if (jump && !wet) {
                                // A jump off the ground sends a position: only a key held on since the last one does not.
                                ghost.jumpTicks = 2;
                            }
                            if (either && !apart) {
                                ghostOther.copyFrom(ghost);
                                dig.air = !dig.air;
                                ghostOther.tick(w, FORWARD[keys], STRAFE[keys], jump, item);
                                dig.air = !dig.air;
                                simulations++;
                            }
                            ghost.tick(w, FORWARD[keys], STRAFE[keys], jump, item);
                            apart |= either && !apart && !sameState(ghost, ghostOther);
                            ghost.endPose(w);
                            simulations++;
                            if (ghost.uncertain) {
                                if (reachSent(ghost, PlayerPhysics.ALL_FACES) <= omit) {
                                    // An idle tick that may have been: what it left is not known.
                                    uncertainScore = 0.0D;
                                }
                                break;
                            }
                            if (!idles(ghost)) {
                                break;
                            }
                            ghostSeen = true;
                            double closest = this.bestScore;
                            curStart = GHOST_START;
                            ghostRunSprint = sprint;
                            prepareStart(ghost, t, flyFirst);
                            boolean liquid = start.inWater || start.inLava || wet;
                            start.dry = !wet;
                            boolean mayJump = start.onGround || liquid || groundSetback || climbJump(w, start, t);
                            jumpHeld = heldClimbs(w);
                            int striderLow = wet ? Math.max(0, t.depthStrider) : 0;
                            int striderHigh = wet ? t.depthStrider < 0 ? 3 : t.depthStrider : 0;
                            searchIdle(w, t, striderLow, striderHigh, groundSetback, start.onGround, mayJump);
                            if (apart && this.bestScore > LANDED) {
                                // The block it dug came back after the idle ticks, or it dug it only then.
                                dig.air = !dig.air;
                                searchIdle(w, t, striderLow, striderHigh, groundSetback, start.onGround, mayJump);
                                dig.air = !dig.air;
                            }
                            if (this.bestScore < closest) {
                                ghostBest.copyFrom(ghost);
                                ghostBestSprint = sprint;
                                improved = true;
                                if (this.bestScore <= LANDED) {
                                    return true;
                                }
                            }
                            if (sameState(ghost, ghostPrev)) {
                                break;
                            }
                        }
                    }
                }
            }
        }
        return improved;
    }

    /**
     * {@link #search} from the end of an idle run: with the likeliest sine table, and with the others only if that
     * one ends as near as the tables differ (most runs end nowhere near, and a miss would pay for each table).
     */
    private void searchIdle(BlockStates w, Tick t, int striderFrom, int striderTo, boolean otherGround,
                            boolean stateGround, boolean mayJump) {
        int last = trigTo;
        double free = maxFreeH;
        trigTo = 0;
        searchScore = Double.MAX_VALUE;
        boolean landed = search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
        trigTo = last;
        if (landed) {
            return;
        }
        if (searchScore < TRIG_GAP) {
            trigFrom = 1;
            search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
            trigFrom = 0;
        } else if (maxFreeH > free) {
            maxFreeH += TRIG_GAP;
        }
    }

    /**
     * True if one idle tick from {@link #state} (any keys, the sneak, sprint and item of the last tick or this one, no
     * jump) stays within the movement threshold of the last sent position with the last sent on-ground: the client
     * may have run it without a packet. One tick per input, no search.
     */
    private boolean ghostPossible(PlayerPhysics from, BlockStates w, Tick t, boolean mayFly) {
        if (mayFly) {
            return false;
        }
        boolean itemEither = t.itemUse == 2;
        boolean wet = from.inWater || from.inLava || nearLiquid(w, from);
        // A swimmer on the bottom (or with the shift key) keeps its sprint without the forward key.
        boolean swims = (from.body & PlayerPhysics.SWIMS) != 0;
        for (int sn = 0; sn <= (lastSneaking != t.sneaking || t.ghostSneakEither ? 1 : 0); sn++) {
            boolean sneak = sn == 0 ? lastSneaking : !lastSneaking;
            for (int sp = 0; sp <= (lastSprinting != t.sprinting || t.ghostSprintEither ? 1 : 0); sp++) {
                boolean sprint = sp == 0 ? lastSprinting : !lastSprinting;
                for (int u = 0; u <= (itemEither ? 1 : 0); u++) {
                    boolean item = itemEither ? u == 1 : t.itemUse == 1;
                    // A hit since the last packet may have cut the motion in the idle tick already; it ended the sprint.
                    // In a liquid the jump key may be held too: it lifts by less than the threshold.
                    int inputs = wet ? 18 : 9;
                    int runs = sprint ? inputs : inputs * (1 + Math.min(t.attacks, MAX_SLOWDOWNS));
                    for (int run = 0; run < runs; run++) {
                        int in = run % inputs;
                        int keys = in % 9;
                        boolean jump = in >= 9;
                        if (sprint && FORWARD[keys] != 1 && !swims || u == 1 && FORWARD[keys] == 0 && STRAFE[keys] == 0) {
                            continue;
                        }
                        if (spent()) {
                            return true;
                        }
                        ghost.copyFrom(from);
                        for (int k = run / inputs; k > 0; k--) {
                            ghost.motionX *= HIT_SLOWDOWN;
                            ghost.motionZ *= HIT_SLOWDOWN;
                        }
                        prepareIdle(ghost, t, sprint, sneak, preferTrig);
                        ghost.crouched = from.sneaking;
                        ghost.dry = !wet;
                        ghost.tick(w, FORWARD[keys], STRAFE[keys], jump, item);
                        ghost.endPose(w);
                        simulations++;
                        if (ghost.uncertain || idles(ghost)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * The most idle ticks the client may have run without a packet before the last tick: {@link Tick#ghosts}, or 0 when
     * the search proved none could have (1.8 always 0).
     */
    public int idleBound() {
        return idleBound;
    }

    /** Ticks that started after idle ticks the client may have skipped ({@link #ghostSearch}). */
    public long ghostTicks() {
        return ghostTicks;
    }

    /** Keeps {@code p} among {@link #tieEnds} unless an equal state is kept already (or there is no room). */
    private void keepTie(PlayerPhysics p) {
        for (int i = 0; i < tieEndCount; i++) {
            if (divergence(tieEnds[i], p) == 0.0D) {
                return;
            }
        }
        if (tieEndCount == mostStarts) {
            tieOverflow = true;
            return;
        }
        if (tieEnds[tieEndCount] == null) {
            tieEnds[tieEndCount] = new PlayerPhysics();
        }
        tieEnds[tieEndCount++].copyFrom(p);
    }

    /** Whether a move of {@code by} along one axis is one of {@code wanted} that an edge stopped short. */
    private static boolean heldBack(double by, double wanted) {
        return wanted > 0.0D ? by < wanted : by > wanted;
    }

    /**
     * A tick without a position ended on the ground where one does not get there (or the other way round), and the client
     * may have run another one before it without a packet: two may, where the closest tick is one the client leaves out
     * (a knockback's is not).
     */
    private boolean landedUnseen(Tick t) {
        if (t.exact || t.ghosts == 0 || best.onGround == t.onGround) {
            return false;
        }
        // After a teleport the first of them may have sent its position, taken for the answer: it is the start's.
        return reach(best, sentX, sentY, sentZ, PlayerPhysics.ALL_FACES) <= omit
                || t.reset && reach(best, start.x, start.y, start.z, PlayerPhysics.ALL_FACES) <= omit;
    }

    /** {@link #search} from {@link #start} after a tick with {@code sprint} and the shift key {@code crouched}, if it had others. */
    private boolean searchAfter(boolean sprint, boolean crouched, BlockStates w, Tick t, int striderFrom, int striderTo,
                                boolean otherGround, boolean stateGround, boolean mayJump, boolean eitherFlight) {
        boolean sprintBefore = start.airSprinting;
        boolean crouchedBefore = start.crouched;
        if (sprintBefore == sprint && crouchedBefore == crouched) {
            return false;
        }
        boolean flying = start.flying;
        boolean landed = false;
        start.airSprinting = sprint;
        start.crouched = crouched;
        start.start = null;
        for (int f = 0; f < (eitherFlight ? 2 : 1); f++) {
            start.flying = f == 0 ? flying : !flying;
            landed |= search(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
        }
        start.flying = flying;
        start.airSprinting = sprintBefore;
        start.crouched = crouchedBefore;
        start.start = null;
        return landed;
    }

    /** {@link #start} from {@code from} with this tick's look, keys, effects and flight; no correction. */
    private void prepareStart(PlayerPhysics from, Tick t, boolean flyFirst) {
        start.copyFrom(from);
        // 1.14+: the pose comes from the end of the last tick (its shift key, standing while flying).
        start.crouched = from.sneaking;
        start.start = null;
        start.dry = false;
        start.yaw = t.yaw;
        start.pitch = t.pitch;
        // The sprint of the tick before: after idle ticks, the run's.
        start.airSprinting = from == ghost ? ghostRunSprint : from == ghostBest ? ghostBestSprint : lastSprinting;
        start.sprinting = t.sprinting;
        start.sneaking = t.sneaking;
        start.jumpBoost = t.jumpBoost;
        start.flySpeed = t.flySpeed;
        start.flying = flyFirst;
        start.flyToggle = t.flyToggle;
        start.jumpTicks = 0;
        start.pastX = false;
        start.pastZ = false;
        start.corrX = 0.0D;
        start.corrY = 0.0D;
        start.corrZ = 0.0D;
    }

    /**
     * Attribute and Jump Boost combinations a tick tries: 1 (the certain ones), 2 (and the other of each, one of them
     * unsure) or 4 ({@link Tick#effectMix}: bit 0 the other attribute, bit 1 the other Jump Boost).
     */
    static int effects(Tick t) {
        return !t.effectAlt ? 1 : t.effectMix ? 4 : 2;
    }

    /**
     * Combination {@code e} differs from an earlier one only in the Jump Boost, which only a jump reads
     * ({@code EntityLivingBase.jump}): without the jump it is that one again.
     */
    private static boolean jumpOnly(Tick t, int e) {
        if (t.effectMix) {
            return (e & 2) != 0;
        }
        return e == 1 && t.altWalkSpeed == t.walkSpeed && t.altSprintSpeed == t.sprintSpeed;
    }

    /** A Depth Strider level the client cannot have ({@link Tick#striders}). */
    private static boolean otherStrider(Tick t, int level) {
        return t.depthStrider < 0 && (t.striders >> level & 1) == 0;
    }

    /** Whether a move is at most {@code max} blocks long (not if it is not a number). */
    private static boolean within(double dx, double dy, double dz, double max) {
        return dx * dx + dy * dy + dz * dz <= max * max;
    }

    /** How different two ticks that ended in the same place leave the player: motion, or everything if on-ground. */
    private static double divergence(PlayerPhysics a, PlayerPhysics b) {
        if (a.onGround != b.onGround || a.inWeb != b.inWeb || !PlayerPhysics.sameBody(a.body, b.body)) {
            return MAX_SLACK;
        }
        double dx = a.motionX - b.motionX;
        double dy = a.motionY - b.motionY;
        double dz = a.motionZ - b.motionZ;
        double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return d <= LANDED ? 0.0D : d;
    }

    /** How far apart {@link #flyBest} and {@link #walkBest} leave the motion once both are corrected to the client. */
    private double correctedFlightGap(BlockStates w, Tick t) {
        // Sinking in a chunk the client does not have yet replaces the motion: none of a correction is left.
        double kept = walkBest.inWater ? 0.800000011920929D : walkBest.inLava ? 0.5D
                : w.columnLoaded((int) walkBest.x, (int) walkBest.z) ? 0.9800000190734863D : 0.0D;
        double dx = flyBest.motionX - walkBest.motionX;
        double dy = flyBest.motionY + 0.6D * (t.y - flyBest.y) - walkBest.motionY - kept * (t.y - walkBest.y);
        double dz = flyBest.motionZ - walkBest.motionZ;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * Tries every input on {@link #start} and keeps the closest in {@link #best} (only if closer than what an earlier
     * call kept). True if a tick that lands exactly was found.
     */
    private boolean search(BlockStates w, Tick t, int striderFrom, int striderTo, boolean otherGround,
            boolean stateGround, boolean mayJump) {
        if (cutsMoves) {
            trial.recall();
        }
        boolean landed = searchAll(w, t, striderFrom, striderTo, otherGround, stateGround, mayJump);
        trial.forget();
        return landed;
    }

    private boolean searchAll(BlockStates w, Tick t, int striderFrom, int striderTo, boolean otherGround,
            boolean stateGround, boolean mayJump) {
        start.start = null;
        // An input that ends farther off than the closest one, than any tolerance the tick may get (looseSlack, and
        // the caller's margin) and than two sine tables differ changes nothing below but how far a move could go.
        boolean cuts = cutsMoves && !start.flying && !trackFlight;
        double told = Math.max(looseSlack, TRIG_GAP) + CUT_MARGIN;
        double left = t.exact ? 0.0D : omit + answerGap;
        trial.aimX = t.exact ? t.x : sentX;
        trial.aimY = t.exact ? t.y : sentY;
        trial.aimZ = t.exact ? t.z : sentZ;
        for (int ds = striderFrom; ds <= striderTo; ds++) {
        if (otherStrider(t, ds)) {
            continue;
        }
        start.depthStrider = ds;
        for (int g = 0; g <= (otherGround ? 1 : 0); g++) {
        start.onGround = g == 0 ? stateGround : t.setbackGround == SETBACK_GROUND ? !stateGround : lastReportedGround;
        for (int v = 0; v <= 1 + t.velAlts; v++) {
            boolean vel = v >= 1;
            if (vel ? t.velocity == 0 : t.velocity == 2) {
                continue;
            }
            velCand = vel ? v - 1 : 0;
            for (int k = 0; k <= Math.min(t.attacks, MAX_SLOWDOWNS); k++) {
                for (int m = trigFrom; m <= trigTo; m++) {
                    int trig = m == 0 ? preferTrig : (m <= preferTrig ? m - 1 : m);
                    for (int s = 0; s <= (t.speedEither ? 1 : 0); s++) {
                        boolean sprintSpeed = s == 0 ? t.sprinting : !t.sprinting;
                        for (int e = 0; e < effects(t); e++) {
                        effCombo = e;
                        for (int u = 0; u <= (t.itemUse == 2 ? 1 : 0); u++) {
                            // Either: as in the last tick first.
                            boolean item = t.itemUse == 2 ? u == 0 == lastItem : t.itemUse == 1;
                            for (int j = 0; j <= jumpKeys(mayJump); j++) {
                                boolean jump = j == JUMP;
                                if (!jump && e != 0 && jumpOnly(t, e)) {
                                    continue;
                                }
                                for (int n = 0; n < 9; n++) {
                                    int keys = n == 0 ? lastKeys : (n <= lastKeys ? n - 1 : n);
                                    if (spent()) {
                                        velCand = 0;
                                        return false;
                                    }
                                    trial.aimReach = cuts ? Math.max(bestScore + 2.0D * LANDED, told) + left
                                            : Double.MAX_VALUE;
                                    run(w, t, trial, vel, k, trig, sprintSpeed, item, j, keys);
                                    trial.aimReach = Double.MAX_VALUE;
                                    if (trial.cut) {
                                        cutAny = true;
                                        maxFreeH = Math.max(maxFreeH, trial.freeH);
                                        continue;
                                    }
                                    if (trial.flying && !trial.onGround && (t.fly & ClientFlight.FLYING) == 0) {
                                        // A C13 stop: a flying move must have landed (the stop is sent after it).
                                        continue;
                                    }
                                    double score = score(t, trial);
                                    if (curVariant >= 0) {
                                        pistons.score(curVariant, score);
                                    }
                                    if (score < velScores[v]) {
                                        velScores[v] = score;
                                    }
                                    if (score < searchScore) {
                                        searchScore = score;
                                    }
                                    anyUncertain |= trial.uncertain;
                                    if (trial.freeH > maxFreeH) {
                                        maxFreeH = trial.freeH;
                                    }
                                    if (trackFlight) {
                                        if (trial.flying ? score < flyScore : score < walkScore) {
                                            (trial.flying ? flyBest : walkBest).copyFrom(trial);
                                            if (trial.flying) {
                                                flyScore = score;
                                            } else {
                                                walkScore = score;
                                            }
                                        }
                                    }
                                    if (trial.uncertain && (faces != 0 || trial.unsureMotion || trial.edged)) {
                                        unsureInput |= trial.unsureMotion;
                                        // It may have ended there, free of walls or with the other on-ground (a jump
                                        // under a ceiling steps back down).
                                        double may = t.exact ? reach(trial, t.x, t.y, t.z, faces)
                                                : Math.max(0.0D, reachSent(trial, faces) - omit);
                                        uncertainScore = Math.min(uncertainScore, may);
                                        searchScore = Math.min(searchScore, may);
                                        minFreeScore = Math.min(minFreeScore, may);
                                        groundOffset = Math.min(groundOffset, may);
                                    } else if (!trial.collidedHorizontally && score < minFreeScore) {
                                        minFreeScore = score;
                                    }
                                    if (t.exact && trial.onGround == t.onGround && score < groundOffset) {
                                        groundOffset = score;
                                    }
                                    if (trial.uncertain && score <= bestScore + LANDED) {
                                        tieUncertain = true;
                                    } else if (score < bestScore - LANDED) {
                                        tieUncertain = false;
                                    }
                                    // With its own dig still there the player would stand inside the block; without
                                    // it nothing is in doubt.
                                    boolean surer = found && dig.air && !bestAir && best.uncertain && !trial.uncertain
                                            && score <= bestScore + LANDED;
                                    if (found && t.exact && Math.abs(score - bestScore) <= LANDED) {
                                        // Same place, maybe not the same state (keys against a wall decide a
                                        // climb out of water; a jump and a step can end alike).
                                        double d = divergence(best, trial);
                                        spread = Math.max(spread, d);
                                        if (d > 0.0D) {
                                            // Kept as a start for the next tick (the one that is not chosen).
                                            keepTie(score < bestScore || surer ? best : trial);
                                        }
                                        if (score >= bestScore) {
                                            otherBlock(w, t, trial, vel, k, trig, sprintSpeed, item, j, keys);
                                        }
                                        // With a knockback and without it (or with another) alike (walls took its
                                        // push, a jump its lift): the client may have taken either in this tick.
                                        tieMask |= 1 << v;
                                    } else if (found && !t.exact && score == bestScore) {
                                        tieMask |= 1 << v;
                                    } else if (score < bestScore) {
                                        spread = 0.0D;
                                        tieMask = 0;
                                        tieEndCount = 0;
                                        tieOverflow = false;
                                    }
                                    if (score < bestScore || surer) {
                                        bestScore = score;
                                        best.copyFrom(trial);
                                        found = true;
                                        usedVelocity = vel;
                                        idleTook = false;
                                        usedCand = velCand;
                                        tieMask |= 1 << v;
                                        bestStartIdx = curStart;
                                        bestVariant = curVariant;
                                        bestKeys = keys;
                                        bestJump = jump;
                                        bestJumpKey = j;
                                        // Without keys an item changes nothing: it may have been in use.
                                        bestItem = item || t.itemUse == 2 && keys == 0;
                                        playedItem = bestItem;
                                        bestSlowdowns = k;
                                        bestSprintSpeed = sprintSpeed;
                                        bestEffCombo = effCombo;
                                        bestStartGround = start.onGround;
                                        bestStartWeb = start.inWeb;
                                        bestStartBody = start.body;
                                        bestStartSprint = start.airSprinting;
                                        bestStartCrouched = start.crouched;
                                        bestMotionX = start.motionX;
                                        bestMotionY = start.motionY;
                                        bestMotionZ = start.motionZ;
                                        bestPastX = start.pastX;
                                        bestPastZ = start.pastZ;
                                        bestStrider = start.depthStrider;
                                        bestAir = dig.air;
                                        bestShared = dig.pack();
                                        // In a liquid or on a ladder (at the start, or where the move ends: the
                                        // lift tests it after the move), keys against a wall lift the player only
                                        // after the move: the rest of the inputs are tried for a tie. Sneaking where
                                        // the edge holds a move back, another input may be held back to this very
                                        // place with another motion (one that never reached the edge stops alike).
                                        // Nor in a corner that keeps the x motion of keys that press into it.
                                        // As well while a knockback may have come in it that ends there too.
                                        if ((t.exact ? score <= LANDED
                                                && (!trial.bumped || !otherGround && floorDecides(w, t))
                                                && !trial.inWater
                                                && !trial.inLava && !trial.onLadder && !trial.endsOnLadder(w)
                                                && !edgeMayHold(w, t)
                                                && !cornerMayKeep(w, t)
                                                : score == 0.0D)
                                                && !knockbackMayTie(w, t, v, k, trig, sprintSpeed, item, j, keys)) {
                                            // The rest is not tried: ties kept so far may not be all of them.
                                            tieOverflow |= tieEndCount > 0;
                                            if (t.exact) {
                                                otherBlock(w, t, best, vel, k, trig, sprintSpeed, item, j, keys);
                                            }
                                            velCand = 0;
                                            return true;
                                        }
                                        if (t.exact) {
                                            otherBlock(w, t, best, vel, k, trig, sprintSpeed, item, j, keys);
                                        }
                                    } else if (item && score == bestScore && keys == bestKeys && j == bestJumpKey
                                            && divergence(best, trial) == 0.0D) {
                                        // The same with the item in use (a wall took the difference): maybe it was.
                                        bestItem = true;
                                    }
                                }
                            }
                        }
                        }
                    }
                }
            }
        }
        }
        }
        velCand = 0;
        return false;
    }

    /** 1.14-1.18.1: whether {@link #start} stands against a wall, where a corner may keep the x motion of the keys. */
    private boolean cornerMayKeep(BlockStates w, Tick t) {
        return Protocols.cornerKeepsX(t.protocol) && !start.sweepFree(w, start.x, start.y, start.z, 1.0E-6D);
    }

    /**
     * Whether a tick with one of the velocity choices after {@code v} may end where {@link #trial} (the choice
     * {@code v}) did: a wall or a jump took its push, or it is no larger than two inputs apart. The rest of the inputs
     * is then tried for it ({@link #velocityTies}: the client may have had the knockback in this tick already).
     */
    private boolean knockbackMayTie(BlockStates w, Tick t, int v, int slowdowns, int trig, boolean sprintSpeed,
            boolean item, int jump, int keys) {
        if (t.velocity == 0) {
            return false;
        }
        boolean fast = start.onGround || start.inWater || start.inLava || start.flying;
        double input = 2.0D * (fast ? Math.max(0.13D, Math.max(t.sprintSpeed, t.altSprintSpeed)) : 0.026D)
                + (start.onGround && t.sprinting ? 0.2D : 0.0D) + looseSlack + (t.exact ? 0.0D : 2.0D * omit);
        boolean may = false;
        for (int c = v; c <= t.velAlts && !may; c++) {
            velCand = c;
            run(w, t, phase, true, slowdowns, trig, sprintSpeed, item, jump, keys);
            double dx = phase.x - trial.x;
            double dz = phase.z - trial.z;
            may = phase.bumped || phase.collidedHorizontally || dx * dx + dz * dz <= input * input;
        }
        velCand = v == 0 ? 0 : v - 1;
        return may;
    }

    /**
     * The input of {@code landed}, which landed with every two-state block as its first state, once more with them as
     * their other one: a block the tick ends in or on (a cobweb another player placed at the feet, ice a dig left)
     * may not hold the move back and still leave another state, so the client's may be either
     * ({@link Tick#exact} only: a start known to within a slack tries the cobweb both ways).
     */
    private void otherBlock(BlockStates w, Tick t, PlayerPhysics landed, boolean vel, int slowdowns, int trig,
            boolean sprintSpeed, boolean item, int jump, int keys) {
        if (dig.touched == 0 || dig.air || score(t, landed) > LANDED) {
            return;
        }
        dig.air = true;
        run(w, t, phase, vel, slowdowns, trig, sprintSpeed, item, jump, keys);
        // Which block under the box held it up is not known, and the one it dug may have left another friction: both.
        int picks = phase.uncertain ? 2 : 0;
        for (int pick = Math.min(picks, 1); pick <= picks; pick++) {
            if (pick > 0) {
                start.frictionPick = pick;
                run(w, t, phase, vel, slowdowns, trig, sprintSpeed, item, jump, keys);
                phase.frictionPick = 0;
            }
            if (Math.abs(score(t, phase) - bestScore) <= LANDED) {
                otherUncertain |= phase.uncertain;
                double d = divergence(landed, phase);
                spread = Math.max(spread, d);
                if (d > 0.0D) {
                    keepTie(phase);
                }
            }
        }
        start.frictionPick = 0;
        dig.air = false;
    }

    /**
     * Whether the client sneaks over a block it may have broken: with it gone the edge holds any key back to where it
     * stood, with it there no key ends there too, and each leaves its own motion.
     */
    private boolean heldWithoutIt(BlockStates w, Tick t) {
        if (!t.exact || !start.sneaking) {
            return false;
        }
        dig.air = true;
        boolean held = edgeMayHold(w, t);
        dig.air = false;
        return held;
    }

    /**
     * Whether sneaking may hold a move of this tick back at an edge from {@link #start} ({@code Entity.moveEntity}: on
     * the ground and sneaking; 1.16.2+ also in the air above ground, {@code Player.isAboveGround}). Not if every cell
     * the box stands over, grown by the farthest any input moves it, has a full cube where the edge test looks: each
     * moved box then meets one. In the air, not if nothing is under the box within the step height.
     */
    private boolean edgeMayHold(BlockStates w, Tick t) {
        if (!start.sneaking || !(start.onGround || Protocols.sneakEdgeInAir(t.protocol))) {
            return false;
        }
        double drop = start.onGround && !Protocols.sneakEdgeInAir(t.protocol) ? Protocols.sneakEdgeDrop(t.protocol)
                : (double) 0.6F;
        int x0 = PlayerPhysics.floor(start.x - PlayerPhysics.HALF_WIDTH);
        int x1 = PlayerPhysics.floor(start.x + PlayerPhysics.HALF_WIDTH);
        int z0 = PlayerPhysics.floor(start.z - PlayerPhysics.HALF_WIDTH);
        int z1 = PlayerPhysics.floor(start.z + PlayerPhysics.HALF_WIDTH);
        int y = PlayerPhysics.floor(start.y - drop);
        if (!start.onGround) {
            // Player.isAboveGround: no ground within the step height under the box, no edge.
            boolean any = false;
            for (int x = x0; x <= x1 && !any; x++) {
                for (int z = z0; z <= z1 && !any; z++) {
                    for (int k = y; k < PlayerPhysics.floor(start.y) + 1 && !any; k++) {
                        any = w.state(x, k, z) != 0;
                    }
                }
            }
            if (!any) {
                return false;
            }
        }
        // The farthest any input moves the box: the motion (or a velocity, or both), the input, a sprint jump's push.
        double base = Math.sqrt(start.motionX * start.motionX + start.motionZ * start.motionZ);
        double reach = base;
        if (t.velocity != 0) {
            for (int c = 0; c <= t.velAlts; c++) {
                double vx = c == 0 ? t.velX : t.altX[c - 1];
                double vz = c == 0 ? t.velZ : t.altZ[c - 1];
                double v = Math.sqrt(vx * vx + vz * vz) + ((c == 0 ? t.velocityAdds : t.altAdds[c - 1]) ? base : 0.0D);
                reach = Math.max(reach, v);
            }
        }
        reach += inputReach(t) + LANDED;
        x0 = PlayerPhysics.floor(start.x - PlayerPhysics.HALF_WIDTH - reach);
        x1 = PlayerPhysics.floor(start.x + PlayerPhysics.HALF_WIDTH + reach);
        z0 = PlayerPhysics.floor(start.z - PlayerPhysics.HALF_WIDTH - reach);
        z1 = PlayerPhysics.floor(start.z + PlayerPhysics.HALF_WIDTH + reach);
        if ((x1 - x0 + 1) * (z1 - z0 + 1) > 16) {
            return true;
        }
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                int s = w.state(x, y, z);
                if (s < 0 || !BlockShapes.fullCube(s >>> 4, w.protocol())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * How far {@code p}, run from {@link #start}, ends at least from a position, for a proof that no such input ends
     * there. One that touched a block not known (taken as air) may have been stopped by it anywhere on its way, or have
     * stepped onto it: the distance to the box around the whole move and a step (none if it was held at a sneak edge,
     * where such a block may have let it go on, or such a block decides its motion). Along an axis on which no block could have
     * stopped it on that position ({@code faces}) it is the end of the move.
     */
    private double reach(PlayerPhysics p, double x, double y, double z, int faces) {
        double dx = Math.abs(x - p.x);
        double dy = Math.abs(y - p.y);
        double dz = Math.abs(z - p.z);
        if (p.uncertain) {
            if (p.edged || p.unsureMotion) {
                return 0.0D;
            }
            double toX = start.x + p.wantedX;
            double toY = start.y + p.wantedY;
            double toZ = start.z + p.wantedZ;
            dx = (faces & PlayerPhysics.FACE_X) != 0 ? outside(x, start.x, p.x, toX) : Math.min(dx, Math.abs(x - toX));
            dz = (faces & PlayerPhysics.FACE_Z) != 0 ? outside(z, start.z, p.z, toZ) : Math.min(dz, Math.abs(z - toZ));
            if ((faces & (PlayerPhysics.FACE_FEET | PlayerPhysics.FACE_HEAD)) == 0) {
                dy = Math.min(dy, Math.abs(y - toY));
            } else {
                dy = outside(y, start.y, p.y, toY);
                if ((faces & PlayerPhysics.FACE_FEET) != 0) {
                    dy = Math.min(dy, outside(y, start.y, p.y, start.y + PlayerPhysics.STEP_HEIGHT));
                }
            }
        }
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** How far {@code v} is outside the span of {@code a}, {@code b} and {@code c}. */
    private static double outside(double v, double a, double b, double c) {
        double low = Math.min(a, Math.min(b, c));
        double high = Math.max(a, Math.max(b, c));
        return v < low ? low - v : v > high ? v - high : 0.0D;
    }

    /**
     * How close any input that keeps every one of the tick's {@link #rules} ends to the sent position, over every start
     * {@link #search} tries (Depth Strider, on-ground, velocity, attack slowdowns, sine tables, attribute and effect
     * alternatives); the closest tick is left in {@link #allowed}. {@link #start} is left as the chosen tick set it.
     * Runs only on a tick whose chosen input breaks a rule (hardly ever for legit play).
     */
    private double allowedOnly(BlockStates w, Tick t, int striderFrom, int striderTo, boolean otherGround,
            boolean stateGround, boolean mayJump) {
        double min = Double.MAX_VALUE;
        boolean still = (rules & InputRule.WINDOW.bit()) != 0;
        boolean walk = (rules & InputRule.SNEAK.bit()) != 0;
        boolean used = (rules & InputRule.ITEM.bit()) != 0;
        int slowed = (rules & InputRule.HIT.bit()) != 0 ? 1 : 0;
        boolean ground = start.onGround;
        int strider = start.depthStrider;
        int eff = effCombo;
        boolean sprinting = start.sprinting;
        boolean airSprinting = start.airSprinting;
        start.sprinting = sprinting && !walk;
        trial.recall();
        search:
        for (int ds = striderFrom; ds <= striderTo; ds++) {
            if (otherStrider(t, ds)) {
                continue;
            }
            start.depthStrider = ds;
            for (int g = 0; g <= (otherGround ? 1 : 0); g++) {
                start.onGround = g == 0 ? stateGround
                        : t.setbackGround == SETBACK_GROUND ? !stateGround : lastReportedGround;
                for (int v = 0; v <= 1 + t.velAlts; v++) {
                    boolean vel = v >= 1;
                    if (vel ? t.velocity == 0 : t.velocity == 2) {
                        continue;
                    }
                    velCand = vel ? v - 1 : 0;
                    for (int k = slowed; k <= Math.min(t.attacks, MAX_SLOWDOWNS); k++) {
                        for (int m = 0; m <= 2; m++) {
                            // Two speeds: the attribute's either (speedEither), or walking after either sprint state.
                            for (int sp = 0; sp <= (walk || t.speedEither ? 1 : 0); sp++) {
                                start.airSprinting = walk && sp == 1 ? !airSprinting : airSprinting;
                                boolean sprintSpeed = !walk && (sp == 0 ? t.sprinting : !t.sprinting);
                                for (int u = 0; u <= (t.itemUse == 2 && !used ? 1 : 0); u++) {
                                    boolean item = used || (t.itemUse == 2 ? u == 0 : t.itemUse == 1);
                                    for (int e = 0; e < effects(t); e++) {
                                        effCombo = e;
                                        for (int j = 0; j <= (still ? NO_JUMP : jumpKeys(mayJump)); j++) {
                                            if (j == NO_JUMP && e != 0 && jumpOnly(t, e)) {
                                                continue;
                                            }
                                            for (int keys = 0; keys < 9; keys++) {
                                                if (!keysAllowed(keys)) {
                                                    continue;
                                                }
                                                run(w, t, trial, vel, k, m, sprintSpeed, item, j, keys);
                                                // Where a block not known may have stopped it, it is no proof.
                                                double score = trial.uncertain ? 0.0D : reach(trial, t.x, t.y, t.z, faces);
                                                if (score < min) {
                                                    min = score;
                                                    allowed.copyFrom(trial);
                                                    if (min <= tolerance) {
                                                        // Explained by an allowed input: nothing to judge.
                                                        break search;
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        trial.forget();
        start.onGround = ground;
        start.depthStrider = strider;
        start.sprinting = sprinting;
        start.airSprinting = airSprinting;
        effCombo = eff;
        velCand = 0;
        return min;
    }

    /** Whether the tick's {@link #rules} allow these movement keys. */
    private boolean keysAllowed(int keys) {
        boolean forward = FORWARD[keys] == 1;
        return !((rules & InputRule.WINDOW.bit()) != 0 && keys != 0
                || (rules & InputRule.FORWARD.bit()) != 0 && !forward
                || (rules & InputRule.STOP.bit()) != 0 && forward);
    }

    /**
     * Whether an input touches something not known on its way, the ones {@link #search} cut before their move included:
     * what they would have met is only looked up when a verdict hangs on it. Only those whose move, cut short or up a
     * step, may end within {@code reach} of the client's position.
     */
    private boolean meetsUnknown(BlockStates w, Tick t, double reach, int striderFrom, int striderTo,
            boolean otherGround, boolean stateGround, boolean mayJump) {
        boolean ground = start.onGround;
        int strider = start.depthStrider;
        int eff = effCombo;
        boolean uncertain = false;
        for (int ds = striderFrom; ds <= striderTo && !uncertain; ds++) {
            start.depthStrider = ds;
            for (int g = 0; g <= (otherGround ? 1 : 0) && !uncertain; g++) {
                start.onGround = g == 0 ? stateGround
                        : t.setbackGround == SETBACK_GROUND ? !stateGround : lastReportedGround;
                uncertain = meetsUnknown(w, t, reach, mayJump);
            }
        }
        start.onGround = ground;
        start.depthStrider = strider;
        effCombo = eff;
        velCand = 0;
        return uncertain;
    }

    private boolean meetsUnknown(BlockStates w, Tick t, double reach, boolean mayJump) {
        for (int v = t.velocity == 2 ? 1 : 0; v <= (t.velocity == 0 ? 0 : 1 + t.velAlts); v++) {
            velCand = Math.max(0, v - 1);
            for (int k = 0; k <= Math.min(t.attacks, MAX_SLOWDOWNS); k++) {
                for (int s = 0; s <= (t.speedEither ? 1 : 0); s++) {
                    for (int e = 0; e < effects(t); e++) {
                        effCombo = e;
                        for (int u = 0; u <= (t.itemUse == 2 ? 1 : 0); u++) {
                            boolean item = t.itemUse == 2 ? u == 0 : t.itemUse == 1;
                            for (int j = 0; j <= jumpKeys(mayJump); j++) {
                                for (int keys = 0; keys < 9; keys++) {
                                    aim(trial, t, reach);
                                    run(w, t, trial, v > 0, k, preferTrig, (s == 0) == t.sprinting, item, j, keys);
                                    trial.aimReach = Double.MAX_VALUE;
                                    if (trial.uncertain && !trial.cut) {
                                        return true;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    /** A liquid (or a block not known) overlapping the player's box grown by {@code margin} (a face touching is not). */
    private static boolean liquidWithin(BlockStates w, PlayerPhysics p, double margin) {
        int x0 = PlayerPhysics.floor(p.x - PlayerPhysics.HALF_WIDTH - margin);
        int x1 = PlayerPhysics.floor(p.x + PlayerPhysics.HALF_WIDTH + margin - 1.0E-7D);
        int y0 = PlayerPhysics.floor(p.y - margin);
        int y1 = PlayerPhysics.floor(p.y + PlayerPhysics.HEIGHT + margin - 1.0E-7D);
        int z0 = PlayerPhysics.floor(p.z - PlayerPhysics.HALF_WIDTH - margin);
        int z1 = PlayerPhysics.floor(p.z + PlayerPhysics.HALF_WIDTH + margin - 1.0E-7D);
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    int s = w.state(x, y, z);
                    int id = s >>> 4;
                    if (s == BlockStates.UNKNOWN || (id >= 8 && id <= 11)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 1.14+: a ladder or vine in or right around the box (or a block not known there). The jump key then lifts the
     * player on it after the move ({@code (horizontalCollision || jumping) && onClimbable()}), in the air too. A move
     * of more than a block (a strong knockback) may end on one the start is not near.
     */
    private static boolean climbJump(BlockStates w, PlayerPhysics p, Tick t) {
        if (w.protocol() < Protocols.V1_14) {
            return false;
        }
        return climbNear(w, p.x, p.y, p.z)
                || t.exact && !within(t.x - p.x, t.y - p.y, t.z - p.z, 1.0D) && climbNear(w, t.x, t.y, t.z);
    }

    /**
     * 1.14+ on the ground beside or on a ladder or vine: the jump key held within 10 ticks of the last jump (a low
     * ceiling) does not jump, but climbs. In the air the jump key never jumps, so there it is the same as {@link #JUMP}.
     */
    private boolean heldClimbs(BlockStates w) {
        return w.protocol() >= Protocols.V1_14 && (start.onGround || lastReportedGround)
                && climbNear(w, start.x, start.y, start.z);
    }

    /** The last jump key {@link #search} and the runs after it try, from {@link #NO_JUMP}. */
    private int jumpKeys(boolean mayJump) {
        return !mayJump ? NO_JUMP : jumpHeld ? HELD : JUMP;
    }

    private static boolean climbNear(BlockStates w, double x, double y, double z) {
        int x0 = PlayerPhysics.floor(x - 1.0D);
        int x1 = PlayerPhysics.floor(x + 1.0D);
        int y0 = PlayerPhysics.floor(y - 1.0D);
        int y1 = PlayerPhysics.floor(y + 2.0D);
        int z0 = PlayerPhysics.floor(z - 1.0D);
        int z1 = PlayerPhysics.floor(z + 1.0D);
        for (int bx = x0; bx <= x1; bx++) {
            for (int by = y0; by <= y1; by++) {
                for (int bz = z0; bz <= z1; bz++) {
                    int s = w.state(bx, by, bz);
                    int id = (s & ~(BlockStates.OR_AIR | BlockStates.OR_STATE)) >>> 4;
                    if (s == BlockStates.UNKNOWN || (s & BlockStates.OR_STATE) != 0 || id == 65 || id == 106) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * True if no other input can end where {@link #trial} just landed and leave another state: a known start on open
     * flat ground ({@link #PLAIN_FLOOR}), its floor under every cell any input reaches and nothing at body height
     * there. The floor then only takes the fall, the same for every input without a jump; a jump leaves the floor by
     * 0.2 at least; and no wall, step or edge hides a difference between two horizontal moves. Not with a velocity
     * that may have been taken (whether it was is asked for too), a dug block or a piston.
     */
    private boolean floorDecides(BlockStates w, Tick t) {
        if (everyInput || !trial.floorOnly || trial.flying || !start.onGround || start.inWeb || start.y != trial.y
                || t.velocity != 0 || t.setbackGround != 0 || curVariant >= 0 || curStart < 0
                || settle < SETTLED && startsKept == 0 || posSlack != 0.0D) {
            return false;
        }
        int floorY = PlayerPhysics.floor(start.y) - 1;
        if (start.y != floorY + 1) {
            return false;
        }
        double reach = Math.sqrt(start.motionX * start.motionX + start.motionZ * start.motionZ)
                + inputReach(t) + LANDED;
        int x0 = PlayerPhysics.floor(start.x - PlayerPhysics.HALF_WIDTH - reach);
        int x1 = PlayerPhysics.floor(start.x + PlayerPhysics.HALF_WIDTH + reach);
        int z0 = PlayerPhysics.floor(start.z - PlayerPhysics.HALF_WIDTH - reach);
        int z1 = PlayerPhysics.floor(start.z + PlayerPhysics.HALF_WIDTH + reach);
        return (x1 - x0 + 1) * (z1 - z0 + 1) <= 16
                && openGround(w, floorY, x0, x1, z0, z1, floorY + 2) && dig.touched == 0 && dig.shared == 0;
    }

    /** The farthest an input moves the player beyond its motion: the acceleration and a sprint jump's push. */
    private static double inputReach(Tick t) {
        float speed = Math.max(Math.max(t.walkSpeed, t.sprintSpeed), Math.max(t.altWalkSpeed, t.altSprintSpeed));
        // Ground acceleration is at most 1.0000001 x the speed (slipperiness 0.6 is the lowest); a flight's is 2 x its.
        return Math.max(speed * 1.0001D, 2.0D * t.flySpeed) + 0.2D;
    }

    private final BoxList edgeBoxes = new BoxList();

    /**
     * True if a block's box at body height has a side within {@code slack} of a side of {@link #start}'s box (or a
     * block there is not known): moves from starts within the slack may be clipped by it differently.
     */
    private boolean edgeWithinSlack(BlockStates w, double slack) {
        double minX = start.x - PlayerPhysics.HALF_WIDTH;
        double maxX = start.x + PlayerPhysics.HALF_WIDTH;
        double minY = start.y;
        double maxY = start.y + PlayerPhysics.HEIGHT;
        double minZ = start.z - PlayerPhysics.HALF_WIDTH;
        double maxZ = start.z + PlayerPhysics.HALF_WIDTH;
        int x0 = PlayerPhysics.floor(minX - slack);
        int x1 = PlayerPhysics.floor(maxX + slack);
        int y0 = PlayerPhysics.floor(minY - slack) - 1;
        int y1 = PlayerPhysics.floor(maxY + slack);
        int z0 = PlayerPhysics.floor(minZ - slack);
        int z1 = PlayerPhysics.floor(maxZ + slack);
        if ((x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 64) {
            return true;
        }
        BoxList boxes = edgeBoxes;
        boxes.clear();
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    BlockShapes.collect(w, x, y, z, minX - slack, minY - slack, minZ - slack, maxX + slack,
                            maxY + slack, maxZ + slack, boxes);
                }
            }
        }
        if (boxes.uncertain()) {
            return true;
        }
        for (int i = 0; i < boxes.size(); i++) {
            // Per axis: the gap between the boxes (negative: how deep they overlap).
            double gx = Math.max(boxes.minX(i) - maxX, minX - boxes.maxX(i));
            double gy = Math.max(boxes.minY(i) - maxY, minY - boxes.maxY(i));
            double gz = Math.max(boxes.minZ(i) - maxZ, minZ - boxes.maxZ(i));
            // At body height (not the floor stood on, not a ceiling), and a side within the slack: whether a move
            // along the other axis meets it depends on where in the slack the start is.
            if (gy < 0.0D && Math.max(gx, gz) <= slack && (Math.abs(gx) <= slack || Math.abs(gz) <= slack)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A liquid in or right around the box: the next tick may start in it, or (1.14-1.15) in the lava the last move
     * touched, wherever a teleport put the player since.
     */
    private static boolean nearLiquid(BlockStates w, PlayerPhysics p) {
        if ((p.body & PlayerPhysics.TOUCHED_LAVA) != 0) {
            return true;
        }
        int x0 = PlayerPhysics.floor(p.x - 1.0D);
        int x1 = PlayerPhysics.floor(p.x + 1.0D);
        int y0 = PlayerPhysics.floor(p.y - 1.0D);
        int y1 = PlayerPhysics.floor(p.y + 2.0D);
        int z0 = PlayerPhysics.floor(p.z - 1.0D);
        int z1 = PlayerPhysics.floor(p.z + 1.0D);
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    int s = w.state(x, y, z);
                    int id = s >>> 4;
                    if (s == BlockStates.UNKNOWN || (id >= 8 && id <= 11)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Distance to the sent position, or for an omitted one how far beyond the 0.03 sphere the prediction ends. Plus
     * {@link #GROUND_TIE} if the prediction's on-ground differs from the client's: of two ticks that end in the same
     * place (a jump into a step lands where the step does, but in the air) the one the client reports is followed.
     */
    private double score(Tick t, PlayerPhysics p) {
        double tie = p.onGround == t.onGround ? 0.0D : groundTie;
        if (t.exact) {
            double dx = t.x - p.x;
            double dy = t.y - p.y;
            double dz = t.z - p.z;
            return Math.sqrt(dx * dx + dy * dy + dz * dz) + tie;
        }
        double d = fromSent(p.x, p.y, p.z);
        if (answerGap > 0.0D && d <= omit * omit && !within(p.x - sentX, p.y - sentY, p.z - sentZ, omit)) {
            // Only near the teleport's place: after one that ends near the last sent position.
            return ANSWER_TIE + tie;
        }
        return (d <= omit * omit ? 0.0D : Math.sqrt(d) - omit) + tie;
    }

    /**
     * Points on the unit sphere: eight around, one above and one below, then the eight halfway up and the eight halfway
     * down. x at {@code d}, y and z in the same row.
     */
    private static final double[] AROUND_X = new double[26];
    private static final double[] AROUND_Y = new double[26];
    private static final double[] AROUND_Z = new double[26];
    private static final int ABOVE = 8;
    private static final int BELOW = 9;
    private static final int HALFWAY = 10;

    static {
        double half = Math.sqrt(0.5D);
        double[] circle = {1.0D, half, 0.0D, -half, -1.0D, -half, 0.0D, half};
        for (int a = 0; a < 8; a++) {
            for (int up = 0; up < 3; up++) {
                int d = up == 0 ? a : HALFWAY + a + 8 * (up - 1);
                double flat = up == 0 ? 1.0D : half;
                AROUND_X[d] = flat * circle[a];
                AROUND_Y[d] = up == 0 ? 0.0D : up == 1 ? half : -half;
                AROUND_Z[d] = flat * circle[(a + 6) % 8];
            }
        }
        AROUND_Y[ABOVE] = 1.0D;
        AROUND_Y[BELOW] = -1.0D;
    }

    /**
     * True if every start within the slack meets the same blocks on its way to {@link #best} or to the client's
     * position: each layer of cells there is either open or plain full cubes throughout. The usual place, looked at in
     * one pass.
     */
    private boolean alike(BlockStates w, Tick t) {
        double m = posSlack + motionSlack + LANDED;
        double side = PlayerPhysics.HALF_WIDTH + m;
        double tx = t.exact ? t.x : sentX;
        double ty = t.exact ? t.y : sentY;
        double tz = t.exact ? t.z : sentZ;
        int x0 = PlayerPhysics.floor(Math.min(start.x, Math.min(best.x, tx)) - side);
        int x1 = PlayerPhysics.floor(Math.max(start.x, Math.max(best.x, tx)) + side);
        int z0 = PlayerPhysics.floor(Math.min(start.z, Math.min(best.z, tz)) - side);
        int z1 = PlayerPhysics.floor(Math.max(start.z, Math.max(best.z, tz)) + side);
        int y0 = PlayerPhysics.floor(Math.min(start.y, Math.min(best.y, ty)) - m) - 1;
        int y1 = PlayerPhysics.floor(Math.max(start.y + Math.max(best.wantedY, 0.0D), Math.max(best.y, ty)) + m
                + PlayerPhysics.HEIGHT);
        if (x1 - x0 > 7 || z1 - z0 > 7 || y1 - y0 > 7 || (x1 - x0 + 1) * (z1 - z0 + 1) > 16) {
            return false;
        }
        for (int y = y0; y <= y1; y++) {
            int layer = -1;
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    int s = w.state(x, y, z);
                    int id = s >>> 4;
                    if (s < 0 || id > 255 || y == y0 && w.borderWall(x, z) != 0) {
                        return false;
                    }
                    int kind = OPEN[id] ? 0 : PLAIN_FLOOR[id] && BlockShapes.fullCube(id, w.protocol()) ? 1 : 2;
                    if (kind == 2 || layer >= 0 && kind != layer) {
                        return false;
                    }
                    layer = kind;
                }
            }
        }
        return true;
    }

    /** How many moves {@link #shiftedStart} may play at once, and how many more it gets each tick. */
    private static final int SHIFT_RUNS = 4_000;
    private static final int SHIFT_RUNS_PER_TICK = 40;
    /**
     * What is left of them. A client chooses when its ticks need the search (it stands still, then moves too far beside
     * a block): one that does so all the time costs this much, and such ticks are not judged once they are used up.
     */
    private int shiftRuns = SHIFT_RUNS;

    /** How much longer than its own a move can be from a start beside it: off ice, or pushed out of a block. */
    private static final double SHIFT_LONGER = 0.25D;
    /** How much higher: up a step (0.6), or out of a liquid (0.3). */
    private static final double SHIFT_HIGHER = 0.65D;

    /**
     * True if some start within {@link #posSlack} of {@link #start}, with a motion within {@link #motionSlack} of
     * {@code (mx, my, mz)}, explains the client's position with any input {@link #search} tries: {@link #start},
     * {@link #best} and the chosen input then become that one. In open space that is what the tolerance allows, and this
     * finds nothing more: position, motion and miss share it. It matters where the two sides of the slack are not alike
     * (a wall, a step, a floor edge under a sneak, ice, a ladder, a cobweb, a block that pushes the player out): from
     * each of ten starts around the edge of the slack, without and with the motion that way, the input is played, and
     * where it moves otherwise than from the middle, played again from the start that its miss asks for. No start inside
     * a block the closest one is outside of: the client was never there, and a move out of a block meets nothing; the one
     * against its side stands for it (a client that stopped just short of a step). Beside such a block the starts halfway
     * up and down count too: over its edge, or under it. So do those that move to a floor or a ceiling: the one straight
     * below may fall past its edge.
     */
    private boolean shiftedStart(BlockStates w, Tick t, int striderFrom, int striderTo, boolean otherGround,
            boolean stateGround, boolean mayJump) {
        boolean moved = start.motionX != state.motionX || start.motionY != state.motionY
                || start.motionZ != state.motionZ;
        boolean found = false;
        shiftUnknown = false;
        for (int a = 0; a < (dig.touched > 0 ? 2 : 1) && !found; a++) {
            // A block the client may have broken itself: with it there, and gone.
            dig.air = bestAir != (a == 1);
            found = shiftedStart(w, t, start.motionX, start.motionY, start.motionZ, striderFrom, striderTo,
                    otherGround, stateGround, mayJump)
                    || moved && shiftedStart(w, t, state.motionX, state.motionY, state.motionZ, striderFrom, striderTo,
                    otherGround, stateGround, mayJump);
        }
        dig.air = bestAir;
        if (found) {
            // Followed from there.
            tieEndCount = 0;
            tieOverflow = false;
            lastKeys = bestKeys;
            lastItem = bestItem;
            predictedX = best.x;
            predictedY = best.y;
            predictedZ = best.z;
        }
        return found;
    }

    /** {@link #shiftedStart} around one motion. */
    private boolean shiftedStart(BlockStates w, Tick t, double mx, double my, double mz, int striderFrom, int striderTo,
            boolean otherGround, boolean stateGround, boolean mayJump) {
        boolean ground = start.onGround;
        int strider = start.depthStrider;
        int eff = effCombo;
        double ownX = start.motionX;
        double ownY = start.motionY;
        double ownZ = start.motionZ;
        boolean web = start.inWeb;
        shiftX = start.x;
        shiftY = start.y;
        shiftZ = start.z;
        shiftMotionX = mx;
        shiftMotionY = my;
        shiftMotionZ = mz;
        middle.recall();
        shiftInBlock = !boxFree(w);
        shiftWeb = start.webNear(w, posSlack + LANDED);
        shiftSides = 0;
        shiftWalls = 0;
        for (int a = 0; a < AROUND_X.length; a++) {
            place(w, posSlack * AROUND_X[a], posSlack * AROUND_Y[a], posSlack * AROUND_Z[a], 0.0D, 0.0D, 0.0D);
            if (a >= HALFWAY && (shiftSides & 1 << (a - HALFWAY & 7)) != 0
                    && (shiftSides & 1 << (a < HALFWAY + 8 ? ABOVE : BELOW)) != 0
                    && start.sweepFree(w, start.x, start.y + (a < HALFWAY + 8 ? Math.max(0.0D, my + motionSlack)
                            : Math.min(0.0D, my - motionSlack)), start.z, -LANDED)) {
                continue; // no block's edge between the two it lies between, nor a floor or ceiling it moves to
            }
            if (shiftInBlock || boxFree(w)) {
                shiftSides |= 1 << a;
            } else if (a < ABOVE) {
                start.x = shiftX;
                start.z = shiftZ;
                start.slide(w, posSlack * AROUND_X[a], posSlack * AROUND_Z[a]);
                boolean known = boxFree(w);
                shiftWalls |= 1 << (known ? a : a + ABOVE);
                wallX[a] = known ? start.x - shiftX : 0.0D;
                wallZ[a] = known ? start.z - shiftZ : 0.0D;
            }
        }
        for (int ds = striderFrom; ds <= striderTo; ds++) {
            if (otherStrider(t, ds)) {
                continue;
            }
            start.depthStrider = ds;
            for (int g = 0; g <= (otherGround ? 1 : 0); g++) {
                start.onGround = g == 0 ? stateGround
                        : t.setbackGround == SETBACK_GROUND ? !stateGround : lastReportedGround;
                if (explained(w, t, mayJump)) {
                    velCand = 0;
                    return true;
                }
            }
        }
        shiftWeb = false;
        start.x = shiftX;
        start.y = shiftY;
        start.z = shiftZ;
        start.motionX = ownX;
        start.motionY = ownY;
        start.motionZ = ownZ;
        start.inWeb = web;
        start.onGround = ground;
        start.depthStrider = strider;
        effCombo = eff;
        velCand = 0;
        return false;
    }

    // The middle of the starts shiftedStart tries, their motion, the sides that are not inside a block (bits), those of
    // the first eight that are and how far that way its side is (or, eight bits on, those in a block that is not known),
    // and whether the middle is inside one; a cobweb near them: the one a start stands in caught the client. Whether a
    // start that reaches the client met a block that is not known.
    private double shiftX;
    private double shiftY;
    private double shiftZ;
    private double shiftMotionX;
    private double shiftMotionY;
    private double shiftMotionZ;
    private int shiftSides;
    private int shiftWalls;
    private final double[] wallX = new double[ABOVE];
    private final double[] wallZ = new double[ABOVE];
    private boolean shiftInBlock;
    private boolean shiftUnknown;
    private boolean shiftWeb;

    /** {@link #start} moved from the middle by {@code (dx, dy, dz)}, with {@code (kx, ky, kz)} more motion. */
    private void place(BlockStates w, double dx, double dy, double dz, double kx, double ky, double kz) {
        start.x = shiftX + dx;
        start.y = shiftY + dy;
        start.z = shiftZ + dz;
        start.motionX = shiftMotionX + kx;
        start.motionY = shiftMotionY + ky;
        start.motionZ = shiftMotionZ + kz;
        if (shiftWeb) {
            int web = start.webAt(w);
            start.inWeb = web < 0 ? start.inWeb : web == 1;
        }
    }

    /** No block within the box at {@link #start} (one it only touches does not count). */
    private boolean boxFree(BlockStates w) {
        return start.sweepFree(w, start.x, start.y, start.z, -LANDED);
    }

    /** The start and input that explained the tick ({@link #shiftedStart}) become the chosen ones. */
    private boolean adopt(Tick t, boolean vel, int slowdowns, boolean sprintSpeed, boolean item, int jump, int keys) {
        best.copyFrom(trial);
        usedVelocity = vel;
        idleTook = false;
        usedCand = velCand;
        tieMask |= 1 << (vel ? velCand + 1 : 0);
        bestKeys = keys;
        bestJump = jump == JUMP;
        bestJumpKey = jump;
        bestItem = item || t.itemUse == 2 && keys == 0;
        playedItem = bestItem;
        bestSlowdowns = slowdowns;
        bestSprintSpeed = sprintSpeed;
        bestEffCombo = effCombo;
        bestStartGround = start.onGround;
        bestStartWeb = start.inWeb;
        bestAir = dig.air;
        return true;
    }

    /** {@link #shiftedStart} with the on-ground and the Depth Strider level of {@link #start}: every input. */
    private boolean explained(BlockStates w, Tick t, boolean mayJump) {
        for (int v = 0; v <= 1 + t.velAlts; v++) {
            boolean vel = v >= 1;
            if (vel ? t.velocity == 0 : t.velocity == 2) {
                continue;
            }
            velCand = vel ? v - 1 : 0;
            for (int k = 0; k <= Math.min(t.attacks, MAX_SLOWDOWNS); k++) {
                for (int sp = 0; sp <= (t.speedEither ? 1 : 0); sp++) {
                    boolean sprintSpeed = sp == 0 ? t.sprinting : !t.sprinting;
                    for (int e = 0; e < effects(t); e++) {
                        effCombo = e;
                        for (int u = 0; u <= (t.itemUse == 2 ? 1 : 0); u++) {
                            boolean item = t.itemUse == 2 ? u == 0 : t.itemUse == 1;
                            for (int j = 0; j <= jumpKeys(mayJump); j++) {
                                if (j == 0 && e != 0 && jumpOnly(t, e)) {
                                    continue;
                                }
                                for (int keys = 0; keys < 9; keys++) {
                                    if (explained(w, t, vel, k, sprintSpeed, item, j, keys)) {
                                        return adopt(t, vel, k, sprintSpeed, item, j, keys);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    /** The next tick of {@code p} matters only if it ends within {@code reach} of where the client may be. */
    private void aim(PlayerPhysics p, Tick t, double reach) {
        p.aimX = t.exact ? t.x : sentX;
        p.aimY = t.exact ? t.y : sentY;
        p.aimZ = t.exact ? t.z : sentZ;
        p.aimReach = t.exact ? reach : reach + omit + answerGap;
    }

    // The way from where a tick ends to the nearest place the client may be in ({@link #gap}).
    private double gapX;
    private double gapY;
    private double gapZ;

    /** How far {@code p} ends from the client's position, or from the 0.03 around the last one of a tick without any. */
    private double gap(Tick t, PlayerPhysics p) {
        boolean answer = !t.exact && answerGap > 0.0D
                && toAnswer(p.x, p.y, p.z) < fromSent(p.x, p.y, p.z) + LANDED;
        gapX = (t.exact ? t.x : answer ? answerX : sentX) - p.x;
        gapY = (t.exact ? t.y : answer ? answerY : sentY) - p.y;
        gapZ = (t.exact ? t.z : answer ? answerZ : sentZ) - p.z;
        double d = Math.sqrt(gapX * gapX + gapY * gapY + gapZ * gapZ);
        if (t.exact) {
            return d;
        }
        double beyond = Math.max(0.0D, d - omit);
        double part = beyond == 0.0D ? 0.0D : beyond / d;
        gapX *= part;
        gapY *= part;
        gapZ *= part;
        return beyond;
    }

    /** {@link #shiftedStart} with one input; {@link #start} and {@link #trial} are then the start and the tick. */
    private boolean explained(BlockStates w, Tick t, boolean vel, int k, boolean sprintSpeed, boolean item, int j,
            int keys) {
        if (shiftRuns <= 0 || spent()) {
            return false;
        }
        shiftRuns--;
        place(w, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D);
        // A cobweb or a push out of a block turns the move in the middle, maybe not beside it; so does a ladder.
        aim(middle, t, cutsMoves && !shiftWeb && !shiftInBlock
                ? 2.0D * (posSlack + motionSlack) + tolerance + SHIFT_LONGER : Double.MAX_VALUE);
        run(w, t, middle, vel, k, preferTrig, sprintSpeed, item, j, keys);
        middle.aimReach = Double.MAX_VALUE;
        if (middle.cut) {
            if (!middle.onLadder) {
                return false;
            }
            run(w, t, middle, vel, k, preferTrig, sprintSpeed, item, j, keys);
        }
        place(w, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D);
        gap(t, start);
        double wayX = gapX;
        double wayY = gapY;
        double wayZ = gapZ;
        double longest = middle.freeH;
        double highest = Math.abs(middle.wantedY);
        if (shiftWeb || middle.onLadder) {
            // Caught or held in the middle, maybe not beside it.
            longest += Math.sqrt(shiftMotionX * shiftMotionX + shiftMotionZ * shiftMotionZ);
            highest += Math.abs(shiftMotionY);
            if (vel) {
                double vx = velCand == 0 ? t.velX : t.altX[velCand - 1];
                double vy = velCand == 0 ? t.velY : t.altY[velCand - 1];
                double vz = velCand == 0 ? t.velZ : t.altZ[velCand - 1];
                longest += Math.sqrt(vx * vx + vz * vz);
                highest += Math.abs(vy);
            }
        }
        if (Math.sqrt(wayX * wayX + wayZ * wayZ) > longest + tolerance + SHIFT_LONGER
                || Math.abs(wayY) > highest + tolerance + SHIFT_HIGHER) {
            return false;
        }
        double moveX = middle.x - shiftX;
        double moveY = middle.y - shiftY;
        double moveZ = middle.z - shiftZ;
        for (int d = posSlack > 0.0D ? 0 : AROUND_X.length; d < 2 * AROUND_X.length; d++) {
            int a = d % AROUND_X.length;
            boolean unknown = a < ABOVE && (shiftWalls & 1 << a + ABOVE) != 0;
            boolean wall = unknown || a < ABOVE && (shiftWalls & 1 << a) != 0;
            if (!wall && (shiftSides & 1 << a) == 0) {
                continue;
            }
            if (spent()) {
                return false;
            }
            // The second time around with the motion the client can have had that way as well.
            double hidden = d < AROUND_X.length ? 0.0D : unknown ? posSlack + motionSlack : motionSlack;
            double sx = wall ? wallX[a] : posSlack * AROUND_X[a];
            double sy = posSlack * AROUND_Y[a];
            double sz = wall ? wallZ[a] : posSlack * AROUND_Z[a];
            double ax = hidden * AROUND_X[a];
            double ay = hidden * AROUND_Y[a];
            double az = hidden * AROUND_Z[a];
            shiftRuns--;
            place(w, sx, sy, sz, ax, ay, az);
            aim(trial, t, cutsMoves ? posSlack + hidden + tolerance + LANDED : Double.MAX_VALUE);
            run(w, t, trial, vel, k, preferTrig, sprintSpeed, item, j, keys);
            if (trial.uncertain && !cutsMoves) {
                // Only a start that may reach the client.
                aim(trial, t, posSlack + hidden + tolerance + LANDED);
                run(w, t, trial, vel, k, preferTrig, sprintSpeed, item, j, keys);
            }
            trial.aimReach = Double.MAX_VALUE;
            if (trial.cut) {
                continue;
            }
            shiftUnknown |= trial.uncertain;
            if (within(trial.x - start.x - moveX - ax, trial.y - start.y - moveY - ay, trial.z - start.z - moveZ - az,
                    JUMP_LANDED)) {
                continue;
            }
            double miss = gap(t, trial);
            if (posSlack + hidden + miss <= tolerance) {
                return true;
            }
            if (miss > posSlack + hidden + tolerance) {
                continue;
            }
            // The same start, with the motion that lands.
            ax += gapX;
            ay += gapY;
            az += gapZ;
            double used = posSlack + Math.sqrt(ax * ax + ay * ay + az * az);
            if (used <= tolerance) {
                shiftRuns--;
                place(w, sx, sy, sz, ax, ay, az);
                run(w, t, trial, vel, k, preferTrig, sprintSpeed, item, j, keys);
                if (used + gap(t, trial) <= tolerance) {
                    return true;
                }
            }
            // The nearest start that lands, with a motion only for what lies beyond the slack.
            ax += sx;
            ay += sy;
            az += sz;
            used = Math.sqrt(ax * ax + ay * ay + az * az);
            if (used <= tolerance) {
                double near = used <= posSlack ? 1.0D : posSlack / used;
                double rest = 1.0D - near;
                shiftRuns--;
                place(w, ax * near, ay * near, az * near, ax * rest, ay * rest, az * rest);
                run(w, t, trial, vel, k, preferTrig, sprintSpeed, item, j, keys);
                if (used + gap(t, trial) <= tolerance && (shiftInBlock || boxFree(w))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * True if the move from {@link #start} to {@link #best} ran over flat open ground for every start within the
     * slack: the floor under the swept box, grown by the slack on each side, is plain full cubes (see
     * {@link #PLAIN_FLOOR}) whose top is where the player stands, and every cell above it up to the head is air or a
     * plant without a box or an effect.
     */
    private boolean openFloor(BlockStates w) {
        double m = posSlack + motionSlack + LANDED;
        int floorY = PlayerPhysics.floor(best.y) - 1;
        if (best.y != floorY + 1) {
            return false;
        }
        int x0 = PlayerPhysics.floor(Math.min(start.x, best.x) - PlayerPhysics.HALF_WIDTH - m);
        int x1 = PlayerPhysics.floor(Math.max(start.x, best.x) + PlayerPhysics.HALF_WIDTH + m);
        int z0 = PlayerPhysics.floor(Math.min(start.z, best.z) - PlayerPhysics.HALF_WIDTH - m);
        int z1 = PlayerPhysics.floor(Math.max(start.z, best.z) + PlayerPhysics.HALF_WIDTH + m);
        int y1 = PlayerPhysics.floor(Math.max(start.y, best.y) + posSlack + PlayerPhysics.HEIGHT);
        return (x1 - x0 + 1) * (z1 - z0 + 1) <= 16 && openGround(w, floorY, x0, x1, z0, z1, y1);
    }

    /** Flat open ground (see {@link #openFloor}) under {@link #state} and every place within {@link #posSlack} of it. */
    private boolean plainFloorUnder(BlockStates w) {
        double r = PlayerPhysics.HALF_WIDTH + posSlack;
        int floorY = PlayerPhysics.floor(state.y) - 1;
        return state.y == floorY + 1 && openGround(w, floorY, PlayerPhysics.floor(state.x - r),
                PlayerPhysics.floor(state.x + r), PlayerPhysics.floor(state.z - r), PlayerPhysics.floor(state.z + r),
                PlayerPhysics.floor(state.y + posSlack + PlayerPhysics.HEIGHT));
    }

    /** Plain full cubes at {@code floorY} in every column, and only air or plants above them up to {@code y1}. */
    private static boolean openGround(BlockStates w, int floorY, int x0, int x1, int z0, int z1, int y1) {
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                if (w.borderWall(x, z) != 0) {
                    return false;
                }
                int f = w.state(x, floorY, z);
                if (f < 0 || !PLAIN_FLOOR[f >>> 4] || !BlockShapes.fullCube(f >>> 4, w.protocol())) {
                    return false;
                }
                for (int y = floorY + 1; y <= y1; y++) {
                    int s = w.state(x, y, z);
                    if (s != 0 && (s < 0 || !OPEN[s >>> 4])) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Full cubes with the default slipperiness (0.6) and no landing or walking effect: any mix of them is the same
     * floor to the movement code (not ice, packed ice, slime; soul sand is not a full cube).
     */
    private static final boolean[] PLAIN_FLOOR = new boolean[256];

    static {
        for (int id = 0; id < 256; id++) {
            PLAIN_FLOOR[id] = BlockShapes.fullCube(id) && id != 79 && id != 174 && id != 165;
        }
    }

    /** Blocks without a collision box or a movement effect (plants, torches, rails, redstone wire). */
    private static final boolean[] OPEN = new boolean[256];

    static {
        for (int id : new int[]{0, 6, 27, 28, 31, 32, 37, 38, 39, 40, 50, 55, 59, 66, 75, 76, 83, 141, 142, 157, 175}) {
            OPEN[id] = true;
        }
    }

    /**
     * A strict tick no legit input explains, in which an S12 may have arrived or up to
     * {@link #KNOCKBACK_TICKS} after one. Tries the same inputs with only a share of the knockback: the velocity's
     * horizontal and vertical parts scaled on their own ({@code motion = share x velocity}), the velocity ignored
     * altogether (once it was certainly applied), or in the ticks after, the start's motion scaled (a knockback cut a
     * few ticks late). Positions are linear in the share until a block clips them: the share is solved per axis from
     * shares 0 and 1 (and as a projection on x/z), then checked by running it. Found if one ends within the tolerance.
     */
    private void knockback(BlockStates w, Tick t, boolean mayJump) {
        boolean velocityTick = t.velocity != 0;
        knockbackTick = velocityTick ? 0 : sinceVelocity;
        knockbackExplosion = velocityTick && t.velocityAdds;
        int slowdowns = Math.min(t.attacks, MAX_SLOWDOWNS);
        velCand = 0;
        if (t.velocity == 2) {
            // Dropped: the inputs alone, with the motion the client had (the search had to apply it).
            for (int k = 0; k <= slowdowns; k++) {
                for (int j = 0; j <= jumpKeys(mayJump); j++) {
                    for (int keys = 0; keys < 9; keys++) {
                        run(w, t, trial, false, k, trigBefore, bestSprintSpeed, playedItem, j, keys);
                        if (distance(t, trial) <= tolerance) {
                            follow(t, trial);
                            knockbackFound = true;
                            knockbackIgnored = true;
                            knockbackH = 0.0D;
                            knockbackV = 0.0D;
                            usedVelocity = true;
                            usedCand = 0;
                            tieMask = 1 << 1;
                            return;
                        }
                    }
                }
            }
        }
        knockbackIgnored = false;
        double bestDist = Double.MAX_VALUE;
        int bestCand = 0;
        scaleStart = !velocityTick;
        // Each velocity the tick offered (the newest, then the older alternatives).
        for (int cand = 0; cand <= (velocityTick ? t.velAlts : 0); cand++) {
        velCand = cand;
        for (int k = 0; k <= slowdowns; k++) {
            for (int jump = NO_JUMP; jump <= jumpKeys(mayJump); jump++) {
                for (int keys = 0; keys < 9; keys++) {
                    scaleH = 0.0D;
                    scaleV = 0.0D;
                    run(w, t, trial, velocityTick, k, trigBefore, bestSprintSpeed, playedItem, jump, keys);
                    double x0 = trial.x;
                    double y0 = trial.y;
                    double z0 = trial.z;
                    scaleH = 1.0D;
                    scaleV = 1.0D;
                    run(w, t, trial, velocityTick, k, trigBefore, bestSprintSpeed, playedItem, jump, keys);
                    double ax = trial.x - x0;
                    double ay = trial.y - y0;
                    double az = trial.z - z0;
                    boolean infoX = Math.abs(ax) >= SHARE_BLIND;
                    boolean infoZ = Math.abs(az) >= SHARE_BLIND;
                    boolean infoY = Math.abs(ay) >= SHARE_BLIND;
                    int informative = (infoX ? 1 : 0) + (infoZ ? 1 : 0) + (infoY ? 1 : 0);
                    double den = ax * ax + az * az;
                    for (int c = 0; c < 4; c++) {
                        double h;
                        if (c == 0) {
                            h = 1.0D;
                        } else if (c == 1) {
                            if (!infoX && !infoZ) {
                                continue;
                            }
                            h = ((t.x - x0) * ax + (t.z - z0) * az) / den;
                        } else if (c == 2) {
                            if (!infoX || !infoZ) {
                                continue;
                            }
                            h = (t.x - x0) / ax;
                        } else {
                            if (!infoX || !infoZ) {
                                continue;
                            }
                            h = (t.z - z0) / az;
                        }
                        for (int e = 0; e < 2; e++) {
                            if (e == 1 && (!infoY || !velocityTick)) {
                                continue;
                            }
                            double v = e == 0 ? 1.0D : (t.y - y0) / ay;
                            // More coordinates must tell the share than shares are fitted: with one axis clipped
                            // by a wall, a fitted share matches any input on the other.
                            int fitted = (c == 0 ? 0 : 1) + e;
                            if (fitted == 0 || informative <= fitted || h < 0.0D || h > 1.0D || v < 0.0D
                                    || v > 1.0D) {
                                continue;
                            }
                            if (!velocityTick && (Math.abs(h - HIT_SLOWDOWN) < SHARE_HIT
                                    || Math.abs(h - HIT_SLOWDOWN * HIT_SLOWDOWN) < SHARE_HIT)) {
                                // The motion cut the way a sprinting hit cuts it: a hit counted in another tick (held
                                // packets), not a knockback cut.
                                continue;
                            }
                            scaleH = h;
                            scaleV = v;
                            run(w, t, trial, velocityTick, k, trigBefore, bestSprintSpeed, playedItem, jump, keys);
                            double d = distance(t, trial);
                            if (d < bestDist && (d > tolerance
                                    || sensitive(w, t, k, jump, keys, velocityTick, h, v, c != 0, e == 1) > fitted)) {
                                bestDist = d;
                                knockbackH = h;
                                knockbackV = v;
                                bestCand = cand;
                                explained.copyFrom(trial);
                            }
                        }
                    }
                }
            }
        }
        }
        velCand = 0;
        scaleH = 1.0D;
        scaleV = 1.0D;
        scaleStart = false;
        knockbackFound = bestDist <= tolerance;
        if (knockbackFound) {
            follow(t, explained);
            if (velocityTick) {
                // The client handled it: dropped from the queue like an applied one.
                usedVelocity = true;
                usedCand = bestCand;
                tieMask = 1 << (bestCand + 1);
                knockbackExplosion = bestCand == 0 ? t.velocityAdds : t.altAdds[bestCand - 1];
            }
        }
    }

    /**
     * How many coordinates of the tick's end move when a fitted share moves by {@link #SHARE_STEP} around (h, v): a
     * wall that clips an axis at the solution leaves that axis telling nothing, though it moved between 0 and 1.
     * Leaves {@link #trial} as it was (the run at h, v).
     */
    private int sensitive(BlockStates w, Tick t, int k, int jump, int keys, boolean vel, double h, double v,
                          boolean fitH, boolean fitV) {
        double x = trial.x;
        double y = trial.y;
        double z = trial.z;
        boolean mx = false;
        boolean my = false;
        boolean mz = false;
        for (int i = 0; i < 2; i++) {
            if (i == 0 ? !fitH : !fitV) {
                continue;
            }
            scaleH = i == 0 ? (h > 0.5D ? h - SHARE_STEP : h + SHARE_STEP) : h;
            scaleV = i == 1 ? (v > 0.5D ? v - SHARE_STEP : v + SHARE_STEP) : v;
            run(w, t, trial, vel, k, trigBefore, bestSprintSpeed, playedItem, jump, keys);
            mx |= Math.abs(trial.x - x) >= SHARE_BLIND * SHARE_STEP;
            my |= Math.abs(trial.y - y) >= SHARE_BLIND * SHARE_STEP;
            mz |= Math.abs(trial.z - z) >= SHARE_BLIND * SHARE_STEP;
        }
        scaleH = h;
        scaleV = v;
        run(w, t, trial, vel, k, trigBefore, bestSprintSpeed, playedItem, jump, keys);
        return (mx ? 1 : 0) + (my ? 1 : 0) + (mz ? 1 : 0);
    }

    /**
     * Continues from the tick that explained the client (its motion and on-ground; the correction of a tick no input
     * explains can leave a motion the client does not have, as when it ends just short of the floor).
     */
    private void follow(Tick t, PlayerPhysics p) {
        state.copyFrom(p);
        state.x = t.x;
        state.y = t.y;
        state.z = t.z;
    }

    private static double distance(Tick t, PlayerPhysics p) {
        double dx = t.x - p.x;
        double dy = t.y - p.y;
        double dz = t.z - p.z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * The chosen tick from a start with the other vertical motion a standing player can have (none, or one tick of
     * gravity): if it lands on the client's position with the client's on-ground, it replaces {@link #trial}.
     */
    private void groundPhase(BlockStates w, Tick t) {
        double motionY = start.motionY;
        for (int i = 0; i < GROUND_PHASES.length; i++) {
            if (GROUND_PHASES[i] == motionY) {
                continue;
            }
            start.motionY = GROUND_PHASES[i];
            phase.corrX = 0.0D;
            phase.corrY = 0.0D;
            phase.corrZ = 0.0D;
            runChosen(w, t, phase);
            phase.corrX = t.x - phase.x;
            phase.corrY = t.y - phase.y;
            phase.corrZ = t.z - phase.z;
            runChosen(w, t, phase);
            double ex = t.x - phase.x;
            double ey = t.y - phase.y;
            double ez = t.z - phase.z;
            if (Math.sqrt(ex * ex + ey * ey + ez * ez) <= LANDED && phase.onGround == t.onGround && !phase.uncertain) {
                trial.copyFrom(phase);
                break;
            }
        }
        start.motionY = motionY;
    }

    /**
     * The followed tick ends on the client's position in the air, but the client landed there: its fall went on into the
     * floor, which took the rest. The same tick a little faster, if the floor stops it on that position, replaces
     * {@link #trial} (the vertical motion after it is the floor's, not the move's).
     */
    private void landing(BlockStates w, Tick t) {
        phase.corrX = trial.corrX;
        phase.corrY = trial.corrY - INTO_FLOOR;
        phase.corrZ = trial.corrZ;
        runChosen(w, t, phase);
        if (distance(t, phase) <= LANDED && phase.onGround && !phase.uncertain) {
            trial.copyFrom(phase);
        }
    }

    /**
     * The followed tick rises to just under a ceiling, from a vertical motion not known (a wall in a liquid lifted the
     * client in a position it left out): the ceiling, over where the tick began, took the rest of it, as
     * {@link #landing} for the floor.
     */
    private void underCeiling(BlockStates w, Tick t) {
        phase.corrX = trial.corrX;
        phase.corrY = trial.corrY + INTO_FLOOR;
        phase.corrZ = trial.corrZ;
        runChosen(w, t, phase);
        if (distance(t, phase) <= LANDED && phase.onGround == trial.onGround && !phase.uncertain) {
            trial.copyFrom(phase);
        }
    }

    /**
     * The followed tick rose to the client's position through the air, but the client is on the ground there: it walked
     * up a step (or a slab, a stair), which leaves no vertical motion. The same keys without a jump, with the horizontal
     * motion that reaches it, replace {@link #trial} if the step ends on that position.
     */
    private void stepUp(BlockStates w, Tick t) {
        double motionY = start.motionY;
        velCand = usedCand;
        effCombo = bestEffCombo;
        start.motionY = Math.min(motionY, -0.08D * DRAG);
        for (int i = 0; i < 2; i++) {
            double cx = i == 0 ? 0.0D : t.x - start.x - phase.wantedX;
            double cz = i == 0 ? 0.0D : t.z - start.z - phase.wantedZ;
            run(w, t, phase, usedVelocity, bestSlowdowns, best.trig, bestSprintSpeed, playedItem, NO_JUMP, bestKeys, cx,
                    0.0D, cz);
        }
        velCand = 0;
        start.motionY = motionY;
        if (distance(t, phase) <= LANDED && phase.onGround && !phase.uncertain) {
            trial.copyFrom(phase);
        }
    }

    /** Where an input ends that was not played ({@link #spent}): outside of every world. */
    private static final double FAR = 1.0E9D;

    private void runChosen(BlockStates w, Tick t, PlayerPhysics p) {
        velCand = usedCand;
        effCombo = bestEffCombo;
        run(w, t, p, usedVelocity, bestSlowdowns, best.trig, bestSprintSpeed, playedItem, bestJumpKey, bestKeys,
                p.corrX, p.corrY, p.corrZ);
        velCand = 0;
    }

    /** NetHandlerPlayClient runs before the tick: S12 sets the motion, S27 adds to it. */
    private static void push(PlayerPhysics p, Tick t, int cand, double scaleH, double scaleV) {
        double vx = scaleH * (cand == 0 ? t.velX : t.altX[cand - 1]);
        double vy = scaleV * (cand == 0 ? t.velY : t.altY[cand - 1]);
        double vz = scaleH * (cand == 0 ? t.velZ : t.altZ[cand - 1]);
        // A knockback share scales an explosion's push the same way: motion before + share x push.
        boolean adds = cand == 0 ? t.velocityAdds : t.altAdds[cand - 1];
        p.motionX = adds ? p.motionX + vx : vx;
        p.motionY = adds ? p.motionY + vy : vy;
        p.motionZ = adds ? p.motionZ + vz : vz;
    }

    private void run(BlockStates w, Tick t, PlayerPhysics p, boolean vel, int slowdowns, int trig,
                     boolean sprintSpeed, boolean item, int jump, int keys) {
        if (spent()) {
            // Ends nowhere near the client: no input is closer by it, and none lands.
            p.copyFrom(start);
            p.x = FAR;
            p.uncertain = false;
            p.cut = false;
            return;
        }
        run(w, t, p, vel, slowdowns, trig, sprintSpeed, item, jump, keys, 0.0D, 0.0D, 0.0D);
    }

    private void run(BlockStates w, Tick t, PlayerPhysics p, boolean vel, int slowdowns, int trig,
                     boolean sprintSpeed, boolean item, int jump, int keys, double cx, double cy, double cz) {
        if (start.start == null && Protocols.modernCollision(t.protocol)) {
            start.begin(w);
        }
        p.copyFrom(start);
        p.trig = trig;
        p.toldGround = t.onGround ? 1 : -1;
        int e = effCombo;
        if (e != 0 && (!t.effectMix || (e & 1) != 0)) {
            p.moveSpeed = sprintSpeed ? t.altSprintSpeed : t.altWalkSpeed;
        } else {
            p.moveSpeed = sprintSpeed ? t.sprintSpeed : t.walkSpeed;
        }
        if (e != 0 && (!t.effectMix || (e & 2) != 0)) {
            p.jumpBoost = t.altJumpBoost;
        }
        p.corrX = cx;
        p.corrY = cy;
        p.corrZ = cz;
        if (vel) {
            push(p, t, velCand, scaleH, scaleV);
        } else if (scaleStart) {
            p.motionX *= scaleH;
            p.motionY *= scaleV;
            p.motionZ *= scaleH;
        }
        for (int i = 0; i < slowdowns; i++) {
            p.motionX *= HIT_SLOWDOWN;
            p.motionZ *= HIT_SLOWDOWN;
        }
        if (jump == HELD) {
            p.jumpTicks = 2;
        }
        p.tick(w, FORWARD[keys], STRAFE[keys], jump != NO_JUMP, item);
        simulations++;
    }

    // ---- result of the last tick ------------------------------------------------------------------------------------

    /** Tests: the piston hypotheses after the last tick. */
    String pistonDebug() {
        return "hyps " + pistons.hypotheses() + (pistons.lost() ? " lost " + pistons.lostWhy : "") + (judged ? " judged" : "")
                + (lastPistonUnknown ? " piston-uncertain" : "") + (lastHeadSensitive ? " head" : "")
                + (lastUncertain ? " uncertain" : "") + (strict ? " strict" : " loose");
    }

    public boolean judged() {
        return judged;
    }

    /** Distance (blocks) between the sent position and the closest legit prediction. */
    public double offset() {
        return offset;
    }

    /** The offset a legit tick can have here: rounding plus the slack of positions the client did not send. */
    public double tolerance() {
        return tolerance;
    }

    /**
     * The velocity choices of the last tick that ended where the chosen one did, the chosen one's included
     * ({@code 1 << v}: v 0 none, 1 the newest, from 2 {@code Tick.alt*[v - 2]}): the client may have taken any of
     * them. 0 if no tick was found.
     */
    public int velocityTies() {
        return found ? tieMask : 0;
    }

    /**
     * True if the chosen prediction, or an idle tick before it, applied one of the tick's velocities (the caller drops
     * it from its queue).
     */
    public boolean usedVelocity() {
        return usedVelocity || idleTook;
    }

    /** States kept for the next tick besides the followed one (a tie that left different states), for tests. */
    int keptStarts() {
        return altStartCount;
    }

    /** With {@link #usedVelocity}: which one, 0 the newest ({@code Tick.vel*}), from 1 {@code Tick.alt*[k - 1]}. */
    public int usedCandidate() {
        return usedCand;
    }

    /**
     * The last tick failed strictly, and the same inputs with only a share of the knockback explain it
     * (see {@link #knockback}).
     */
    public boolean knockbackFound() {
        return knockbackFound;
    }

    /** The share found was of an explosion's push ({@code S27}, added to the motion), not of an S12. */
    public boolean knockbackExplosion() {
        return knockbackExplosion;
    }

    /** The found tick ignored the velocity altogether (shares 0). */
    public boolean knockbackIgnored() {
        return knockbackIgnored;
    }

    /** Horizontal share of the knockback the found tick kept (1 if its move does not tell). */
    public double knockbackH() {
        return knockbackH;
    }

    /** Vertical share of the knockback the found tick kept (1 if its move does not tell, as with a jump). */
    public double knockbackV() {
        return knockbackV;
    }

    /** 0 if the found tick is the one the velocity arrived in, else how many ticks after it the motion was cut. */
    public int knockbackTick() {
        return knockbackTick;
    }

    /** The client's on-ground differs from the closest prediction's (NoFall, or a ground spoof). */
    public boolean groundMismatch() {
        return groundMismatch;
    }

    /**
     * For a sent position: how far from it the closest tried tick ends that has the client's on-ground
     * ({@link Double#MAX_VALUE} if none). Every input is tried when the closest one's on-ground differs (a tick with
     * the other on-ground never ends the search), so this is the whole search's answer.
     */
    public double groundOffset() {
        return groundOffset;
    }

    public double predictedX() {
        return predictedX;
    }

    /** True if the last tick was predicted (the state is followed); the predicted values below are this tick's. */
    public boolean followed() {
        return known;
    }

    /** The closest prediction ends in water, lava, cobweb or on a ladder: 1.8.9 clears (or caps) the fall there. */
    public boolean predictedFallReset() {
        return best.inWater || best.inLava || best.inWeb || best.onLadder;
    }

    /** Vertical motion after the closest prediction's move. */
    public double predictedMotionY() {
        return best.motionY;
    }

    /** Motion along x after the closest prediction's move (what the client holds going into the next tick). */
    public double predictedMotionX() {
        return best.motionX;
    }

    /** Motion along z after the closest prediction's move. */
    public double predictedMotionZ() {
        return best.motionZ;
    }

    public double predictedY() {
        return predictedY;
    }

    public double predictedZ() {
        return predictedZ;
    }

    /** Half a degree past {@code isHorizontalCollisionMinor}'s 8 (the sine table, the move's rounding). */
    private static final double MINOR_WALL = (double) 0.13962634F + 0.0087D;
    /** Keys whose direction is this much farther from the chosen move are not tried for a minor wall (2 degrees). */
    private static final double MINOR_NEAR = MINOR_WALL + 0.035D;

    /**
     * 1.18+: the chosen tick may have left a minor wall ({@link #minorWall}) with the keys of any input that ends within
     * the tolerance (a wall can take what tells keys apart: in a corner they all end alike, and the search stops at the
     * first). Only keys pointing within {@link #MINOR_NEAR} of the move are run (at most two of the eight), with each
     * knockback, item, jump, speed and hit choice the search had; only on a tick that would prove a wall otherwise.
     */
    private boolean minorWallPossible(BlockStates w, Tick t) {
        double mx = state.x - start.x;
        double mz = state.z - start.z;
        for (int keys = 1; keys < 9; keys++) {
            if (!minorWall(t.yaw, keys, mx, mz, MINOR_NEAR)) {
                continue;
            }
            if (keys == bestKeys && minorWall(t.yaw, keys, mx, mz, MINOR_WALL)) {
                return true;
            }
            for (int v = 0; v <= 1; v++) {
                boolean vel = v == 1;
                if (vel ? t.velocity == 0 : t.velocity == 2) {
                    continue;
                }
                for (int k = 0; k <= Math.min(t.attacks, MAX_SLOWDOWNS); k++) {
                    for (int s = 0; s <= (t.speedEither ? 1 : 0); s++) {
                        boolean sprintSpeed = s == 0 ? t.sprinting : !t.sprinting;
                        for (int u = 0; u <= (t.itemUse == 2 ? 1 : 0); u++) {
                            boolean item = t.itemUse == 2 ? u == 0 : t.itemUse == 1;
                            for (int j = 0; j <= jumpKeys(true); j++) {
                                velCand = vel && usedVelocity ? usedCand : 0;
                                effCombo = bestEffCombo;
                                run(w, t, minorTrial, vel, k, best.trig, sprintSpeed, item, j, keys);
                                velCand = 0;
                                if (minorTrial.collidedHorizontally && score(t, minorTrial) <= tolerance
                                        && minorWall(t.yaw, keys, minorTrial.x - start.x, minorTrial.z - start.z,
                                        MINOR_WALL)) {
                                    return true;
                                }
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * 1.18+ {@code LocalPlayer.isHorizontalCollisionMinor}: the move a wall left (x, z) is within {@code limit} radians
     * of the direction of {@code keys} at {@code yaw} (8 degrees, so the wall keeps the sprint; with
     * {@link #MINOR_WALL}'s half-degree margin near the bound counts as minor, no proof). No keys or a move under
     * {@code 1.0E-5F} squared is never minor.
     */
    private static boolean minorWall(float yaw, int keys, double mx, double mz, double limit) {
        double rad = (double) (yaw * 0.017453292F);
        double sin = Math.sin(rad);
        double cos = Math.cos(rad);
        double strafe = STRAFE[keys];
        double forward = FORWARD[keys];
        double ix = strafe * cos - forward * sin;
        double iz = forward * cos + strafe * sin;
        double inputSq = ix * ix + iz * iz;
        double moveSq = mx * mx + mz * mz;
        if (inputSq < (double) 1.0E-5F || moveSq < (double) 1.0E-5F) {
            return false;
        }
        double cosAngle = (ix * mx + iz * mz) / Math.sqrt(inputSq * moveSq);
        return Math.acos(Math.max(-1.0D, Math.min(1.0D, cosAngle))) < limit;
    }

    /**
     * The rule the last tick broke, null if none: strictly judged and within the tolerance, but no input that keeps
     * the rules it was held to ends there. {@link InputRule#WALL}: reported sprinting after a tick against a wall.
     */
    public InputRule broken() {
        return broken;
    }

    /**
     * With {@link #broken}: how far the closest input that keeps every rule ends from the sent position, at most 1
     * (also if there is none); for {@link InputRule#WALL} how much of the wanted move the wall took.
     */
    public double brokenBy() {
        return brokenBy;
    }

    /** Whether the last tick was held to {@code rule} (one that is judged by where the tick ends). */
    public boolean heldTo(InputRule rule) {
        return (rules & rule.bit()) != 0;
    }

    /** With {@link #broken}: copies the closest tick that keeps every rule into {@code out} (a setback target). */
    public void copyAllowed(PlayerPhysics out) {
        out.copyFrom(allowed);
    }

    /** {@link InputRule#STOP}: the last tick was asked for ({@link Tick#nextStop}) and certainly hit no wall. */
    public boolean wallFree() {
        return wallFree;
    }

    /** The chosen keys: forward (-1..1). */
    /**
     * KillAuraH: the index of the last tick's keys when only they explain it (strict, landed, no block touched, no
     * tie, not in a liquid or on a ladder), else -1.
     */
    public int certainKeys() {
        return keysCertain ? bestKeys : -1;
    }

    public int forward() {
        return FORWARD[bestKeys];
    }

    /** The chosen keys: strafe (-1..1). */
    public int strafe() {
        return STRAFE[bestKeys];
    }

    /**
     * The last tick was a jump off the ground that ended exactly on the sent position ({@link #JUMP_LANDED}), with no
     * block it could not know: no input without the jump key ends there.
     */
    public boolean groundJump() {
        return groundJump;
    }

    /**
     * What the last tick's miss looks like, for staff (PredictionA's alert names it; the verdict is the same): in a
     * web, in a liquid, on a ladder, against a wall, up, down, faster or slower than every legit move. Only for a
     * tick with an exact position; computed on demand, no allocation.
     */
    public String missKind(Tick t) {
        double dy = t.y - predictedY;
        double sentH = Math.hypot(t.x - start.x, t.z - start.z);
        double predH = Math.hypot(predictedX - start.x, predictedZ - start.z);
        double dh = sentH - predH;
        boolean up = dy > 0.0D && dy >= Math.abs(dh);
        if (start.inWeb || best.inWeb) {
            return "NoWeb";
        }
        if (best.flying) {
            // Allowed flight (/fly, double jump) moved faster or higher than its fly speed lets it.
            return up ? "FlyUp" : dh > 0.0D ? "FlySpeed" : "FlyMove";
        }
        if (start.inWater || start.inLava || best.inWater || best.inLava) {
            return up ? "Jesus" : dh > 0.0D ? "WaterSpeed" : "Liquid";
        }
        if ((start.onLadder || best.onLadder) && dy > 0.0D) {
            return "FastLadder";
        }
        if ((start.collidedHorizontally || best.collidedHorizontally) && up && !t.onGround) {
            return "Spider";
        }
        boolean arc = jumpArc >= 0 && jumpArc <= JUMP_ARC_TICKS;
        if (up) {
            return t.onGround ? "Step" : arc && jumpArc == 0 ? "HighJump" : "Fly";
        }
        if (dy < 0.0D && -dy >= Math.abs(dh)) {
            // Within a jump: a lower or shorter hop than vanilla (LowHop, Y-port speed).
            return arc ? "LowHop" : "FastFall";
        }
        if (dh > 0.0D) {
            // Faster than the jump allows while hopping: Bhop/Strafe speed (holding space alone is vanilla).
            return arc || bestJump ? "Bhop" : "Speed";
        }
        return usedVelocity ? "Velocity" : "Slow";
    }

    public boolean jumped() {
        return bestJump;
    }

    /** The sine table the client uses as far as its ticks tell: a {@code PlayerPhysics.TRIG_*} value. */
    public int trig() {
        return preferTrig;
    }

    /** The predicted on-ground state after the last tick. */
    public boolean predictedOnGround() {
        return best.onGround;
    }

    /** Copies the closest prediction's whole state after the last tick into {@code out} (a setback target run on). */
    public void copyPredicted(PlayerPhysics out) {
        out.copyFrom(best);
    }

    /** The followed client state (tests). */
    PlayerPhysics state() {
        return state;
    }

    public long judgedTicks() {
        return judgedTicks;
    }

    /** Judged ticks with the state fully known (tolerance {@link #EPSILON}). */
    public long strictTicks() {
        return strictTicks;
    }

    /** True if the last tick was judged with the state fully known. */
    public boolean strict() {
        return strict;
    }

    /** One-tick simulations run so far (cost). */
    public long simulations() {
        return simulations;
    }

    /**
     * The world with every two-state block ({@link BlockStates#OR_AIR}, {@link BlockStates#OR_STATE}) as its first
     * state or as its other one ({@link #air}); counts the distinct such blocks a search touched (up to 2).
     */
    static final class DigView implements BlockStates {
        /** Shared-bounds block kinds: chest, trapped chest, anvil. */
        static final int KINDS = 3;
        static final int[] VARIANTS = {BlockShapes.CHEST_VARIANTS, BlockShapes.CHEST_VARIANTS,
                BlockShapes.ANVIL_VARIANTS};
        BlockStates world;
        /** Blocks read since the tick began ({@link #MAX_READS}). */
        int reads;
        boolean air;
        /**
         * Such a block is {@link #UNKNOWN} instead, for a rule that plays no state: also where only the shape of a block
         * next to it is asked for (a pane joined to it).
         */
        boolean either;
        int touched;
        /**
         * The bounds the client's chests, trapped chests and anvils have ({@link BlockStates#sharedBounds}): kept from
         * tick to tick, as the client keeps them until it ray-traces another one.
         */
        final int[] bounds = {OWN_BOUNDS, OWN_BOUNDS, OWN_BOUNDS};
        /** Bit per kind whose shape an input asked for this tick. */
        int shared;

        @Override
        public int sharedBounds(int id) {
            int g = id == 54 ? 0 : id == 146 ? 1 : id == 145 ? 2 : -1;
            if (g < 0 || either) {
                return OWN_BOUNDS;
            }
            shared |= 1 << g;
            return bounds[g];
        }

        int pack() {
            return (bounds[0] + 1) | (bounds[1] + 1) << 4 | (bounds[2] + 1) << 8;
        }

        void unpack(int p) {
            bounds[0] = (p & 15) - 1;
            bounds[1] = (p >>> 4 & 15) - 1;
            bounds[2] = (p >>> 8 & 15) - 1;
        }
        private int firstX;
        private int firstY;
        private int firstZ;

        @Override
        public boolean legacy() {
            return world.legacy();
        }

        @Override
        public int protocol() {
            return world.protocol();
        }

        @Override
        public boolean viaJoins() {
            return world.viaJoins();
        }

        @Override
        public boolean columnLoaded(int x, int z) {
            return world.columnLoaded(x, z);
        }

        @Override
        public boolean ultraWarm() {
            return world.ultraWarm();
        }

        @Override
        public int borderWall(int x, int z) {
            return world.borderWall(x, z);
        }

        @Override
        public boolean movingBoxes(int x, int y, int z, double qMinX, double qMinY, double qMinZ, double qMaxX,
                                   double qMaxY, double qMaxZ, BoxList out) {
            return world.movingBoxes(x, y, z, qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, out);
        }

        @Override
        public int state(int x, int y, int z) {
            reads++;
            int s = world.state(x, y, z);
            if (!BlockStates.twoStates(s)) {
                return s;
            }
            if (either) {
                return UNKNOWN;
            }
            if (touched == 0) {
                firstX = x;
                firstY = y;
                firstZ = z;
                touched = 1;
            } else if (touched == 1 && (x != firstX || y != firstY || z != firstZ)) {
                touched = 2;
            }
            return air ? BlockStates.second(s) : BlockStates.first(s);
        }

        @Override
        public BlockStates there() {
            return there;
        }

        private final BlockStates there = new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                int s = world.state(x, y, z);
                return BlockStates.twoStates(s) ? BlockStates.first(s) : s;
            }

            @Override
            public boolean legacy() {
                return DigView.this.legacy();
            }

            @Override
            public int protocol() {
                return DigView.this.protocol();
            }

            @Override
            public boolean viaJoins() {
                return DigView.this.viaJoins();
            }

            @Override
            public int sharedBounds(int id) {
                return DigView.this.sharedBounds(id);
            }

            @Override
            public boolean columnLoaded(int x, int z) {
                return DigView.this.columnLoaded(x, z);
            }

            @Override
            public boolean ultraWarm() {
                return DigView.this.ultraWarm();
            }

            @Override
            public int borderWall(int x, int z) {
                return DigView.this.borderWall(x, z);
            }

            @Override
            public boolean movingBoxes(int x, int y, int z, double qMinX, double qMinY, double qMinZ, double qMaxX,
                                       double qMaxY, double qMaxZ, BoxList out) {
                return DigView.this.movingBoxes(x, y, z, qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, out);
            }
        };
    }
}
