package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.EyeSlack;
import com.rajozost.anticheat.core.combat.PickView;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.MobHulls;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.PistonEvents;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;

/** The client as the one who aims: its eye, look, pose, reach and item, for the {@link AttackGeometry} of its picks. */
final class Attacker {

    /** A modern server refuses an attack on a box farther than the reach plus this ({@code handleInteract}). */
    private static final double SERVER_REACH_BUFFER = 3.0D;

    /**
     * A tick of a piston moves what stands before it this far, after the client has sent the tick's position ({@code
     * TileEntityPiston.launchWithSlimeBlock}).
     */
    private static final double PISTON_STEP = 0.5625D;
    /** At most this much of it is taken back by the client's own move in the next tick: then the block is in the way. */
    private static final double PISTON_GAP = 0.0625D;
    /** Both its ticks and the last quarter: a player the client shows, until the server says where it is. */
    private static final double PISTON_PUSH = 2.0D * PISTON_STEP + 0.25D;
    /** Pistons farther away move nobody in a fight. */
    private static final double PISTONS_WITHIN = 24.0D;

    final AttackGeometry geometry = new AttackGeometry();
    private final PlayerContext owner;
    private final SelfState self;
    private final GameModeTracker gameMode;
    private final PickView view = new PickView();
    /** The rotation of the flying packet that ends the tick being judged. */
    private float yaw;
    private float pitch;
    private boolean spear;
    /**
     * A 1.9+ client: its eye at an attack is the one of the sneak state it last sent. It sends every change in the tick
     * that made it, after that tick's attacks (the pose follows in the same tick, docs/CLIENT-1.9.md), and picks the next
     * tick's target with it. So the state when the attack arrived is certain, and a client that toggles sneaking between
     * its hits does not get both heights (0.35 apart from 1.14).
     */
    private boolean sneakAtArrival;
    private final PistonEvents pistons = new PistonEvents();
    /** When the tick of the picks being judged ended or, if it has not, now; and how far it moved along one axis. */
    private long pickNanos;
    private double moved;
    private final double[] hullBox = new double[6];
    private final double[] eyeHeights = new double[2];
    private final double[] eyeBox = new double[6];

    Attacker(PlayerContext owner, SelfState self, GameModeTracker gameMode) {
        this.owner = owner;
        this.self = self;
        this.gameMode = gameMode;
    }

    /** The client's release and whether each of its ticks ends with a flying packet ({@link AttackGeometry#setVersion}). */
    void setVersion(int protocol, boolean tickEnd, int serverProtocol) {
        geometry.setVersion(protocol, tickEnd);
        sneakAtArrival = Protocols.newerThan18(protocol);
        if (serverProtocol != Protocols.V1_8) {
            geometry.nativeItems();
        }
    }

    /**
     * A tick to judge ends with the rotation {@code yaw}, {@code pitch}. {@code oneTick}: the span since the previous
     * flying packet was certainly one tick ({@link EyeSlack#setSpan}). {@link #endSpan} afterwards.
     */
    void startSpan(float yaw, float pitch, boolean oneTick) {
        this.yaw = yaw;
        this.pitch = pitch;
        geometry.eyeSlack().setSpan(oneTick);
        if (!oneTick && owner.answersHideTicks()) {
            geometry.eyeSlack().setHiddenTick();
        }
    }

    void endSpan() {
        geometry.eyeSlack().setSpan(false);
    }

    /** {@code S24} of a piston. */
    void piston(int x, int y, int z, long nanos) {
        if (Math.max(Math.abs(self.x() - x), Math.max(Math.abs(self.y() - y), Math.abs(self.z() - z))) <= PISTONS_WITHIN) {
            pistons.add(x, y, z, nanos);
        }
    }

    /** The next picks are judged as they arrive, before their tick's position is known. */
    void arriving(long nanos) {
        pickNanos = nanos;
        moved = PISTON_STEP;
    }

    /** The next picks are judged at the packet that ends their tick, with this position if it has one. */
    void ending(long nanos, boolean hasPos, double x, double y, double z) {
        pickNanos = nanos;
        moved = hasPos ? Math.max(Math.abs(x - self.x()), Math.max(Math.abs(y - self.y()), Math.abs(z - self.z()))) : 0.0D;
    }

    /**
     * Before the geometry of a pick on {@code target} (null: none that a piston moves): how far a piston may have moved
     * either. The eye no farther than the tick's position shows, as that packet came after the push. Returns that.
     */
    double against(TrackedPlayer target) {
        double push = 0.0D;
        if (target != null && pistons.row(target.serverX(), target.serverY(), target.serverZ(), self.x(), self.y(),
                self.z(), pickNanos)) {
            push = PISTON_PUSH;
        } else if (pistons.row(self.x(), self.y(), self.z(), Double.NaN, Double.NaN, Double.NaN, pickNanos)) {
            push = Math.min(PISTON_STEP, moved + PISTON_GAP);
        }
        geometry.eyeSlack().setPush(push);
        return push;
    }

    /**
     * The pose facts for the geometry: it may sprint (so swim) when sprinting, unknown, or stopped since the last tick
     * began (the pose follows a tick later), and it may fly with the abilities.
     */
    void pose() {
        boolean low = self.sprinting() || !self.sprintKnown() || self.sprintChangedWithin(1);
        ModernSelf modern = owner.modernSelf();
        if (modern != null) {
            boolean lying = modern.lowPosePossible();
            low |= lying;
            geometry.eyes().setLying(lying);
            geometry.eyes().setScale(modern.scale());
        }
        geometry.eyes().setPose(low, owner.abilities().possiblyMayFly());
        geometry.eyes().setWorldKnown(owner.blocksKnown());
    }

    /** As {@link #pose}, without the swimming pose. */
    void upright() {
        geometry.eyes().setPose(false, owner.abilities().possiblyMayFly());
    }

    /** Where the client stood for a pick of this tick, with its own sneak state. */
    PickView eye() {
        return eye(self.sneaking(), self.eyeHeightUncertain() || toldOtherwise(self.sneaking()));
    }

    /** {@link #eye()} at {@code a}, with the sneak state it arrived with if that is certain. */
    PickView eye(PendingAttack a) {
        return sneakAtArrival && !self.sneakLate() ? eye(a.sneaking, toldOtherwise(a.sneaking)) : eye();
    }

    /** A modern server's word for its pose may have replaced the one of its own keys for this tick's pick. */
    private boolean toldOtherwise(boolean sneaking) {
        ModernSelf modern = owner.modernSelf();
        long acked = owner.latency().ackedSequence();
        return modern != null && (owner.blocksKnown() ? modern.otherPoseCame(sneaking, acked)
                : modern.otherEyePossible(sneaking, acked));
    }

    private PickView eye(boolean sneaking, boolean uncertain) {
        return view.at(self.baseX(), self.baseY(), self.baseZ(), self.positionExact()).sneaking(sneaking, uncertain);
    }

    /** {@code eye} with the rotations around the flying packet that ends the tick ({@link #startSpan}). */
    PickView look(PickView eye) {
        return eye.looking(self.yaw(), self.pitch(), yaw, pitch, self.tickYaw(), self.tickPitch());
    }

    /** False while no eye or look is known. */
    boolean placed() {
        return self.hasPosition() && self.hasLook();
    }

    /** The client may be in {@code mode} for a pick with everything before {@code processedSeq} processed (-1: acked). */
    boolean mayBe(int mode, long processedSeq) {
        return gameMode.possiblyAtPick(mode, owner.legacyClient(), processedSeq);
    }

    /**
     * How far the client may hit an entity, for a pick with everything written before transaction {@code processedSeq}
     * processed (-1: what it answered). 1.8 clients: 6.0 in creative ({@code PlayerControllerMP.extendedReach}), else
     * 3.0, and ViaVersion gives newer ones the same; a modern server tells a 1.20.5+ client its reach. One that holds
     * its answers keeps no older reach for that (review 2026-12-21).
     */
    double reach(long processedSeq) {
        ModernSelf modern = owner.modernSelf();
        return modern != null && Protocols.hasAttribute(owner.protocol(), ConnectionEvents.ATTRIBUTE_ENTITY_RANGE)
                ? modern.entityRange(processedSeq)
                : mayBe(GameModeTracker.CREATIVE, processedSeq) ? AttackResult.CREATIVE_REACH
                : AttackResult.SURVIVAL_REACH;
    }

    /** A spear was in the hand in this tick: its attacks may hit what the spear aimed at ({@code setSpear}). */
    void spear() {
        spear = true;
    }

    /** For picks of this tick, whose hit point tells what they aimed with: a spear's too if one was in the hand. */
    boolean takeSpear() {
        geometry.setSpear(spearExtra(reach(-1L), -1L));
        return spear;
    }

    void noSpear() {
        spear = false;
        geometry.setSpear(0.0D);
    }

    /**
     * How far beyond the reach a spear's ray goes, 0 without one in this tick: 4.5 blocks (6.5 in creative) and the
     * client's motion along it, at most what the last tick moved it and gravity adds. A knockback or teleport that the
     * position may not show yet can add any motion, up to what the server accepts. Above 0 with a longer reach too.
     */
    double spearExtra(double reach, long processedSeq) {
        if (!spear) {
            return 0.0D;
        }
        double range = gameMode.possiblyAtPick(GameModeTracker.CREATIVE, false, processedSeq) ? 6.5D : 4.5D;
        return owner.pushMayBeUnseen() ? SERVER_REACH_BUFFER : Math.max(1.0E-9D,
                Math.min(SERVER_REACH_BUFFER, range - reach + Math.sqrt(self.movedSq()) + 0.08D));
    }

    /**
     * ReachB's bound on a mob kept as a box ({@link MobHulls}): from the eye (its sneak state's heights, the omission
     * slack) to the box of every hitbox the client can show it with, grown by the border.
     */
    double hullDistance(MobHulls.Hull hull) {
        hull.positionBox(hullBox);
        geometry.eyes().range(self.sneaking(), self.eyeHeightUncertain(), eyeHeights);
        int protocol = owner.protocol();
        double w = MobSizes.spawnHalfWidth(hull.type, protocol);
        eyeBox[0] = self.baseX();
        eyeBox[1] = self.baseY() + eyeHeights[0];
        eyeBox[2] = self.baseZ();
        eyeBox[3] = self.baseX();
        eyeBox[4] = self.baseY() + eyeHeights[1];
        eyeBox[5] = self.baseZ();
        return geometry.boxPointDistance(eyeBox, geometry.eyeSlack().of(self.positionExact()), hullBox[0] - w,
                hullBox[1], hullBox[2] - w, hullBox[3] + w, hullBox[4] + MobSizes.height(hull.type, protocol),
                hullBox[5] + w);
    }
}
