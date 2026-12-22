package com.rajozost.anticheat.core.check.horsejump;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Supplier;

/**
 * HorseJumpA: a horse jump stronger than the jump key charged it. In 1.8 the server moves every vehicle itself (the
 * riding client sends only {@code C05} and {@code C0C}, never a position), so BoatFly and vehicle speed have nothing to
 * move; what the client decides is the jump power it sends with {@code C0B RIDING_JUMP}. See
 * {@code docs/checks/horsejump.md}.
 *
 * <p>The 1.8.9 client ({@code EntityPlayerSP.onLivingUpdate}, on a saddled horse), once per tick:
 * <pre>
 * if (counter &lt; 0) { counter++; if (counter == 0) power = 0; }
 * if (wasJump &amp;&amp; !jump) { counter = -10; send C0B RIDING_JUMP (int) (power * 100); }
 * else if (!wasJump &amp;&amp; jump) { counter = 0; power = 0; }
 * else if (wasJump) { counter++; power = counter &lt; 10 ? counter * 0.1F : 0.8F + 2.0F / (counter - 9) * 0.1F; }
 * </pre>
 * The {@code C0C} sent at the end of every riding tick carries that tick's jump key, so the server replays the
 * counter exactly from the press it saw. Fails, each exact:
 * <ul>
 *   <li>a power no counter gives (only 0, 10-100 in tens, 90, 86, 85, 84, ... down to 80 exist; a negative one, which the
 *   server takes as 0, comes from a key held while mounting again within ten ticks of a jump);</li>
 *   <li>a jump sent in a tick where the key was not released (it was not down the tick before, or is still down);</li>
 *   <li>a power other than the one the key's held ticks charged (a tap that jumps at full power).</li>
 * </ul>
 * The counter is known only after a press seen in the same ride (a ride is a run of ticks with {@code C0C}). Each
 * failure adds 2 (threshold 2.5): the second is confirmed. O(1) per packet, no allocation unless it reports.
 *
 * <p>Every release up to 1.21.11 charges and sends the jump the same way and ends each riding tick with a rotation packet,
 * so none of its riding ticks is skipped. Up to 1.21.1 the client sends its keys every riding tick, as 1.8.9 does. From
 * 1.21.2 it sends them only when one changes, and ViaVersion repeats the last ones after each rotation, starting from
 * "no key" when the player mounts ({@code ClientVehicleStorage}): the keys are the client's own from the first
 * {@code C0C} with one down, and unknown again when the jump key goes up without a jump (the passengers were sent
 * again).
 */
public final class HorseJumpChecks implements PlayerContext.VehicleListener, PlayerContext.TickListener {

    /** Every power a held counter can send, {@code (int) (power * 100)}. */
    private static final boolean[] VALID = new boolean[101];

    static {
        for (int c = 0; c < 10_000; c++) {
            VALID[boost(power(c))] = true;
        }
    }

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    /** A C0C arrived since the last tick-ending flying packet: the player is riding. */
    private boolean steered;
    private boolean wasJumpKnown;
    private boolean wasJump;
    /** Counter and power are known (a press was seen in this ride). */
    private boolean known;
    private int counter;
    private float power;
    /** A riding jump arrived in this tick (before its C0C); -1 when none. */
    private int pendingBoost = -1;
    /** The pending jump already failed on its own (one report per packet). */
    private boolean pendingFailed;

    /** Ticks of {@link PlayerContext#tickStatusOnly} in a row that end a 1.9+ client's ride (a riding tick turns). */
    private static final int IDLE_TICKS = 10;
    /** 1.9+: status-only packets in a row, which are the translator's idle filler and no riding tick. */
    private int idle;
    /** 1.21.2+: a {@code C0C} of this ride had a key down, so they repeat what the client sent. */
    private boolean keysSent;
    private long judged;
    private final SubCheck a = new SubCheck(CheckType.HORSEJUMP_A);

    public HorseJumpChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    static float power(int counter) {
        if (counter <= 0) {
            return 0.0F;
        }
        return counter < 10 ? (float) counter * 0.1F : 0.8F + 2.0F / (float) (counter - 9) * 0.1F;
    }

    static int boost(float power) {
        return (int) (power * 100.0F);
    }

    static boolean validBoost(int boost) {
        return boost >= 0 && boost < VALID.length && VALID[boost];
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (Protocols.newerThan18(player.protocol())) {
            if (player.tickStatusOnly() && ++idle < IDLE_TICKS) {
                return;
            }
            idle = 0;
        }
        if (!steered) {
            // Not riding in the last tick: the key history and the counter are unknown again.
            forget();
            pendingBoost = -1;
        }
        steered = false;
    }

    private void forget() {
        wasJumpKnown = false;
        known = false;
        keysSent = false;
    }

    @Override
    public void onRidingJump(PlayerContext player, long nanos, int boost) {
        CheckSettings s = config.get().get(CheckType.HORSEJUMP_A);
        if (!s.enabled) {
            return;
        }
        pendingFailed = true;
        if (pendingBoost >= 0) {
            fail(player, s, "sent two horse jumps in one tick");
        } else if (boost >= 0 && !validBoost(boost)) {
            fail(player, s, String.format("sent horse jump power %d, which no held jump key gives", boost));
        } else {
            pendingFailed = false;
        }
        pendingBoost = Math.max(0, boost);
    }

    @Override
    public void onSteerVehicle(PlayerContext player, long nanos, float strafe, float forward, boolean jump,
                               boolean unmount) {
        steered = true;
        if (Protocols.sendsKeysOnChange(player.protocol())) {
            keysSent |= jump || unmount || strafe != 0.0F || forward != 0.0F;
            if (!keysSent || wasJumpKnown && wasJump && !jump && pendingBoost < 0) {
                forget();
                pendingBoost = -1;
                return;
            }
        }
        if (pendingBoost >= 0) {
            judgeRelease(player, jump);
        }
        pendingBoost = -1;
        if (!wasJumpKnown) {
            wasJump = jump;
            wasJumpKnown = true;
            return;
        }
        if (known && counter < 0) {
            counter++;
            if (counter == 0) {
                power = 0.0F;
            }
        }
        if (wasJump && !jump) {
            counter = -10;
        } else if (!wasJump && jump) {
            counter = 0;
            power = 0.0F;
            known = true;
        } else if (wasJump && known) {
            counter++;
            power = power(counter);
        }
        wasJump = jump;
    }

    private void judgeRelease(PlayerContext player, boolean jump) {
        CheckSettings s = config.get().get(CheckType.HORSEJUMP_A);
        if (!s.enabled || !wasJumpKnown) {
            return;
        }
        judged++;
        if (!wasJump || jump) {
            fail(player, s, wasJump ? "sent a horse jump while still holding the jump key"
                    : "sent a horse jump without holding the jump key");
            return;
        }
        if (!known || pendingFailed) {
            return;
        }
        float p = counter < 0 && counter + 1 == 0 ? 0.0F : power;
        int expected = boost(p);
        if (pendingBoost != expected) {
            fail(player, s, String.format("sent horse jump power %d after the key charged %d", pendingBoost, expected));
        } else {
            a.pass(s);
        }
    }

    private void fail(PlayerContext player, CheckSettings s, String detail) {
        a.failWeighted(player, s, sink, 2.0D, 1.0D, detail);
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.HORSEJUMP_A;
    }

    /** Horse jumps judged (sent while the key history was known). */
    public long judged() {
        return judged;
    }

    public long failures() {
        return a.failures();
    }

    public int violations() {
        return a.violations();
    }

    public double buffer() {
        return a.buffer();
    }
}
