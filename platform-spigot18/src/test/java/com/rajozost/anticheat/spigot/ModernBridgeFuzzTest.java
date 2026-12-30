package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.replay.SimulatedClient;
import io.netty.buffer.ByteBuf;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The two bridges of a modern server, fed bytes ({@code docs/FUZZ.md}): the packet fuzzer's 1.20.5+ client is written
 * as its packets, and the core must get every event of it back, in order and at its time.
 */
class ModernBridgeFuzzTest {

    private static final int TICKS = 1200;
    /** Of each client. */
    private static final int SEEDS = Integer.getInteger("bridge.fuzz.seeds", 5);

    /** Every client packet the inbound bridge reads. */
    private static final PacketTypeCommon[] READ = {PacketType.Play.Client.PLAYER_FLYING,
            PacketType.Play.Client.PLAYER_POSITION, PacketType.Play.Client.PLAYER_ROTATION,
            PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION, PacketType.Play.Client.CLIENT_TICK_END,
            PacketType.Play.Client.INTERACT_ENTITY, PacketType.Play.Client.ATTACK, PacketType.Play.Client.ANIMATION,
            PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT, PacketType.Play.Client.USE_ITEM,
            PacketType.Play.Client.PLAYER_DIGGING, PacketType.Play.Client.CLICK_WINDOW,
            PacketType.Play.Client.CLOSE_WINDOW, PacketType.Play.Client.CLIENT_STATUS,
            PacketType.Play.Client.ENTITY_ACTION, PacketType.Play.Client.PLAYER_INPUT,
            PacketType.Play.Client.HELD_ITEM_CHANGE, PacketType.Play.Client.PONG,
            PacketType.Play.Client.TELEPORT_CONFIRM, PacketType.Play.Client.KEEP_ALIVE,
            PacketType.Play.Client.PUNCH, PacketType.Play.Client.PLAYER_ABILITIES};

    private static final double[] DOUBLES = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            Double.MAX_VALUE, -Double.MAX_VALUE, Double.MIN_VALUE, -0.0D, 3.0000001E7D, 2.9999999E7D, 1.0E300D, 0.0D};
    private static final float[] FLOATS = {Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
            Float.MAX_VALUE, -Float.MAX_VALUE, Float.MIN_VALUE, 90.0F, 1.0E9F, 0.0F};
    private static final int[] INTS = {Integer.MIN_VALUE, Integer.MAX_VALUE, -1, 0, 1, 2, 3, 6, 9, 40, 127, 128, 255,
            32767, -32767, -32768};

    @Test
    void everyPacketOfALegitClientReachesTheCoreAsItWasSent() {
        List<String> problems = new ArrayList<>();
        Map<String, Integer> flags = new TreeMap<>();
        int[][] pairs = SimulatedClient.pairs();
        for (int seed = 0; seed < SEEDS * pairs.length; seed++) {
            int[] pair = pairs[seed % pairs.length];
            ModernWire wire = new ModernWire(pair[0], pair[1], SimulatedClient.SELF,
                    v -> {
                        if (!SimulatedClient.notModelled(v.check)) {
                            flags.merge(v.check + " " + pair[0] + "-" + pair[1], 1, Integer::sum);
                        }
                    });
            ModernEncoder encoder = new ModernEncoder(wire, pair[0], seed, true);
            SimulatedClient.play(9_000_001L + seed, false, TICKS, pair, encoder.events());
            encoder.finish();
            assertTrue(encoder.packets > TICKS, "only " + encoder.packets + " packets");
            List<String> sent = held(encoder.sent);
            List<String> got = held(encoder.got);
            int n = Math.min(sent.size(), got.size());
            int i = 0;
            while (i < n && sent.get(i).equals(got.get(i))) {
                i++;
            }
            if (i < sent.size() || i < got.size()) {
                problems.add("seed " + seed + ", client " + pair[0] + " on " + pair[1] + ", event " + i + " of "
                        + sent.size() + "/" + got.size() + "\n    sent " + around(sent, i) + "\n    got  "
                        + around(got, i));
            }
        }
        assertEquals("", String.join("\n", problems));
        // docs/FUZZ.md: BacktrackE is the one known false flag of these streams, capped by PacketFuzzTest.
        flags.keySet().removeIf(k -> k.startsWith(CheckType.BACKTRACK_E.toString()));
        assertEquals("{}", flags.toString());
    }

    /**
     * Between a player's own packets: ones no client sends, of numbers at every edge, cut short, or of random bytes.
     * What PacketEvents cannot read may throw there (the vanilla decoder kicks for it), the bridge and the core never,
     * no number outside the world gets into the core, and no slot outside the hotbar into the hand.
     */
    @Test
    void hostilePacketsNeitherThrowNorGetNumbersOutsideTheWorldIntoTheCore() {
        Map<String, String> problems = new TreeMap<>();
        int[][] pairs = SimulatedClient.pairs();
        int hostile = 0;
        for (int seed = 0; seed < SEEDS * pairs.length; seed++) {
            int[] pair = pairs[seed % pairs.length];
            String at = "seed " + seed + ", client " + pair[0] + " on " + pair[1] + ": ";
            ModernWire wire = new ModernWire(pair[0], pair[1], SimulatedClient.SELF, v -> {
            });
            wire.session.recorders.setTraceSink(guard(at, problems));
            ModernEncoder encoder = new ModernEncoder(wire, pair[0], seed, false);
            Random r = new Random(seed);
            int[] sent = {0};
            encoder.between = t -> {
                if (r.nextInt(8) == 0) {
                    PacketTypeCommon type = READ[r.nextInt(READ.length)];
                    if (wire.has(type)) {
                        sent[0]++;
                        try {
                            wire.receive(type, t, b -> hostile(b, r));
                        } catch (Throwable e) {
                            String frame = frameToBlame(e);
                            if (frame != null) {
                                problems.putIfAbsent(type + " " + frame, at + e);
                            }
                        }
                        // A change to a slot outside the hotbar is told (BadPacketsC) and changes nothing.
                        int slot = wire.session.context().hand().heldSlot();
                        if (slot < -1 || slot > 8) {
                            problems.putIfAbsent("slot in hand", at + slot);
                        }
                    }
                }
            };
            long begin = System.nanoTime();
            SimulatedClient.play(9_100_001L + seed, true, TICKS, pair, encoder.events());
            encoder.finish();
            hostile += sent[0];
            long ms = (System.nanoTime() - begin) / 1_000_000L;
            if (ms > 20_000L) {
                problems.put(at + "slow", ms + " ms");
            }
        }
        assertTrue(hostile > 100 * pairs.length, "only " + hostile + " hostile packets");
        assertEquals("", lines(problems));
    }

    /** Ten thousand ids of everything the client can name, twice: nothing the session keeps may grow by it. */
    @Test
    void endlessNewIdsFromTheClientKeepMemoryBounded() {
        List<String> problems = new ArrayList<>();
        for (int[] pair : SimulatedClient.pairs()) {
            ModernWire wire = new ModernWire(pair[0], pair[1], SimulatedClient.SELF, v -> {
            });
            Random r = new Random(pair[0]);
            long first = 0L;
            long[] t = {System.nanoTime()};
            for (int round = 1; round <= 2; round++) {
                for (int i = 0; i < 10_000; i++) {
                    int id = round * 1_000_000 + i;
                    for (PacketTypeCommon type : READ) {
                        if (wire.has(type)) {
                            t[0] += 1_000_000L;
                            try {
                                wire.receive(type, t[0], b -> {
                                    ByteBufHelper.writeVarInt(b, id);
                                    ByteBufHelper.writeVarInt(b, r.nextInt(3));
                                    b.writeZero(40);
                                });
                            } catch (RuntimeException e) {
                                assertNull(frameToBlame(e), () -> type + ": " + e);
                            }
                        }
                    }
                }
                long units = SimulatedClient.units(wire.session);
                if (round == 1) {
                    first = units;
                } else if (units > first + first / 10 + 2_000L) {
                    problems.add(pair[0] + " on " + pair[1] + ": " + first + " -> " + units + " "
                            + SimulatedClient.biggest(wire.session));
                }
            }
        }
        assertEquals("", String.join("\n", problems));
    }

    /** A body of 1-7 fields at their edges, in no order; at times cut short, or random bytes alone. */
    private static void hostile(ByteBuf b, Random r) {
        if (r.nextInt(6) == 0) {
            byte[] bytes = new byte[r.nextInt(64)];
            r.nextBytes(bytes);
            b.writeBytes(bytes);
            return;
        }
        int start = b.writerIndex();
        int form = r.nextInt(3);
        for (int i = form == 0 ? 3 : 1 + r.nextInt(7); i > 0; i--) {
            switch (form == 0 ? 0 : r.nextInt(6)) {
                case 0:
                    b.writeDouble(r.nextInt(3) == 0 ? r.nextGaussian() * 100.0D : DOUBLES[r.nextInt(DOUBLES.length)]);
                    break;
                case 1:
                    b.writeFloat(FLOATS[r.nextInt(FLOATS.length)]);
                    break;
                case 2:
                    ByteBufHelper.writeVarInt(b, INTS[r.nextInt(INTS.length)]);
                    break;
                case 3:
                    b.writeInt(INTS[r.nextInt(INTS.length)]);
                    break;
                case 4:
                    b.writeShort(INTS[r.nextInt(INTS.length)]);
                    break;
                default:
                    b.writeLong(r.nextLong());
            }
        }
        if (form == 0) {
            b.writeFloat(FLOATS[r.nextInt(FLOATS.length)]);
            b.writeFloat(FLOATS[r.nextInt(FLOATS.length)]);
            b.writeByte(r.nextInt(4));
        }
        if (r.nextInt(5) == 0) {
            b.writerIndex(start + r.nextInt(b.writerIndex() - start + 1));
        } else {
            b.writeZero(r.nextInt(24));
        }
    }

    /** The plugin's method that threw, or null if PacketEvents did while it read the packet. */
    private static String frameToBlame(Throwable e) {
        if (e instanceof OutOfMemoryError || e instanceof StackOverflowError) {
            return e.toString();
        }
        for (StackTraceElement f : e.getStackTrace()) {
            if (f.getClassName().startsWith("com.github.retrooper.packetevents.")) {
                return null;
            }
            if (f.getClassName().startsWith("com.rajozost.anticheat.")) {
                return f.toString();
            }
        }
        return e.getStackTrace().length == 0 ? null : e.toString(); // the JIT leaves out a frequent throw's stack
    }

    /** What the core may be told: {@code CrasherD}'s numbers for a flying packet. */
    private static ConnectionEvents guard(String at, Map<String, String> problems) {
        return (ConnectionEvents) Proxy.newProxyInstance(ConnectionEvents.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, a) -> {
                    switch (method.getName()) {
                        case "clientFlying":
                            if ((boolean) a[1] && outside((double) a[2], (double) a[3], (double) a[4])
                                    || (boolean) a[5] && !(finite((float) a[6]) && finite((float) a[7]))) {
                                problems.putIfAbsent("clientFlying", at + Arrays.toString(a));
                            }
                            break;
                        case "clientUseRotation":
                            if (outside((double) a[1], (double) a[2], (double) a[3])
                                    || !(finite((float) a[4]) && finite((float) a[5]))) {
                                problems.putIfAbsent("clientUseRotation", at + Arrays.toString(a));
                            }
                            break;
                        default:
                    }
                    return null;
                });
    }

    private static boolean outside(double x, double y, double z) {
        return !(Math.abs(x) <= 3.0E7D && Math.abs(y) <= 1.0E6D && Math.abs(z) <= 3.0E7D);
    }

    private static boolean finite(float v) {
        return Math.abs(v) <= Float.MAX_VALUE;
    }

    private static String lines(Map<String, String> problems) {
        StringBuilder b = new StringBuilder();
        problems.forEach((what, detail) -> b.append(what).append(": ").append(detail).append('\n'));
        return b.toString();
    }

    /**
     * A position-and-look packet is held until the client's next packet tells whether it was a use's
     * ({@code HeldPackets.offerUse}), so what the server wrote in between is reported first.
     */
    private static List<String> held(List<String> events) {
        List<String> out = new ArrayList<>(events.size());
        List<String> waiting = new ArrayList<>();
        for (String event : events) {
            if (event.startsWith("clientUseRotation ") || LOOKS.matcher(event).lookingAt()) {
                waiting.add(event);
                continue;
            }
            if (!event.startsWith("server")) {
                out.addAll(waiting);
                waiting.clear();
            }
            out.add(event);
        }
        out.addAll(waiting);
        return out;
    }

    private static final Pattern LOOKS = Pattern.compile("clientFlying \\S+ true \\S+ \\S+ \\S+ true ");

    private static String around(List<String> events, int i) {
        return events.subList(Math.max(0, Math.min(i, events.size()) - 1), Math.min(events.size(), i + 3)).toString();
    }
}
