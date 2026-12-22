package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

/**
 * KillAuraM (multi aura over several ticks): {@code 3 + margin} different players attacked within {@link #WINDOW}
 * ticks, every attack with its own arm swing and on a player the client knew. KillAuraB catches two targets in one
 * tick; a switch aura with a short switch delay spreads them over a few ticks instead.
 *
 * <p>A hand that hits a third player must have turned the crosshair from the first to the second and on to the third
 * and clicked on each; in a crowd it still hits the player in front for a few clicks before the next one. Ticks with a
 * camera on another entity, spectator mode or a forced rotation clear the window. O(window) per attack, no allocation.
 */
final class MultiTargetCheck {

    /** Span in ticks (0.5 s) within which the attacks are judged together. */
    static final int WINDOW = 10;
    /** Distinct targets that fail with margin 0. */
    static final int TARGETS = 3;
    /** Attacks kept; a window holds at most this many (more are clicks on the same few targets). */
    private static final int KEEP = 32;

    private final SubCheck check = new SubCheck(CheckType.KILLAURA_M);

    private long tick;
    private final long[] attackTick = new long[KEEP];
    private final int[] attackTarget = new int[KEEP];
    private int head;
    private int size;
    /** Tick of the last failure: one failure per window. */
    private long failedAt = Long.MIN_VALUE / 2;
    private long judged;
    private boolean pending;
    /** Attacks added since the last {@link #onTick}, stamped there. */
    private int unstamped;
    // Scratch for the distinct count, no allocation.
    private final int[] distinct = new int[KEEP];

    /** An attack of the current tick, judged when {@link #onTick} closes the tick. */
    void onAttack(int target, boolean swung, boolean ok) {
        if (!swung || !ok) {
            return;
        }
        attackTarget[head] = target;
        head = (head + 1) % KEEP;
        if (size < KEEP) {
            size++;
        }
        if (unstamped < KEEP) {
            unstamped++;
        }
        pending = true;
    }

    /**
     * Closes a tick; a tick whose rotation or camera is unknown clears the window. {@code gap}: the most ticks beyond
     * one since the last call ({@link PlayerContext#tickGap}); {@link #tick} counts the most ticks, so the window holds
     * only attacks surely within {@link #WINDOW} ticks.
     */
    void onTick(PlayerContext player, CheckConfig cfg, boolean unknown, boolean forced, int gap, ViolationSink sink) {
        tick += gap;
        // The attacks since the last call are this tick's: stamped once its gap is known.
        for (int k = 1; k <= unstamped; k++) {
            attackTick[Math.floorMod(head - k, KEEP)] = tick;
        }
        unstamped = 0;
        boolean attacked = pending;
        pending = false;
        if (unknown || forced) {
            size = 0;
        } else if (attacked) {
            judge(player, cfg.get(CheckType.KILLAURA_M), sink);
        }
        tick++;
    }

    private void judge(PlayerContext player, CheckSettings s, ViolationSink sink) {
        if (!s.enabled) {
            return;
        }
        judged++;
        int n = 0;
        long oldest = tick;
        for (int k = 1; k <= size; k++) {
            int i = Math.floorMod(head - k, KEEP);
            if (tick - attackTick[i] > WINDOW) {
                break;
            }
            int t = attackTarget[i];
            boolean seen = false;
            for (int j = 0; j < n; j++) {
                if (distinct[j] == t) {
                    seen = true;
                    break;
                }
            }
            if (!seen) {
                distinct[n++] = t;
                oldest = attackTick[i];
            }
        }
        int limit = TARGETS + (int) Math.max(0.0D, s.margin);
        if (n < limit) {
            check.pass(s);
        } else if (tick - failedAt > WINDOW) {
            failedAt = tick;
            check.fail(player, s, sink, 1.0D, String.format("attacked %d different players within %d ticks", n,
                    tick - oldest));
        }
    }

    SubCheck check() {
        return check;
    }

    /** Ticks with swung attacks on known players judged. */
    long judged() {
        return judged;
    }
}
