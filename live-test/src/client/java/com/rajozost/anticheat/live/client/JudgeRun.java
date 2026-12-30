package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * A {@link RealClient} that plays a scene over a line with some delay, its packets judged by PredictionA: nothing it does
 * may be flagged, and what a cheat makes of it has to be.
 */
final class JudgeRun {

    private static final long TICK = 50_000_000L;
    private static final int SELF = 1;
    private static final int EXAMPLES = 3;
    /** Attack speeds: a hand, a sword, an axe, a mace. */
    private static final double[] WEAPONS = {4.0D, 1.6D, 1.0D, 0.6D};
    /** Of a tick on the line: the client answers what came before it ticks. */
    private static final long ANSWER = 5_000_000L;

    /** What a cheat does before each of its ticks. */
    interface Cheat {
        void tick(RealClient client, int tick) throws ReflectiveOperationException;
    }

    /** Something on its way, and when it arrives. */
    private record Sent(long at, Object what) {
    }

    private record Push(boolean adds, double x, double y, double z) {
    }

    private record Teleport(int id, double[] to, double[] motion, float yaw, float pitch, int relative) {
    }

    private record Turn(float yaw, float pitch) {
    }

    /** An attribute's value for the client's player, by its name in {@code Attributes}. */
    record Attribute(String name, double value) {
    }

    /** An effect, taken with -1. */
    record Effect(String name, int amplifier) {
    }

    private record Hit(int id) {
    }

    /** The bits of a teleport's flags: the position, the look, and from 1.21.2 on the motion, kept and turned. */
    private static final int POSITION = 0x07;
    private static final int LOOK = 0x18;
    private static final int MOTION = 0x1E0;

    private final RealClient client;
    private final Scene scene;
    private final Cheat cheat;
    /** The client does not take knockback; it says it is on the ground, or sneaks, all the time. */
    boolean takesNoPush;
    boolean alwaysGround;
    boolean alwaysSneaks;
    private static final boolean ALL_LATE = Boolean.getBoolean("oracle.lateSneaks");
    /** Its hits neither slow it nor stop its sprint. */
    boolean keepsSprint;
    /** {@link Company#farther}. */
    double farther;
    /** Of a block's damage, what the client waits for before it says that the block is broken. */
    float digsUntil = 1.0F;
    boolean digsAsOnLand;
    /** It throws itself with a trident that nothing wets, that it just drew, or farther than it does. */
    boolean throwsDry;
    boolean throwsEarly;
    boolean throwsFar;

    /**
     * Those the client told of: one before 1.21.2 sends nothing for a tick in which it stands still. Without
     * {@link Company}: a tick that somebody may have touched is not judged, so there only a failure counts.
     */
    long ticks;
    /** Ticks whose move proves that the client left none out before them ({@code MoveProof}), and those of them it did. */
    long proofs;
    int falseProofs;
    long judged;
    /** Clicks and digs, and those {@link Clicks} judged. */
    long clicks;
    long clicksJudged;
    /** Blocks broken, and those FastBreakA timed. */
    long broken;
    long brokenJudged;
    final Map<String, Integer> flags = new TreeMap<>();
    final List<String> examples = new ArrayList<>();

    private final Deque<Sent> down = new ArrayDeque<>();
    private final Deque<Sent> up = new ArrayDeque<>();
    private PlayerContext player;
    private Wire wire;
    private Digs digs;
    private Echoes echoes;
    private Flights flights;
    /** Pings the server sent beside the one of each tick. */
    private int extra;
    private int ticksOf;
    private String now = "";
    private int teleports;
    /** Teleports and turns the client handled. */
    private long answered;

    JudgeRun(RealClient client, Scene scene, Cheat cheat) {
        this.client = client;
        this.scene = scene;
        this.cheat = cheat;
    }

    /**
     * Whether the run of {@code seed} is one of {@link Wire#late}: every third of a client before 1.21.2, or all with
     * {@code -Doracle.lateSneaks=true}.
     */
    static boolean tellsLate(RealClient client, int seed) {
        return client.protocol < Protocols.V1_21_2 && (ALL_LATE || seed % 3 == 2);
    }

    void run(int seed, int length) throws ReflectiveOperationException {
        Random r = new Random(scene.name.hashCode() * 31L + seed);
        client.enter(scene, r);
        Scene.Keys keys = scene.new Keys(r);
        Random server = new Random(r.nextLong());
        int delay = seed % 5;
        CheckConfig config = CheckConfig.defaults();
        PredictionChecks checks = new PredictionChecks(() -> config, this::flagged);
        player = new PlayerContext(new UUID(client.protocol, seed), "client");
        player.addListeners(checks);
        long[] told = new long[1];
        player.addTickListener((p, nanos) -> {
            told[0]++;
            proofs += p.spans().movedEveryTick() ? 1 : 0;
            falseProofs += p.spans().movedEveryTick() && wire.ended > 1 ? 1 : 0;
            wire.ended = 0;
        });
        Clicks clicker = new Clicks(player, client.blocks, config, this::flagged, new Random(seed));
        digs = new Digs(client, player, checks, config, this::flagged, new Random(~seed));
        digs.needed = digsUntil;
        digs.asOnLand = digsAsOnLand;
        if (scene.riptide > 0) {
            digs.busy();
        }
        wire = new Wire(player, client.protocol);
        wire.alwaysGround = alwaysGround;
        wire.alwaysSneaks = alwaysSneaks;
        boolean late = tellsLate(client, seed);
        wire.late = late ? new Random(~seed) : null;
        player.self().setSneakLate(late);
        extra = 0;
        ticksOf = length;
        down.clear();
        up.clear();
        answered = 0L;
        join();
        echoes = new Echoes(client, player, SELF);
        flights = new Flights(client, player, scene, seed % 3 == 0);
        JudgedWorld world = new JudgedWorld(client.blocks, scene, flights.rain);
        client.packets = packet -> up.add(new Sent(at, packet));
        Company company = seed % 4 >= 2 ? new Company(client, new Random(seed)) : null;
        if (company != null) {
            company.farther = farther;
        }
        boolean using = false;
        for (int t = 0; t < length; t++) {
            long begin = (t + 1) * TICK;
            long arrives = begin + delay * TICK / 2;
            serve(server, t, begin, arrives);
            Consumer<Object> tells = what -> down.add(new Sent(arrives, what));
            digs.serve(begin, SELF, tells);
            flights.serve(server, begin, echoes.glides(), what -> {
                tells.accept(what);
                ping(begin, arrives, 2 * ticksOf + extra++);
            });
            boolean again = echoes.glides(wire.startedGlide, server.nextInt(6) == 0 || !scene.glider);
            wire.startedGlide = false;
            echoes.serve(begin, again, tells);
            if (seed % 2 == 1) {
                move(server, begin, arrives);
            }
            if (company != null) {
                arm(server, begin, arrives);
                for (Company.Place place : company.serve(player, begin, server)) {
                    down.add(new Sent(arrives, place));
                }
            }
            at = arrives + ANSWER;
            receive(begin + ANSWER, company);
            Scene.Input in = keys.next(client.number("getX"), client.number("getZ"));
            digs.steady(in);
            now = "seed " + seed + " tick " + t + ": " + in;
            digs.keys(in.using && !using, this::sends);
            // Minecraft picks the block of a tick before its keys: what lets go of an item (and flies off) clicks none.
            boolean drawn = client.is("isUsingItem");
            if (using != in.using) {
                using = in.using;
                client.use(using);
                up.add(new Sent(at, using ? "use" : "release"));
            }
            client.press(in);
            flights.hands(server, this, this::sends);
            cheat.tick(client, t);
            drawn |= client.is("isUsingItem");
            digs.tick(company != null && fight(company, server) || drawn, this::sends);
            Clicks.Click click = drawn || digs.digging() ? null : clicker.click(client);
            if (click != null) {
                up.add(new Sent(at, click));
            }
            if (company != null) {
                company.tick(true);
            }
            client.tick();
            if (company != null) {
                company.push();
                company.tick(false);
            }
            up.add(new Sent(at, echoes.keep()));
            up.add(new Sent(at, "end"));
            deliver(begin + TICK - 1L, clicker);
            checks.drain(world, begin + TICK - 1L);
            clicker.drain();
        }
        if (company == null) {
            ticks += told[0];
            judged += checks.judged();
        }
        clicks += clicker.made;
        clicksJudged += clicker.judged();
        broken += digs.made;
        brokenJudged += digs.judged();
        deliver(Long.MAX_VALUE, clicker);
        if (player.packetAnswers() != answered || player.unansweredTeleports() != 0L) {
            throw new IllegalStateException("seed " + seed + ": " + player.packetAnswers() + " of " + answered
                    + " teleports and turns answered, " + player.unansweredTeleports() + " not");
        }
    }

    /** When what the client writes now arrives. */
    private long at;

    /** Who it is, and what it wears. */
    private void join() throws ReflectiveOperationException {
        int protocol = client.protocol;
        player.serverVersion(0L, Math.max(protocol, Protocols.V1_20_5)); // the oldest of the modern servers
        player.clientVersion(0L, protocol);
        player.clientTickEnd(0L);
        player.serverJoinGame(0L, SELF);
        player.serverGameMode(0L, 0);
        player.serverHealth(0L, 20.0F, 20);
        attribute("STEP_HEIGHT", ConnectionEvents.ATTRIBUTE_STEP_HEIGHT);
        attribute("GRAVITY", ConnectionEvents.ATTRIBUTE_GRAVITY);
        attribute("JUMP_STRENGTH", ConnectionEvents.ATTRIBUTE_JUMP_STRENGTH);
        attribute("SNEAKING_SPEED", ConnectionEvents.ATTRIBUTE_SNEAKING_SPEED);
        attribute("MOVEMENT_EFFICIENCY", ConnectionEvents.ATTRIBUTE_MOVEMENT_EFFICIENCY);
        attribute("WATER_MOVEMENT_EFFICIENCY", ConnectionEvents.ATTRIBUTE_WATER_EFFICIENCY);
        attribute("SUBMERGED_MINING_SPEED", ConnectionEvents.ATTRIBUTE_SUBMERGED_MINING_SPEED);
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

    /** One that the client's release has. */
    private void attribute(String name, int number) throws ReflectiveOperationException {
        if (client.knows(name)) {
            player.serverEntityAttribute(0L, SELF, number, client.attribute(name));
        }
    }

    /** The server's tick: its ping, and now and then a push between two of them. */
    private void serve(Random r, int t, long begin, long arrives) {
        ping(begin, arrives, 2 * t);
        if (scene.thrown > 0.0D && r.nextInt(25) == 0) {
            push(new Push(false, (r.nextDouble() - 0.5D) * scene.thrown,
                    (r.nextDouble() - 0.4D) * 2.0D * scene.thrown, (r.nextDouble() - 0.5D) * scene.thrown), begin, arrives);
            ping(begin, arrives, 2 * t + 1);
        }
        if (scene.blown > 0.0D && r.nextInt(12) == 0) {
            for (int n = r.nextInt(3) == 0 ? 2 : 1; n > 0; n--) {
                push(new Push(true, (r.nextDouble() - 0.5D) * scene.blown, r.nextDouble() * scene.blown,
                        (r.nextDouble() - 0.5D) * scene.blown), begin, arrives);
                ping(begin, arrives, 2 * ticksOf + extra++);
            }
        }
    }

    private void push(Push push, long begin, long arrives) {
        player.serverOwnMotion(begin, push.adds, push.x, push.y, push.z);
        down.add(new Sent(arrives, push));
    }

    /** A server that now and then teleports the client, and turns it. */
    private void move(Random r, long begin, long arrives) {
        if (r.nextInt(30) == 0) {
            boolean stays = r.nextInt(3) == 0;
            boolean keepsLook = r.nextBoolean();
            int relative = (stays ? POSITION : 0) | (keepsLook ? LOOK : 0);
            double[] to = stays ? new double[] {0.0D, r.nextInt(3) * 0.5D, 0.0D}
                    : new double[] {scene.startX, scene.startY + r.nextInt(2), scene.startZ};
            double[] motion = new double[3];
            if (client.protocol >= Protocols.V1_21_2 && r.nextBoolean()) {
                relative |= MOTION;
            } else if (client.protocol >= Protocols.V1_21_2 && r.nextBoolean()) {
                motion = new double[] {r.nextDouble() - 0.5D, r.nextDouble() - 0.5D, r.nextDouble() - 0.5D};
            }
            Teleport teleport = new Teleport(++teleports, to, motion, keepsLook ? 0.0F : r.nextFloat() * 360.0F,
                    keepsLook ? 0.0F : r.nextFloat() * 90.0F, relative);
            player.serverTeleport(begin, teleport.id, to[0], to[1], to[2], motion[0], motion[1], motion[2],
                    teleport.yaw, teleport.pitch, relative);
            down.add(new Sent(arrives, teleport));
        } else if (client.protocol >= Protocols.V1_21_2 && r.nextInt(40) == 0) {
            Turn turn = new Turn(r.nextFloat() * 360.0F, r.nextFloat() * 90.0F);
            player.serverRotation(begin, turn.yaw, turn.pitch, 0);
            down.add(new Sent(arrives, turn));
        }
    }

    /** Now and then another weapon: how fast its attacks charge. */
    private void arm(Random r, long begin, long arrives) {
        if (r.nextInt(60) == 0) {
            double speed = WEAPONS[r.nextInt(WEAPONS.length)];
            player.serverEntityAttribute(begin, SELF, ConnectionEvents.ATTRIBUTE_ATTACK_SPEED, speed);
            down.add(new Sent(arrives, new Attribute("ATTACK_SPEED", speed)));
        }
    }

    private void sends(Object what) {
        up.add(new Sent(at, what));
    }

    /** Returns whether it hit somebody. */
    private boolean fight(Company company, Random r) throws ReflectiveOperationException {
        if (r.nextInt(6) != 0 || client.is("isUsingItem")) {
            return false; // Minecraft.handleKeybinds drops the attack clicks of a client that uses an item
        }
        double[] motion = client.vector("getDeltaMovement");
        boolean sprints = client.is("isSprinting");
        int id = company.hit();
        if (id >= 0) {
            digs.sync(this::sends);
            sends(new Hit(id));
            if (keepsSprint && sprints) {
                client.push(motion[0], motion[1], motion[2]);
                client.call("setSprinting", true);
            }
        }
        return id >= 0;
    }

    private void ping(long begin, long arrives, int number) {
        short id = (short) -(4 + number % 30000);
        player.serverTransaction(begin, 0, id, false);
        down.add(new Sent(arrives, id));
    }

    /** What reached the client by {@code time}. */
    private void receive(long time, Company company) throws ReflectiveOperationException {
        while (!down.isEmpty() && down.peek().at <= time) {
            Object what = down.poll().what;
            if (what instanceof Push push) {
                if (!takesNoPush) {
                    double[] motion = push.adds ? client.vector("getDeltaMovement") : new double[3];
                    client.push(motion[0] + push.x, motion[1] + push.y, motion[2] + push.z);
                }
            } else if (what instanceof Teleport to) {
                client.teleport(to.id, to.to, to.motion, to.yaw, to.pitch, to.relative);
                answered++;
            } else if (what instanceof Turn to) {
                client.rotate(to.yaw, to.pitch);
                answered++;
            } else if (what instanceof Attribute given) {
                client.attribute(given.name, given.value);
            } else if (what instanceof Effect given) {
                client.effect(given.name, given.amplifier);
            } else if (what instanceof Company.Place place) {
                company.told(place);
            } else if (!echoes.handled(what) && !flights.handled(what)) {
                up.add(new Sent(at, what));
            }
        }
    }

    /** What reached the server by {@code time}. */
    private void deliver(long time, Clicks clicker) throws ReflectiveOperationException {
        while (!up.isEmpty() && up.peek().at <= time) {
            Sent sent = up.poll();
            Object what = sent.what;
            if (what instanceof Short id) {
                player.clientTransaction(sent.at, 0, id, true);
            } else if (what instanceof Hit hit) {
                player.clientAttack(sent.at, hit.id);
                player.clientSwing(sent.at);
                echoes.hit();
            } else if (what instanceof Clicks.Click click) {
                clicker.arrives(sent.at, click, digs);
            } else if (what instanceof Digs.Held held) {
                digs.holds(sent.at, held);
            } else if (what.equals("swing")) {
                player.clientSwing(sent.at);
            } else if (what instanceof Echoes.Kept state) {
                echoes.arrives(state);
            } else if (what.equals("use")) {
                player.traceItemUse(sent.at, ConnectionEvents.USE_BOW);
                player.clientBlockPlace(sent.at, ConnectionEvents.PLACE_FACE_USE_ITEM);
            } else if (what instanceof Flights.Release release) {
                flights.released(sent.at);
                if (release.thrown()) {
                    echoes.thrown();
                }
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
