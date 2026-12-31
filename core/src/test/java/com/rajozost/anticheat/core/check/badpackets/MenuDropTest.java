package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ModernCheckSet;
import com.rajozost.anticheat.core.check.ModernGates;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.sim.ModernHost;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Items thrown out of an open inventory. From 1.16 to 26.2 the client swings its arm for each one, behind the screen and
 * before the click ({@code Player.drop(ItemStack, boolean, boolean)}: {@code if (level.isClientSide) swing(MAIN_HAND)},
 * {@code MultiPlayerGameMode.handleInventoryMouseClick}: {@code clicked}, then the packet).
 */
class MenuDropTest {

    private static final long TICK = 50_000_000L;

    private static final class Client {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final List<String> raised = new ArrayList<>();
        final boolean tickEnds;
        long now = TICK;
        short transaction = -1;
        double x;

        /** {@code server}: its release, 1.8.8's protocol for one behind ViaVersion. */
        Client(int protocol, int server) {
            tickEnds = Protocols.sendsTickEnd(protocol) && server != Protocols.V1_8;
            ViolationSink sink = v -> raised.add(v.check + " " + v.detail);
            if (server == Protocols.V1_8) {
                ctx.addListeners(new PacketOrderChecks(CheckConfig::defaults, sink));
                ctx.addListeners(new BadPacketsChecks(CheckConfig::defaults, sink));
                ctx.addListeners(new AutoClickerChecks(CheckConfig::defaults, sink));
            } else {
                new ModernCheckSet(new ModernHost(ctx), new ModernGates(protocol, server, false, true, false),
                        CheckConfig::defaults, sink).add(protocol);
            }
            ctx.clientVersion(0, protocol);
            ctx.serverVersion(0, server);
            if (tickEnds) {
                ctx.clientTickEnd(0);
                ctx.clientInput(0, InputKeys.STATE);
            }
            ctx.serverJoinGame(0, 1);
            run(20);
        }

        void run(int ticks) {
            for (int i = 0; i < ticks; i++) {
                tick();
            }
        }

        void tick() {
            short id = transaction--;
            ctx.serverTransaction(now, 0, id, false);
            ctx.clientTransaction(now, 0, id, true);
            x += 0.05D;
            ctx.clientFlying(now, true, x, 64.0D, 0.5D, false, 0.0F, 10.0F, true);
            if (tickEnds) {
                ctx.clientTickDone(now);
            }
            now += TICK;
        }

        /** One click of a screen, which throws {@code stacks} away. */
        void click(int window, int slot, int mode, int stacks) {
            for (int i = 0; i < stacks; i++) {
                ctx.clientSwing(now);
            }
            ctx.clientWindowClick(now, window, slot, 0, mode);
        }
    }

    @ParameterizedTest
    @CsvSource({"754, 774", "763, 774", "767, 774", "768, 774", "774, 774", "776, 776", "754, 47", "767, 47", "774, 47"})
    void aHeldDropKeyIsNoFight(int protocol, int server) {
        Client c = new Client(protocol, server);
        for (int stack = 0; stack < 6; stack++) {
            // The keys of the system repeat about 30 times a second.
            double due = 0.0D;
            for (int tick = 0; tick < 43; tick++) {
                for (due += 1.5D; due >= 1.0D; due--) {
                    c.click(0, 20, 4, 1);
                }
                c.tick();
            }
            c.ctx.clientCloseWindow(c.now, 0);
            c.run(20);
        }
        assertEquals(new ArrayList<>(), c.raised);
    }

    /** Outside of the window, and all a grid can craft with ctrl and the drop key: one swing for each. */
    @ParameterizedTest
    @CsvSource({"754, 774", "767, 774", "774, 774", "767, 47", "774, 47"})
    void neitherIsAClickOutsideNorARowOfCraftedItems(int protocol, int server) {
        Client c = new Client(protocol, server);
        for (int i = 0; i < 30; i++) {
            c.click(0, 20, 0, 0);
            c.click(0, -999, 0, 1);
            c.run(3);
            c.click(0, 0, 4, 12);
            c.run(4);
        }
        assertEquals(new ArrayList<>(), c.raised);
    }

    @ParameterizedTest
    @CsvSource({"763, 774", "774, 774", "777, 777", "774, 47"})
    void aSwingWithoutAClickBehindItStillFails(int protocol, int server) {
        Client c = new Client(protocol, server);
        for (int i = 0; i < 30; i++) {
            c.click(0, 20, 0, 0);
            c.tick();
            c.ctx.clientSwing(c.now);
            c.tick();
        }
        assertTrue(c.raised.stream().anyMatch(v -> v.startsWith("BADPACKETS_H ")), c.raised.toString());
    }
}
