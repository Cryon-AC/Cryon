package com.rajozost.anticheat.live;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * What a crash client does to everybody else on a real server: one attack at a time beside eight bystanders, who measure
 * how long the server takes to answer. With Cryon on 1.8.8 none may keep them waiting, and those that would are cut off
 * (CrasherH). {@code -Dlive.scenario=crash}; {@code -Dlive.crash.plain=true}: without Cryon, only measured; {@code
 * -Dlive.crash.modern=true}: on a modern server (default 1.21.11, {@code -Dlive.server} picks another), where the
 * server's own limits do the work and the engine only keeps non-finite numbers out of its models.
 */
class LiveCrashTest {

    /** On {@link ModernServer} instead of 1.8.8. */
    private static final boolean MODERN = Boolean.getBoolean("live.crash.modern");
    private static final String NAMES = "Attacker";
    private static final int SECONDS = 5;
    private static final int BYSTANDERS = 8;
    /** Without an attack an answer takes up to two server ticks. */
    private static final long MOST_MILLIS = 400L;

    private final List<String> problems = new ArrayList<>();

    @Test
    void crash() throws Exception {
        if (!"crash".equals(System.getProperty("live.scenario"))) {
            return;
        }
        Path dir = Paths.get(System.getProperty("live.dir"));
        Path cache = Paths.get(System.getProperty("live.cache", dir.resolve("cache").toString()));
        Path java = Paths.get(System.getProperty(MODERN ? "live.modernJava" : "live.java",
                Paths.get(System.getProperty("java.home"), "bin", "java").toString()));
        boolean plain = Boolean.getBoolean("live.crash.plain");
        Path plugin = plain ? null : Paths.get(System.getProperty("live.plugin"));
        Path folder = dir.resolve((MODERN ? "server-crash-modern" : "server-crash") + (plain ? "-plain" : ""));
        TestServer modern = MODERN ? ModernServer.chosen().plain(folder, cache, java, plugin) : null;
        if (modern != null && !plain) {
            modern.jvmArg("-Dcryon.modernServer=true");
        }
        try (TestServer server = MODERN ? modern : new TestServer(folder, cache, java, plugin)) {
            server.start(plain ? null : "");
            List<CrashClient> bystanders = new ArrayList<>();
            for (int i = 0; i < BYSTANDERS; i++) {
                bystanders.add(new CrashClient(server.port, "Bystander" + i, MODERN));
            }
            Thread.sleep(3_000);
            wait(bystanders, null, null, 3);
            System.out.println("CRASH none slowest=" + slowest(bystanders));
            for (CrashAttack attack : CrashAttack.values()) {
                if (attack.modern() == MODERN) {
                    run(server, attack, bystanders);
                }
            }
            assertTrue(plain || problems.isEmpty(), () -> String.join("\n", problems));
            if (!plain && !MODERN) {
                Violations log = Violations.read(server.dataFolder().resolve("violations.log"));
                List<String> closed = log.of(NAMES + CrashAttack.ITEM_LISTS.ordinal()).stream()
                        .filter(e -> e.check.equals("CrasherH") && e.confirmed).map(e -> e.line)
                        .collect(Collectors.toList());
                assertTrue(closed.size() == 1, "one line for a closed connection: " + closed);
            }
            List<String> errors = LiveServerTest.pluginErrors(server.output(0));
            assertTrue(errors.isEmpty(), () -> String.join("\n", errors));
        }
    }

    private void run(TestServer server, CrashAttack attack, List<CrashClient> bystanders) throws Exception {
        try (CrashClient attacker = new CrashClient(server.port, NAMES + attack.ordinal(), MODERN)) {
            Thread.sleep(1_500);
            int line = server.lines();
            byte[] frame = attacker.connection.frame(attack.id, attack.payload());
            long[] cpu = {ServerCpu.threads(server.pid()).get("Server thread"),
                    ServerCpu.threads(server.pid()).get("Netty (netværk)")};
            slowest(bystanders);
            int sent = wait(bystanders, attacker, frame, SECONDS, attack);
            long slowest = slowest(bystanders);
            System.out.println("CRASH " + attack + " slowest=" + slowest + "ms sent=" + sent + " frame=" + frame.length
                    + " main=" + (ServerCpu.threads(server.pid()).get("Server thread") - cpu[0]) * 10 + "ms netty="
                    + (ServerCpu.threads(server.pid()).get("Netty (netværk)") - cpu[1]) * 10 + "ms lines="
                    + (server.lines() - line) + " closed=" + attacker.closed);
            // A raw flood on a modern server is the server's own rate limiter to stop; the brief cost until it kicks is
            // the engine's ordinary per-packet work, not a Crasher rule. The others must stay under the bound on every
            // other attack, and the flood must be cut off.
            boolean modernFlood = MODERN && attack == CrashAttack.MODERN_FLOOD;
            if (slowest > MOST_MILLIS && !modernFlood) {
                problems.add(attack + ": the others waited " + slowest + " ms");
            }
            if (attacker.closed == null && (modernFlood || (!MODERN && attack.overloads()))) {
                problems.add(attack + " was not cut off");
            }
        }
        Thread.sleep(2_000);
        long open = bystanders.stream().filter(b -> b.closed == null).count();
        if (open < BYSTANDERS) {
            problems.add(attack + ": " + open + " of " + BYSTANDERS + " others still connected");
        }
    }

    private static int wait(List<CrashClient> bystanders, CrashClient attacker, byte[] frame, int seconds)
            throws InterruptedException {
        return wait(bystanders, attacker, frame, seconds, null);
    }

    /** Asks for {@code seconds}, while a thread of its own sends the attack. How many packets it sent. */
    private static int wait(List<CrashClient> bystanders, CrashClient attacker, byte[] frame, int seconds,
                            CrashAttack attack) throws InterruptedException {
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        int[] sent = new int[1];
        Thread sender = new Thread(() -> {
            try {
                attacker.connection.sendFrame(frame, attack.atOnce);
                sent[0] = attack.atOnce;
                while (System.nanoTime() < end && attacker.closed == null) {
                    int n = Math.max(1, attack.perSecond / 20);
                    attacker.connection.sendFrame(frame, n);
                    sent[0] += n;
                    Thread.sleep(50);
                }
            } catch (Exception e) {
                attacker.onClosed(e.toString());
            }
        });
        sender.setDaemon(true);
        if (attack != null) {
            sender.start();
        }
        // Paper kicks for more than two tab completions a second: they take turns.
        for (int i = 0; System.nanoTime() < end; i++) {
            bystanders.get(i % BYSTANDERS).ask();
            Thread.sleep(600 / BYSTANDERS);
        }
        return sent[0];
    }

    private static long slowest(List<CrashClient> bystanders) {
        return bystanders.stream().mapToLong(CrashClient::slowestMillis).max().orElse(0L);
    }
}
