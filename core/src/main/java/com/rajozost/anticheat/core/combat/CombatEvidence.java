package com.rajozost.anticheat.core.combat;

/**
 * Per-player mailbox for the measurements that combat checks judge against their own limits: the newest value of each
 * {@link Signal}, written by the check that measured it and read by the combined combat score (ClosetA) in the same
 * tick, on the same network thread. A value below every single limit still tells how far from a typical player it
 * is. Fixed arrays, no allocation.
 */
public final class CombatEvidence {

    /** Measurements the combined score reads. Ordinals index the arrays; append only. */
    public enum Signal {
        /** AimI: standard deviation (degrees) of the aim error over the last 20 hits on a moving target. Low = aura. */
        AIM_SPREAD,
        /** AimF: slow approaches of the last 150 that crossed through the target. Low = aim assist. */
        AIM_OVERSHOOT,
        /** AutoClickerD: share of the last 100 click intervals that are exactly 1 tick. High = clicker. */
        CLICK_EVEN,
        /** VelocityG: log10 chance of the hits timed into the knockback tick. Low = attack-reduce. */
        KB_HIT_TIMING,
        /** CombatScoreA itself: attacks per click over the last 100 clicks in fights. High = aura/triggerbot. */
        ACCURACY,
        /**
         * CombatScoreA itself: share of the last 20 hits that would deal damage (client's own model) after which the
         * client stayed silent through the damage pause and clicked in its tick 10-12. High = hit select.
         */
        HIT_SELECT;

        public static final Signal[] ALL = values();
    }

    /** Receives every offered value (research and tests); null in the plugin. */
    public interface Observer {
        void onEvidence(Signal signal, double value);
    }

    private final double[] value = new double[Signal.ALL.length];
    private final boolean[] fresh = new boolean[Signal.ALL.length];
    private volatile Observer observer;

    /** Records a new measurement. NaN and infinite values are ignored. */
    public void offer(Signal signal, double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            return;
        }
        int i = signal.ordinal();
        value[i] = v;
        fresh[i] = true;
        Observer o = observer;
        if (o != null) {
            o.onEvidence(signal, v);
        }
    }

    /** True once if a value arrived since the last call; then {@link #value} holds it. */
    public boolean take(Signal signal) {
        int i = signal.ordinal();
        boolean f = fresh[i];
        fresh[i] = false;
        return f;
    }

    public double value(Signal signal) {
        return value[signal.ordinal()];
    }

    public void setObserver(Observer observer) {
        this.observer = observer;
    }
}
