package com.rajozost.anticheat.core.check.horsejump;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Supplier;

/**
 * HorseJumpA: a horse jump stronger than the jump key charged it. In 1.8 the server moves every vehicle itself (the
 * riding client sends only {@code C05} and {@code C0C}, never a position), so BoatFly and vehicle speed have nothing to
 * move; what the client decides is the jump power it sends with {@code C0B RIDING_JUMP}. On a modern server it is how
 * high the client's own mount jumps. See {@code docs/checks/horsejump.md}.
 */
public final class HorseJumpChecks extends CheckFamily implements PlayerContext.VehicleListener,
        PlayerContext.TickListener {

    /** Every power a held counter can send, {@code (int) (power * 100)}. */
    private static final boolean[] VALID = new boolean[101];

    static {
        for (int c = 0; c < 10_000; c++) {
            VALID[boost(power(c))] = true;
        }
    }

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
    /** On a modern server: what it rides ({@code ConnectionEvents.VEHICLE_*}), and what was sent before it mounted. */
    private int kind = ConnectionEvents.VEHICLE_NONE;
    private int mount = -1;
    private long mountSeq;
    private int lives;
    private long oldInputs;
    private long packets;
    private long judged;
    private final SubCheck a = sub(CheckType.HORSEJUMP_A);

    public HorseJumpChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.HORSEJUMP_A);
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
        if (followsTicks(player)) {
            modernTick(player);
            return;
        }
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

    /** On a modern server each tick of a 1.21.2+ client is seen, and the keys it was played with. */
    private boolean followsTicks(PlayerContext player) {
        return kind != ConnectionEvents.VEHICLE_NONE && Protocols.sendsTickEnd(player.protocol());
    }

    private void modernTick(PlayerContext player) {
        if (player.respawns() != lives) {
            lives = player.respawns();
            oldInputs = player.keys().inputPackets(); // the new player tells its keys only once one is down
        }
        long answers = player.placements() + player.uses().stillUseRotations();
        if (!player.tickEndReported() || player.keys().inputPackets() <= oldInputs || answers != packets) {
            // The keys are not known, or a packet that is no tick of its own came with this one.
            packets = answers;
            forget();
            pendingBoost = -1;
            return;
        }
        turn(player, (player.keys().inputKeys() & InputKeys.JUMP) != 0);
        if (player.latency().ackedSequence() <= mountSeq) {
            known = false; // it may still ride the last one, or none
        }
    }

    private void forget() {
        wasJumpKnown = false;
        known = false;
        keysSent = false;
    }

    @Override
    public void onRidingJump(PlayerContext player, long nanos, int boost) {
        CheckSettings s = settings(CheckType.HORSEJUMP_A);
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
        if (followsTicks(player)) {
            return; // ViaVersion's copy of its keys for a server before 1.21.2
        }
        steered = true;
        if (Protocols.sendsKeysOnChange(player.protocol())) {
            keysSent |= jump || unmount || strafe != 0.0F || forward != 0.0F;
            if (!keysSent || wasJumpKnown && wasJump && !jump && pendingBoost < 0) {
                forget();
                pendingBoost = -1;
                return;
            }
        }
        turn(player, jump);
    }

    @Override
    public void onServerVehicle(PlayerContext player, int entityId, int kind, float width, float height, float speed,
                                float step, float jump, double gravity) {
        if (entityId != mount) {
            mount = entityId;
            mountSeq = player.latency().sentSequence();
            forget();
        }
        this.kind = kind;
    }

    /** One riding tick of the client, played with the jump key down or not. */
    private void turn(PlayerContext player, boolean jump) {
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
        CheckSettings s = settings(CheckType.HORSEJUMP_A);
        if (!s.enabled || !wasJumpKnown) {
            return;
        }
        judged++;
        if (!wasJump || jump) {
            fail(player, s, wasJump ? "sent a horse jump while still holding the jump key"
                    : "sent a horse jump without holding the jump key");
            return;
        }
        if (!known || pendingFailed || kind != ConnectionEvents.VEHICLE_NONE && kind != ConnectionEvents.VEHICLE_HORSE) {
            return; // a camel and a nautilus do not count the key while they rest after a dash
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

    /** Horse jumps judged (sent while the key history was known). */
    public long judged() {
        return judged;
    }
}
