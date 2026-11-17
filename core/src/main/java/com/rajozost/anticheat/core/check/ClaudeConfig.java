package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.punish.BanRules;

/**
 * The ClaudeConfig preset: the strictest settings the real corpus allows (0 failed legit attacks or ticks in
 * {@code CorpusTest}, which replays every trace under this preset too).
 *
 * <ul>
 *   <li>Margins stay at the defaults: they already sit at the vanilla limit (Reach 3.0 exactly, KeepSprintA 0),
 *       or at the legit maximum measured. Going below vanilla would flag legitimate hits that the model measures
 *       at full range (legit maximum 2.9924 ray / point over 21 legit traces up to 340 ms ping).</li>
 *   <li>Reach/Hitbox: two failed hits confirm (threshold 2.01) and a failure is remembered for about 100 hits
 *       (decay 0.01 instead of 0.05), so small reach (3.03-3.1) that only now and then measures beyond 3.0 still
 *       confirms.</li>
 *   <li>Every other check: threshold 2.1 (two failures in a row) and decay at 40 % of its default, except checks
 *       whose default threshold differs from 2.5 for a reason (NoSlowA 6, SpeedB 4, FastBreakA 2.05), which keep it.
 *       Log-only checks (KnockbackDisplace, BlinkA, Step) keep their defaults.</li>
 *   <li>Auto-ban: advanced mode (score 100, half-life 15 min, unconfirmed flags count 10 %, combo bonus 25 %),
 *       escalation 1 h, 1 day, 7 days, permanent; Reach/Hitbox ban-vl 10 for simple mode.</li>
 * </ul>
 */
public final class ClaudeConfig {

    public static final String NAME = "ClaudeConfig";

    public static final double REACH_THRESHOLD = 2.01D;
    public static final double REACH_DECAY = 0.01D;
    public static final double THRESHOLD = 2.1D;
    public static final double DECAY_FACTOR = 0.4D;

    public static final double BAN_SCORE = 100.0D;
    public static final double HALF_LIFE_MINUTES = 15.0D;
    public static final double FLAG_FACTOR = 0.1D;
    public static final double COMBO_BONUS = 0.25D;
    public static final long MEMORY_MINUTES = 60L;
    /** Minutes of the 1st, 2nd, 3rd and every later auto-ban; 0 = permanent. */
    public static final long[] ESCALATION = {60L, 1440L, 10080L, 0L};
    public static final int REACH_BAN_VL = 10;

    private ClaudeConfig() {
    }

    /** Log only by default (no alert, mitigation or ban): left as they are. */
    public static boolean logOnly(CheckType type) {
        switch (type) {
            case KNOCKBACK_DISPLACE_A:
            case KNOCKBACK_DISPLACE_B:
            case KNOCKBACK_DISPLACE_C:
            case BLINK_A:
            case STEP_A:
            case STEP_B:
                return true;
            default:
                return false;
        }
    }

    private static boolean reachOrHitbox(CheckType type) {
        return type == CheckType.REACH_A || type == CheckType.REACH_B || type == CheckType.HITBOX_A
                || type == CheckType.HITBOX_B;
    }

    public static CheckSettings settings(CheckType type) {
        CheckSettings d = CheckConfig.defaultSettings(type);
        if (logOnly(type)) {
            return d;
        }
        if (reachOrHitbox(type)) {
            return new CheckSettings(true, d.alerts, REACH_THRESHOLD, REACH_DECAY, d.margin);
        }
        double threshold = Math.abs(d.threshold - CheckConfig.DEFAULT_SETTINGS.threshold) < 1e-9 ? THRESHOLD
                : d.threshold;
        return new CheckSettings(true, d.alerts, threshold, d.decay * DECAY_FACTOR, d.margin);
    }

    public static CheckConfig checks() {
        CheckConfig c = CheckConfig.defaults();
        for (CheckType t : CheckType.values()) {
            c = c.with(t, settings(t));
        }
        return c;
    }

    public static int banVl(CheckType type) {
        int d = BanRules.defaultBanVl(type);
        return d > 0 && reachOrHitbox(type) ? REACH_BAN_VL : d;
    }

    /** Auto-ban rules of the preset (whether auto-ban is on stays the server owner's choice). */
    public static BanRules banRules() {
        BanRules r = BanRules.DEFAULT.withMode(BanRules.Mode.ADVANCED).withCountFlags(false)
                .withScoring(BAN_SCORE, HALF_LIFE_MINUTES, FLAG_FACTOR, COMBO_BONUS, MEMORY_MINUTES);
        for (CheckType t : CheckType.values()) {
            r = r.withBanVl(t, banVl(t)).withWeight(t, BanRules.defaultWeight(t));
        }
        return r;
    }
}
