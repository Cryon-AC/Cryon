package com.rajozost.anticheat.spigot.engine;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.legacy.LegacyEngine;

/** Picks the {@link ServerEngine} for the server Cryon is enabled on, once, in {@code onEnable}. */
public final class ServerEngines {

    private ServerEngines() {
    }

    /**
     * The engine for a server speaking {@code protocol}, or null if this build does not run on it: the checks would
     * judge every player against another server's rules. Only 1.8.8 (protocol 47, every 1.8.x server) so far; the
     * modern engine (Paper 1.20.5-26.x) comes in phase 2 of the design.
     */
    public static ServerEngine select(int protocol) {
        if (protocol == Protocols.V1_8) {
            return new LegacyEngine();
        }
        return null;
    }
}
