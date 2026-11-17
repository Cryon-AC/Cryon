package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.self.GameModeTracker;

import java.util.function.Supplier;

/**
 * BadPacketsA and BadPacketsB: the answers to the anti-cheat's own transactions are not what a 1.8.9 client gives.
 * BadPacketsC, D and E: movement, slot and attack packets a 1.8.9 client never sends. See
 * {@code docs/checks/badpackets.md}.
 *
 * <p>The 1.8.9 client answers every {@code S32} for window 0 that is not accepted, in a game frame, in the order it
 * read them ({@code NetHandlerPlayClient.handleConfirmTransaction}). So the answers come back one by one, oldest
 * first, and a client that keeps ticking keeps answering. Checks that read transactions (Reach's entity model,
 * Velocity, KnockbackDelay, the lag checks) all trust that.
 * <ul>
 *   <li><b>BadPacketsA</b>: an answer that passes over pending transactions (a cheat that drops answers, or cancels
 *       them while it holds or "disables" the connection) or answers one that is not pending (never sent, answered
 *       twice). Exact protocol facts, no timing: each failure adds 2, every answer in order removes {@code decay}.</li>
 *   <li><b>BadPacketsB</b>: the oldest unanswered transaction is more than {@value #UNANSWERED_MS} ms (+
 *       {@code margin}) older than the fastest recent round trip, while the client's flying packets kept arriving at
 *       least every {@value #SMOOTH_GAP_MS} ms the whole time. The client was running and its uplink worked, but it did
 *       not answer: it cancels or holds transactions (a "transaction disabler" that blinds every check above, or a
 *       Backtrack/Blink-In hold of 10 s or more). Fails once per unanswered transaction; a failure adds
 *       {@code 1 + min(1, excess / 2 s)}, each tick removes {@code decay}.</li>
 * </ul>
 * Not judged after pending transactions had to be dropped ({@link LatencyTracker#hasOverflowed()}).
 *
 * <p>C, D and E are exact rules from {@code EntityPlayerSP.onUpdateWalkingPlayer} and
 * {@code PlayerControllerMP.syncCurrentPlayItem}, judged on tick-ending flying packets (teleport answers are sent
 * from the packet handler and follow none of them):
 * <ul>
 *   <li><b>BadPacketsC</b>, a value the client cannot hold: a pitch beyond +-90 (the mouse clamps it; only a server
 *       teleport can set one, so a pitch already out of range is not judged until it is back), a {@code C09} slot
 *       outside 0-8, or an attack on its own entity (the mouse-over never returns the camera entity; not judged
 *       while the camera may be another entity or spectator mode is possible).</li>
 *   <li><b>BadPacketsD</b>, a repeat: a {@code C05}/{@code C06} rotation equal to the last one sent (the client sends
 *       a rotation only when it differs from {@code lastReportedYaw/Pitch}), or a {@code C09} to the slot of the last
 *       {@code C09}. Not judged while riding (a {@code C06} every tick) or in a tick where a teleport or respawn may
 *       have applied (a new player entity reports from 0/0).</li>
 *   <li><b>BadPacketsE</b>, {@value #MAX_NO_POSITION_TICKS}+ tick-ending flying packets in a row without a position:
 *       {@code positionUpdateTicks >= 20} forces one (Freecam and packet modes that send only {@code C03}). Not
 *       judged while riding; a teleport or respawn restarts the count.</li>
 * </ul>
 * Each failure adds 2 (threshold 2.5: the second one within 10 judged packets is confirmed). O(1) per answer and per
 * tick (the round-trip scan only runs once the age is already over the limit); allocates only when it reports.
 */
public final class BadPacketsChecks implements PlayerContext.TransactionListener, PlayerContext.TickListener,
        PlayerContext.FlagListener {

    /** BadPacketsE: {@code positionUpdateTicks >= 20} sends a position, so at most 20 ticks in a row omit it. */
    static final int MAX_NO_POSITION_TICKS = 21;
    private static final int A = 0;
    private static final int B = 1;
    private static final int C = 2;
    private static final int D = 3;
    private static final int E = 4;
    private static final int F = 5;
    private static final CheckType[] TYPES = {CheckType.BADPACKETS_A, CheckType.BADPACKETS_B,
        CheckType.BADPACKETS_C, CheckType.BADPACKETS_D, CheckType.BADPACKETS_E, CheckType.BADPACKETS_F};

    /**
     * BadPacketsB: unanswered this long beyond the fastest recent round trip. Legit worst on 224 traces: 689 ms, but
     * a slow downlink queues transactions behind chunk data for seconds (teleport, join) while ticks stay smooth, and
     * a lossy one stalls them for TCP retransmission timeouts. Like Grim's transaction timeout, only a client that
     * stops answering for a long time is judged; inbound holds of a few seconds are BacktrackB's job.
     */
    static final int UNANSWERED_MS = 10_000;
    /** BadPacketsB: longest gap between flying packets that still counts as a client that kept ticking. */
    static final int SMOOTH_GAP_MS = 110;
    private static final long MS = 1_000_000L;
    private static final double B_FULL_WEIGHT_MS = 2000.0D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private final double[] buffers = new double[TYPES.length];
    private final int[] violations = new int[TYPES.length];
    private final long[] failures = new long[TYPES.length];
    private long judged;
    private long judgedTicks;
    private long judgedSlots;

    // C/D/E state from tick-ending flying packets.
    private boolean rotationKnown;
    private float lastYaw;
    private float lastPitch;
    private int noPositionRun;
    /** Own attacks of this tick, judged once the tick shows where the camera was. */
    private int selfAttacks;
    /** BadPacketsF: sprint and sneak actions since the last tick-ending flying packet. */
    private int sprintActions;
    private int sneakActions;

    private long lastTick = Long.MIN_VALUE;
    /** Arrival of the first tick after the last gap over {@link #SMOOTH_GAP_MS}. */
    private long smoothSince = Long.MIN_VALUE;
    /** Acked sequence when BadPacketsB last failed: one failure per unanswered transaction. */
    private long failedAtAcked = -1;
    private long maxExcessNanos;

    public BadPacketsChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        judged++;
        CheckSettings s = config.get().get(CheckType.BADPACKETS_A);
        buffers[0] = Math.max(0.0D, buffers[0] - s.decay);
    }

    @Override
    public void onTransactionAnomaly(PlayerContext player, int skipped, short actionId, long nanos) {
        CheckSettings s = config.get().get(CheckType.BADPACKETS_A);
        if (!s.enabled || player.latency().hasOverflowed()) {
            return;
        }
        String detail = skipped == LatencyTracker.UNKNOWN_ANSWER
                ? "answered transaction " + actionId + ", which is not pending (never sent or answered before)"
                : "answered transaction " + actionId + " and skipped " + skipped + " older pending";
        fail(player, 0, s, 2.0D, skipped == LatencyTracker.UNKNOWN_ANSWER ? 0 : skipped, detail);
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.ATTACK) {
            if (target != -1 && target == player.selfEntityId()) {
                selfAttacks++;
            }
            return;
        }
        if (cause == PlayerContext.FlagCause.START_SPRINTING || cause == PlayerContext.FlagCause.STOP_SPRINTING) {
            sprintActions++;
            return;
        }
        if (cause == PlayerContext.FlagCause.SNEAKING) {
            sneakActions++;
            return;
        }
        if (cause != PlayerContext.FlagCause.HELD_ITEM) {
            return;
        }
        judgedSlots++;
        int slot = player.slotPacket();
        if (slot < 0 || slot > 8) {
            judge(player, C, "held item slot " + slot + " (the hotbar is 0-8)");
        } else if (player.slotRepeated()) {
            judge(player, D, "held item change to slot " + slot + ", the slot it already sent");
        } else {
            pass(D);
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        judgePackets(player);
        if (lastTick == Long.MIN_VALUE || nanos - lastTick > SMOOTH_GAP_MS * MS) {
            smoothSince = nanos;
        }
        lastTick = nanos;
        CheckSettings s = config.get().get(CheckType.BADPACKETS_B);
        buffers[1] = Math.max(0.0D, buffers[1] - s.decay);
        LatencyTracker latency = player.latency();
        long age = latency.oldestPendingAgeNanos(nanos);
        long limit = UNANSWERED_MS * MS + Math.round(s.margin * MS);
        if (!s.enabled || age <= limit || latency.hasOverflowed() || nanos - age < smoothSince
                || latency.ackedSequence() == failedAtAcked) {
            return;
        }
        long floor = latency.minRecentRttNanos();
        if (floor < 0) {
            return;
        }
        long excess = age - floor;
        maxExcessNanos = Math.max(maxExcessNanos, excess);
        if (excess <= limit) {
            return;
        }
        failedAtAcked = latency.ackedSequence();
        fail(player, 1, s, 1.0D + Math.min(1.0D, excess / (B_FULL_WEIGHT_MS * MS)), excess / 1e6,
                String.format("transaction unanswered %.0fms above the %.0fms round trip while ticking every %dms",
                        excess / 1e6, floor / 1e6, SMOOTH_GAP_MS));
    }

    private void judgePackets(PlayerContext player) {
        judgedTicks++;
        pass(C);
        pass(E);
        // BadPacketsF: onUpdateWalkingPlayer compares isSprinting()/isSneaking() with the last state it sent once a
        // tick and sends at most one action for each.
        if (sprintActions > 1 || sneakActions > 1) {
            judge(player, F, sprintActions > 1 ? sprintActions + " sprint actions in one tick (sprint reset without"
                    + " stopping)" : sneakActions + " sneak actions in one tick");
        } else {
            pass(F);
        }
        sprintActions = 0;
        sneakActions = 0;
        boolean forced = player.rotationForcedThisTick();
        boolean riding = player.selfPossiblyRiding();
        boolean spectator = player.gameMode().possibly(GameModeTracker.SPECTATOR);
        if (selfAttacks > 0) {
            if (!player.cameraAwayThisTick() && !spectator) {
                judge(player, C, "attacked itself (#" + player.selfEntityId() + ")");
            }
            selfAttacks = 0;
        }
        // BadPacketsE: positionUpdateTicks forces a position every 21st tick at the latest.
        if (player.self().positionExact() || riding || forced) {
            noPositionRun = 0;
        } else if (++noPositionRun >= MAX_NO_POSITION_TICKS) {
            noPositionRun = 0;
            judge(player, E, MAX_NO_POSITION_TICKS + " movement packets in a row without a position");
        }
        if (!player.tickHadLook()) {
            if (forced) {
                // A respawned player reports from 0/0; the teleport rotation was not reported by a tick.
                rotationKnown = false;
            }
            return;
        }
        float yaw = player.self().yaw();
        float pitch = player.self().pitch();
        if (rotationKnown && !forced && !riding) {
            if (Math.abs(pitch) > 90.0F && Math.abs(lastPitch) <= 90.0F) {
                judge(player, C, String.format("pitch %.3f (the mouse clamps it to +-90)", pitch));
            }
            if (yaw == lastYaw && pitch == lastPitch) {
                judge(player, D, String.format("rotation %.3f/%.3f sent again unchanged", yaw, pitch));
            } else {
                pass(D);
            }
        }
        rotationKnown = true;
        lastYaw = yaw;
        lastPitch = pitch;
    }

    private void pass(int i) {
        CheckSettings s = config.get().get(TYPES[i]);
        buffers[i] = Math.max(0.0D, buffers[i] - s.decay);
    }

    private void judge(PlayerContext player, int i, String detail) {
        CheckSettings s = config.get().get(TYPES[i]);
        if (s.enabled) {
            fail(player, i, s, 2.0D, 1.0D, detail);
        }
    }

    private void fail(PlayerContext player, int i, CheckSettings s, double weight, double magnitude, String detail) {
        failures[i]++;
        buffers[i] = Math.min(2.0D * s.threshold, buffers[i] + weight);
        boolean confirmed = buffers[i] >= s.threshold;
        if (confirmed) {
            violations[i]++;
        }
        sink.onViolation(new Violation(TYPES[i], player.uuid(),
                player.name(), (int) failures[i], confirmed, buffers[i], magnitude, detail,
                player.latency().medianRttNanos()));
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    private static int index(CheckType type) {
        for (int i = 0; i < TYPES.length; i++) {
            if (TYPES[i] == type) {
                return i;
            }
        }
        throw new IllegalArgumentException(type.id() + " is not a BadPackets check");
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type.family().equals("BadPackets");
    }

    /** Tick-ending flying packets judged by C, D and E. */
    public long judgedTicks() {
        return judgedTicks;
    }

    /** {@code C09} held item changes judged by C and D. */
    public long judgedSlots() {
        return judgedSlots;
    }

    /** Transaction answers in order. */
    public long judged() {
        return judged;
    }

    /** BadPacketsB: largest unanswered age above the round trip seen while ticking, once it passed the limit's age. */
    public long maxExcessNanos() {
        return maxExcessNanos;
    }

    public double buffer(CheckType type) {
        return buffers[index(type)];
    }

    public int violations(CheckType type) {
        return violations[index(type)];
    }

    public long failures(CheckType type) {
        return failures[index(type)];
    }
}
