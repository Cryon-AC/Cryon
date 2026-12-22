package com.rajozost.anticheat.core.check.blockhit;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ModernClient;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BlockHitA on 1.9+ clients of every release: a held block is caught, one that stands still and blocks is not. */
class ModernBlockHitTest {

    /**
     * Blocks for 9 ticks, is hit in the fourth, releases and attacks. {@code hold}: holds everything from the third tick
     * on, releases and attacks on its own screen at once; the server sees it blocking until the burst.
     */
    private static void block(ModernClient c, boolean hold, boolean standing) {
        for (int i = 0; i < 9; i++) {
            c.begin();
            if (i == 0) {
                c.block();
            }
            if (i == 2) {
                c.hitPlayer();
                c.hold(hold);
            }
            if (hold && i == 3) {
                c.release();
            }
            if (hold && i > 3) {
                c.attack();
            }
            c.end(standing ? 0.0D : 0.03D, !standing);
        }
        c.begin();
        if (hold) {
            c.hold(false);
        } else {
            c.release();
        }
        c.end(standing ? 0.0D : 0.1D, !standing);
        c.begin();
        c.attack();
        c.end(0.1D, true);
        for (int i = 0; i < 25; i++) {
            c.begin();
            c.end(0.1D, true);
        }
    }

    @Test
    void heldBlocksFailAndStandingBlocksPass() {
        for (int protocol : ModernClient.RELEASES) {
            for (boolean tickEnd : new boolean[]{false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                for (int ping : new int[]{10, 25, 40}) {
                    for (boolean standing : new boolean[]{false, true}) {
                        String where = Protocols.name(protocol) + (tickEnd ? " tick end" : "") + " ping " + ping
                                + (standing ? " standing" : "");
                        BlockHitChecks held = new BlockHitChecks(CheckConfig::defaults, v -> { });
                        ModernClient cheat = new ModernClient(protocol, tickEnd, ping, 5, 1, held);
                        BlockHitChecks legit = new BlockHitChecks(CheckConfig::defaults, v -> { });
                        ModernClient hand = new ModernClient(protocol, tickEnd, ping, 30, 2, legit);
                        for (int i = 0; i < 6; i++) {
                            block(cheat, true, standing);
                            block(hand, false, standing);
                        }
                        assertTrue(held.violations() > 0, where + " " + held.episodes());
                        assertEquals(0, legit.failures(), where);
                    }
                }
            }
        }
    }
}
