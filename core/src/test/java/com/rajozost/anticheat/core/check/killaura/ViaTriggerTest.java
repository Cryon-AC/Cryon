package com.rajozost.anticheat.core.check.killaura;

import org.junit.jupiter.api.Nested;

/**
 * TriggerBotA's cases for 1.9+ clients (ViaVersion): the attack comes before its swing, the pick has no collision border,
 * the eye may stand, sneak or swim, and the look follows the release's formula. The verdicts are 1.8.9's.
 */
class ViaTriggerTest {

    /** 1.12.2: the legacy look formula, sneaking eye 1.54, move threshold 0.03. */
    @Nested
    class Release1122 extends TriggerTest {
        @Override
        int protocol() {
            return 340;
        }
    }

    /** 1.21.1: the modern look formula, crouching eye 1.27, swimming eye 0.4, move threshold 0.0002. */
    @Nested
    class Release1211 extends TriggerTest {
        @Override
        int protocol() {
            return 767;
        }
    }

    /** 1.21.11 on a server of its own release: positions in blocks, the server's reach, scale and poses. */
    @Nested
    class OnAModernServer extends TriggerTest {
        @Override
        int protocol() {
            return 774;
        }

        @Override
        int server() {
            return 774;
        }
    }
}
