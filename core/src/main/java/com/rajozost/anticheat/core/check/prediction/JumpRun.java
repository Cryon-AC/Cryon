package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.movement.MovementPredictor;

/**
 * {@link InputRule#JUMP}: 1.8.9's {@code jumpTicks} lets a held key jump again only {@link #DELAY} ticks after the last
 * jump and is cleared with the key up, which is not sent; so a jump sooner proves a re-press, not a cheat, and a run of
 * them that no hand makes is NoJumpDelay. Only jumps the prediction proved count (no input without the jump key ends
 * there), so slime bounces, knockback and steps never do. Main thread, one per connection.
 */
final class JumpRun {

    /** 1.8.9 {@code EntityLivingBase.jumpTicks}: a held jump key jumps again this many ticks after the last jump. */
    static final int DELAY = 10;
    /**
     * The longest jump-to-jump cycle that counts. Under a 2-block ceiling the next jump can come 3 ticks after the
     * last, so a re-press needs the key up in one of the 2 ticks between: a hand mashing space misses some. From 4
     * ticks up (higher ceilings, a block up) a hand re-presses at ease, so those jumps tell nothing.
     */
    static final int CYCLE = 3;
    /**
     * Such jumps in a row that pass. A player tapping space under a 2-block ceiling made at most 16 in a row
     * (legit-jumpspam trace, 2026-11-17); NoJumpDelay made 82. Strict: exactly the legit maximum.
     */
    static final int STREAK = 16;
    /**
     * And this many without one that waited on the ground, however many pauses lie between. A hand that taps space about
     * as often as it lands makes longer runs than {@link #STREAK} by luck (35 in 540 simulated sessions of 5 minutes),
     * but it is late now and then; a module never is.
     */
    static final int NEVER_LATE = 40;
    /**
     * Ticks after the last short jump in which the run still continues (1.5 s). One open-ground jump between
     * head-hitters (3 + 13 + 3 ticks from short jump to short jump) keeps it; a longer pause ends it, as a hand that
     * stopped mashing starts a new run.
     */
    static final int GAP = 30;
    private static final long NONE = Long.MIN_VALUE / 2;

    /**
     * Client ticks so far: one per flying packet, plus for a client that skips idle ticks the most it may have run
     * without one before it ({@link MovementPredictor#idleBound}: the timing bound unless the search proved no idle
     * tick ends there; 0 for 1.8). Counting every one that may have run only makes the gap between two jumps longer.
     */
    private long now;
    private long last = NONE;
    private long landed = NONE;
    private long lastShort = NONE;
    private long since;
    private boolean groundBefore;
    private int streak;
    /** Short jumps since the last one that waited on the ground. */
    private int sinceWait;
    private int longest;
    private long jumps;
    private long shorts;
    private long waited;

    /** One drained tick, after the prediction. True if its jump is one more than a hand presses in a row. */
    boolean tick(ClientTick t, MovementPredictor p) {
        now += 1 + p.idleBound();
        boolean broken = false;
        if (t.unknown || t.pending || t.reset) {
            last = NONE;
            streak = 0;
        } else {
            if (groundBefore && last != NONE && landed == NONE) {
                landed = now;
            }
            if (p.groundJump()) {
                jumps++;
                broken = last != NONE && jump();
                last = now;
                landed = NONE;
            }
        }
        groundBefore = t.onGround;
        return broken;
    }

    /**
     * A proven ground jump with {@link #last} known. One {@link #CYCLE} or fewer ticks after it needed the key up in a
     * tick between and down again (a re-press in 2 ticks or less): the run grows, and past {@link #STREAK} and
     * {@link #NEVER_LATE} it is a break. One that came a tick or more after the first tick it stood on the ground
     * within the delay (a held key, a late press) ends the run. One the delay never touched (it landed after the delay
     * ran out: open ground) or one 4-9 ticks after the last right at landing (a re-press a hand makes at ease) says
     * nothing and leaves the run as it is, so one open-ground jump between head-hitters does not reset NoJumpDelay's
     * run. A pause of more than {@link #GAP} ticks after the last short jump, a teleport or an unknown tick ends it.
     */
    private boolean jump() {
        since = now - last;
        if (since <= CYCLE) {
            shorts++;
            if (now - lastShort > GAP) {
                streak = 0;
            }
            lastShort = now;
            streak++;
            longest = Math.max(longest, streak);
            sinceWait++;
            return streak > STREAK && sinceWait > NEVER_LATE;
        }
        if (landed != NONE && landed < now && landed < last + DELAY) {
            waited++;
            if (now - landed <= DELAY) {
                sinceWait = 0; // longer: it stopped, not late
            }
            streak = 0;
        }
        return false;
    }

    String detail() {
        return String.format("%d jumps in a row %d or fewer ticks after the last (this one %d), every time the delay "
                + "mattered; a held key waits %d", streak, CYCLE, since, DELAY);
    }

    long jumps() {
        return jumps;
    }

    long shorts() {
        return shorts;
    }

    long waited() {
        return waited;
    }

    int longest() {
        return longest;
    }
}
