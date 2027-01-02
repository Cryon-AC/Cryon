package com.rajozost.anticheat.core.self;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * The attacker's own client state as reported by its movement packets. One client tick ends with exactly one flying
 * packet in 1.8.9 ({@code EntityPlayerSP.onUpdateWalkingPlayer}), so a flying packet is the tick boundary.
 *
 * <p>Position omission: the client only sends its position when it moved more than {@code sqrt(9.0E-4) = 0.03}
 * blocks from the last reported position, or every 20 ticks. When omitted, the true position is within
 * {@link #OMITTED_POSITION_RADIUS} of the last reported one.
 */
public final class SelfState {

    public static final double OMITTED_POSITION_RADIUS = 0.03D;
    /** {@code EntityPlayer.getEyeHeight()}: 1.62F, minus 0.08F while sneaking, computed in float. */
    public static final double EYE_HEIGHT = (double) 1.62F;
    public static final double EYE_HEIGHT_SNEAKING = (double) (1.62F - 0.08F);

    private long tick;
    private boolean hasPosition;
    private double x;
    private double y;
    private double z;
    /** How far the last tick moved the client, squared, as reported; 0 if it left the position out. */
    private double movedSq;
    private boolean positionExact;
    /** Where the player stood one, two and three flying packets ago (x, y, z each); a teleport answer forgets them. */
    private final double[] trail = new double[9];
    /**
     * The client's {@code lastReportedPosX/Y/Z}: the last position a tick sent. A teleport answer leaves it alone, so
     * after one an omitted position is within the radius of this, not of the teleport target.
     */
    private boolean hasOmitReference;
    private double omitX;
    private double omitY;
    private double omitZ;
    private float yaw;
    private float pitch;
    private boolean hasLook;
    private boolean onGround;
    private boolean tickGround;
    /** A tick of the current player entity ended: {@link #tickYaw} and {@link #tickPitch} are its own. */
    private boolean tickReported;
    /** More than any first step from standing (0.13 sprinting on the ground, Speed II 0.18). */
    private static final double STEP = 0.2D;
    /** The last flying packet answered a teleport. */
    private boolean answered;
    private float tickYaw;
    private float tickPitch;
    /** One of the answers since the last tick may have been a tick's own packet ({@link #tickAmongAnswers}). */
    private boolean eitherLook;

    private boolean sneaking;
    private long sneakChangedTick = Long.MIN_VALUE;
    private volatile boolean legacyEye;
    private volatile boolean sneakLate;
    private boolean sprinting;
    /** True once a sprint action since the last reset showed the client's sprint state. */
    private boolean sprintKnown;
    private long sprintChangedTick = Long.MIN_VALUE;

    /** As above; {@code teleportAnswer} marks the C06 that answers a teleport (it does not move the omission reference). */
    public void onFlying(long nanos, boolean hasPos, double x, double y, double z,
                         boolean look, float yaw, float pitch, boolean onGround, boolean teleportAnswer) {
        tick++;
        System.arraycopy(trail, 0, trail, 3, 6);
        trail[0] = this.x;
        trail[1] = this.y;
        trail[2] = this.z;
        if (teleportAnswer) {
            for (int i = 0; i < 9; i += 3) {
                trail[i] = x;
                trail[i + 1] = y;
                trail[i + 2] = z;
            }
        }
        if (hasPos && !teleportAnswer) {
            reported(x, y, z);
        }
        if (!teleportAnswer) {
            double dx = x - this.x;
            double dy = y - this.y;
            double dz = z - this.z;
            movedSq = hasPos && hasPosition ? dx * dx + dy * dy + dz * dz : 0.0D;
        }
        if (hasPos) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.hasPosition = true;
        }
        this.positionExact = hasPos;
        if (look) {
            this.yaw = yaw;
            this.pitch = pitch;
            this.hasLook = true;
        } else if (tickReported && !teleportAnswer && !eitherLook) {
            // The tick left its look out: it is the one a tick reported last, also when a teleport since turned the view.
            this.yaw = tickYaw;
            this.pitch = tickPitch;
        }
        this.onGround = onGround;
        answered = teleportAnswer;
        tickGround = teleportAnswer ? tickGround : onGround;
    }

    /**
     * The last flying packet answered a teleport to so near the position the client reported in a tick last that its next
     * tick, a step from standing at most, may send no position (within the omission threshold of that one).
     */
    public boolean stoodAtAnswer(double thresholdSquared) {
        double reach = Math.sqrt(thresholdSquared) + STEP;
        double dx = x - omitX;
        double dy = y - omitY;
        double dz = z - omitZ;
        return answered && hasOmitReference && dx * dx + dy * dy + dz * dz <= reach * reach;
    }

    private void reported(double x, double y, double z) {
        hasOmitReference = true;
        omitX = x;
        omitY = y;
        omitZ = z;
    }

    /**
     * One flying packet more than there were teleports came from the place of the last one ({@link
     * com.rajozost.anticheat.core.TeleportQueue}): one was a tick's, so a tick reported that place and look last.
     */
    public void tickedAtAnswer(double x, double y, double z) {
        if (this.x == x && this.y == y && this.z == z) {
            reported(x, y, z);
            tickYaw = yaw;
            tickPitch = pitch;
        }
    }

    /**
     * The teleport answer that follows comes from the place of the last one, with no tick between: one of the two may be
     * a tick that ended there. A next tick without a look then has theirs, which that one reported; a mouse that turned
     * back to the bit onto the look before the teleport is the other way, and far rarer.
     */
    public void tickAmongAnswers() {
        eitherLook = true;
    }

    /**
     * The player entity's last tick reported this rotation: its next tick sends a rotation only if it is another one
     * ({@code lastReportedYaw}), whatever the client version and however many teleports it answered since (an answer
     * leaves the reported one alone). False before the first tick of a new entity, which starts from 0.
     */
    public boolean reported(float yaw, float pitch) {
        return tickReported && yaw == tickYaw && pitch == tickPitch;
    }

    /**
     * A new player entity (after a respawn) answered its first teleport: it starts with this onGround
     * ({@link #tickGround}), as ViaVersion's idle filler does.
     */
    public void newPlayerGround(boolean onGround) {
        tickReported = false;
        tickGround = onGround;
    }

    /** How far the last tick moved the client, squared, as reported. */
    public double movedSq() {
        return movedSq;
    }

    /** A tick reported this rotation in a packet that was not applied as a flying packet. */
    public void turned(float yaw, float pitch) {
        this.yaw = tickYaw = yaw;
        this.pitch = tickPitch = pitch;
    }

    /**
     * True if the client's next player tick must send a position: it stands farther than the client's threshold from
     * the last one a tick sent (only after a teleport answer, which leaves that reference alone), or no tick has sent
     * one yet (the join's teleport).
     */
    public boolean owesPosition(double thresholdSquared) {
        if (!hasOmitReference) {
            return hasPosition;
        }
        double dx = x - omitX;
        double dy = y - omitY;
        double dz = z - omitZ;
        return dx * dx + dy * dy + dz * dz > thresholdSquared;
    }

    /**
     * Marks the flying packet just applied as tick-ending. A teleport answer also carries a rotation (the S08's), but
     * {@code handlePlayerPosLook} sets it with {@code setPositionAndRotation}, which leaves {@code rotationYawHead}
     * alone: the next tick's mouse-over still aims with the yaw of the last tick's. No look seen yet: none is known.
     */
    public void endTick() {
        tickReported = hasLook;
        eitherLook = false;
        tickYaw = yaw;
        tickPitch = pitch;
    }

    /**
     * Writes what a trace that starts at {@code now} must know of this. A client sends sneak and sprint only when they
     * change, so without them a player who sprints as the trace starts moves too fast until the next change.
     */
    public void write(ConnectionEvents w, long now) {
        if (hasPosition && hasLook) {
            w.traceSelfState(now, x, y, z, yaw, pitch, onGround);
        }
        if (sneaking) {
            w.clientEntityAction(now, ConnectionEvents.ACTION_START_SNEAKING);
        }
        if (sprinting) {
            w.clientEntityAction(now, ConnectionEvents.ACTION_START_SPRINTING);
        }
    }

    /**
     * State known when a trace starts mid-session: position and look as last reported. Treated as an omitted position
     * (the exact last packet is not known) and does not advance the tick.
     */
    public void restore(double x, double y, double z, float yaw, float pitch, boolean onGround) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.hasPosition = true;
        this.positionExact = false;
        reported(x, y, z);
        this.yaw = yaw;
        this.pitch = pitch;
        this.tickYaw = yaw;
        this.tickPitch = pitch;
        this.hasLook = true;
        this.onGround = onGround;
        this.tickGround = onGround;
    }

    /** Sneak changes ({@code C0B}) since the connection began: two between flying packets passed the other state. */
    private int sneakChanges;
    /** Sprint changes, as {@link #sneakChanges}. */
    private int sprintChanges;

    public int sneakChanges() {
        return sneakChanges;
    }

    public int sprintChanges() {
        return sprintChanges;
    }

    /**
     * A start sent while already started, since the last {@link #respawnWritten}: only a new player entity does that,
     * which starts with neither. So the start is its own, although the client has not yet proven that it has the entity.
     */
    private boolean sneakAgain;
    private boolean sprintAgain;

    /** A start since the last {@link #respawnWritten} that both the old and the new player entity may have sent. */
    private boolean sneakStarted;
    private boolean sprintStarted;
    /** Tick until which {@link #keysUnsure} holds at most. */
    private long unsureUntil = Long.MIN_VALUE;
    private static final int UNSURE_TICKS = 100;

    /**
     * A sneak or sprint start arrived between the S07 and the client's proof that it has the new entity: whether the
     * entity it has now holds that state is known with its next change of it (for 5 s at most: a client cannot keep it
     * open).
     */
    public boolean keysUnsure() {
        return tick < unsureUntil;
    }

    /** {@code S07} written: from now on an action may come from the new player entity. */
    public void respawnWritten() {
        sneakAgain = false;
        sprintAgain = false;
        sneakStarted = false;
        sprintStarted = false;
    }

    public void onEntityAction(int action, int startSneaking, int stopSneaking, int startSprinting, int stopSprinting) {
        if (action == startSneaking || action == stopSneaking) {
            boolean now = action == startSneaking;
            sneakAgain = now && (sneaking || sneakAgain);
            sneakStarted = now;
            unsureUntil = Long.MIN_VALUE;
            if (now != sneaking) {
                sneaking = now;
                sneakChangedTick = tick;
                sneakChanges++;
            }
        } else if (action == startSprinting || action == stopSprinting) {
            boolean now = action == startSprinting;
            sprintAgain = now && (sprinting || sprintAgain);
            sprintStarted = now;
            unsureUntil = Long.MIN_VALUE;
            if (now != sprinting) {
                sprinting = now;
                sprintChangedTick = tick;
                sprintChanges++;
            }
            sprintKnown = true;
        }
    }

    /**
     * A new player entity that carries on the old one's last sent sneak and sprint state
     * ({@code Protocols.respawnKeepsKeys}): only what differs is sent from its first tick.
     */
    public void resetKeepingKeys() {
        hasPosition = false;
        hasOmitReference = false;
        hasLook = false;
    }

    /** The client has the new player entity: what it sent before counts only if that one sent it. */
    public void newEntity() {
        boolean sneak = sneakAgain;
        boolean sprint = sprintAgain;
        boolean unsure = sneakStarted && !sneak || sprintStarted && !sprint;
        reset();
        unsureUntil = unsure ? tick + UNSURE_TICKS : Long.MIN_VALUE;
        sneaking = sneak;
        sprinting = sprint;
        sprintKnown = sprint;
    }

    /**
     * Right after {@link #newEntity}, for a client whose keys say that it sneaks (1.21.6+): the new entity sent the
     * shift key as {@code shift}, or with {@code unsure} the old one did.
     */
    public void newEntitySneaks(boolean shift, boolean unsure) {
        sneaking = shift;
        unsureUntil = shift && unsure ? tick + UNSURE_TICKS : unsureUntil;
    }

    /**
     * Right after {@link #resetKeepingKeys}, where the client may no longer count as sneaking without a stop: its next
     * start or stop tells. {@code unlessStarted}: a start since the S07 was written stands.
     */
    public void newEntityMayStand(boolean unlessStarted) {
        if (sneaking && !(unlessStarted && sneakStarted)) {
            sneaking = false;
            unsureUntil = tick + UNSURE_TICKS;
        }
    }

    /** The shift key of a client that sneaks by nothing else (1.21.6+ {@code PLAYER_INPUT}). */
    public void onShiftKey(boolean down) {
        unsureUntil = Long.MIN_VALUE;
        if (down != sneaking) {
            sneaking = down;
            sneakChangedTick = tick;
            sneakChanges++;
        }
    }

    public void reset() {
        resetKeepingKeys();
        sneakAgain = false;
        sprintAgain = false;
        sneaking = false;
        sprinting = false;
        sprintKnown = false;
        sneakChangedTick = Long.MIN_VALUE;
        sprintChangedTick = Long.MIN_VALUE;
    }

    public long tick() {
        return tick;
    }

    public boolean hasPosition() {
        return hasPosition;
    }

    public boolean hasLook() {
        return hasLook;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    /** The eye for the reported sneak state: {@code posY + getEyeHeight()} (float heights, as 1.8.9 adds them). */
    public double eyeY() {
        return y + (sneaking ? EYE_HEIGHT_SNEAKING : EYE_HEIGHT);
    }

    /**
     * The eye for the other sneak state while {@link #eyeHeightUncertain} (the client may have aimed from either, or
     * for a 1.7 client from anywhere between; a distance is convex in the eye's height, so the two ends bound it),
     * else {@link #eyeY}.
     */
    public double otherEyeY() {
        return eyeHeightUncertain() ? y + (sneaking ? EYE_HEIGHT : EYE_HEIGHT_SNEAKING) : eyeY();
    }

    public double z() {
        return z;
    }

    /**
     * Centre of the positions the client can be at: the last sent position, or when the last flying packet omitted
     * it, the client's last reported one (within {@link #OMITTED_POSITION_RADIUS} of it, a ball). Differs from
     * {@link #x()} only after a teleport answer.
     */
    public double baseX() {
        return positionExact || !hasOmitReference ? x : omitX;
    }

    public double baseY() {
        return positionExact || !hasOmitReference ? y : omitY;
    }

    public double baseZ() {
        return positionExact || !hasOmitReference ? z : omitZ;
    }

    /** False when the last flying packet omitted the position; see {@link #OMITTED_POSITION_RADIUS}. */
    public boolean positionExact() {
        return positionExact;
    }

    public float yaw() {
        return yaw;
    }

    public float pitch() {
        return pitch;
    }

    /** Yaw of the last tick-ending flying packet (equal to {@link #yaw()} unless a teleport answer came since). */
    public float tickYaw() {
        return tickYaw;
    }

    public float tickPitch() {
        return tickPitch;
    }

    public boolean onGround() {
        return onGround;
    }

    /**
     * The onGround of the last flying packet that was no teleport answer: what a 1.9+ client compares its next one with
     * ({@code LocalPlayer.lastOnGround}). It answers a teleport with false whatever it stands on and leaves this as it
     * is, and ViaVersion's idle filler repeats this one too.
     */
    public boolean tickGround() {
        return tickGround;
    }

    public boolean sneaking() {
        return sneaking;
    }

    /**
     * True if the eye may be anywhere between the sneaking and the standing height: the sneak state changed this tick
     * (1.8), or in the last 12 ticks for a 1.7 client, whose {@code ySize} (0.2 while sneaking, times 0.4 per move)
     * lowers the eye and decays over the ticks after the key is released.
     */
    public boolean eyeHeightUncertain() {
        return sneakChangedWithin(legacyEye ? 12 : 1);
    }

    /** 1.7 client: see {@link #eyeHeightUncertain}. */
    public void setLegacyEye(boolean legacyEye) {
        this.legacyEye = legacyEye;
    }

    /** Its sneak state arrives late or never ({@link Protocols#sneaksLate}): any tick may have had the other one. */
    public void setSneakLate(boolean sneakLate) {
        this.sneakLate = sneakLate;
    }

    public boolean sneakLate() {
        return sneakLate;
    }

    /** True if the sneak state changed in the last {@code ticks} ticks, so both eye heights are plausible. */
    public boolean sneakChangedWithin(int ticks) {
        return sneakLate || sneakChangedTick != Long.MIN_VALUE && tick - sneakChangedTick <= ticks;
    }

    /**
     * True when a sprint action since the last reset told the client's sprint state: the 1.8.9 client sends one exactly
     * when {@code isSprinting()} differs from the state it last sent ({@code onUpdateWalkingPlayer}), so
     * {@link #sprinting()} is then the state the client moved with in the last tick.
     */
    public boolean sprintKnown() {
        return sprintKnown;
    }

    public boolean sprinting() {
        return sprinting;
    }

    /** True if a sprint action changed the sprint state in the last {@code ticks} ticks. */
    public boolean sprintChangedWithin(int ticks) {
        return sprintChangedTick != Long.MIN_VALUE && tick - sprintChangedTick <= ticks;
    }
}
