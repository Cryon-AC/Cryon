package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** KillAuraQ: stabs by {@code Minecraft.startAttack}'s own rule, and stabs before it. */
class SpearChecksTest {

    private static final int TARGET = 7;
    /** Attacks a second: a sword's, and an iron spear's. */
    private static final double SWORD = 1.6D;
    private static final double SPEAR = 1.0D / 0.95D;

    private final List<Violation> raised = new ArrayList<>();
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "spear");
    private long time = 1_000_000_000L;
    private short transaction = -1;
    /** The client's own: {@code attackStrengthTicker}. */
    private int ticker = 100;
    private double speed = 4D;

    @BeforeEach
    void join() {
        ctx.addListeners(new SpearChecks(CheckConfig::defaults, raised::add));
        ctx.serverVersion(time, Protocols.V1_21_11);
        ctx.clientVersion(time, Protocols.V1_21_11);
        ctx.clientTickEnd(time);
        ctx.clientInput(time, InputKeys.STATE);
        ctx.serverJoinGame(time, 1);
        tick();
    }

    /** The server's attack speed reaches the client a tick later. */
    private void attackSpeed(double value) {
        ctx.serverEntityAttribute(time, 1, ConnectionEvents.ATTRIBUTE_ATTACK_SPEED, value);
        short id = transaction--;
        ctx.serverTransaction(time, 0, id, false);
        tick();
        ctx.clientTransaction(time, 0, id, true);
        speed = value;
    }

    private void tick() {
        time += 50_000_000L;
        ctx.clientFlying(time, true, time * 1.0E-9D, 64D, 0D, false, 0F, 0F, true);
        ctx.clientTickDone(time);
        ticker++;
    }

    private boolean charged() {
        return !((float) ticker / (float) (1D / speed * 20D) < 1F);
    }

    private void stab(int kind) {
        ctx.clientHiddenAttack(time, kind);
        ticker = 0;
    }

    @Test
    void stabsAsSoonAsItIsChargedAreClean() {
        for (double value : new double[]{SPEAR, 1D / 0.65D, 1D / 1.15D, 1D, 0.5D, 4D, 1024D}) {
            attackSpeed(value);
            for (int i = 0; i < 30; i++) {
                while (!charged()) {
                    tick();
                }
                stab(ConnectionEvents.STAB);
            }
        }
        assertEquals(0, raised.size(), raised::toString);
    }

    @Test
    void aStabAfterASwordsHitIsClean() {
        attackSpeed(SWORD);
        for (int i = 0; i < 40; i++) {
            ctx.clientAttack(time, TARGET);
            ctx.clientSwing(time);
            ticker = 0;
            while (!charged()) {
                tick();
            }
            // The spear's key and its click in one tick: the client still has the sword's speed.
            ctx.clientHeldItemChange(time, 1);
            stab(ConnectionEvents.STAB);
            ctx.serverEntityAttribute(time, 1, ConnectionEvents.ATTRIBUTE_ATTACK_SPEED, SPEAR);
            tick();
            ctx.clientHeldItemChange(time, 0);
            attackSpeed(SWORD);
            for (int t = 0; t < 13; t++) {
                tick();
            }
        }
        assertEquals(0, raised.size(), raised::toString);
    }

    /** What an aura that waits for 90 % does, and one that does not wait. */
    @Test
    void stabsBeforeAreCaught() {
        attackSpeed(SPEAR);
        for (int waits : new int[]{17, 10, 1}) {
            raised.clear();
            for (int i = 0; i < 6; i++) {
                for (int t = 0; t < waits; t++) {
                    tick();
                }
                stab(ConnectionEvents.STAB);
            }
            assertTrue(raised.stream().anyMatch(v -> v.confirmed && v.check == CheckType.KILLAURA_Q), waits + " ticks");
        }
    }

    @Test
    void aPluginsSpearMayStabAtOnce() {
        attackSpeed(SPEAR);
        for (int i = 0; i < 20; i++) {
            stab(ConnectionEvents.STAB_AT_ONCE);
            tick();
        }
        assertEquals(0, raised.size(), raised::toString);
    }
}
