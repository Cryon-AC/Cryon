package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.live.script.Duelist;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Duelling pairs {@link #SPACING} blocks apart, six to a row, so most of a crowd sees most of it. */
final class Crowd implements AutoCloseable {

    private static final int SPACING = 12;

    final List<Bot> bots = new ArrayList<>();
    private final TestServer server;
    private final String prefix;
    private final int size;
    private int joined;

    Crowd(TestServer server, String prefix, int size) {
        this.server = server;
        this.prefix = prefix;
        this.size = size;
    }

    /** Everyone joins, is put in place and fights. */
    Crowd fight() throws Exception {
        for (int i = 0; i < size; i++) {
            bots.add(join(i));
            Thread.sleep(60);
        }
        awaitSpawn();
        for (int i = 0; i < size; i++) {
            place(i);
        }
        Thread.sleep(3000);
        for (Bot b : bots) {
            b.go = true;
        }
        return this;
    }

    /** The oldest {@code n} leave and come back under the same names. */
    void rejoin(int n) throws Exception {
        for (int k = 0; k < n; k++) {
            int i = joined++ % size;
            bots.get(i).disconnect();
            bots.set(i, join(i));
            Thread.sleep(20);
        }
        awaitSpawn();
        for (int k = 1; k <= n; k++) {
            int i = (joined - k) % size;
            place(i);
            bots.get(i).go = true;
        }
    }

    private Bot join(int i) throws Exception {
        Duelist script = new Duelist(prefix + (i ^ 1));
        script.blockChance = 0.3D;
        script.jumpResetChance = 0.2D;
        // A player's hand: the plain Aim turns by a fixed share of the angle left, as a smoothing aim does (AimH).
        script.skill = HumanHand.CORPUS[i % HumanHand.CORPUS.length];
        Bot b = new Bot(prefix + i, 0xBEEF + i, script);
        for (int k = 0; k < size; k++) {
            b.knowPlayer(prefix + k);
        }
        b.connect("127.0.0.1", server.port);
        return b;
    }

    private void awaitSpawn() throws InterruptedException {
        long until = System.nanoTime() + 60_000_000_000L;
        while (System.nanoTime() < until && !bots.stream().allMatch(b -> b.spawned || !b.connected())) {
            Thread.sleep(100);
        }
    }

    private void place(int i) throws Exception {
        int pair = i / 2;
        server.command(String.format(Locale.ROOT, "tp %s %.1f 4 %.1f", prefix + i,
                pair % 6 * SPACING + 0.5D + i % 2 * 3, pair / 6 * SPACING + 0.5D));
        server.command("effect " + prefix + i + " 11 100000 255 true");
    }

    /** Who the server or the connection threw out, with the reason. */
    List<String> gone() {
        List<String> out = new ArrayList<>();
        for (Bot b : bots) {
            if (!b.connected()) {
                out.add(b.name + ": " + b.disconnectReason);
            }
        }
        return out;
    }

    int hits() {
        return bots.stream().mapToInt(b -> b.attacksSent).sum();
    }

    @Override
    public void close() {
        for (Bot b : bots) {
            b.go = false;
        }
        bots.parallelStream().forEach(Bot::disconnect);
        bots.clear();
    }
}
