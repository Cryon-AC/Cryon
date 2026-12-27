package com.rajozost.anticheat.core.profile;

/**
 * What a player's fights have shown of small holds so far, over its sessions (BacktrackJ): the logarithm (base 10) of
 * how many times as likely they are with a hold as without. Only suspicion is kept, no ping and no address: honest
 * sessions are no credit for later ones, and what is old fades. Immutable.
 */
public final class Suspicion {

    public static final Suspicion NONE = new Suspicion(0.0D, 0.0D, 0L);
    /** Earlier sessions never say more than this. */
    static final double MOST = 6.0D;
    /** The share of its sessions a cheat may be on in. */
    private static final double HELD = 0.3D;
    /** Back within this long: the same session goes on. */
    private static final long SAME_MILLIS = 10L * 60_000L;
    private static final double DAY_MILLIS = 86_400_000.0D;
    /** Half of it is left after this many days. */
    private static final double HALF_LIFE_DAYS = 14.0D;
    /** Nothing is left after this many days. */
    private static final double KEPT_DAYS = 35.0D;

    /** Of all sessions but the last, 0 to {@link #MOST}. */
    public final double earlier;
    /** Of the last session with fights; below 0 for an honest one. */
    public final double last;
    /** When that one ended. */
    public final long millis;

    public Suspicion(double earlier, double last, long millis) {
        this.earlier = earlier;
        this.last = last;
        this.millis = millis;
    }

    /** What a session that begins now goes on from: {@link #last} is part of it if the player is right back. */
    public Suspicion at(long now) {
        long away = Math.max(0L, now - millis);
        if (away < SAME_MILLIS) {
            return this;
        }
        double days = away / DAY_MILLIS;
        double left = days > KEPT_DAYS ? 0.0D : sum() * Math.pow(0.5D, days / HALF_LIFE_DAYS);
        return new Suspicion(left, 0.0D, now);
    }

    private double sum() {
        double session = Math.log10(1.0D - HELD + HELD * Math.pow(10.0D, Math.min(last, MOST + 1.0D)));
        return Math.max(0.0D, Math.min(MOST, earlier + session));
    }

    /** With a session on top of it. */
    public Suspicion with(Session session) {
        Suspicion before = session.reported ? NONE : at(session.began);
        return new Suspicion(before.earlier, before.last + session.fights, session.ended);
    }

    /** One session's part. */
    public static final class Session {
        private final double fights;
        private final boolean reported;
        private final long began;
        private final long ended;

        /**
         * @param fights   what its fights showed (log10), those after the report only if there was one
         * @param reported a check failed for it, so nothing from before counts any more
         */
        public Session(double fights, boolean reported, long began, long ended) {
            this.fights = fights;
            this.reported = reported;
            this.began = began;
            this.ended = ended;
        }
    }
}
