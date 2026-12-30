package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.movement.ModernBlocks;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** {@link ViaBlockSettings}: only settings read from the running ViaVersion count; anything else knows nothing. */
class ViaBlockSettingsTest {

    /** Stands in for {@code ViaVersionConfig}. */
    public interface Config {
        boolean isServersideBlockConnections();

        String getBlockConnectionMethod();

        boolean isVineClimbFix();
    }

    /** An older {@code ViaVersionConfig} with {@code reduce-blockstorage-memory}. */
    public interface OldConfig extends Config {
        boolean isReduceBlockStorageMemory();
    }

    /** An API without the vine setting. */
    public interface PartialConfig {
        boolean isServersideBlockConnections();

        String getBlockConnectionMethod();
    }

    static Config config(boolean joins, String method, boolean vineFix) {
        return new Config() {
            public boolean isServersideBlockConnections() {
                return joins;
            }

            public String getBlockConnectionMethod() {
                return method;
            }

            public boolean isVineClimbFix() {
                return vineFix;
            }
        };
    }

    /** The two settings that keep others from pushing a 1.9+ client. */
    public interface PushConfig {
        boolean isPreventCollision();

        boolean isAutoTeam();
    }

    private static int pushes(boolean prevents, boolean teams) {
        return ViaBlockSettings.pushes(new PushConfig() {
            public boolean isPreventCollision() {
                return prevents;
            }

            public boolean isAutoTeam() {
                return teams;
            }
        }, PushConfig.class);
    }

    @Test
    void nobodyPushesAClientOnlyWithBothOfItsSettings() {
        assertEquals(ModernBlocks.VIA_NO_PUSH, pushes(true, true));
        assertEquals(0, pushes(true, false));
        assertEquals(0, pushes(false, true));
        assertEquals(0, ViaBlockSettings.pushes(null, PushConfig.class));
        assertEquals(0, ViaBlockSettings.pushes(config(true, "packet", true), Config.class));
    }

    @Test
    void readsTheLoadedSettings() {
        int both = ModernBlocks.VIA_JOINS | ModernBlocks.VIA_VINES;
        assertEquals(both, ViaBlockSettings.of(config(true, "packet", false), Config.class));
        assertEquals(ModernBlocks.VIA_VINES, ViaBlockSettings.of(config(true, "world", false), Config.class));
        assertEquals(ModernBlocks.VIA_JOINS, ViaBlockSettings.of(config(true, "packet", true), Config.class));
        assertEquals(ModernBlocks.VIA_VINES, ViaBlockSettings.of(config(false, "packet", true), Config.class));
    }

    @Test
    void olderReduceStorageDropsTheJoins() {
        OldConfig old = new OldConfig() {
            public boolean isReduceBlockStorageMemory() {
                return true;
            }

            public boolean isServersideBlockConnections() {
                return true;
            }

            public String getBlockConnectionMethod() {
                return "packet";
            }

            public boolean isVineClimbFix() {
                return false;
            }
        };
        assertEquals(ModernBlocks.VIA_VINES, ViaBlockSettings.of(old, OldConfig.class));
    }

    @Test
    void unreadableSettingsKnowNothing() {
        // No ViaVersion classes: nothing is assumed (no defaults from a config file).
        assertEquals(0, ViaBlockSettings.read(getClass().getClassLoader()));
        assertEquals(0, ViaBlockSettings.of(null, Config.class));
        assertEquals(0, ViaBlockSettings.of("not a config", Config.class));
        assertEquals(0, ViaBlockSettings.of(config(true, null, false), Config.class));
        PartialConfig partial = new PartialConfig() {
            public boolean isServersideBlockConnections() {
                return true;
            }

            public String getBlockConnectionMethod() {
                return "packet";
            }
        };
        assertEquals(0, ViaBlockSettings.of(partial, PartialConfig.class));
        Config failing = new Config() {
            public boolean isServersideBlockConnections() {
                throw new IllegalStateException("not loaded");
            }

            public String getBlockConnectionMethod() {
                return "packet";
            }

            public boolean isVineClimbFix() {
                return false;
            }
        };
        assertEquals(0, ViaBlockSettings.of(failing, Config.class));
    }
}
