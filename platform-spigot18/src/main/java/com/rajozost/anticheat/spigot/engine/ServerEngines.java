package com.rajozost.anticheat.spigot.engine;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.legacy.LegacyEngine;

/** Picks the {@link ServerEngine} for the server Cryon is enabled on, once, in {@code onEnable}. */
public final class ServerEngines {

    /** Turns on the modern engine ({@code -Dcryon.modernServer=true} on the server's command line). */
    public static final String MODERN_FLAG = "cryon.modernServer";

    /** The modern engine, in the jar's {@code modern} source set (Java 17): loaded by name, only on such a server. */
    static final String MODERN_ENGINE = "com.rajozost.anticheat.spigot.engine.modern.ModernEngine";

    private ServerEngines() {
    }

    /**
     * The engine for a server speaking {@code protocol} ({@code release} its name, such as 1.21.11), or null if this
     * build does not run on it: the checks would judge every player against another server's rules. 1.8.8 (protocol
     * 47, every 1.8.x server); Paper 1.20 and newer only with {@link #MODERN_FLAG} while the modern engine is being
     * built (phase 2 of {@code docs/design/multi-server-version.md}).
     */
    public static ServerEngine select(int protocol, String release, boolean modernAllowed) {
        if (protocol == Protocols.V1_8) {
            return named18(release) ? new LegacyEngine() : null;
        }
        if (modernAllowed && modern(protocol)) {
            try {
                return (ServerEngine) Class.forName(MODERN_ENGINE).getConstructor(int.class, String.class)
                        .newInstance(protocol, release);
            } catch (ReflectiveOperationException | LinkageError e) {
                return null;
            }
        }
        return null;
    }

    /** PacketEvents takes a server newer than it knows for 1.8.8. */
    private static boolean named18(String release) {
        return release.startsWith("1.8");
    }

    /**
     * Why {@link #select} has no engine for the server of the Bukkit version {@code server}: the checks would judge
     * every player against the wrong server's rules. {@code modernChecks}: what the modern engine runs.
     */
    public static String refusal(int protocol, String release, String server, String modernChecks) {
        if (protocol == Protocols.V1_8 && !named18(release)) {
            return "This build of Cryon does not know Minecraft " + release + " yet. A newer build may. Disabled.";
        }
        // What the owner must do comes before the long list of rules.
        return "This build of Cryon runs only on a 1.8.8 server (PaperSpigot or Spigot 1.8.8); this server is "
                + server + ". Disabled."
                + (modern(protocol) ? " On Paper 1.20 and newer it runs part of its checks when the server is started"
                + " with the flag: java -D" + MODERN_FLAG + "=true -jar <server>.jar (docs/CLIENT-VERSIONS.md). With"
                + " the flag it runs " + modernChecks + "." : "");
    }

    /** True for a server the modern engine is built for: 1.20 and newer. */
    public static boolean modern(int protocol) {
        return protocol >= Protocols.V1_20;
    }
}
