package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.movement.ClientFlight;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.EyesInWater;
import com.rajozost.anticheat.core.movement.LegacyBlocks;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.movement.OwnTraits;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.movement.ServerBlocks;
import com.rajozost.anticheat.core.version.Protocols;

/** Fills the engine's {@link ClientTick} from the next queued tick. */
final class TickReader {

    private final PredictionState state;
    /** Lets go of every rule's failures. */
    private final Runnable forgetRules;
    private final RuleJudge rules;
    private final SetbackTarget setback;
    private final TickQueue ring;
    private final VelocityQueue velocities;

    /** {@link #heldBy}; null until a client was put back after a click. */
    private ServerBlocks serverBlocks;
    final LegacyBlocks legacyWorld = new LegacyBlocks();
    final ModernBlocks modernWorld = new ModernBlocks();
    private final PortalScreens portals = new PortalScreens();
    /** The last sent position drained (NaN none): the start of the box {@link PredictionWorld#alone} is asked for. */
    private double lastX = Double.NaN;
    private double lastY;
    private double lastZ;

    /** Sideways reach of a boat or minecart of a 1.9+ client: its push (0.2) plus a left-out position's 0.03 and rounding. */
    static final double VEHICLE_REACH = 0.25D;
    /** Above and below: standing on one or hitting it from below (a left-out position's 0.03 and rounding). */
    static final double VEHICLE_CONTACT = 0.05D;
    /** A sneaking 1.8 client looks for ground this far down before it moves, and a step this far up. */
    private static final double SNEAK_DOWN = 1.0D;
    private static final double STEP_UP = 0.6D;

    /** Ticks after a Depth Strider change on the server in which the client may still have the other armor. */
    static final int STRIDER_SETTLE = 40;
    /** Ticks a Knockback item seen on the hotbar still allows every attack of a tick to slow the player. */
    static final int KNOCKBACK_SETTLE = 200;
    private final WornGear worn = new WornGear();
    private final FlightGear gear = new FlightGear();
    /** Null: nobody asks. */
    private EyesInWater eyes;
    /** The tick a Knockback item was last seen (from the start: as if just seen). */
    private long knockbackSeen;
    private int lastStrider = -1;
    /** The Depth Strider levels worn in this session, one bit each; none always. */
    private int striderWorn = 1;
    /** The last tick the server had the player in each Depth Strider level. */
    private final long[] striderAt = {Long.MIN_VALUE / 2, Long.MIN_VALUE / 2, Long.MIN_VALUE / 2, Long.MIN_VALUE / 2};
    private long striderChanged = Long.MIN_VALUE / 2;
    /** The transaction the client must have answered past to hold the server's Depth Strider level. */
    private long striderSeq;

    TickReader(PredictionState state, RuleJudge rules, SetbackTarget setback, TickQueue ring,
            VelocityQueue velocities, Runnable forgetRules) {
        this.state = state;
        this.forgetRules = forgetRules;
        this.rules = rules;
        this.setback = setback;
        this.ring = ring;
        this.velocities = velocities;
    }

    /**
     * The client clicked a block and was then inside one the server holds: only that one can have come back around it.
     */
    private boolean heldBy(PredictionWorld world, int i, int flags) {
        if (serverBlocks == null) {
            serverBlocks = new ServerBlocks();
        }
        return serverBlocks.around(world, ring.resetSlackX[i], ring.resetSlackY[i], ring.resetSlackZ[i],
                (flags & TickQueue.PUT_BACK_LOOSE) != 0 ? Protocols.movementThreshold(world.protocol()) : 0.0D);
    }

    /** Fills {@link PredictionState#tick} from the ring entry at {@link TickQueue#read} (lock held). */
    void load(PredictionWorld world) {
        int i = (int) (ring.read % TickQueue.MAX_QUEUED);
        int flags = ring.flags[i];
        ClientTick t = state.tick;
        long acked = ring.acked[i];
        world.clientHaste(ring.haste[i] - 1);
        world.at(acked, ring.nanos[i]);
        t.unknown = (flags & TickQueue.UNKNOWN) != 0 || world.flying();
        t.pending = (flags & TickQueue.TELEPORT_PENDING) != 0;
        if ((flags & TickQueue.FORGET) != 0) {
            state.predictor.forget();
        }
        if ((flags & TickQueue.NAMED) != 0) {
            forgetRules.run();
        }
        t.protocol = world.protocol();
        t.ghosts = ring.ghosts[i] & 0xFF;
        t.sneakEither = (ring.ghosts[i] & TickQueue.GHOST_SNEAK_LATE) != 0;
        t.ghostSneakEither = t.sneakEither || (ring.ghosts[i] & TickQueue.GHOST_SNEAK_EITHER) != 0;
        t.ghostSprintEither = (ring.ghosts[i] & TickQueue.GHOST_SPRINT_EITHER) != 0;
        rules.hungry = (flags & TickQueue.HUNGRY) != 0;
        state.fight = (flags & TickQueue.FIGHT) != 0;
        rules.blindStart = (flags & TickQueue.BLIND_START) != 0;
        rules.keylessStart = (flags & TickQueue.KEYLESS_START) != 0;
        t.reset = (flags & TickQueue.RESET) != 0;
        t.resetKeeps = ring.keeps[i] & PlayerContext.RELATIVE_POSITION;
        t.resetUnseen = (ring.keeps[i] & PlayerContext.MOVED_UNSEEN) != 0;
        t.resetDoubt = flags >> TickQueue.RESET_DOUBT & 3;
        t.maybeAnswer = (flags & TickQueue.MAYBE_ANSWER) != 0;
        t.resetX = ring.resetX[i];
        t.resetY = ring.resetY[i];
        t.resetZ = ring.resetZ[i];
        t.back = (flags & TickQueue.PUT_BACK) != 0
                && ((flags & TickQueue.PUT_BACK_CLICKED) == 0 || heldBy(world, i, flags));
        t.backLikely = (flags & TickQueue.PUT_BACK_LIKELY) != 0;
        t.backX = ring.resetX[i];
        t.backY = ring.resetY[i];
        t.backZ = ring.resetZ[i];
        t.resetSentX = ring.resetSlackX[i];
        t.resetSentY = ring.resetSlackY[i];
        t.resetSentZ = ring.resetSlackZ[i];
        t.exact = (flags & TickQueue.EXACT) != 0;
        t.x = ring.x[i];
        t.y = ring.y[i];
        t.z = ring.z[i];
        t.yaw = ring.yaw[i];
        t.pitch = ring.pitch[i];
        t.onGround = (flags & TickQueue.GROUND) != 0;
        t.sprinting = (flags & TickQueue.SPRINT) != 0;
        t.sneaking = (flags & TickQueue.SNEAK) != 0;
        t.itemUse = ring.item[i];
        t.keys = ring.keys[i];
        t.itemSure = (flags & TickQueue.ITEM_SURE) != 0;
        // 1.9+: no window proofs yet.
        t.windowSure = (flags & TickQueue.WINDOW_SURE) != 0 && !portals.closed(world, state.window, ring.proofs[i],
                Double.isNaN(lastX) ? t.x : lastX, Double.isNaN(lastX) ? t.y : lastY, Double.isNaN(lastX) ? t.z : lastZ)
                && !Protocols.newerThan18(t.protocol);
        t.sneakStops = rules.sneakStops() && !t.sneakEither;
        t.hitSure = (flags & TickQueue.HIT_SURE) != 0;
        t.stopJudged = (flags & TickQueue.STOP_FREE) != 0;
        // The next tick is always queued here (drain keeps LOOKAHEAD ticks back).
        t.nextStop = (ring.flags[(int) ((ring.read + 1) % TickQueue.MAX_QUEUED)] & TickQueue.STOP_FREE) != 0;
        attacks(t, world, i);
        t.walkSpeed = ring.walk[i];
        t.sprintSpeed = ring.sprint[i];
        t.speedEither = (flags & TickQueue.SPEED_EITHER) != 0;
        t.jumpBoost = ring.jump[i];
        t.effectAlt = (flags & TickQueue.EFFECT_ALT) != 0;
        t.effectMix = (flags & TickQueue.EFFECT_MIX) != 0;
        t.altWalkSpeed = ring.altWalk[i];
        t.altSprintSpeed = ring.altSprint[i];
        t.altJumpBoost = ring.altJump[i];
        t.fly = ring.fly[i];
        t.flySpeed = ring.flySpeed[i];
        t.flyToggle = ring.flyToggle[i];
        state.mayFly = ClientFlight.mayFly(t.fly);
        modern(t, world, i, acked);
        boots(t, ring.own != null && t.protocol < Protocols.V1_21 ? worn.depthStrider() : world.depthStrider(), acked);
        boolean answer = setback.answers(t);
        ring.boats.load(i);
        t.solids = null;
        t.noJudge = (flags & (TickQueue.EFFECT_UNSURE | TickQueue.FLY_SPEED_UNSURE)) != 0;
        t.passed = (flags & TickQueue.PASSED) != 0;
        meets(t, world, (flags & TickQueue.MET) != 0);
        ended(t);
        velocities.receive();
        if (t.reset) {
            velocities.clear(i, answer);
        }
        velocities.offer(t, acked, ring.later[i]);
        pushed(t, i);
    }

    private void attacks(ClientTick t, PredictionWorld world, int i) {
        t.attacks = ring.attacks[i];
        if (t.attacks > 0) {
            // Every attack of the tick slows only with a Knockback item; else the first (which stops the sprint).
            // Seen on the hotbar at any attack, it counts for KNOCKBACK_SETTLE ticks (the client may have dropped or
            // moved it after the attack, before the server read its hotbar).
            if (world.knockbackItem()) {
                knockbackSeen = ring.read;
            }
            if (t.attacks > 1 && ring.read - knockbackSeen >= KNOCKBACK_SETTLE) {
                t.attacks = 1;
            }
        }
    }

    /**
     * On a modern server: what other players pushed the client by since its last tick. Where more than its next move
     * hangs on that, the tick is not judged.
     */
    private void pushed(ClientTick t, int i) {
        t.pushSlack = 0.0D;
        double[] push = ring.push;
        if (push == null || push[4 * i] == push[4 * i + 1] && push[4 * i + 2] == push[4 * i + 3]) {
            return;
        }
        // Before 1.18.2 a push may be too small to show, and any of the ticks without a position may have had one.
        boolean hidden = t.ghosts > 0 && t.protocol < Protocols.V1_18_2;
        if (!t.exact || t.unknown || t.maybeAnswer || hidden || t.velocity != 0 || t.riptide > 0
                || t.otherRiptide > 0) {
            t.besideVehicle = true;
            t.noJudge = true;
            return;
        }
        double wideX = (push[4 * i + 1] - push[4 * i]) * 0.5D;
        double wideZ = (push[4 * i + 3] - push[4 * i + 2]) * 0.5D;
        t.pushX = push[4 * i] + wideX;
        t.pushZ = push[4 * i + 2] + wideZ;
        t.pushSlack = Math.sqrt(wideX * wideX + wideZ * wideZ);
    }

    /** What only a modern server gives its client: a motion with a teleport, attributes, effects, boots, a flight. */
    private void modern(ClientTick t, PredictionWorld world, int i, long acked) {
        if (ring.own == null) {
            t.own = OwnTraits.PLAIN;
            t.word = ring.word == null ? 0L : ring.word[i];
            return;
        }
        t.resetMotionX = ring.resetMotion[3 * i];
        t.resetMotionY = ring.resetMotion[3 * i + 1];
        t.resetMotionZ = ring.resetMotion[3 * i + 2];
        t.own = ring.own[i];
        worn.load(t.own, t.protocol, world.worn(), ring.read, acked, state.latency);
        t.word = ring.word[i];
        t.rockets = ring.rockets[i];
        t.sureRockets = ring.sureRockets[i];
        gear.load(t, world, ring.read, ring.flags[i], ring.draws[i]);
        // A throw needs the rain where it begins.
        t.rain = (t.riptide > 0 || t.otherRiptide > 0) && (t.reset ? world.rain(t.resetX, t.resetY, t.resetZ)
                : Double.isNaN(lastX) ? world.rain(t.x, t.y, t.z) : world.rain(lastX, lastY, lastZ));
        if (eyes != null) {
            eyes.tick(world, t, ring.read);
        }
    }

    EyesInWater watchEyes() {
        eyes = state.predictor.eyes();
        return eyes;
    }

    /** The Depth Strider levels the client's boots may have, the server's now being {@code strider}. */
    private void boots(ClientTick t, int strider, long acked) {
        // The server's armor now; the client's changes at its own time (an equip it did itself, an S2F it processes):
        // the levels it had lately are tried for a while after a change.
        // A change the client made itself (an equip) it had before the server read it; one the server made reaches it
        // with the packets written before the next transaction: so not known until the client answered past the one
        // written after the change was seen (+1: the tick's transaction may still be on its way to the network
        // thread), and at most STRIDER_SETTLE ticks.
        if (strider != lastStrider) {
            striderChanged = lastStrider >= 0 ? ring.read : Long.MIN_VALUE / 2;
            LatencyTracker l = state.latency;
            striderSeq = l == null ? Long.MAX_VALUE : l.sentSequence() + 1;
            lastStrider = strider;
        }
        int level = Math.max(0, Math.min(3, strider));
        striderWorn |= 1 << level;
        striderAt[level] = ring.read;
        // 1.21+ has it as an attribute, which ViaVersion sends only with some packets that carry the boots: after boots
        // with it, the client may have it or not whatever it wears now.
        boolean attribute = t.protocol >= Protocols.V1_21;
        t.striders = attribute ? striderWorn : 0;
        for (int l = 0; l <= 3 && !attribute; l++) {
            if (ring.read - striderAt[l] <= STRIDER_SETTLE) {
                t.striders |= 1 << l;
            }
        }
        t.depthStrider = ring.read - striderChanged < STRIDER_SETTLE && acked <= striderSeq
                || attribute && striderWorn != 1 ? -1 : strider;
    }

    /**
     * A move beside a vehicle, or (1.9+) through a player or a mob, is not judged: they push it. {@code met}: as the
     * network thread saw it, on a modern server all of them ({@link Meetings}), on a 1.8 server the boats a 1.9+ client
     * may show ({@link ShownBoats}).
     */
    private void meets(ClientTick t, PredictionWorld world, boolean met) {
        t.besideVehicle = met;
        t.noJudge |= met;
        if (world.table() != null) {
            // The network thread asked (Meetings).
            t.besideVehicle |= ring.boats.resting(t);
            t.noJudge |= t.besideVehicle;
            return;
        }
        if (!t.unknown && t.exact) {
            // A boat or minecart the move may have touched: the box swept from the last sent position to this one
            // (the platform grows each entity's box by how far the client's copy of it may be). Its box only matters
            // where the player's box meets it, and from 1.9 on its push (LivingEntity.pushEntities) within 0.2
            // sideways of it; plus the 0.03 a left-out position may have strayed.
            double h = PlayerPhysics.HALF_WIDTH + reach(t);
            boolean legacy = !Protocols.newerThan18(t.protocol);
            double down = legacy ? SNEAK_DOWN : VEHICLE_CONTACT;
            double up = legacy ? STEP_UP : VEHICLE_CONTACT;
            double px = Double.isNaN(lastX) ? t.x : lastX;
            double py = Double.isNaN(lastX) ? t.y : lastY;
            double pz = Double.isNaN(lastX) ? t.z : lastZ;
            t.besideVehicle |= vehicle(t, world, Math.min(px, t.x) - h, Math.min(py, t.y) - down, Math.min(pz, t.z) - h,
                    Math.max(px, t.x) + h, Math.max(py, t.y) + PlayerPhysics.HEIGHT + up, Math.max(pz, t.z) + h);
            t.noJudge |= t.besideVehicle;
            // 1.9+ pushes itself away from the players and mobs its box meets (LivingEntity.pushEntities), within
            // the threshold a left-out position may have strayed by.
            double m = PlayerPhysics.HALF_WIDTH + Protocols.movementThreshold(t.protocol);
            if (Protocols.newerThan18(t.protocol) && !world.pushFree(Math.min(px, t.x) - m, Math.min(py, t.y) - m,
                    Math.min(pz, t.z) - m, Math.max(px, t.x) + m, Math.max(py, t.y) + PlayerPhysics.HEIGHT + m,
                    Math.max(pz, t.z) + m)) {
                t.noJudge = true;
            }
        }
        if (!t.unknown && !t.exact && !Double.isNaN(lastX)) {
            double h = PlayerPhysics.HALF_WIDTH + reach(t);
            boolean legacy = !Protocols.newerThan18(t.protocol);
            t.besideVehicle |= vehicle(t, world, lastX - h, lastY - (legacy ? SNEAK_DOWN : VEHICLE_CONTACT), lastZ - h,
                    lastX + h, lastY + PlayerPhysics.HEIGHT + (legacy ? STEP_UP : VEHICLE_CONTACT), lastZ + h);
            t.noJudge |= t.besideVehicle;
        }
    }

    /** The next tick begins where this one ended. */
    private void ended(ClientTick t) {
        if (t.exact) {
            lastX = t.x;
            lastY = t.y;
            lastZ = t.z;
        } else if (t.unknown) {
            lastX = Double.NaN;
        }
    }

    /** A 1.8 client's vehicles only stop its player ({@link com.rajozost.anticheat.core.tracking.Boats}). */
    private static double reach(ClientTick t) {
        return Protocols.newerThan18(t.protocol) ? VEHICLE_REACH : VEHICLE_CONTACT;
    }

    /** A boat or minecart whose place on the client is not known may be there; the known ones are the tick's. */
    private boolean vehicle(ClientTick t, PredictionWorld world, double minX, double minY, double minZ, double maxX,
                            double maxY, double maxZ) {
        return ring.boats.meets(t, world, minX, minY, minZ, maxX, maxY, maxZ)
                || !world.alone(minX, minY, minZ, maxX, maxY, maxZ);
    }
}
