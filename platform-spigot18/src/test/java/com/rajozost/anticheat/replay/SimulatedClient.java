package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.Protocols;

/** The packet fuzzer's 1.20+ client on a modern server, for tests outside its package. */
public final class SimulatedClient {

    /** Its own entity id. */
    public static final int SELF = PacketFuzzer.SELF;

    private SimulatedClient() {
    }

    /** Pairs of a client's and its server's protocol, as {@code PacketFuzzTest.modernServer} cycles through. */
    public static int[][] pairs() {
        int[][] pairs = new int[PacketFuzzTest.MODERN.length][];
        for (int i = 0; i < pairs.length; i++) {
            pairs[i] = new int[]{PacketFuzzTest.MODERN[i].protocol, PacketFuzzTest.MODERN[i].server};
        }
        return pairs;
    }

    /** Writes a whole connection of {@code ticks} client ticks to {@code out}. */
    public static void play(long seed, boolean chaos, int ticks, int[] pair, ConnectionEvents out) {
        PacketFuzzer client = new PacketFuzzer(seed, chaos ? PacketFuzzer.Mode.CHAOS : PacketFuzzer.Mode.VANILLA, ticks,
                pair[0], new PacketFuzzTest.Client(pair[0], pair[1]).tickEnd, false, 0L, pair[1]);
        // On a third of them an operator uses /tick (1.20.3+) all along.
        client.tickCommands = !chaos && seed % 3 == 0 && pair[1] >= Protocols.V1_20_3;
        // On half of them the player dies, respawns and changes worlds.
        client.worldEvents = seed / 3 % 2 == 0;
        client.run(out);
    }

    /** Checks whose signal the simulation has no human for ({@code PacketFuzzTest.notModelled}). */
    public static boolean notModelled(CheckType check) {
        return PacketFuzzTest.notModelled(check);
    }

    /** The size of everything reachable from {@code root}, in units ({@code ReachableState}). */
    public static long units(Object root) {
        return ReachableState.measure(root).total;
    }

    public static String biggest(Object root) {
        return ReachableState.measure(root).top(6);
    }
}
