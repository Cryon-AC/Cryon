package com.rajozost.anticheat.core.check.crasher;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ModernCheckSet;
import com.rajozost.anticheat.core.check.ModernGates;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.sim.ModernHost;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The Crasher family is native-only (1.8/1.7): a modern server validates those packets itself, so none of its rules is
 * registered in {@link ModernCheckSet}. The live {@code LiveCrashTest} measures the server's behaviour; this pins the
 * policy directly on the registry, so it cannot regress silently if a later change registers one by accident.
 */
class ModernPolicyTest {

    /** 1.20.1, 1.21.1, 1.21.4, 1.21.11, 26.3. */
    private static final int[] PROTOCOLS = {763, 767, 769, 774, 778};

    @Test
    void noCrasherRuleOnModernServers() {
        for (int protocol : PROTOCOLS) {
            List<Object> registered = register(protocol, true);
            registered.addAll(register(protocol, false));
            assertTrue(registered.stream().anyMatch(c -> c instanceof TimerChecks),
                    "expected the modern set to register checks at protocol " + protocol);
            for (Object check : registered) {
                assertFalse(check.getClass().getName().contains(".check.crasher."),
                        "a Crasher rule must not run on a modern server (protocol " + protocol + "): " + check);
            }
        }
    }

    private static List<Object> register(int protocol, boolean entities) {
        Recorder host = new Recorder(new PlayerContext(UUID.randomUUID(), "modern"));
        new ModernCheckSet(host, new ModernGates(protocol, protocol, false, entities, false),
                CheckConfig::defaults, v -> {}).add(protocol);
        return host.registered;
    }

    private static final class Recorder extends ModernHost {
        final List<Object> registered = new ArrayList<>();

        Recorder(PlayerContext player) {
            super(player);
        }

        @Override
        public void add(Object check) {
            registered.add(check);
            super.add(check);
        }
    }
}
