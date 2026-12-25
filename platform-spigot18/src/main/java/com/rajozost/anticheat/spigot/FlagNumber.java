package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one number of a flag that means something without knowing the check: "3.13 blocks (max 3.0)". Read from the
 * rule's evidence text; a rule without such a number has none.
 */
final class FlagNumber {

    /** Decimals as the server's locale writes them. */
    private static final String N = "(\\d+(?:[.,]\\d+)?)";
    private static final Pattern REACH = Pattern.compile("^(?:ray|nearest point) " + N + " > " + N);
    private static final Pattern BEYOND = Pattern.compile("^(?:right click )?" + N + " beyond ");
    private static final Pattern GROW = Pattern.compile("^hitbox must grow " + N);
    private static final Pattern CLICKS = Pattern.compile(N + " clicks/s");
    private static final Pattern BREAK = Pattern.compile("x" + N + " vanilla speed");
    private static final Pattern HELD = Pattern.compile("held " + N + "ms above the ");
    private static final Pattern KNOCKBACK = Pattern.compile("; took " + N + "% horizontal / " + N
            + "% vertical (?:knockback|explosion push)");
    private static final String IGNORED = "; ignored the ";

    private FlagNumber() {
    }

    /** The number with its unit, or null. {@code speed} is the client's clock, for Timer only. */
    static String of(Violation v, double speed) {
        switch (v.check) {
            case REACH_A:
            case REACH_B:
                return reach(v.detail);
            case REACH_C:
            case MISPLACE_B:
                return first(BEYOND, v.detail, "%.2f blocks too far");
            case HITBOX_A:
                return first(GROW, v.detail, "missed by %.2f blocks");
            case HITBOX_B:
                return first(GROW, v.detail, "%.2f blocks bigger");
            case TIMER_A:
            case TIMER_B:
                return Math.abs(speed - 1.0D) < 0.005D ? null
                        : String.format(Locale.ROOT, "%.2fx speed (normal 1.00x)", speed);
            case AUTOCLICKER_A:
            case AUTOCLICKER_C:
            case AUTOCLICKER_D:
            case AUTOCLICKER_G:
                return first(CLICKS, v.detail, "%.0f clicks per second");
            case FASTBREAK_A:
                return first(BREAK, v.detail, "%.2fx normal speed");
            case BACKTRACK_A:
            case BACKTRACK_C:
                return first(HELD, v.detail, "%.0f ms late");
            case PREDICTION_A:
                return knockback(v.detail);
            default:
                return null;
        }
    }

    /** How much of a knockback PredictionA found in the move, or null if the miss is not about one. */
    static String knockback(String detail) {
        if (detail.contains(IGNORED)) {
            return "took 0%";
        }
        Matcher m = KNOCKBACK.matcher(detail);
        return m.find() ? String.format(Locale.ROOT, "took %.0f%% sideways, %.0f%% up", number(m.group(1)),
                number(m.group(2))) : null;
    }

    private static String reach(String detail) {
        Matcher m = REACH.matcher(detail);
        if (!m.find()) {
            return null;
        }
        double distance = number(m.group(1));
        double max = number(m.group(2));
        // Two decimals, unless they would show no difference from the limit.
        return String.format(Locale.ROOT, distance - max < 0.01D ? "%.3f blocks (max %.1f)" : "%.2f blocks (max %.1f)",
                distance, max);
    }

    private static String first(Pattern pattern, String detail, String format) {
        Matcher m = pattern.matcher(detail);
        return m.find() ? String.format(Locale.ROOT, format, number(m.group(1))) : null;
    }

    private static double number(String s) {
        return Double.parseDouble(s.replace(',', '.'));
    }
}
