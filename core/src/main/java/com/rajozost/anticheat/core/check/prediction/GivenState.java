package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.ClientFlight;
import com.rajozost.anticheat.core.movement.ClientJumpBoost;
import com.rajozost.anticheat.core.movement.ClientSpeed;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.self.SelfWord;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * Network thread: what the server gave the client that its movement depends on (food, effects, the speed attribute,
 * flight), as far as the transactions the client answered tell which of it the client holds.
 */
final class GivenState {

    private static final int JUMP_BOOST = 8;
    private static final int HASTE = 3;
    private static final int BLINDNESS = 15;
    private static final int WEAKNESS = 18;
    /** {@code Entity}'s flag 3, of its flag byte. */
    private static final int SPRINT_FLAG = 8;
    /** 1.8.9 {@code EntityPlayerSP.onLivingUpdate}: sprinting needs food above 6 (or being allowed to fly). */
    static final int SPRINT_FOOD = 6;

    // The food the client certainly has, and S06 sent it may not have processed yet. The client only lowers its food
    // itself (exhaustion), never raises it, so it has at most the confirmed level.
    private int foodConfirmed = 20;
    private int foodPending;
    private int foodPendingMin;
    private int foodPendingMax;
    private long foodSeq = -1;
    // Certainly blind, and a change sent the client may not have processed yet.
    private boolean blindConfirmed;
    private boolean blindPending;
    private long blindSeq = -1;
    /** The client's movement speed attribute (S20 snapshots, new entities, its own sprint modifier). */
    private final ClientSpeed speed = new ClientSpeed();
    /** The client's {@code isFlying} and fly speed (S39, C13, new entities). */
    private final ClientFlight flight = new ClientFlight();
    /** The client's Jump Boost (S1D, S1E, new entities). */
    private final ClientJumpBoost jump = new ClientJumpBoost();
    /** Weakness, whose levels reach the client as those of Jump Boost do. */
    private final ClientJumpBoost weakness = new ClientJumpBoost();
    /** Haste, the same way. */
    private final ClientJumpBoost haste = new ClientJumpBoost();
    /** What only a modern server gives. */
    private final GivenTraits traits = new GivenTraits();
    /** What a 1.8.8 server says of a 1.13+ client's sprint; null until it does. */
    private SelfWord told;
    /** The other attribute the client may hold in this tick (else its own). */
    private float altWalk;
    private float altSprint;

    void effect(PlayerContext player, int effectId, int amplifier) {
        checkRespawn(player);
        if (effectId == BLINDNESS) {
            settleBlind(player.latency().ackedSequence());
            if (blindSeq >= 0) {
                // A change still in flight: the client may hold either, so only a run of the same keeps "certain".
                blindConfirmed = blindConfirmed && blindPending;
            }
            blindPending = amplifier >= 0;
            blindSeq = player.latency().sentSequence();
            return;
        }
        // Speed and Slowness reach the client's movement only through the S20 that follows ({@link ClientSpeed}).
        ClientJumpBoost levels = effectId == JUMP_BOOST ? jump : effectId == WEAKNESS ? weakness
                : effectId == HASTE ? haste : null;
        if (levels != null) {
            levels.effect(player.latency().ackedSequence(), amplifier, player.latency().sentSequence(),
                    player.protocol());
        } else if (player.modernSelf() != null
                && (effectId != GivenTraits.WEAVING || player.protocol() >= Protocols.V1_20_5)) {
            traits.effect(effectId, amplifier, player.latency().sentSequence(), player.protocol());
        }
    }

    void abilities(PlayerContext player, int flags, float flySpeed) {
        checkRespawn(player);
        flight.server(player.latency().sentSequence(), flags, flySpeed);
    }

    void clientAbilities(PlayerContext player, int flags) {
        flight.client(flags, player.latency().ackedSequence());
    }

    void movementSpeed(PlayerContext player, double base, long[] uuidMost, long[] uuidLeast, double[] amounts,
                       int[] operations) {
        checkRespawn(player);
        speed.attributes(player.latency().sentSequence(), base, uuidMost, uuidLeast, amounts, operations);
    }

    void food(PlayerContext player, int food) {
        checkRespawn(player);
        settleFood(player.latency().ackedSequence());
        foodPendingMax = foodSeq >= 0 ? Math.max(foodPendingMax, food) : food;
        foodPendingMin = foodSeq >= 0 ? Math.min(foodPendingMin, food) : food;
        foodPending = food;
        foodSeq = player.latency().sentSequence();
    }

    /**
     * A new player entity starts with 20 food and no effects; the server's S06/S1D for it follow (checked as soon as
     * the next of them or a tick comes, so an S06/S1D sent right after the respawn counts for the new entity).
     */
    void checkRespawn(PlayerContext player) {
        if (speed.respawns(player.respawns(), player.respawnsOnly(), player.lastRespawnSeq(),
                player.latency().sentSequence())) {
            // The new entity has no effects: they come back only with a new S1D.
            jump.server(player.latency().ackedSequence(), 0, speed.newEntitySeq());
            weakness.server(player.latency().ackedSequence(), 0, speed.newEntitySeq());
            haste.server(player.latency().ackedSequence(), 0, speed.newEntitySeq());
            flight.newEntity(speed.newEntitySeq());
            traits.newEntity(speed.newEntitySeq());
            foodConfirmed = 20;
            foodSeq = -1;
            blindConfirmed = false;
            blindPending = false;
            blindSeq = -1;
        }
    }

    void settleBlind(long acked) {
        if (blindSeq >= 0 && acked > blindSeq) {
            blindConfirmed = blindPending;
            blindSeq = -1;
        }
    }

    void settleFood(long acked) {
        if (foodSeq >= 0 && acked > foodSeq) {
            foodConfirmed = foodPending;
            foodSeq = -1;
        }
    }

    /** At a tick, before anything reads the effects. */
    void tickEffects(long acked) {
        jump.tick(acked);
        weakness.tick(acked);
    }

    /** At a tick: the client's own sprint modifier ({@link ClientSpeed#tick}). */
    void tickSprint(long acked, long saidAcked, boolean sprint, boolean stopEcho, boolean startEcho) {
        speed.tick(acked, saidAcked, sprint, stopEcho, startEcho);
    }

    boolean surelyNotWeak() {
        return weakness.level() == 0 && weakness.levels() == 1;
    }

    boolean surelyBlind() {
        return blindConfirmed && (blindSeq < 0 || blindPending);
    }

    boolean maybeBlind() {
        return blindConfirmed || blindPending || blindSeq >= 0;
    }

    /** An S06 the client may not have processed yet. */
    boolean foodUnsure() {
        return foodSeq >= 0;
    }

    /** The client may have too little food to sprint. */
    boolean maybeHungry() {
        return foodConfirmed <= SPRINT_FOOD || foodSeq >= 0 && foodPendingMin <= SPRINT_FOOD;
    }

    /** {@code EntityPlayerSP.onLivingUpdate}: food > 6 || capabilities.allowFlying (the client's, from S39). */
    boolean surelyHungry() {
        return foodConfirmed <= SPRINT_FOOD && (foodSeq < 0 || foodPendingMax <= SPRINT_FOOD) && !flight.mayAllow();
    }

    /** At a tick: the flight, movement speed and Jump Boost the client may hold in it, as {@link TickQueue} flags. */
    int speedFlags(SelfState self, long acked) {
        int flags = 0;
        flight.tick(acked);
        if (flight.speedUnsure() && (flight.mask() & ClientFlight.FLYING) != 0) {
            flags |= TickQueue.FLY_SPEED_UNSURE;
        }
        boolean effectUnsure = jump.levels() > 1;
        boolean speedUnsure = speed.unsure();
        altWalk = speed.walk();
        altSprint = speed.sprint();
        if (speedUnsure) {
            altWalk = speed.unsureValue(false);
            altSprint = speed.unsureValue(true);
        }
        if (jump.levels() > 2 || speedUnsure && (Float.isNaN(altWalk) || Float.isNaN(altSprint))) {
            // Several attribute snapshots or Jump Boosts may each be the last handled: followed, not judged.
            flags |= TickQueue.EFFECT_UNSURE;
        } else if (effectUnsure && speedUnsure) {
            // An S20 and an S1D both maybe handled (in either order, so each alone too): every combination.
            flags |= TickQueue.EFFECT_ALT | TickQueue.EFFECT_MIX;
        } else if (effectUnsure || speedUnsure) {
            flags |= TickQueue.EFFECT_ALT;
        }
        if (self.keysUnsureLastTick()) {
            flags |= TickQueue.EFFECT_UNSURE;
        }
        // After an S20 or a new entity the client holds that sprint modifier until it sets its own sprint state.
        if (speed.sprintEither(self.sprinting())) {
            flags |= TickQueue.SPEED_EITHER;
        }
        return flags;
    }

    /**
     * A 1.8.8 server's byte of the player's own flags. It takes a 1.13+ client's swim away with its sprint until the
     * next tick works both out again: ViaVersion leaves out the bit that would name one.
     */
    void selfFlags(PlayerContext player, int flags) {
        if (player.modernSelf() == null && Protocols.swims(player.protocol())) {
            told = told == null ? new SelfWord() : told;
            told.onFlags(flags & SPRINT_FLAG, player.latency().sentSequence());
        }
    }

    /** With {@link TickQueue#lock} held: what the client holds in the tick at {@code i}; {@code own}: null on 1.8.8. */
    void write(TickQueue ring, int i, long acked, ModernSelf own) {
        ring.walk[i] = speed.walk();
        ring.sprint[i] = speed.sprint();
        ring.jump[i] = jump.level();
        ring.altWalk[i] = altWalk;
        ring.altSprint[i] = altSprint;
        ring.altJump[i] = jump.alt();
        ring.fly[i] = flight.mask();
        ring.flySpeed[i] = flight.speed();
        ring.flyToggle[i] = flight.toggle();
        if (own != null) {
            if (ring.own == null) {
                ring.makeOwn();
            }
            ring.word[i] = own.word.tick(acked);
            ring.rockets[i] = own.rockets.most(acked);
            ring.sureRockets[i] = own.rockets.least(acked);
            if (!traits.write(own, acked, ring.own[i])) {
                ring.flags[i] |= TickQueue.EFFECT_UNSURE;
            }
        } else if (told != null) {
            ring.word = ring.word == null ? new long[TickQueue.MAX_QUEUED] : ring.word;
            ring.word[i] = told.tick(acked);
        }
        ring.haste[i] = Math.max(0, haste.highest(acked));
    }
}
