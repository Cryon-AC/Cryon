package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.TeleportMotions;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.PutBacks;
import com.rajozost.anticheat.core.version.Protocols;

/** Network thread: writes what is known of each client tick into the {@link TickQueue}. No allocation per tick. */
final class TickWriter {

    /**
     * KillAuraH judges key changes only this many ticks after an attack: a silent aura's rotations differ from the
     * camera only while it has a target, and outside fights a legit client's W+strafe to W while turning toward the
     * walk fits now and then (simulated legit client, 1 in 80 runs of 6000 ticks).
     */
    static final int FIGHT_TICKS = 40;

    private final PredictionState state;
    private final TickQueue ring;
    private final VelocityQueue velocities;
    private final GivenState given;
    private final SprintFacts sprints;
    private final HeldUse use;

    private final Meetings meetings = new Meetings();
    private final ShownBoats boats = new ShownBoats();

    private int ticksSinceAttack = Integer.MAX_VALUE;
    private long lastPutBacks;
    private long lastTeleportAnswers;
    private int lastNewEntities;
    /** The client's version changed since the last tick given to the predictor. */
    private boolean renamed;
    private long lastLostTeleports;
    /** Flags the next queued tick takes over from those that found the queue full. */
    private int lost;
    /** Translator idle packets since the last tick of a client that skips idle ticks. */
    private int fillers;
    private int lastSneakChanges;
    private int lastSprintChanges;
    /** No tick of the client may be missing between the last one and this one. */
    private boolean oneTick;
    /** The client let go of the item it used since the last tick. */
    boolean letGo;
    /** Client ticks since it began to use the item. */
    private int usedTicks = DRAWN_TICKS;
    /** {@code TridentItem.releaseUsing}: a trident is thrown after this many. */
    private static final int DRAWN_TICKS = 10;
    /** The position last reported in a tick. */
    private double reportedX = Double.NaN;
    private double reportedY = Double.NaN;
    private double reportedZ = Double.NaN;

    TickWriter(PredictionState state, TickQueue ring, VelocityQueue velocities, GivenState given, SprintFacts sprints,
            HeldUse use) {
        this.state = state;
        this.ring = ring;
        this.velocities = velocities;
        this.given = given;
        this.sprints = sprints;
        this.use = use;
    }

    /** The client began to use an item. */
    void useStarted() {
        usedTicks = 0;
        letGo = false;
    }

    void tick(PlayerContext player, long nanos) {
        state.legacy = player.legacyClient();
        if (player.protocol() != state.protocol) {
            state.protocol = player.protocol();
            renamed = true;
        }
        if (player.serverProtocol() != state.serverProtocol) {
            state.serverProtocol = player.serverProtocol();
        }
        state.skips = player.skipsTicks();
        int ghosts = 0;
        oneTick = true;
        if (player.skipsTicks()) {
            if (player.tickStatusOnly()) {
                // The translator's idle packet (ViaVersion on a proxy, or with nms-player-ticking off), not a tick of
                // the client: it may have run an idle tick then, which the next tick tries (MovementPredictor ghosts).
                fillers = Math.min(fillers + 1, ClientTick.MAX_GHOSTS);
                return;
            }
            ghosts = skipped(player);
        }
        state.latency = player.latency();
        state.window = player.window();
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        if (state.uuid == null) {
            state.uuid = player.uuid();
            state.name = player.name();
        }
        state.pingNanos = player.latency().medianRttNanos();
        boolean teleported = player.teleportAnswers() != lastTeleportAnswers;
        lastTeleportAnswers = player.teleportAnswers();
        if (teleported && player.answersHideTicks()) {
            ghosts = 1;
            oneTick = false;
        }
        PutBacks back = teleported ? null : player.putBack();
        int flags = startFlags(player, acked, teleported, back) | ownFlags(self, player.clicks().attacksThisTick() > 0);
        // No crowding test: the 1.8.9 client never pushes its own player away from other players or mobs
        // (EntityLivingBase.collideWithNearbyEntities runs only on the server, which sends no velocity for it), so a
        // fight at close range moves the client exactly as alone. Ticks there are judged.
        given.checkRespawn(player);
        given.tickEffects(acked);
        if (sprints.surelySlowed(player, state.protocol, acked, ghosts)) {
            flags |= TickQueue.HIT_SURE;
        }
        flags |= sprints.tick(player, state.protocol, acked, ghosts, use.possible()) | use.windowFlags(player);
        // 1.9+: an item may be in use the server does not see (the off hand, a shield the translator shows): both.
        int item = use.possible() || Protocols.newerThan18(state.protocol) ? 2 : 0;
        flags |= use.tick(player, state.protocol, acked, oneTick);
        queue(player, nanos, flags, item, ghosts, teleported, back);
        letGo = false;
        usedTicks = Math.min(DRAWN_TICKS, usedTicks + 1 + (ghosts & 0xFF));
        reportedX = self.baseX();
        reportedY = self.baseY();
        reportedZ = self.baseZ();
    }

    /** {@link TickQueue#ghosts}: the ticks the client may have skipped before this one, and what they may have held. */
    private int skipped(PlayerContext player) {
        int ghosts = Math.min(fillers + player.spans().maySkipBeforeTick(), ClientTick.MAX_GHOSTS);
        oneTick = fillers + player.spans().skippedBeforeTick() == 0;
        fillers = 0;
        // The client sends its sneak and sprint changes in the ticks it skips too: two or more since the last
        // flying packet passed through the other state, which a skipped tick may have run with.
        SelfState s = player.self();
        if (s.sneakChanges() - lastSneakChanges >= 2) {
            ghosts |= TickQueue.GHOST_SNEAK_EITHER;
        }
        if (s.sprintChanges() - lastSprintChanges >= 2) {
            ghosts |= TickQueue.GHOST_SPRINT_EITHER;
        }
        lastSneakChanges = s.sneakChanges();
        lastSprintChanges = s.sprintChanges();
        return ghosts;
    }

    /** Where the tick starts: at a teleport's target, out of a block that put the client back, or not known. */
    private int startFlags(PlayerContext player, long acked, boolean teleported, PutBacks back) {
        SelfState self = player.self();
        int flags = 0;
        boolean usable = self.hasPosition() && self.hasLook() && player.selfEntityId() != -1
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !player.riding().possiblyRiding(player.selfEntityId(), acked)
                && !player.possiblyDead(acked) && !player.loadingWorld();
        ModernSelf modern = player.modernSelf();
        if (!usable || modern != null && !sized(modern)) {
            flags |= TickQueue.UNKNOWN;
        }
        if (modern != null) {
            flags |= (modern.startedGlide() ? TickQueue.STARTS_GLIDE : 0)
                    | (meetings.possible(player, teleported, back != null) ? TickQueue.MET : 0)
                    | (meetings.pushers.passed ? TickQueue.PASSED : 0)
                    | (modern.pulled(acked) ? TickQueue.FORGET : 0);
        } else if (boats.met(player, teleported, reportedX, reportedY, reportedZ)) {
            flags |= TickQueue.MET;
        }
        if (teleported) {
            flags |= TickQueue.RESET | player.teleportAnswerDoubt() << TickQueue.RESET_DOUBT;
            if (modern != null && player.teleportMotions().unsure()) {
                flags |= TickQueue.FORGET;
            }
        }
        if (player.maybeTeleportAnswer()) {
            flags |= TickQueue.MAYBE_ANSWER;
        }
        long putBacks = player.placements() - lastTeleportAnswers;
        if (back != null) {
            flags |= (putBacks != lastPutBacks ? TickQueue.PUT_BACK | TickQueue.PUT_BACK_LIKELY : TickQueue.PUT_BACK)
                    | (back.dug() ? 0 : TickQueue.PUT_BACK_CLICKED) | (back.loose() ? TickQueue.PUT_BACK_LOOSE : 0);
        }
        lastPutBacks = putBacks;
        if (player.pendingTeleports() > 0) {
            flags |= TickQueue.TELEPORT_PENDING;
        }
        if (renamed) {
            renamed = false;
            flags |= Protocols.newerThan18(state.protocol) ? TickQueue.FORGET | TickQueue.NAMED : TickQueue.FORGET;
        }
        if (player.newEntities() != lastNewEntities || player.lostTeleports() != lastLostTeleports) {
            lastNewEntities = player.newEntities();
            lastLostTeleports = player.lostTeleports();
            flags |= TickQueue.FORGET;
        }
        return flags;
    }

    /** On a modern server: it is as large as a player and does not sleep, as far as the server knows. */
    private static boolean sized(ModernSelf self) {
        return !self.tinyPossible() && self.scale().sure() && self.scale().applied() == 1.0D;
    }

    /** What the client said of itself. */
    private int ownFlags(SelfState self, boolean attacks) {
        int flags = 0;
        if (self.positionExact()) {
            flags |= TickQueue.EXACT;
        }
        if (self.onGround()) {
            flags |= TickQueue.GROUND;
        }
        if (self.sprinting()) {
            flags |= TickQueue.SPRINT;
        }
        if (self.sneaking()) {
            flags |= TickQueue.SNEAK;
        }
        if (attacks) {
            ticksSinceAttack = 0;
        } else if (ticksSinceAttack < Integer.MAX_VALUE) {
            ticksSinceAttack++;
        }
        if (ticksSinceAttack <= FIGHT_TICKS) {
            flags |= TickQueue.FIGHT;
        }
        return flags;
    }

    private void putBack(int i, PutBacks back) {
        ring.resetX[i] = back.x();
        ring.resetY[i] = back.y();
        ring.resetZ[i] = back.z();
        ring.resetSlackX[i] = back.fromX();
        ring.resetSlackY[i] = back.fromY();
        ring.resetSlackZ[i] = back.fromZ();
    }

    /** Hands the tick to the main thread. */
    private void queue(PlayerContext player, long nanos, int flags, int item, int ghosts, boolean teleported,
                       PutBacks back) {
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        synchronized (ring.lock) {
            if (ring.full()) {
                // The main thread fell behind: this tick is lost, and the prediction starts over at the next one that
                // finds room, which takes over what this one was to reset.
                ring.lost++;
                lost |= TickQueue.UNKNOWN | flags & (TickQueue.FORGET | TickQueue.NAMED);
                return;
            }
            flags |= lost;
            lost = 0;
            int i = (int) (ring.written % TickQueue.MAX_QUEUED);
            ring.flags[i] = flags;
            // The context counts the velocities from the join, this check from where it was registered.
            long unseen = player.serverMotions() - velocities.pushed;
            long later = player.pendingTeleportMotions();
            ring.later[i] = later == Long.MAX_VALUE ? later : later - unseen;
            if (back != null) {
                putBack(i, back);
            }
            if (teleported) {
                answered(player, i, unseen);
            }
            ring.x[i] = self.x();
            ring.y[i] = self.y();
            ring.z[i] = self.z();
            ring.yaw[i] = self.yaw();
            ring.pitch[i] = self.pitch();
            ring.acked[i] = acked;
            ring.proofs[i] = player.window().proofs();
            ring.nanos[i] = nanos;
            ring.item[i] = item;
            ring.keys[i] = sprints.reportedKeys();
            ring.attacks[i] = player.clicks().movementAttacksThisTick();
            given.write(ring, i, acked, player.modernSelf());
            if (ring.push != null) {
                Pushers pushers = meetings.pushers;
                ring.push[4 * i] = pushers.minX;
                ring.push[4 * i + 1] = pushers.maxX;
                ring.push[4 * i + 2] = pushers.minZ;
                ring.push[4 * i + 3] = pushers.maxZ;
            }
            if (ring.draws != null) {
                ring.draws[i] = (usedTicks == 0 ? TickQueue.DRAWN_STARTS : 0)
                        | (letGo && usedTicks >= DRAWN_TICKS ? TickQueue.DRAWN_ENDS : 0);
            }
            ring.ghosts[i] = self.sneakLate() ? ghosts | TickQueue.GHOST_SNEAK_LATE : ghosts;
            ring.boats.write(i, player.modernSelf() == null ? player.boats() : player.bodies().restingBoats(), self.x(),
                    self.y(), self.z());
            ring.written++;
        }
    }

    /** The client answered a teleport before this tick: it moved from there. */
    private void answered(PlayerContext player, int i, long unseen) {
        SelfState self = player.self();
        ring.resetX[i] = player.teleportAnswerX();
        ring.resetY[i] = player.teleportAnswerY();
        ring.resetZ[i] = player.teleportAnswerZ();
        // Omitted after the answer, a position is within 0.03 of the last one reported in a tick (SelfState);
        // so is every idle tick's before one with a position.
        boolean omitted = !self.positionExact();
        ring.resetSlackX[i] = omitted ? self.baseX() : reportedX;
        ring.resetSlackY[i] = omitted ? self.baseY() : reportedY;
        ring.resetSlackZ[i] = omitted ? self.baseZ() : reportedZ;
        ring.keeps[i] = player.teleportAnswerKeeps();
        if (ring.resetMotion != null) {
            TeleportMotions set = player.teleportMotions();
            ring.resetMotion[3 * i] = set.x();
            ring.resetMotion[3 * i + 1] = set.y();
            ring.resetMotion[3 * i + 2] = set.z();
        }
        ring.handled[i] = player.teleportAnswerMotions() - unseen;
        ring.clearedX[i] = player.teleportClearedX() - unseen;
        ring.clearedY[i] = player.teleportClearedY() - unseen;
        ring.clearedZ[i] = player.teleportClearedZ() - unseen;
    }
}
