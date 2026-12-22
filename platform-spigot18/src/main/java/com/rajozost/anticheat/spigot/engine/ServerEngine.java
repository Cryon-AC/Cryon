package com.rajozost.anticheat.spigot.engine;

/**
 * Everything that depends on the server's own version, chosen once at startup by {@link ServerEngines#select}
 * ({@code docs/design/multi-server-version.md}). Only one implementation is loaded on a server, so calls through this
 * interface cost what a direct call costs once the JIT has inlined them; nothing branches on the server version per
 * packet or per tick.
 */
public interface ServerEngine {

    /** The server's protocol ({@code Protocols}; 47 for 1.8.8): every session gets it as its server version. */
    int protocol();

    /** One line for the startup log. */
    String describe();
}
