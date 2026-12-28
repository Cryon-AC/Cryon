package com.rajozost.anticheat.core.check.lag.lift;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** Whose packets are held: a FakeLag's own, which its ticks show, or the server's. */
class FightNameTest {

    /** 1.9 to 1.21.1 send nothing for a tick they stood still in. */
    private static final int[] CLIENTS = {Protocols.V1_8, 340, 763};
    private static final int SEEDS = 6;

    private static FightLiftChecks run(int protocol, long seed, Consumer<NetworkSimulation.Config> tweak) {
        NetworkSimulation.Config c = new NetworkSimulation.Config();
        c.seed = seed;
        c.movingTarget = true;
        c.durationMs = 480_000;
        c.fights = new long[10][];
        for (int i = 0; i < c.fights.length; i++) {
            c.fights[i] = new long[]{20_000 + i * 45_000, 42_000 + i * 45_000};
        }
        c.down.baseMs = c.up.baseMs = 30;
        if (protocol != Protocols.V1_8) {
            c.protocol = protocol;
            c.stepping = true;
            c.stepBlocks = 0.2D;
            c.idleShare = 0.3D;
        }
        tweak.accept(c);
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "sim");
        FightLiftChecks checks = new FightLiftChecks(CheckConfig::defaults, v -> { });
        player.addListeners(checks);
        new NetworkSimulation(c, player).run();
        return checks;
    }

    private static Consumer<NetworkSimulation.Config> cheat(Cheat cheat, int ms) {
        return c -> {
            c.cheat = cheat;
            c.cheatMs = ms;
            c.cheatMinMs = ms / 2;
        };
    }

    private static void named(CheckType name, CheckType other, Cheat cheat, int... holds) {
        for (int protocol : CLIENTS) {
            for (int ms : holds) {
                for (long seed = 1; seed <= SEEDS; seed++) {
                    FightLiftChecks checks = run(protocol, seed, cheat(cheat, ms));
                    String which = cheat + " " + ms + " ms, protocol " + protocol + ", seed " + seed;
                    assertTrue(checks.failures(name) > 0, which + " is no " + name + ": " + checks.evidence());
                    assertEquals(0, checks.failures(other), which + " is a " + other);
                }
            }
        }
    }

    /** One that lets go of everything at once: its answers always come with a tick, as with frames of a whole tick. */
    @Test
    void aFakeLagIsNoBacktrack() {
        named(CheckType.FAKELAG_E, CheckType.BACKTRACK_I, Cheat.FAKELAG, 20, 50, 100);
    }

    @Test
    void aBacktrackIsNoFakeLag() {
        named(CheckType.BACKTRACK_I, CheckType.FAKELAG_E, Cheat.BACKTRACK, 20, 50, 100);
        named(CheckType.BACKTRACK_I, CheckType.FAKELAG_E, Cheat.SMART_BACKTRACK, 20, 50, 100);
    }

    /** It lets go when it hits, so what counts is when each hit was, by the player's own clock. */
    @Test
    void aFakeLagThatLetsGoForItsHitsFailsOnEveryClient() {
        for (int protocol : CLIENTS) {
            int caught = 0;
            for (long seed = 1; seed <= SEEDS; seed++) {
                FightLiftChecks checks = run(protocol, seed, cheat(Cheat.RANDOM_FAKELAG, 50));
                caught += checks.failures(CheckType.FAKELAG_E) > 0 ? 1 : 0;
                assertEquals(0, checks.failures(CheckType.BACKTRACK_I), "protocol " + protocol + ", seed " + seed);
            }
            assertTrue(caught >= SEEDS / 2, "protocol " + protocol + ": " + caught + " of " + SEEDS);
        }
    }

    /**
     * The plugin writes more keep-alives while no tick comes, which is when a busy way up is at its slowest. At 12 fps in
     * fights the player is silent more often there, and its fights looked 40 ms slower than the calm play.
     */
    @Test
    void slowFramesOnABusyUplinkAreNoHold() {
        for (long seed = 1; seed <= SEEDS; seed++) {
            FightLiftChecks checks = run(Protocols.V1_8, seed, c -> {
                c.durationMs = 720_000;
                c.fights = new long[][]{{15_000, 25_720}, {50_703, 70_048}, {93_988, 120_872}, {136_905, 155_587},
                        {177_212, 199_364}, {227_149, 240_972}, {255_095, 269_381}, {284_296, 292_756},
                        {316_628, 331_675}, {354_117, 384_559}, {396_254, 416_094}, {441_607, 454_594},
                        {469_083, 480_783}, {504_942, 528_272}, {546_735, 559_118}, {576_739, 588_107},
                        {599_031, 608_678}, {623_648, 632_560}, {648_871, 677_733}};
                c.down.baseMs = c.up.baseMs = 5;
                c.up.shareDepthMs = 391;
                c.up.shareEveryMs = 3_554;
                c.up.shareOnMs = 2_193.4D;
                c.up.shareSaw = 0.416D;
                c.fps = 144;
                c.steadyFrames = true;
                c.fightFps = 12;
            });
            assertEquals(0, checks.failures(CheckType.BACKTRACK_I) + checks.failures(CheckType.FAKELAG_E),
                    "seed " + seed + ": " + checks.evidence());
        }
    }
}
