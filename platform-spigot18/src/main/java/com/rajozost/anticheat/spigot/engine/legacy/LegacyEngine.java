package com.rajozost.anticheat.spigot.engine.legacy;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

/**
 * The 1.8.8 server (PaperSpigot 1.8.8 and its forks): Cryon's primary target. Classes in this package may use the
 * 1.8 Bukkit API freely ({@code ServerApiGuardTest} exempts them): only a 1.8.8 server ever loads them.
 */
public final class LegacyEngine implements ServerEngine {

    @Override
    public int protocol() {
        return Protocols.V1_8;
    }

    @Override
    public String describe() {
        return "1.8.8 (protocol 47)";
    }
}
