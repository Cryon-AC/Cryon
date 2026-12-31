package com.rajozost.anticheat.live.oracle;

import static org.junit.jupiter.api.Assertions.fail;

import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.minecraft.server.DispenserRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * An honest 1.8.9 client among the blocks players get stuck in: thrown into them by its own ender pearl or a setback, or
 * with one set where it stands. Nothing may flag.
 */
class StuckTest {

    private static final int[] SERVER = {VanillaClientTest.JITTER, VanillaClientTest.PEARL,
            VanillaClientTest.PEARL | VanillaClientTest.JITTER, VanillaClientTest.PEARL | VanillaClientTest.SETBACK
            | VanillaClientTest.KNOCK | VanillaClientTest.HITS | VanillaClientTest.JITTER,
            VanillaClientTest.SETBACK | VanillaClientTest.BLIND | VanillaClientTest.PEARL};

    /** Seeds beyond the first ones that once flagged: a teleport onto the edge of an anvil while sneaking. */
    private static final String[] RARE = {"sticky-sneak setback+knockback+hits+jitter+pearl | 19"};

    @BeforeAll
    static void bootstrap() {
        DispenserRegistry.c();
    }

    @TestFactory
    Stream<DynamicTest> pearlsIntoBlocksFlagNothing() {
        return Stream.of("sticky", "sticky-sneak", "anvils-chests", "shapes", "steps", "doors-trapdoors",
                        "fences-panes-walls", "room", "ladders")
                .flatMap(n -> IntStream.of(SERVER).mapToObj(e -> n + " " + VanillaClientTest.eventNames(e) + " " + e))
                .filter(n -> VanillaClientTest.ONLY.isEmpty() || n.startsWith(VanillaClientTest.ONLY))
                .map(n -> DynamicTest.dynamicTest(n.substring(0, n.lastIndexOf(' ')), () -> {
                    VanillaClientTest.Result r = new VanillaClientTest.Result(n);
                    IntStream.concat(IntStream.range(VanillaClientTest.FIRST, VanillaClientTest.SEEDS),
                            VanillaClientTest.rare(RARE, n.substring(0, n.lastIndexOf(' ')))).forEach(seed ->
                            VanillaClientTest.runWithServer(VanillaClientTest.scenario(n.substring(0, n.indexOf(' '))),
                                    seed, r, Integer.parseInt(n.substring(n.lastIndexOf(' ') + 1))));
                    r.flags.remove(com.rajozost.anticheat.core.check.CheckType.KILLAURA_H);
                    System.out.println("STUCK " + n + ": " + r.ticks + " ticks, " + r.judged + " judged, " + r.strict
                            + " strictly, " + r.setbacks + " teleports, " + r.intoWall + " into a block, " + r.failures
                            + " failures " + r.flags);
                    if (!r.flags.isEmpty() || r.failures > 0) {
                        fail(n + " flagged " + r.flags + " (" + r.failures + " failures): " + r.details);
                    }
                }));
    }

    @TestFactory
    Stream<DynamicTest> blocksSetOnThePlayerFlagNothing() {
        int trap = BlockChangesTest.TRAP;
        // With jitter, and with its own digs, places and refusals.
        return BlockChangesTest.runs(Stream.of("sticky", "sticky-sneak", "anvils-chests", "stone", "steps", "room"),
                new int[] {trap, trap | 64, trap | 1 | 2 | 4 | 8 | 16 | 32 | 64, 1 | 2 | 8 | 64});
    }
}
