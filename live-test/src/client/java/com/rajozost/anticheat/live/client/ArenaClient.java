package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.sim.VanillaClient;
import com.rajozost.anticheat.core.sim.VanillaClientRun;
import com.rajozost.anticheat.core.sim.VanillaRecording;
import com.rajozost.anticheat.core.version.Protocols;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * A {@link RealClient} in the arenas of {@link VanillaClientRun}, on the blocks ViaVersion shows it on a 1.8 server:
 * makes the recordings of {@code VanillaRecordingsTest}.
 */
final class ArenaClient implements VanillaClient {

    private static final String[] KEYS = {"Up", "Down", "Left", "Right", "Jump", "Shift", "Sprint"};
    private static final int[] BITS = {FORWARD, BACK, LEFT, RIGHT, JUMP, SHIFT, SPRINT};
    private static final String[] INPUT = {"forward", "backward", "left", "right", "jump", "shift", "sprint"};

    /** Land, slime, water, lava and cobwebs; with a bow, teleports, Depth Strider, and without knockback. */
    private static final String[] ARENAS = {"", "s", "su", "sj", "st", "w", "wt", "wd", "wu", "l", "lt", "b", "bt", "swbut",
        "sljbt", "K", "wK"};

    static final String PLAYED = "arenas judged ";

    private final RealClient client;
    private final Scene plain;

    private ArenaClient(RealClient client, Scene plain) throws ReflectiveOperationException {
        this.client = client;
        this.plain = plain;
        client.enter(plain, new Random(0));
        client.blocks.clear();
    }

    /** The runs in {@code old}, made again. */
    static void record(RealClient client, Path old, Path made, PrintStream told)
            throws IOException, ReflectiveOperationException {
        Scene plain = plain();
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(Files.newInputStream(old)));
                DataOutputStream out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(made)))) {
            for (VanillaRecording r = VanillaRecording.next(in); r != null; r = VanillaRecording.next(in)) {
                new VanillaClientRun(r, r.features, r.seed, r.ticks).run(); // on to the next one
                VanillaClient real = VanillaRecording.record(new ArenaClient(client, plain), out, r.features, r.seed,
                        r.ticks);
                VanillaClientRun run = new VanillaClientRun(real, r.features, r.seed, r.ticks).run();
                told.println(r.features + ":" + r.seed + " " + run.flags + " " + run.details);
            }
        }
    }

    /** New runs in every arena, each told if something flags. */
    static void play(RealClient client, int first, int seeds, int ticks, PrintStream told)
            throws ReflectiveOperationException {
        Scene plain = plain();
        int flagged = 0;
        long judged = 0;
        for (String features : ARENAS) {
            if (features.contains("d") && client.protocol >= Protocols.V1_21) {
                continue;
            }
            for (int seed = first; seed < first + seeds; seed++) {
                VanillaClientRun run = new VanillaClientRun(new ArenaClient(client, plain), features, seed, ticks).run();
                judged += run.judged();
                if (!run.flags.isEmpty()) {
                    flagged++;
                    told.println(ClientOracle.MISSED + features + ":" + seed + " " + run.flags + " " + run.details);
                }
            }
        }
        told.println(PLAYED + judged + " flagged " + flagged);
    }

    private static Scene plain() {
        return Scenes.all().stream().filter(scene -> scene.name.equals("stone")).findAny().orElseThrow();
    }

    /** What ViaVersion makes of a 1.8 block of the arenas. */
    private static String name(int state) {
        int data = state & 15;
        return switch (state >>> 4) {
            case 1 -> "stone";
            case 8, 9 -> "water[level=" + data + "]";
            case 10, 11 -> "lava[level=" + data + "]";
            case 30 -> "cobweb";
            case 44 -> data < 8 ? "smooth_stone_slab[type=bottom]" : "smooth_stone_slab[type=top]";
            case 65 -> "ladder[facing=east]";
            case 78 -> "snow[layers=" + (data + 1) + "]";
            case 79 -> "ice";
            case 88 -> "soul_sand";
            case 106 -> "vine[east=true]";
            case 165 -> "slime_block";
            case 171 -> "white_carpet";
            default -> throw new IllegalArgumentException("block " + (state >>> 4) + ":" + data);
        };
    }

    @Override
    public void block(int x, int y, int z, int state) {
        asks(() -> client.blocks.put(x, y, z, state == 0 ? "air" : name(state)));
    }

    @Override
    public void spawn(double x, double y, double z, float yaw, float pitch) {
        asks(() -> {
            client.packets = packet -> { };
            client.spawn(x, y, z);
            client.gear.wear(plain);
            client.look(yaw, pitch);
        });
    }

    @Override
    public void depthStrider(int level) {
        if (client.protocol >= Protocols.V1_21) {
            throw new UnsupportedOperationException("an attribute, which comes with other packets than the boots");
        }
        client.answers.put("EnchantmentHelper.getDepthStrider", level);
    }

    @Override
    public void velocity(double x, double y, double z) {
        asks(() -> client.push(x, y, z));
    }

    @Override
    public void teleport(double x, double y, double z, float yaw, float pitch) {
        // The run answers it.
        client.packets = packet -> { };
        asks(() -> client.teleport(0, new double[] {x, y, z}, new double[3], yaw, pitch, 0));
    }

    @Override
    public void blockBack(int x, int y, int z, int state, double px, double py, double pz) {
        throw new UnsupportedOperationException("the refused digs");
    }

    @Override
    public void useItem(boolean use) {
        asks(() -> client.use(use));
    }

    @Override
    public void tick(int keys, float yaw, float pitch, Output out) {
        client.packets = packet -> asks(() -> write(packet, out));
        for (int i = 0; i < KEYS.length; i++) {
            client.key(KEYS[i], (keys & BITS[i]) != 0);
        }
        asks(() -> {
            client.look(yaw, pitch);
            client.tick();
        });
        if (Protocols.sendsTickEnd(client.protocol)) {
            out.tickEnd();
        }
    }

    private static void write(Object packet, Output out) throws ReflectiveOperationException {
        String name = packet.getClass().getName();
        if (name.contains("ServerboundMovePlayerPacket")) {
            boolean position = (Boolean) Reach.get(packet, "hasPos");
            boolean look = (Boolean) Reach.get(packet, "hasRot");
            out.flying(position, position ? (Double) Reach.get(packet, "x") : 0.0D,
                    position ? (Double) Reach.get(packet, "y") : 0.0D, position ? (Double) Reach.get(packet, "z") : 0.0D,
                    look, look ? (Float) Reach.get(packet, "yRot") : 0.0F,
                    look ? (Float) Reach.get(packet, "xRot") : 0.0F, (Boolean) Reach.get(packet, "onGround"));
        } else if (name.contains("ServerboundPlayerCommandPacket")) {
            out.action(switch (Reach.get(packet, "action").toString()) {
                case "START_SNEAKING", "PRESS_SHIFT_KEY" -> ConnectionEvents.ACTION_START_SNEAKING;
                case "STOP_SNEAKING", "RELEASE_SHIFT_KEY" -> ConnectionEvents.ACTION_STOP_SNEAKING;
                case "START_SPRINTING" -> ConnectionEvents.ACTION_START_SPRINTING;
                case "STOP_SPRINTING" -> ConnectionEvents.ACTION_STOP_SPRINTING;
                default -> throw new IllegalStateException(packet.toString());
            });
        } else if (name.contains("ServerboundPlayerInputPacket")) {
            Object input = Reach.get(packet, "input");
            int keys = 0;
            for (int i = 0; i < INPUT.length; i++) {
                keys |= (Boolean) Reach.get(input, INPUT[i]) ? BITS[i] : 0;
            }
            out.input(keys);
        } else {
            throw new IllegalStateException("a packet the recording has no place for: " + name);
        }
    }

    private interface Ask {
        void run() throws ReflectiveOperationException;
    }

    private static void asks(Ask ask) {
        try {
            ask.run();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public int protocol() {
        return client.protocol;
    }

    @Override
    public double x() {
        return number("getX");
    }

    @Override
    public double y() {
        return number("getY");
    }

    @Override
    public double z() {
        return number("getZ");
    }

    private double number(String getter) {
        try {
            return client.number(getter);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public boolean onGround() {
        try {
            return client.is("onGround");
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
