package com.rajozost.anticheat.recorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.replay.RecordingStore;
import com.rajozost.anticheat.replay.TraceReader;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Logger;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The packets as a 1.8 server and client write them, and what of them reaches the disk. */
class PacketsTest {

    private static final int SELF = 7;
    private static final int OTHER = 8;
    private static final UUID REAL = UUID.fromString("11111111-2222-4333-8444-555555555555");

    @TempDir
    File data;
    private final ConcurrentHashMap<Integer, Connection> others = new ConcurrentHashMap<>();
    private RecordingStore store;
    private Players players;
    private Connection connection;

    @BeforeEach
    void join() throws Exception {
        store = new RecordingStore(new File(data, "recordings"), w -> { });
        players = new Players(data, Runnable::run);
        connection = connect(SELF, REAL);
        server(0x0C, b -> {
            varInt(b, OTHER);
            b.writeLong(REAL.getMostSignificantBits()).writeLong(REAL.getLeastSignificantBits());
            b.writeInt(64).writeInt(128).writeInt(64).writeByte(3).writeByte(4).writeShort(276);
            b.writeByte(0).writeByte(2).writeByte(0x7F);
        });
    }

    private Connection connect(int entity, UUID player) {
        Connection c = new Connection(new EmbeddedChannel(new io.netty.channel.ChannelHandlerAdapter() { }), entity,
                players.join(player, "SecretName", 1L), new ClientVersion(-1, true), store, others,
                Logger.getLogger("test"));
        c.begin(() -> c.sink.serverJoinGame(System.nanoTime(), entity));
        return c;
    }

    private static void varInt(ByteBuf b, int value) {
        int left = value;
        for (; (left & ~0x7F) != 0; left >>>= 7) {
            b.writeByte(left & 0x7F | 0x80);
        }
        b.writeByte(left);
    }

    private static void string(ByteBuf b, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        varInt(b, bytes.length);
        b.writeBytes(bytes);
    }

    private static ByteBuf packet(int id, Consumer<ByteBuf> body) {
        ByteBuf b = Unpooled.buffer();
        varInt(b, id);
        body.accept(b);
        return b;
    }

    /** Each packet is read whole and handed back as it was. */
    private void server(int id, Consumer<ByteBuf> body) {
        ByteBuf b = packet(id, body);
        String before = ByteBufUtil.hexDump(b);
        connection.server(b);
        assertEquals(before, ByteBufUtil.hexDump(b));
    }

    private void client(int id, Consumer<ByteBuf> body) {
        ByteBuf b = packet(id, body);
        String before = ByteBufUtil.hexDump(b);
        connection.client(b);
        assertEquals(before, ByteBufUtil.hexDump(b));
    }

    private void hit() {
        client(0x02, b -> {
            varInt(b, OTHER);
            varInt(b, 1);
        });
    }

    /** A diamond sword with a name, lore and a book's pages. */
    private static void sword(ByteBuf b) {
        b.writeShort(276).writeByte(1).writeShort(5).writeByte(10).writeShort(0);
        b.writeByte(10).writeShort(7).writeBytes("display".getBytes(StandardCharsets.UTF_8));
        text(b, "Name", "SecretSword");
        b.writeByte(0);
        b.writeByte(9).writeShort(5).writeBytes("pages".getBytes(StandardCharsets.UTF_8)).writeByte(8).writeInt(1);
        b.writeShort(10).writeBytes("SecretPage".getBytes(StandardCharsets.UTF_8));
        b.writeByte(0);
    }

    private static void text(ByteBuf b, String key, String value) {
        b.writeByte(8).writeShort(key.length()).writeBytes(key.getBytes(StandardCharsets.UTF_8));
        b.writeShort(value.length()).writeBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    /** Ends the recording; every file's records as text, and the raw bytes in {@code raw}. */
    private List<String> written(StringBuilder raw) throws Exception {
        connection.end();
        store.close(10);
        List<String> out = new ArrayList<>();
        File[] files = new File(data, "recordings").listFiles((d, n) -> n.endsWith(".actrace.gz"));
        for (File f : files == null ? new File[0] : files) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = new GZIPInputStream(Files.newInputStream(f.toPath()))) {
                byte[] buf = new byte[8192];
                for (int n; (n = in.read(buf)) > 0; ) {
                    bytes.write(buf, 0, n);
                }
            }
            raw.append(f.getName()).append(new String(bytes.toByteArray(), StandardCharsets.ISO_8859_1));
            new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay((ConnectionEvents) Proxy.newProxyInstance(
                    PacketsTest.class.getClassLoader(), new Class<?>[] {ConnectionEvents.class}, (p, method, args) -> {
                        out.add(method.getName() + Arrays.deepToString(Arrays.copyOfRange(args, 1, args.length)));
                        return null;
                    }));
        }
        return out;
    }

    private static void has(List<String> records, String... wanted) {
        for (String w : wanted) {
            assertTrue(records.contains(w), () -> w + " not in\n" + String.join("\n", records));
        }
    }

    @Test
    void whatTheClientDoes() throws Exception {
        client(0x06, b -> b.writeDouble(1.5D).writeDouble(4.0D).writeDouble(-2.5D).writeFloat(90F).writeFloat(-10F)
                .writeBoolean(true));
        hit();
        client(0x0A, b -> { });
        client(0x07, b -> b.writeByte(0).writeLong((long) -5 << 38 | 64L << 26 | 9L).writeByte(1));
        client(0x08, b -> {
            b.writeLong(-1L).writeByte(255);
            sword(b);
            b.writeByte(0).writeByte(0).writeByte(0);
        });
        client(0x0E, b -> {
            b.writeByte(0).writeShort(36).writeByte(1).writeShort(12).writeByte(2);
            sword(b);
        });
        client(0x0B, b -> {
            varInt(b, SELF);
            varInt(b, 3);
            varInt(b, 0);
        });
        client(0x0F, b -> b.writeByte(0).writeShort(-300).writeBoolean(true));
        List<String> records = written(new StringBuilder());
        has(records, "clientFlying[true, 1.5, 4.0, -2.5, true, 90.0, -10.0, true]", "clientAttack[8]", "clientSwing[]",
                "clientDigging[0]", "clientRawFields[1, 0, -5, 64, 9, 1]", "traceItemUse[1]", "clientBlockPlace[255]",
                "clientWindowClick[0, 36, 1, 2]", "clientClickedItem[276]", "clientClickAction[12]", "clientEntityAction[3]",
                "clientTransaction[0, -300, true]");
    }

    @Test
    void whatTheServerSays() throws Exception {
        hit();
        server(0x06, b -> {
            b.writeFloat(12.5F);
            varInt(b, 17);
            b.writeFloat(1F);
        });
        server(0x12, b -> {
            varInt(b, SELF);
            b.writeShort(100).writeShort(200).writeShort(-300);
        });
        server(0x17, b -> {
            varInt(b, OTHER);
            b.writeByte(1).writeByte(-2).writeByte(3).writeByte(4).writeByte(5).writeBoolean(true);
        });
        server(0x27, b -> b.writeFloat(1).writeFloat(1).writeFloat(1).writeFloat(1).writeInt(1).writeMedium(0).writeFloat(0.5F)
                .writeFloat(0.25F).writeFloat(0F));
        server(0x2F, b -> {
            b.writeByte(0).writeShort(36);
            sword(b);
        });
        server(0x20, b -> {
            varInt(b, SELF);
            b.writeInt(1);
            string(b, "generic.movementSpeed");
            b.writeDouble(0.1D);
            varInt(b, 1);
            b.writeLong(5L).writeLong(6L).writeDouble(0.3D).writeByte(2);
        });
        server(0x32, b -> b.writeByte(0).writeShort(-300).writeBoolean(false));
        server(0x1C, b -> {
            varInt(b, SELF);
            b.writeByte(4 << 5 | 2);
            string(b, "SecretName");
            b.writeByte(5 << 5 | 10);
            sword(b);
            b.writeByte(3 << 5 | 6).writeFloat(0F).writeByte(0x7F);
        });
        server(0x13, b -> {
            varInt(b, 1);
            varInt(b, OTHER);
        });
        List<String> records = written(new StringBuilder());
        has(records, "serverSpawnPlayer[8, 64, 128, 64]", "serverHealth[12.5, 17]", "serverEntityVelocity[7, 100, 200, -300]",
                "serverEntityRelativeMove[8, 1, -2, 3, true]", "serverExplosion[0.5, 0.25, 0.0]",
                "serverSlotItem[0, 36, " + (276 << 16) + "]", "serverSetSlot[0, 36]",
                "serverMovementSpeed[0.1, [5], [6], [0.3], [2]]", "serverTransaction[0, -300, false]", "serverSelfDeath[]",
                "serverDestroyEntities[[8]]");
    }

    @Test
    void nothingWrittenNamesAnybody() throws Exception {
        hit();
        client(0x01, b -> string(b, "/login SecretWord"));
        client(0x14, b -> string(b, "SecretWord"));
        client(0x12, b -> string(b, "SecretSign"));
        client(0x17, b -> {
            string(b, "MC|BEdit");
            string(b, "SecretBook");
        });
        client(0x15, b -> string(b, "da_DK"));
        client(0x10, b -> {
            b.writeShort(36);
            sword(b);
        });
        server(0x02, b -> string(b, "{\"text\":\"SecretChat\"}"));
        server(0x38, b -> string(b, "SecretName"));
        server(0x04, PacketsTest::sword);
        server(0x2D, b -> {
            b.writeByte(1);
            string(b, "minecraft:chest");
            string(b, "SecretShop");
            b.writeByte(27);
        });
        server(0x2F, b -> {
            b.writeByte(0).writeShort(36);
            sword(b);
        });
        StringBuilder raw = new StringBuilder();
        has(written(raw), "serverOpenWindow[1]", "serverChestSlots[27]");
        assertFalse(raw.toString().contains("Secret"), "a text");
        assertFalse(raw.toString().contains("da_DK"));
        ByteBuf real = Unpooled.buffer().writeLong(REAL.getMostSignificantBits());
        assertFalse(raw.toString().contains(real.toString(StandardCharsets.ISO_8859_1)), "the UUID");
        assertTrue(raw.toString().contains("player-1"));
    }

    @Test
    void withoutAFightNothingIsWritten() throws Exception {
        client(0x03, b -> b.writeBoolean(true));
        client(0x02, b -> { // a mob, not a player
            varInt(b, 99);
            varInt(b, 1);
        });
        assertEquals(new ArrayList<String>(), written(new StringBuilder()));
    }

    /** Whoever is hit is recorded from their own side too. */
    @Test
    void bothSidesOfAFightAreWritten() throws Exception {
        Connection other = connect(OTHER, new UUID(1L, 2L));
        hit();
        other.client(packet(0x03, b -> b.writeBoolean(true)));
        other.end();
        StringBuilder raw = new StringBuilder();
        written(raw);
        assertTrue(raw.toString().contains("player-1") && raw.toString().contains("player-2"));
    }

    @Test
    void aBrokenPacketChangesNothing() throws Exception {
        hit();
        client(0x04, b -> b.writeDouble(Double.NaN).writeDouble(1E300D).writeDouble(0D).writeBoolean(true));
        client(0x08, b -> b.writeByte(1));
        client(0x0E, b -> b.writeByte(0).writeShort(1).writeByte(0).writeShort(1).writeByte(0).writeShort(5).writeByte(1)
                .writeShort(0).writeByte(77));
        client(0x0A, b -> { });
        has(written(new StringBuilder()), "clientSwing[]");
    }

    @Test
    void theProxyNamesTheClientsVersion() throws Exception {
        client(0x17, b -> {
            string(b, "vv:proxy_details");
            b.writeBytes("{\"specVersion\":1,\"version\":769,\"versionName\":\"1.21.4\"}".getBytes(StandardCharsets.UTF_8));
        });
        assertEquals(769, connection.version.protocol());
        assertEquals("fight", connection.version.comment());
        hit();
        has(written(new StringBuilder()), "clientVersion[769]");
    }
}
