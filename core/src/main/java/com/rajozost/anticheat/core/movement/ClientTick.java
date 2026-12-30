package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.self.SelfWord;
import com.rajozost.anticheat.core.version.Protocols;

/** What the server knows about one client tick, for {@link MovementPredictor}; filled by the caller and reused. */
public final class ClientTick {

    /** Most idle ticks played before one tick ({@link #ghosts}): a 1.9+ client sends a position every 20 ticks. */
    public static final int MAX_GHOSTS = 20;
    /** {@link #resetDoubt}: the answer was confirmed by its id. */
    public static final int ANSWER_SURE = 0;
    /** {@link #resetDoubt}: the answer may have been the tick after the last one. */
    public static final int ANSWER_OR_TICK = 1;
    /** {@link #resetDoubt}: the answer may have been the tick after an earlier answer at the same place. */
    public static final int ANSWER_OR_NEXT_TICK = 2;
    /** {@link #setbackGround}: the setback target was in the air. */
    public static final int SETBACK_AIR = 1;
    /** {@link #setbackGround}: the setback target was on the ground. */
    public static final int SETBACK_GROUND = 2;

    /** Most older velocity alternatives one tick tries besides the newest ({@link #velAlts}). */
    public static final int MAX_VELOCITY_ALTS = 7;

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
    /**
     * With {@link #resetKeeps}: the client moved a little in ticks it said nothing of before the teleport. The motion it
     * kept is that of the last of them.
     */
    public boolean resetUnseen;
    public double resetX;
    public double resetY;
    public double resetZ;
    /** With {@link #reset}: what it set the motion of the other axes to; 0 but from a 1.21.2+ server. */
    public double resetMotionX;
    public double resetMotionY;
    public double resetMotionZ;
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

    /** Whether {@code start} is one of a client put back. */
    boolean putBack(PlayerPhysics start) {
        return back && !reset && start.x == backX && start.y == backY && start.z == backZ;
    }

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
    /** Without a position: a boat or minecart may have pushed the client. */
    public boolean besideVehicle;
    /**
     * On a modern server: the tick's way may have led through another player, which ends the spin of a Riptide throw
     * ({@code LivingEntity.checkAutoSpinAttack}).
     */
    public boolean passed;
    /**
     * Other players pushed the client by this much right before the tick, within {@link #pushSlack} (a radius; 0:
     * nobody did).
     */
    public double pushX;
    public double pushZ;
    public double pushSlack;
    /** The boats near the client, each where it certainly has it: solid to its player. Null: none. */
    public BoxList solids;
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
    /**
     * The movement keys the client reported for this tick ({@link #reportedKeys}): {@link InputRule#KEYS}; -1 not
     * known. The search still tries every key.
     */
    public int keys = -1;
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
    /** What only a modern server gives it. */
    public OwnTraits own = OwnTraits.PLAIN;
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
    /**
     * {@link ClientFlight#WALKING}, {@link ClientFlight#FLYING}, {@link ClientFlight#LANDING}: how it may have moved.
     */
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
    /**
     * The server is told late when the client sneaks ({@code Protocols.sneaksLate}): this tick and the last one may each
     * have run with the other state than {@link #sneaking}, which becomes the one that explains the move.
     */
    public boolean sneakEither;
    public boolean ghostSprintEither;
    /** What a modern server may have said right before it of its sprint, swim, glide, spin and pose ({@link SelfWord}). */
    public long word;
    /** The client said in this tick that it began to glide, and wears what it takes. */
    public boolean startsGlide;
    /** The Riptide levels of the trident it may have thrown itself with before this tick; 0 none. */
    public int riptide;
    public int otherRiptide;
    /** With {@link #riptide}: rain may have fallen on it. */
    public boolean rain;
    /** At the end of this tick it has between {@link #sureRockets} and this many rockets that carry its glide. */
    public int rockets;
    public int sureRockets;

    /** {@link #keys} for a forward and a strafe input of -1, 0 or 1. */
    public static int reportedKeys(int forward, int strafe) {
        for (int keys = 0; keys < InputRun.FORWARD.length; keys++) {
            if (InputRun.FORWARD[keys] == forward && InputRun.STRAFE[keys] == strafe) {
                return keys;
            }
        }
        return -1;
    }

    /** The forward and the strafe input of {@link #keys}. */
    public static int forward(int keys) {
        return InputRun.FORWARD[keys];
    }

    public static int strafe(int keys) {
        return InputRun.STRAFE[keys];
    }

    /** The client may have flown in it, or land out of a flight. */
    boolean mayFly() {
        return (fly & (ClientFlight.FLYING | ClientFlight.LANDING)) != 0;
    }

    /** It may have flown or walked. */
    boolean eitherFlight() {
        return mayFly() && (fly & ClientFlight.WALKING) != 0;
    }

    /**
     * Attribute and Jump Boost combinations a tick tries: 1 (the certain ones), 2 (and the other of each, one of them
     * unsure) or 4 ({@link #effectMix}: bit 0 the other attribute, bit 1 the other Jump Boost).
     */
    int effects() {
        return !effectAlt ? 1 : effectMix ? 4 : 2;
    }

    /**
     * Combination {@code e} differs from an earlier one only in the Jump Boost, which only a jump reads
     * ({@code EntityLivingBase.jump}): without the jump it is that one again.
     */
    boolean jumpOnly(int e) {
        if (effectMix) {
            return (e & 2) != 0;
        }
        return e == 1 && altWalkSpeed == walkSpeed && altSprintSpeed == sprintSpeed;
    }

    /** A Depth Strider level the client cannot have ({@link #striders}). */
    boolean otherStrider(int level) {
        return depthStrider < 0 && (striders >> level & 1) == 0;
    }

    /**
     * What comes right before the tick: the rockets of an idle tick, if there was one ({@code idled}), and other
     * players' pushes, which would have shown in an idle tick.
     */
    void before(PlayerPhysics start, boolean idled) {
        if (idled && sureRockets > 0) {
            start.rockets(sureRockets);
        }
        if (pushSlack > 0.0D) {
            start.motionX += pushX;
            start.motionZ += pushZ;
        }
    }
}
