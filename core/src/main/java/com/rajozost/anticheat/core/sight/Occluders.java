package com.rajozost.anticheat.core.sight;

/** What only the server knows about the players and entities around the attacker. Thread-safe. */
public interface Occluders {
    /** Every player counts, no other entities: for replays, which carry no deaths or mobs. */
    Occluders PACKETS_ONLY = new Occluders() {
        @Override
        public boolean unreliable(int entityId) {
            return false;
        }

        @Override
        public boolean otherEntityNearEye() {
            return false;
        }
    };

    /**
     * True if the client may not ray-trace this player as a full player box right now: dead or dying, in spectator
     * mode, sleeping, or one of those changed in the last few seconds.
     */
    boolean unreliable(int entityId);

    /** True unless the server recently saw no non-player entity whose box could hold the attacker's eye. */
    boolean otherEntityNearEye();
}
