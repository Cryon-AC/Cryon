package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;

/**
 * A {@link RealClient} that plays a scene over a line with some delay, its packets judged by PredictionA: nothing it does
 * may be flagged, and what a cheat makes of it has to be.
 */
final class JudgeRun {

    private static final long TICK = 50_000_000L;
    private static final int SELF = 1;
    private static final int EXAMPLES = 3;
    /** Of a tick on the line: the client answers what came before it ticks. */
    private static final long ANSWER = 5_000_000L;

    /** What a cheat does before each of its ticks. */
    interface Cheat {
        void tick(RealClient client, int tick) throws ReflectiveOperationException;
    }

    /** Something on its way, and when it arrives. */
    private record Sent(long at, Object what) {
    }

    private record Push(double x, double y, double z) {
    }

    private final RealClient client;
    private final Scene scene;
    private final Cheat cheat;
    /** The client does not take knockback; it says it is on the ground all the time. */
    boolean takesNoPush;
    boolean alwaysGround;

    int ticks;
    long judged;
    final Map<String, Integer> flags = new TreeMap<>();
    final List<String> examples = new ArrayList<>();

    private final Deque<Sent> down = new ArrayDeque<>();
    private final Deque<Sent> up = new ArrayDeque<>();
    private PlayerContext player;
    private Wire wire;
    private String now = "";

    JudgeRun(RealClient client, Scene scene, Cheat cheat) {
        this.client = client;
        this.scene = scene;
        this.cheat = cheat;
    }

    void run(int seed, int length) throws ReflectiveOperationException {
        Random r = new Random(scene.name.hashCode() * 31L + seed);
        client.enter(scene, r);
        Scene.Keys keys = scene.new Keys(r);
        Random server = new Random(r.nextLong());
        int delay = seed % 5;
        CheckConfig config = CheckConfig.defaults();
        PredictionChecks checks = new PredictionChecks(() -> config, this::flagged);
        player = new PlayerContext(new UUID(client.protocol(), seed), "client");
        player.addListeners(checks);
        wire = new Wire(player, client.protocol());
        wire.alwaysGround = alwaysGround;
        down.clear();
        up.clear();
        join();
        JudgedWorld world = new JudgedWorld(client.blocks, scene.boots);
        client.packets = packet -> up.add(new Sent(at, packet));
        boolean using = false;
        for (int t = 0; t < length; t++) {
            long begin = (t + 1) * TICK;
            serve(server, t, begin, begin + delay * TICK / 2);
            at = begin + ANSWER + delay * TICK / 2;
            receive(begin + ANSWER);
            Scene.Input in = keys.next(client.number("getX"), client.number("getZ"));
            now = "seed " + seed + " tick " + t + ": " + in;
            if (using != in.using) {
                using = in.using;
                client.use(using);
                up.add(new Sent(at, using ? "use" : "release"));
            }
            client.press(in);
            cheat.tick(client, t);
            client.tick();
            up.add(new Sent(at, "end"));
            deliver(begin + TICK - 1L);
            checks.drain(world, begin + TICK - 1L);
            ticks++;
        }
        judged += checks.judged();
    }

    /** When what the client writes now arrives. */
    private long at;

    /** Who it is, and what it wears. */
    private void join() throws ReflectiveOperationException {
        int protocol = client.protocol();
        player.serverVersion(0L, protocol);
        player.clientVersion(0L, protocol);
        player.serverJoinGame(0L, SELF);
        player.serverGameMode(0L, 0);
        player.serverHealth(0L, 20.0F, 20);
        attribute("STEP_HEIGHT", ConnectionEvents.ATTRIBUTE_STEP_HEIGHT);
        attribute("GRAVITY", ConnectionEvents.ATTRIBUTE_GRAVITY);
        attribute("JUMP_STRENGTH", ConnectionEvents.ATTRIBUTE_JUMP_STRENGTH);
        if (client.knows("SNEAKING_SPEED")) {
            attribute("SNEAKING_SPEED", ConnectionEvents.ATTRIBUTE_SNEAKING_SPEED);
            attribute("MOVEMENT_EFFICIENCY", ConnectionEvents.ATTRIBUTE_MOVEMENT_EFFICIENCY);
            attribute("WATER_MOVEMENT_EFFICIENCY", ConnectionEvents.ATTRIBUTE_WATER_EFFICIENCY);
        }
        player.serverMovementSpeed(0L, client.attribute("MOVEMENT_SPEED"), new long[0], new long[0], new double[0],
                new int[0]);
        for (Map.Entry<String, Integer> effect : scene.effects.entrySet()) {
            int id = switch (effect.getKey()) {
                case "SPEED" -> 1;
                case "SLOWNESS" -> 2;
                case "JUMP_BOOST" -> 8;
                case "LEVITATION" -> 25;
                case "SLOW_FALLING" -> 28;
                case "DOLPHINS_GRACE" -> 30;
                case "WEAVING" -> 37;
                default -> throw new IllegalStateException(effect.getKey());
            };
            player.serverEntityEffect(0L, SELF, id, effect.getValue());
        }
        for (int i = 0; i < 3; i++) {
            player.serverTransaction(1L + i, 0, (short) -(1 + i), false);
        }
        for (int i = 0; i < 3; i++) {
            player.clientTransaction(5L + i, 0, (short) -(1 + i), true);
        }
    }

    private void attribute(String name, int number) throws ReflectiveOperationException {
        player.serverEntityAttribute(0L, SELF, number, client.attribute(name));
    }

    /** The server's tick: its ping, and now and then a push between two of them. */
    private void serve(Random r, int t, long begin, long arrives) {
        ping(begin, arrives, 2 * t);
        if (scene.thrown > 0.0D && r.nextInt(25) == 0) {
            Push push = new Push((r.nextDouble() - 0.5D) * scene.thrown, (r.nextDouble() - 0.4D) * 2.0D * scene.thrown,
                    (r.nextDouble() - 0.5D) * scene.thrown);
            player.serverOwnMotion(begin, false, push.x, push.y, push.z);
            down.add(new Sent(arrives, push));
            ping(begin, arrives, 2 * t + 1);
        }
    }

    private void ping(long begin, long arrives, int number) {
        short id = (short) -(4 + number % 30000);
        player.serverTransaction(begin, 0, id, false);
        down.add(new Sent(arrives, id));
    }

    /** What reached the client by {@code time}. */
    private void receive(long time) throws ReflectiveOperationException {
        while (!down.isEmpty() && down.peek().at <= time) {
            Object what = down.poll().what;
            if (what instanceof Push push) {
                if (!takesNoPush) {
                    client.push(push.x, push.y, push.z);
                }
            } else {
                up.add(new Sent(at, what));
            }
        }
    }

    /** What reached the server by {@code time}. */
    private void deliver(long time) throws ReflectiveOperationException {
        while (!up.isEmpty() && up.peek().at <= time) {
            Sent sent = up.poll();
            Object what = sent.what;
            if (what instanceof Short id) {
                player.clientTransaction(sent.at, 0, id, true);
            } else if (what.equals("use")) {
                player.traceItemUse(sent.at, ConnectionEvents.USE_BOW);
                player.clientBlockPlace(sent.at, ConnectionEvents.PLACE_FACE_USE_ITEM);
            } else if (what.equals("release")) {
                player.clientDigging(sent.at, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            } else if (what.equals("end")) {
                wire.tickEnd(sent.at);
            } else {
                wire.write(sent.at, what);
            }
        }
    }

    private void flagged(Violation v) {
        flags.merge(v.check.name(), 1, Integer::sum);
        if (examples.size() < EXAMPLES) {
            examples.add(String.format(Locale.ROOT, "%s %s, by %s at %s blocks %s", v.check, v.detail, now, where(), around()));
        }
    }

    private String where() {
        return player.self().x() + " " + player.self().y() + " " + player.self().z();
    }

    private String around() {
        return client.blocks.around(player.self().x(), player.self().y(), player.self().z());
    }
}
