package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackCharge;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * Network thread: what the packets tell of the client's sprint: whether a hit slowed it, and whether a start or a stop
 * can be its own ({@link TickQueue#HIT_SURE}, {@link TickQueue#BLIND_START}, {@link TickQueue#KEYLESS_START}, {@link
 * TickQueue#STOP_FREE}, {@link TickQueue#HUNGRY}).
 */
final class SprintFacts {

    /**
     * 1.8.9 {@code EntityPlayerSP.sprintingTicksLeft}: {@code setSprinting(true)} sets 600 and the sprint stops 600
     * ticks later (a player not holding the sprint key then sends the stop). {@link #sinceStart} reads 599 in that
     * tick.
     */
    static final int SPRINT_TICKS = 599;

    private final GivenState given;
    private final SprintEchoes echoes = new SprintEchoes();
    private final SprintKeys keys = new SprintKeys();
    /**
     * After the client stopped sprinting, the server may still echo its earlier sprint state back in the player's own
     * metadata ({@code S1C}), which sets the client's flag again without the start rules. Where the trace has no such
     * flags ({@link PlayerContext#selfFlagsReported}): judged once the client answered a transaction written after the
     * server processed the stop.
     */
    private long stopSeq = -1;
    /** Client ticks since the last {@code START_SPRINTING}; {@link Integer#MAX_VALUE} before the first. */
    private int sinceStart = Integer.MAX_VALUE;
    private long prevTickAcked = -1;
    private boolean lastSprint;
    /** The shift key of the tick before (1.14+: this tick's crouching pose). */
    private boolean lastSneak;
    // This tick's attacks: on a player entity of the client, the first one (1.9+: at full charge), any not surely one.
    private int playerHits;
    private boolean attacked;
    private boolean firstCharged;
    private boolean unclearHit;
    // This tick's attacks as they arrived: with an item that surely has Knockback, any other.
    private boolean knockbackHit;
    private boolean otherHit;

    SprintFacts(GivenState given) {
        this.given = given;
    }

    /** {@link com.rajozost.anticheat.core.movement.ClientTick#keys} of the last {@link #tick}. */
    int reportedKeys() {
        return keys.reported();
    }

    void selfFlags(PlayerContext player, int flags) {
        echoes.onSelfFlags(flags, player.latency().sentSequence());
        given.selfFlags(player, flags);
    }

    void flagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        echoes.onFlagPacket(cause, target, player.latency().sentSequence());
        if (cause == PlayerContext.FlagCause.ATTACK) {
            boolean knockback = player.hand().surelyKnockback() && !player.gameMode().possibly(GameModeTracker.CREATIVE);
            knockbackHit |= knockback;
            otherHit |= !knockback;
        }
    }

    void attack(AttackResult attack) {
        boolean onPlayer = attack.status == AttackResult.Status.OK || attack.status == AttackResult.Status.DEGRADED
                || attack.status == AttackResult.Status.UNAIMED;
        if (onPlayer) {
            playerHits++;
        } else if (attack.status != AttackResult.Status.UNKNOWN_TARGET) {
            unclearHit = true;
        }
        // Sprint reported before the hit is not the order a vanilla client sends (KillAuraA): its sprint is not known.
        unclearHit |= attack.afterEntityAction;
        if (!attacked) {
            attacked = true;
            firstCharged = onPlayer && attack.charge == AttackCharge.FULL;
        }
    }

    /**
     * Whether a hit of this tick certainly slowed the client: {@code EntityPlayer.attackTargetEntityWithCurrentItem}
     * counts sprinting as one knockback level, and with one the attacker loses 40 % of its sideways motion when the hit
     * lands, which it always does on another player's entity ({@code EntityOtherPlayerMP.attackEntityFrom}) and never
     * on a mob's. The hit is made before the move and before the tick's own sprint report, so with the sprint of the
     * tick before, unless the server's echo of the flags may have stopped that unseen ({@link SprintEchoes}). 1.9+:
     * only with a charge above 0.9, which an attack earlier in the tick resets. An item with Knockback has a level of its
     * own: every hit slows, sprinting or not and at any charge, up to 1.20.6 (1.21 asks the server for its knockback). In
     * creative the client fills its slots itself.
     */
    boolean surelySlowed(PlayerContext player, int protocol, long acked, int ghosts) {
        boolean modern = Protocols.newerThan18(protocol);
        boolean sprintHit = lastSprint && (!modern || firstCharged) && !maybeStopEcho(player, acked);
        boolean slowed = playerHits > 0 && !unclearHit && (!modern || ghosts == 0) && given.surelyNotWeak()
                && (sprintHit || knockbackHit && !otherHit && protocol < Protocols.V1_21);
        playerHits = 0;
        knockbackHit = false;
        otherHit = false;
        attacked = false;
        firstCharged = false;
        unclearHit = false;
        return slowed;
    }

    /**
     * Whether it may crouch without the key, crawl, or lie as after a glide ({@code LivingEntity.isVisuallySwimming}),
     * which scales the keys as the crouch does.
     */
    private static boolean maybeLow(PlayerContext player, long acked) {
        ModernSelf modern = player.modernSelf();
        return modern != null && (modern.lowPosePossible()
                || modern.otherEyePossible(player.self().sneaking(), acked));
    }

    private boolean maybeStopEcho(PlayerContext player, long acked) {
        return echoes.possible(player.selfFlagsReported(), acked, prevTickAcked);
    }

    /**
     * At a tick, once: its sprint, food and Blindness as {@link TickQueue} flags, and the client's sprint modifier in
     * {@link GivenState}. {@code itemPossible}: an item may be in use.
     */
    int tick(PlayerContext player, int protocol, long acked, int ghosts, boolean itemPossible) {
        SelfState self = player.self();
        boolean sprint = self.sprinting();
        // A stop may be the server's sprint-off echo, which leaves the sprint modifier on, and a start its sprint-on
        // echo, which leaves it off (ClientSpeed, SprintEchoes).
        boolean startEcho = !lastSprint && sprint
                && echoes.possibleStart(player.selfFlagsReported(), acked, prevTickAcked);
        given.tickSprint(acked, player.order().sprintAcked(), sprint,
                lastSprint && !sprint && maybeStopEcho(player, acked), startEcho);
        int flags = given.speedFlags(self, acked);
        if (lastSprint && !sprint) {
            stopSeq = player.latency().sentSequence();
        }
        given.settleBlind(acked);
        boolean keyless = keys.tick(player, protocol,
                itemPossible || self.sneaking() || lastSneak || self.sneakLate() || maybeLow(player, acked));
        if (sprint && !lastSprint && !startEcho
                && (player.selfFlagsReported() || stopSeq < 0 || acked > stopSeq)) {
            flags |= (given.surelyBlind() ? TickQueue.BLIND_START : 0) | (keyless ? TickQueue.KEYLESS_START : 0);
        }
        given.settleFood(acked);
        if (lastSprint && !sprint && stopUnexplained(player, protocol, acked, ghosts != 0, itemPossible)) {
            flags |= TickQueue.STOP_FREE;
        }
        echoes.tickEnd(sprint, acked);
        prevTickAcked = acked;
        if (sprint && !lastSprint) {
            sinceStart = 0;
        } else if (sinceStart < Integer.MAX_VALUE) {
            sinceStart++;
        }
        lastSprint = sprint;
        lastSneak = self.sneaking();
        if (given.surelyHungry()) {
            flags |= TickQueue.HUNGRY;
        }
        return flags;
    }

    /**
     * This tick's {@code STOP_SPRINTING} has none of the client's reasons the packets show (see {@link
     * TickQueue#STOP_FREE}); the move decides the rest (forward key, sneaking, item, wall). A 1.9+ client stops for the
     * same ones ({@code LocalPlayer.aiStep}), 1.21.4 also for the crouching pose (the shift key of the tick before) or
     * an item in use, 1.21.9+ also for blindness; and not after a tick it may have run without a packet, whose move may
     * have hit a wall.
     */
    private boolean stopUnexplained(PlayerContext player, int protocol, long acked, boolean idleBefore,
                                    boolean itemPossible) {
        if (Protocols.newerThan18(protocol) && (idleBefore || itemPossible || lastSneak
                || Protocols.blindnessStopsSprint(protocol) && given.maybeBlind())) {
            return false;
        }
        if (player.legacyClient() || acked <= player.newEntitySeq() || player.clicks().movementAttacksThisTick() > 0
                || sinceStart >= SPRINT_TICKS) {
            return false;
        }
        return !given.maybeHungry() && !maybeStopEcho(player, acked);
    }
}
