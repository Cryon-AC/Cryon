package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Supplier;

/**
 * BadPackets: packets, values and orders the client never sends. The client code behind each rule is in
 * {@code docs/checks/badpackets.md}.
 */
public final class BadPacketsChecks extends CheckFamily implements PlayerContext.TransactionListener,
        PlayerContext.TickListener, PlayerContext.FlagListener, PlayerContext.ItemUseListener,
        PlayerContext.TeleportAnswerListener, PlayerContext.VehicleListener, PlayerContext.WindowListener,
        PlayerContext.PacketFieldListener, PlayerContext.InteractListener, PlayerContext.OffhandListener,
        PlayerContext.PlaceListener {

    private static final String[] DEAD_NAMES = {"", "attacked", "swung its arm", "started digging",
        "clicked a block or item", "right-clicked an entity"};
    /**
     * A use ViaVersion cancels on its own (a sword's main hand before its fake shield reached the off hand) is excused at
     * most once in this many tick-ending packets: the client's own flying packet of that tick follows it, so a client
     * that sends only use-shaped positions is still judged on every other one.
     */
    private static final int USE_DELAY_TICKS = 2;
    private static final String[] ORDER_NAMES = {"arm swing (C0A)", "dig/release/drop (C07)", "block/item click (C08)",
        "sprint/sneak action (C0B)", "slot change (C09)", "window click (C0E)", "entity right click (C02 interact)",
        "spear stab"};
    private static final CheckType[] TYPES = {CheckType.BADPACKETS_A, CheckType.BADPACKETS_B,
        CheckType.BADPACKETS_C, CheckType.BADPACKETS_D, CheckType.BADPACKETS_E, CheckType.BADPACKETS_F,
        CheckType.BADPACKETS_G, CheckType.BADPACKETS_H, CheckType.BADPACKETS_I, CheckType.BADPACKETS_J,
        CheckType.BADPACKETS_K, CheckType.BADPACKETS_L, CheckType.BADPACKETS_M,
        CheckType.BADPACKETS_N, CheckType.BADPACKETS_O, CheckType.BADPACKETS_P, CheckType.BADPACKETS_Q,
        CheckType.BADPACKETS_R, CheckType.BADPACKETS_S, CheckType.BADPACKETS_T, CheckType.BADPACKETS_U,
        CheckType.BADPACKETS_V, CheckType.BADPACKETS_W, CheckType.BADPACKETS_X, CheckType.BADPACKETS_Y,
        CheckType.BADPACKETS_Z};
    private static final int USE_UNKNOWN = 0;
    private static final int USE_SENT = 1;
    private static final int USE_RELEASED = 2;

    /** By the ordinal of their type. */
    private final PacketRule[] rules = new PacketRule[CheckType.values().length];
    private final PacketRule values = rule(CheckType.BADPACKETS_C);
    private final PacketRule repeats = rule(CheckType.BADPACKETS_D);
    private final PacketRule actionsPerTick = rule(CheckType.BADPACKETS_F);
    private final PacketRule windowActions = rule(CheckType.BADPACKETS_H);
    private final PacketRule releases = rule(CheckType.BADPACKETS_I);
    private final PacketRule teleportLooks = rule(CheckType.BADPACKETS_J);
    private final PacketRule afterMovement = rule(CheckType.BADPACKETS_K);
    private final PacketRule teleports = rule(CheckType.BADPACKETS_M);
    private final PacketRule deadActions = rule(CheckType.BADPACKETS_N);
    private final PacketRule abilities = rule(CheckType.BADPACKETS_O);
    private final PacketRule impossibleAnswers = rule(CheckType.BADPACKETS_Q);
    private final PacketRule windowClicks = rule(CheckType.BADPACKETS_S);
    private final PacketRule removedTargets = rule(CheckType.BADPACKETS_U);
    private final PacketRule digs = rule(CheckType.BADPACKETS_X);

    private final TickGaps gaps = new TickGaps();
    private final AnswerRules answers = new AnswerRules(rule(CheckType.BADPACKETS_A), rule(CheckType.BADPACKETS_B),
            teleports, rule(CheckType.BADPACKETS_Z), gaps);
    private final SilenceRule silence = new SilenceRule(rule(CheckType.BADPACKETS_Y));
    private final PositionRules positions = new PositionRules(rule(CheckType.BADPACKETS_E), rule(CheckType.BADPACKETS_L));
    private final LookRules looks = new LookRules(values, repeats, rule(CheckType.BADPACKETS_V), gaps);
    private final SwordBlockRule swordBlock = new SwordBlockRule(rule(CheckType.BADPACKETS_G));
    private final FieldRules fields = new FieldRules(rule(CheckType.BADPACKETS_T), rule(CheckType.BADPACKETS_W));
    private final RidingRules riding = new RidingRules(rule(CheckType.BADPACKETS_R), rule(CheckType.BADPACKETS_P));
    /** S. */
    private final ClickCounters clickCounters = new ClickCounters();

    /** Whether a flying packet's span is one client tick (1.9+ clients skip idle ticks). */
    /** Ticks since a tick was excused as a possible use rotation, up to {@link #USE_DELAY_TICKS}. */
    private int ticksSinceMaybeUse = USE_DELAY_TICKS;
    /** Own attacks and right clicks on itself of this tick (C), judged once the tick shows where the camera was. */
    private int selfAttacks;
    private int selfInteracts;
    /** F: sprint and sneak actions since the last tick-ending flying packet. */
    private int sprintActions;
    /** A sprint of this span was the last packet of the tick before ({@code ActionOrder.sprintsLast}). */
    private boolean lastTicksSprint;
    private int sneakActions;
    // H: a failure needs a new proof of the open window before the next.
    private boolean windowArmed = true;
    // I: whether a C08 item use came since the last C07 release (unknown until the first of either).
    private int useState = USE_UNKNOWN;
    /** 1.9+: transaction written before the last flag byte that may start a use on the client, or -1 (none left). */
    private long useFlagSeq = -1;

    /** U and C: the entities the client was sent are known from the start. */
    private boolean entitiesKnown = true;
    private boolean answeredFor;

    public BadPacketsChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, TYPES);
    }

    /** For a session that began after its player joined. */
    public void entitiesUnknown() {
        entitiesKnown = false;
    }

    /** A ViaVersion on the proxy answers the transactions for this client. */
    public void answeredFor() {
        answeredFor = true;
        entitiesKnown = false;
    }

    /**
     * On a modern server the client's own packets are not modelled for one before 1.14, which ViaBackwards translates:
     * there it is held to its answers (A, B, M), the order of its tick (K), its yaw (V) and the entities it has (C, U).
     */
    private boolean translatedUp(PlayerContext player) {
        return answeredFor || player.serverProtocol() != Protocols.V1_8 && !Protocols.followedOnModern(player.protocol());
    }

    private PacketRule rule(CheckType type) {
        PacketRule known = rules[type.ordinal()];
        return known != null ? known : (rules[type.ordinal()] = new PacketRule(sub(type)));
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        answers.onAnswer();
        silence.onAnswer(player, nanos - rttNanos, nanos);
    }

    @Override
    public void onTransactionAnomaly(PlayerContext player, int skipped, short actionId, long nanos) {
        answers.onAnomaly(player, skipped, actionId);
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        switch (cause) {
            case ATTACK:
                if (target != -1 && target == player.selfEntityId()) {
                    selfAttacks++;
                }
                break;
            case START_SPRINTING:
            case STOP_SPRINTING:
                if (player.order().sprintsLast() && !lastTicksSprint) {
                    lastTicksSprint = true;
                } else {
                    sprintActions++;
                }
                break;
            case SNEAKING:
                sneakActions++;
                break;
            case USE_ITEM:
                useState = USE_SENT;
                break;
            case RELEASE_ITEM:
                judgeRelease(player);
                break;
            case HELD_ITEM:
                swordBlock.onSlotChange();
                judgeSlot(player);
                break;
            default:
                break;
        }
    }

    /**
     * I: PlayerControllerMP.onStoppedUsingItem is the only sender of C07 RELEASE_USE_ITEM and runs only while
     * isUsingItem(); itemInUse is set only by sendUseItem, right after its C08, and cleared by the release.
     */
    private void judgeRelease(PlayerContext player) {
        if (translatedUp(player)) {
            return;
        }
        boolean byFlag = useFlagSeq >= 0;
        if (byFlag && player.latency().ackedSequence() > useFlagSeq) {
            useFlagSeq = -1; // the client had processed the byte: this release ended what it started
        }
        if (useState == USE_SENT) {
            releases.pass();
        } else if (useState == USE_RELEASED && !byFlag) {
            releases.fail(player, "released an item use without using an item since its last release");
        }
        if (useState != USE_UNKNOWN) {
            releases.count();
        }
        useState = USE_RELEASED;
    }

    private void judgeSlot(PlayerContext player) {
        if (translatedUp(player)) {
            return;
        }
        int slot = player.hand().slotPacket();
        if (slot < 0 || slot > 8) {
            values.fail(player, "held item slot " + slot + " (the hotbar is 0-8)");
        } else if (player.hand().slotRepeated()) {
            repeats.fail(player, "held item change to slot " + slot + ", the slot it already sent");
        } else {
            repeats.pass();
        }
    }

    /** I: the off hand starts a use too. A 1.8.8 server gets no click of it. */
    @Override
    public void onOffhandClick(PlayerContext player) {
        useState = USE_SENT;
    }

    /** I: a brush (1.20+) is in use from the click on the block, without a use-item packet. */
    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        if (player.serverProtocol() != Protocols.V1_8) {
            useState = USE_SENT;
        }
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        swordBlock.onUse(player, kind);
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        swordBlock.onUseEnd(player, fromServer);
    }

    @Override
    public void onServerSlot(PlayerContext player) {
        swordBlock.onServerSlot();
    }

    @Override
    public void onServerUseFlag(PlayerContext player, boolean using) {
        if (using) {
            useFlagSeq = player.latency().sentSequence();
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean oneTick = player.spans().provenOneTick();
        boolean maybeUse = maybeUse(player);
        gaps.tick(nanos);
        if (translatedUp(player)) {
            boolean forced = player.rotationForcedThisTick();
            boolean mayRide = player.selfPossiblyRiding();
            if (oneTick) {
                judgePost(player, forced || mayRide);
            }
            looks.onTick(player, maybeUse, forced, mayRide, false);
            answers.onTick(player, nanos);
            return;
        }
        fields.onTick(player);
        values.count();
        swordBlock.onTick(player);
        judgeWindowActions(player);
        values.pass();
        boolean forced = player.rotationForcedThisTick();
        boolean mayRide = player.selfPossiblyRiding();
        judgeActions(player, oneTick, forced);
        judgeSelfClicks(player);
        positions.onTick(player, oneTick, maybeUse, forced || mayRide);
        looks.onTick(player, maybeUse, forced, mayRide, true);
        silence.onTick(player);
        judgeStates(player);
        answers.onTick(player, nanos);
    }

    /**
     * A use ViaVersion cancelled leaves its use rotation as a flying packet (UseRotations): excused at most once in
     * {@link #USE_DELAY_TICKS}.
     */
    private boolean maybeUse(PlayerContext player) {
        if (ticksSinceMaybeUse < USE_DELAY_TICKS) {
            ticksSinceMaybeUse++;
        }
        boolean maybeUse = player.tickMaybeUse() && ticksSinceMaybeUse >= USE_DELAY_TICKS;
        if (maybeUse) {
            ticksSinceMaybeUse = 0;
        }
        return maybeUse;
    }

    /** N, X and O: what a dead player, a digger and a player who may not fly cannot send. */
    private void judgeStates(PlayerContext player) {
        int dead = player.order().deadActionThisTick();
        if (dead > 0) {
            deadActions.fail(player, DEAD_NAMES[dead] + " while dead (the death screen was open)");
        }
        int strayDig = player.digs().strayDigThisTick();
        if (strayDig >= 0) {
            digs.fail(player, strayDig == ConnectionEvents.DIG_ABORT
                    ? "aborted digging (C07 ABORT) with no dig started since its last ABORT or FINISH"
                    : "finished digging (C07 FINISH) twice with no dig started in between");
        }
        int sent = player.abilities().illegalAbilitiesThisTick();
        if (sent >= 0) {
            abilities.fail(player, String.format("sent abilities (flying %b, may fly %b) without being allowed to fly",
                    (sent & 2) != 0, (sent & 4) != 0));
        }
    }

    /** H: world actions while a window was certainly open; a failure waits for a new proof of the window. */
    private void judgeWindowActions(PlayerContext player) {
        int actions = player.window().worldActionsThisTick();
        boolean proven = player.window().proofsThisTick() > 0;
        if (actions == 0) {
            if (proven) {
                windowArmed = true;
            }
            return;
        }
        if (!windowArmed && !proven) {
            return;
        }
        windowArmed = false;
        windowActions.fail(player, worldAction(player.window().worldAction()) + " with window " + player.window().openWindow() + " open"
                + (actions > 1 ? " (" + actions + " actions this tick)" : ""));
    }

    private static String worldAction(int kind) {
        switch (kind) {
            case PlayerContext.WORLD_ATTACK:
                return "attacked";
            case PlayerContext.WORLD_SWING:
                return "swung its arm";
            case PlayerContext.WORLD_DIG:
                return "started digging";
            case PlayerContext.WORLD_INTERACT:
                return "right-clicked an entity";
            case PlayerContext.WORLD_DROP:
                return "dropped an item with the drop key";
            case PlayerContext.WORLD_SLOT:
                return "took another hotbar slot";
            case PlayerContext.WORLD_GLIDE:
                return "started to glide";
            case PlayerContext.WORLD_HORSE:
                return "asked for its horse's inventory";
            default:
                return "clicked a block or item";
        }
    }

    /**
     * F: onUpdateWalkingPlayer compares isSprinting()/isSneaking() with the last state it sent once a tick and sends at
     * most one action for each. K: an action packet sent after its tick's flying packet (post); a freshly teleported or
     * respawned player can skip one flying packet, and a camera on another entity sends none. Several ticks may lie in a
     * span of a client that skips idle ticks: each may send one of each, and the action may come from an earlier tick
     * of the span, which sent no flying packet.
     */
    private void judgeActions(PlayerContext player, boolean oneTick, boolean forced) {
        int sprints = sprintActions;
        int sneaks = sneakActions;
        sprintActions = 0;
        lastTicksSprint = false;
        sneakActions = 0;
        if (!oneTick) {
            return;
        }
        if (sprints > 1 || sneaks > 1) {
            actionsPerTick.fail(player, sprints > 1 ? sprints + " sprint actions in one tick (sprint reset without"
                    + " stopping)" : sneaks + " sneak actions in one tick");
        } else {
            actionsPerTick.pass();
        }
        judgePost(player, forced);
    }

    private void judgePost(PlayerContext player, boolean unknown) {
        int post = player.order().postActionThisTick();
        if (post >= 0 && !unknown && !player.camera().cameraAwayThisTick()) {
            String detail = ORDER_NAMES[post] + " sent after its tick's movement packet";
            if (player.spans().tickCertain()) {
                afterMovement.fail(player, detail);
            } else {
                afterMovement.failByTiming(player, detail);
            }
        } else {
            afterMovement.pass();
        }
    }

    /** C: getMouseOver never returns the camera entity, so no click names it. */
    private void judgeSelfClicks(PlayerContext player) {
        if (selfAttacks + selfInteracts > 0 && !player.camera().cameraAwayThisTick()
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            if (selfAttacks > 0) {
                values.fail(player, "attacked itself (#" + player.selfEntityId() + ")");
            }
            if (selfInteracts > 0) {
                values.fail(player, "right-clicked itself (#" + player.selfEntityId() + ")");
            }
        }
        selfAttacks = 0;
        selfInteracts = 0;
    }

    /**
     * Packets or ticks {@code type} had what it needs to judge: C the ticks of C, D and E, G those spent blocking with a
     * known sprint state, T the C07, C08 and C0B packets with their raw fields.
     */
    public long judged(CheckType type) {
        return rules[type.ordinal()].judged;
    }

    @Override
    public void onTeleportAnswer(PlayerContext player, long nanos, boolean judged, boolean matched, float yaw,
                                 float pitch, float expectedYaw, float expectedPitch, int relativeFlags) {
        teleports.pass();
        silence.onTeleport();
        looks.onTeleport(pitch);
        if (judged && !translatedUp(player)) {
            teleportLooks.judge(player, matched ? null : String.format("answered a teleport to yaw %.2f pitch %.2f with "
                    + "yaw %.2f pitch %.2f", expectedYaw, expectedPitch, yaw, pitch));
        }
    }

    @Override
    public void onImpossibleAnswer(PlayerContext player, int kind, int windowId, short actionId, long nanos) {
        String what;
        if (kind == PlayerContext.ANSWER_CANARY) {
            what = "answered canary transaction " + actionId + ", which the server wrote as accepted (a 1.8.9 client"
                    + " never answers it): the client makes its own transaction answers";
        } else if (kind == PlayerContext.ANSWER_NOT_ACCEPTED) {
            what = "answered transaction " + actionId + " in window " + windowId + " with accepted=false"
                    + " (1.8.9 always answers true)";
        } else {
            what = "answered transaction " + actionId + " in window " + windowId
                    + ", which the server never asked it to answer (accepted or never written)";
        }
        impossibleAnswers.fail(player, what);
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        clickCounters.opened(player, windowId);
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        String wrong = clickCounters.clicked(player, windowId, slot, button, mode);
        if (wrong != null) {
            windowClicks.judge(player, wrong.isEmpty() ? null : wrong);
        }
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z) {
        if (entityId != -1 && entityId == player.selfEntityId()) {
            selfInteracts++;
        }
    }

    @Override
    public void onRawFields(PlayerContext player, int kind, int a, int b, int c, int d, int e, long nanos) {
        if (!translatedUp(player)) {
            fields.onFields(player, kind, a, b, c, d, e);
        }
    }

    @Override
    public void onRemovedTarget(PlayerContext player, int entityId, boolean attack, long nanos) {
        if (entitiesKnown) {
            removedTargets.fail(player, (attack ? "attacked" : "right-clicked") + " entity " + entityId
                    + ", which its client had already removed from the world (S13 processed)");
        }
    }

    @Override
    public void onUnspawnedTarget(PlayerContext player, int entityId, boolean spawnWritten, long nanos) {
        if (entitiesKnown) {
            values.fail(player, "clicked entity " + entityId + (spawnWritten
                    ? " before its client processed the spawn" : " before it was spawned to its client"));
        }
    }

    @Override
    public void onHorseInventory(PlayerContext player, long nanos) {
        riding.onAction(player, "opened a horse inventory (C0B)");
    }

    @Override
    public void onSteerVehicle(PlayerContext player, long nanos, float strafe, float forward, boolean jump,
                               boolean unmount) {
        riding.onSteer(player, strafe, forward);
    }

    @Override
    public void onRidingJump(PlayerContext player, long nanos, int boost) {
        riding.onAction(player, "jumped a horse (C0B)");
    }
}
