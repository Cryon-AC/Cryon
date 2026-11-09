package com.rajozost.anticheat.core.punish;

/**
 * Tempban escalation ({@code punishment.escalation}): the n-th auto-ban of a player lasts the n-th step, the last step
 * for every later one. A step of 0 is permanent. No steps: every ban lasts {@code fallbackMinutes}.
 */
public final class Escalation {

    private Escalation() {
    }

    /** Minutes for a ban after {@code priorBans} earlier auto-bans; 0 = permanent. */
    public static long minutes(long[] steps, int priorBans, long fallbackMinutes) {
        if (steps == null || steps.length == 0) {
            return Math.max(0L, fallbackMinutes);
        }
        return Math.max(0L, steps[Math.min(steps.length - 1, Math.max(0, priorBans))]);
    }
}
