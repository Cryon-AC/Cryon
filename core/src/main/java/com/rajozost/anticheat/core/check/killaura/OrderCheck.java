package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * KillAuraA: an attack out of vanilla's order. {@code Minecraft.runTick} handles the keys before the player's own tick,
 * so an attack comes with its arm swing, before the tick's sprint and sneak changes and its flying packet, and after
 * the answers to the server's packets, which a client handles between ticks. It also aborts the dig it was breaking a
 * block with in the tick of the attack.
 *
 * <p>1.9+ sends the swing directly after the attack ({@link com.rajozost.anticheat.core.Clicks#attacksWithoutSwing}).
 * Where a span may hold a tick without a flying packet, the change or the answer may belong to that one: the order says
 * nothing there, for the player or against. A 1.21.2+ client's own tick ends show it for each attack
 * ({@link com.rajozost.anticheat.core.TickEnds}).
 */
final class OrderCheck {

    private static final int NO_SWING = 1;
    private static final int AFTER_ACTION = 2;
    private static final int POST = 4;
    /** {@link #POST} by the client's own tick end, whatever the server answered or turned. */
    private static final int SURELY_POST = 8;
    /**
     * How much an attack of a 1.9+ client says, failed or passed, where only the packets' timing proves its span one
     * tick ({@link #fail}). Players sneak and sprint in the ticks they stand still in all the time, so a timing that
     * errs shows a failure now and then: ten confirm.
     */
    private static final double BY_TIMING = 0.125D;

    private final SubCheck check;
    /** What was wrong with each attack of the current tick. */
    private final int[] flags = new int[KillAuraChecks.MAX_TICK_ATTACKS];
    /** {@code Clicks.attacksWithoutSwing} at the last tick. */
    private long noSwingSeen;

    // The open dig: a START in an earlier tick, not stopped since, and the ticks with an attack meanwhile.
    private boolean digOpen;
    private boolean digThisTick;
    private int digAttacks;
    /** 1.17-1.20.6: attacks of the last span, held until the next one shows whether its ABORT belongs to them. */
    private int digHeld;
    private int digTarget;
    /** The block of the last START, and that a FINISH waits for its own to be judged. */
    private int digX;
    private int digY;
    private int digZ;
    private boolean finishPending;

    OrderCheck(SubCheck check) {
        this.check = check;
    }

    /** Attack {@code i} of the current tick. */
    void onAttack(PlayerContext player, AttackResult a, int i) {
        boolean post = player.latency().ackedSequence() != a.ackedSequenceAtArrival
                || player.teleportAnswers() != a.teleportAnswersAtArrival;
        flags[i] = (a.swung ? 0 : NO_SWING) | (a.afterEntityAction ? AFTER_ACTION : 0) | (post ? POST : 0)
                | (a.afterMovement ? SURELY_POST : 0);
    }

    /** {@code targets[0..attacks)}: the entity ids attacked in the tick that ended; {@code unknown}: not judged. */
    void onTick(PlayerContext player, int[] targets, int attacks, boolean unknown) {
        long without = player.clicks().attacksWithoutSwing();
        int noSwing = (int) Math.min(KillAuraChecks.MAX_TICK_ATTACKS, without - noSwingSeen);
        noSwingSeen = without;
        boolean modern = Protocols.swingsAfterAttack(player.protocol());
        // ViaVersion (1.16+) drops swings while a window the server opened is open in its view, which starts before the
        // client processed the S2D: that tick's attacks are not judged.
        if (unknown || !check.settings().enabled || modern && player.clicks().swingMayBeDroppedInTick()) {
            return;
        }
        int judged = NO_SWING | AFTER_ACTION | SURELY_POST | (player.rotationForcedThisTick() ? 0 : POST);
        double weight = player.spans().tickCertain() ? 1.0D
                : player.spans().skippedBeforeTick() == 0 ? BY_TIMING : 0.0D;
        for (int i = 0; i < attacks; i++) {
            int wrong = flags[i] & judged;
            if (modern && (wrong & NO_SWING) != 0) {
                continue; // counted below
            }
            check.judged++;
            if (wrong == 0) {
                check.passWeighted(check.settings(), weight);
            } else if (weight > 0.0D) {
                fail(player, weight, "attack #" + targets[i] + reasons(wrong));
            }
        }
        for (int i = 0; modern && i < noSwing; i++) {
            check.judged++;
            check.fail(player, 1.0D, "attack #" + player.clicks().noSwingTarget()
                    + " without the arm swing a 1.9+ client sends directly after it");
        }
    }

    private static String reasons(int wrong) {
        return (((wrong & NO_SWING) != 0 ? ", without arm swing" : "")
                + ((wrong & AFTER_ACTION) != 0 ? ", after sprint/sneak/key change in same tick" : "")
                + ((wrong & (POST | SURELY_POST)) != 0 ? ", sent after its tick's movement packet" : "")).substring(1);
    }

    /**
     * A failure that holds only if its span was one tick. Where only the packets' timing says so it can be wrong, when
     * the delay falls by a tick just where the client skipped one: it adds to the buffer, but is reported only once
     * that confirms.
     */
    private void fail(PlayerContext player, double weight, String detail) {
        Violation v = check.failDeferred(player, 2.0D * weight, 1.0D, detail);
        if (v.confirmed || player.spans().tickCertain()) {
            check.report(v);
        } else {
            check.drop(v);
        }
    }

    void onDig(PlayerContext player, int action) {
        if (action == ConnectionEvents.DIG_START) {
            digOpen = true;
        } else if (action == ConnectionEvents.DIG_ABORT || action == ConnectionEvents.DIG_FINISH) {
            digOpen = false;
            if (digAttacks > 0 && action == ConnectionEvents.DIG_ABORT) {
                failDig(player, "ABORT");
            } else if (digAttacks > 0) {
                finishPending = true; // its block is not known yet
                digThisTick = true;
                digHeld = 0;
                return;
            }
        } else {
            return;
        }
        digThisTick = true;
        digAttacks = 0;
        digHeld = 0;
    }

    /**
     * The block of the START or FINISH just seen. A 1.14+ client that broke the block of its START at once still has the
     * one it dug before ({@link Protocols#keepsBrokenBlock}) and goes on with that without a START: a FINISH elsewhere
     * says that no dig was open.
     */
    void onDigTarget(PlayerContext player, int x, int y, int z) {
        if (!finishPending) {
            digX = x;
            digY = y;
            digZ = z;
            return;
        }
        if (x == digX && y == digY && z == digZ || !Protocols.keepsBrokenBlock(player.protocol())) {
            failDig(player, "FINISH");
        }
        finishPending = false;
        digAttacks = 0;
    }

    private void failDig(PlayerContext player, String end) {
        check.fail(player, 1.0D, String.format("attack #%d while breaking a block (%d attack ticks between C07 START"
                + " and %s; vanilla aborts the dig in the tick of the attack)", digTarget, digAttacks, end));
    }

    /**
     * The attacks of the tick that ended came in the middle of a dig: judged once its ABORT or FINISH shows that it was
     * open. A 1.9+ client sends its ABORT in the attack's own tick too ({@code continueAttack},
     * {@code stopDestroyBlock}), however many ticks the span holds. {@code used}: the tick had an item use.
     */
    void openDig(PlayerContext player, int[] targets, int attacks, boolean unknown, boolean used) {
        if (finishPending) {
            // A trace without the blocks of its digs.
            failDig(player, "FINISH");
            finishPending = false;
            digAttacks = 0;
        }
        if (!used) {
            digAttacks += digHeld;
        }
        digHeld = 0;
        if (digOpen && !digThisTick && attacks > 0 && !unknown && !used && !player.legacyClient()) {
            if (Protocols.useSendsPosition(player.protocol())) {
                // A right click that ViaVersion cancels leaves its flying packet between the attack and the ABORT (or
                // the use, by the off hand, that leaves it out).
                digHeld = 1;
            } else {
                digAttacks++;
            }
            digTarget = targets[0];
        }
        digThisTick = false;
    }
}
