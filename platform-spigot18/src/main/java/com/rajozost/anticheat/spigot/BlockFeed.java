package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAcknowledgeBlockChanges;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockAction;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChunkData;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerExplosion;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUnloadChunk;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.BlockRay;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.version.BlockPick;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.spigot.engine.PacketBlocks;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import org.bukkit.World;

/**
 * Tells {@link ClientBlocks} what a modern server sends one client about its blocks, and what the client itself does to
 * them. Packets are read raw: a chunk or an explosion near many players is one packet for each. Network thread only, but
 * for what {@link BlockService} keeps here.
 */
final class BlockFeed implements BlockRay.Cells {

    /** Longer than any crosshair reaches in vanilla: a hit too far is only a cell that may have changed. */
    private static final double REACH = 6.0D;

    private volatile PacketBlocks server;
    private final BlockTable table;
    private final ClientBlocks client;
    private final DugCells dugCells;
    private final PlayerContext player;
    private final BlockRay ray = new BlockRay();
    private final BlockPick pick = new BlockPick();
    private final double[] eyes = new double[BlockPick.MAX_EYES];
    private final Vec3 look = new Vec3();
    /** The cells and sides the crosshairs of one click hit. */
    private final int[] hits = new int[2 * BlockPick.MAX_EYES * 4];
    /** Whose world {@link #state} reads, for the time of a call. */
    private Object bukkitPlayer;
    /** Main thread: the session's event loop, and the player's world at its line; null if packets were held back. */
    BlockService.Line line;
    World lineWorld;
    /**
     * All that was sent by then is known to {@link #client}: its ticks are judged in this server tick. Read by the live
     * test ({@code LiveBlocks}, by reflection).
     */
    boolean whole;
    /** XRayA's places, while the client has some. */
    private OrePlaces ores;
    private int number;
    private long usedAt;
    private boolean second;
    private float aimedYaw;
    private float aimedPitch;

    private BlockFeed(PacketBlocks server, PlayerContext player) {
        this.server = server;
        this.table = server.table();
        this.player = player;
        this.client = new ClientBlocks(table);
        client.keeps(player.protocol() >= Protocols.V1_19);
        this.dugCells = new DugCells(server.stateOfBlock(0), player.latency());
        player.addTickListener((p, nanos) -> client.ticked(p.latency().ackedSequence()));
    }

    /**
     * The feed of a new session; null where no client's blocks are followed: on a 1.8.8 server, and for a client whose
     * blocks are not known ({@link PacketBlocks#seenBy}).
     */
    static BlockFeed of(ServerEngine engine, PlayerContext player) {
        PacketBlocks blocks = engine.blocks() == null ? null : engine.blocks().seenBy(player.protocol());
        return blocks == null ? null : new BlockFeed(blocks, player);
    }

    /** For a client that turns out to be of another release; null as {@link #of}. */
    BlockFeed seenBy(int protocol) {
        PacketBlocks seen = server.seenBy(protocol);
        if (seen == null) {
            return null;
        }
        server = seen;
        client.keeps(protocol >= Protocols.V1_19);
        client.forget();
        dugCells.newWorld();
        return this;
    }

    /**
     * For the next dig or click of a client that numbers none: the server answers with it, and ViaBackwards keeps the
     * answer from the client.
     */
    int number() {
        return ++number;
    }

    /** The server's blocks as this client is shown them. */
    PacketBlocks shown() {
        return server;
    }

    ClientBlocks client() {
        return client;
    }

    /** From here on these are told what is sent of the blocks around them. */
    void follow(OrePlaces ores) {
        this.ores = ores;
    }

    /** The packets {@link #sent} reads. */
    static boolean reads(PacketType.Play.Server type) {
        switch (type) {
            case BLOCK_CHANGE:
            case MULTI_BLOCK_CHANGE:
            case CHUNK_DATA:
            case UNLOAD_CHUNK:
            case ACKNOWLEDGE_BLOCK_CHANGES:
            case BLOCK_ACTION:
            case EXPLOSION:
                return true;
            default:
                return false;
        }
    }

    void newWorld() {
        client.newWorld();
        dugCells.newWorld();
    }

    void sent(PacketSendEvent event, PacketType.Play.Server type, ConnectionEvents sink, long now) {
        if (event.getLastUsedWrapper() != null) {
            wrapped(event, type, sink, now);
            return;
        }
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        long sequence = player.latency().sentSequence();
        switch (type) {
            case BLOCK_CHANGE: {
                long at = ByteBufHelper.readLong(buf);
                sent((int) (at >> 38), (int) (at << 52 >> 52), (int) (at << 26 >> 38), ByteBufHelper.readVarInt(buf),
                        sequence, false);
                break;
            }
            case MULTI_BLOCK_CHANGE: {
                long section = ByteBufHelper.readLong(buf);
                int x = (int) (section >> 42) << 4;
                int y = (int) (section << 44 >> 44) << 4;
                int z = (int) (section << 22 >> 42) << 4;
                int count = ByteBufHelper.readVarInt(buf);
                for (int n = 0; n < count; n++) {
                    long change = readVarLong(buf);
                    sent(x | (int) (change >> 8) & 15, y | (int) change & 15, z | (int) (change >> 4) & 15,
                            (int) (change >> 12), sequence, n > 0);
                }
                break;
            }
            case CHUNK_DATA: {
                int x = ByteBufHelper.readInt(buf);
                chunk(x, ByteBufHelper.readInt(buf), sequence, sink, now);
                break;
            }
            case UNLOAD_CHUNK: {
                // ChunkPos.toLong: x in the low half.
                int z = ByteBufHelper.readInt(buf);
                unload(ByteBufHelper.readInt(buf), z, sequence, sink, now);
                break;
            }
            case ACKNOWLEDGE_BLOCK_CHANGES:
                client.answered(ByteBufHelper.readVarInt(buf), sequence);
                break;
            default:
                // Few enough to decode: a piston's event and an explosion.
                ByteBufHelper.readerIndex(buf, start);
                wrapped(event, type, sink, now);
                return;
        }
        ByteBufHelper.readerIndex(buf, start);
    }

    /** A block of the server's state {@code id}. */
    private void sent(int x, int y, int z, int id, long sequence, boolean more) {
        int state = server.state(id);
        client.sent(x, y, z, state, sequence, more);
        if (ores != null && !is(state, BlockTable.OUTLINE_CUBE)) {
            ores.opened(x, y, z);
        }
        dugCells.sent(x, y, z, server.stateOfBlock(id));
    }

    private void chunk(int x, int z, long sequence, ConnectionEvents sink, long now) {
        client.chunk(x, z, sequence);
        dugCells.chunk(x, z);
        if (ores != null) {
            ores.chunk(x, z);
        }
        sink.traceChunk(now, ConnectionEvents.CHUNK_LOAD, x, z);
    }

    private void unload(int x, int z, long sequence, ConnectionEvents sink, long now) {
        client.unload(x, z, sequence);
        if (ores != null) {
            ores.chunk(x, z);
        }
        sink.traceChunk(now, ConnectionEvents.CHUNK_UNLOAD, x, z);
    }

    private static long readVarLong(Object buf) {
        long value = 0L;
        for (int shift = 0; shift < 64; shift += 7) {
            byte b = ByteBufHelper.readByte(buf);
            value |= (long) (b & 0x7F) << shift;
            if (b >= 0) {
                break;
            }
        }
        return value;
    }

    /** As {@link #sent} once another plugin has read, and maybe changed, the packet. */
    private void wrapped(PacketSendEvent event, PacketType.Play.Server type, ConnectionEvents sink, long now) {
        long sequence = player.latency().sentSequence();
        switch (type) {
            case BLOCK_CHANGE: {
                WrapperPlayServerBlockChange change = new WrapperPlayServerBlockChange(event);
                Vector3i at = change.getBlockPosition();
                sent(at.getX(), at.getY(), at.getZ(), change.getBlockId(), sequence, false);
                break;
            }
            case MULTI_BLOCK_CHANGE: {
                boolean more = false;
                for (WrapperPlayServerMultiBlockChange.EncodedBlock b
                        : new WrapperPlayServerMultiBlockChange(event).getBlocks()) {
                    sent(b.getX(), b.getY(), b.getZ(), b.getBlockId(), sequence, more);
                    more = true;
                }
                break;
            }
            case CHUNK_DATA: {
                WrapperPlayServerChunkData chunk = new WrapperPlayServerChunkData(event);
                chunk(chunk.getColumn().getX(), chunk.getColumn().getZ(), sequence, sink, now);
                break;
            }
            case UNLOAD_CHUNK: {
                WrapperPlayServerUnloadChunk chunk = new WrapperPlayServerUnloadChunk(event);
                unload(chunk.getChunkX(), chunk.getChunkZ(), sequence, sink, now);
                break;
            }
            case ACKNOWLEDGE_BLOCK_CHANGES:
                client.answered(new WrapperPlayServerAcknowledgeBlockChanges(event).getSequence(), sequence);
                break;
            case BLOCK_ACTION: {
                WrapperPlayServerBlockAction action = new WrapperPlayServerBlockAction(event);
                if (server.piston(action.getBlockTypeId())) {
                    Vector3i at = action.getBlockPosition();
                    client.piston(at.getX(), at.getY(), at.getZ(), now);
                    sink.serverPiston(now, at.getX(), at.getY(), at.getZ());
                }
                break;
            }
            case EXPLOSION:
                if (player.serverProtocol() < Protocols.V1_21_2) {
                    exploded(new WrapperPlayServerExplosion(event), sequence);
                }
                break;
            default:
                break;
        }
    }

    /**
     * The client takes the blocks away itself, and the server's changes follow. The packet also names those of an
     * explosion that breaks none: a wind charge's, or any without the gamerule {@code mobGriefing}.
     */
    private void exploded(WrapperPlayServerExplosion explosion, long sequence) {
        WrapperPlayServerExplosion.BlockInteraction does = explosion.getBlockInteraction();
        if (does != WrapperPlayServerExplosion.BlockInteraction.DESTROY_BLOCKS
                && does != WrapperPlayServerExplosion.BlockInteraction.DECAY_DESTROYED_BLOCKS) {
            return;
        }
        boolean more = false;
        for (Vector3i at : explosion.getRecords()) {
            sent(at.getX(), at.getY(), at.getZ(), 0, sequence, more);
            more = true;
        }
    }

    /**
     * A dig START ({@code finished} false) or STOP, before the server handles it. True if the client surely digs, and
     * dug since the START, the block that the server has there now.
     */
    boolean dug(Object bukkitPlayer, Vector3i at, boolean finished, int number, long now) {
        int x = at.getX();
        int y = at.getY();
        int z = at.getZ();
        int prior = server.at(bukkitPlayer, x, y, z);
        int saw = saw(bukkitPlayer, x, y, z, prior, now);
        boolean guessed = client.guessed();
        int left = saw == BlockStates.UNKNOWN ? BlockStates.UNKNOWN : server.remains(BlockStates.first(saw));
        if (BlockStates.twoStates(saw) && server.remains(BlockStates.second(saw)) != left) {
            left = BlockStates.UNKNOWN;
        }
        // Whether the first hit breaks it can be asked for the server's block only.
        act(finished ? ClientBlocks.GONE : saw == prior ? ClientBlocks.START : ClientBlocks.MAYBE, x, y, z, prior, left,
                number, now);
        if (guessed) {
            act(ClientBlocks.LATE, x, y, z, prior, BlockStates.UNKNOWN, number, now);
        }
        int block = server.stateOfBlockAt(bukkitPlayer, x, y, z);
        boolean sure = finished ? dugCells.finish(x, y, z, block)
                : dugCells.start(x, y, z, block, server.unsent(bukkitPlayer, x, y, z));
        // Or another block that a plugin showed this client alone, longer ago than those cells go back.
        return sure && (saw == BlockStates.UNKNOWN || BlockStates.first(saw) == prior
                || BlockStates.twoStates(saw) && BlockStates.second(saw) == prior);
    }

    /** {@code USE_ITEM_ON}: what the click may do to the clicked block and to the one before it. */
    void usedOn(Object bukkitPlayer, int slot, Vector3i clicked, int face, int number, long now) {
        int x = clicked.getX();
        int y = clicked.getY();
        int z = clicked.getZ();
        int at = server.at(bukkitPlayer, x, y, z);
        int saw = saw(bukkitPlayer, x, y, z, at, now);
        boolean guessed = client.guessed();
        int turned = server.turnedBy(bukkitPlayer, slot);
        int placed = server.placedBy(bukkitPlayer, slot);
        boolean before = placed != PacketBlocks.NOTHING;
        if (saw != at) {
            if (saw == BlockStates.UNKNOWN || changes(BlockStates.first(saw), turned)
                    || BlockStates.twoStates(saw) && changes(BlockStates.second(saw), turned)) {
                act(ClientBlocks.OTHER, x, y, z, at, BlockStates.UNKNOWN, number, now);
            }
        } else {
            if (is(at, BlockTable.USABLE)) {
                act(ClientBlocks.AS_SERVER, x, y, z, at, server.stateOfBlockAt(bukkitPlayer, x, y, z), number, now);
            }
            if (turned != PacketBlocks.NOTHING && is(at, BlockTable.OUTLINE_CUBE)) {
                act(ClientBlocks.MAYBE, x, y, z, at, turned, number, now);
            }
            if (before && (at == 0 || is(at, BlockTable.REPLACEABLE))) {
                placed(ClientBlocks.MAYBE, x, y, z, at, placed, number, now);
                dugCells.sent(x, y, z, server.blockPlacedBy(bukkitPlayer, slot));
                before = guessed;
            } else if (before && !is(at, BlockTable.OUTLINE_CUBE)) {
                // A slab onto its half, one more layer of snow, one more candle.
                act(ClientBlocks.MAYBE, x, y, z, at, placed < 0 ? placed : BlockStates.UNKNOWN, number, now);
            }
        }
        if (guessed) {
            act(ClientBlocks.LATE, x, y, z, at, BlockStates.UNKNOWN, number, now);
        }
        if (!before) {
            return;
        }
        x += face == 4 ? -1 : face == 5 ? 1 : 0;
        y += face == 0 ? -1 : face == 1 ? 1 : 0;
        z += face == 2 ? -1 : face == 3 ? 1 : 0;
        at = server.at(bukkitPlayer, x, y, z);
        saw = saw(bukkitPlayer, x, y, z, at, now);
        if (saw == BlockStates.UNKNOWN || open(BlockStates.first(saw))
                || BlockStates.twoStates(saw) && open(BlockStates.second(saw))) {
            placed(ClientBlocks.MAYBE, x, y, z, at, placed, number, now);
            dugCells.sent(x, y, z, server.blockPlacedBy(bukkitPlayer, slot));
        } else if (client.guessed()) {
            placed(ClientBlocks.LATE, x, y, z, at, placed, number, now);
        }
    }

    /**
     * What the client saw in the cell as it clicked: its click is about that, not about what the server holds by now
     * ({@code at}). Its own changes before this one and those on their way to it count, but one that the server is just
     * making is not told here yet: {@link ClientBlocks#guessed} if that cannot be ruled out.
     */
    private int saw(Object bukkitPlayer, int x, int y, int z, int at, long now) {
        return client.peek(x, y, z, at, server.unsent(bukkitPlayer, x, y, z), player.latency().ackedSequence(), now);
    }

    /** True if a click with a block or a bottle in hand may change this clicked block itself. */
    private boolean changes(int state, int turned) {
        return state != 0 && (turned != PacketBlocks.NOTHING || !is(state, BlockTable.OUTLINE_CUBE)
                || is(state, BlockTable.USABLE) || is(state, BlockTable.REPLACEABLE));
    }

    /** True if a block may be set there. */
    private boolean open(int state) {
        return state == 0 || is(state, BlockTable.REPLACEABLE) || !is(state, BlockTable.OUTLINE_CUBE);
    }

    private void placed(int kind, int x, int y, int z, int prior, int placed, int number, long now) {
        act(kind, x, y, z, prior, placed, number, now);
        if (server.door(placed)) {
            act(ClientBlocks.MAYBE, x, y + 1, z, BlockStates.UNKNOWN, placed, number, now);
        }
    }

    /** Before 1.21: the rotation of the packet that a client writes before its {@code USE_ITEM}. */
    void aimed(float yaw, float pitch) {
        aimedYaw = yaw;
        aimedPitch = pitch;
    }

    /** {@code USE_ITEM}: a bucket or a lily pad goes where the crosshair is. */
    void used(Object bukkitPlayer, int slot, float yaw, float pitch, int number, long now) {
        int poured = server.pouredBy(bukkitPlayer, slot);
        if (poured == PacketBlocks.NOTHING) {
            return;
        }
        this.bukkitPlayer = bukkitPlayer;
        pick.follow(player);
        SelfState self = player.self();
        boolean own = player.protocol() < Protocols.V1_21;
        LookVector.modern(pick.lookFormula(), 0, own ? aimedYaw : yaw, own ? aimedPitch : pitch, look);
        boolean fluid = poured != 0 && table.fluid(poured) != BlockTable.DRY;
        int n = pick.eyes(player, eyes, 0);
        usedAt = now;
        int found = 0;
        // Along the first of the states it may see in each cell, then along the second.
        for (int i = 0; i < 2 * n; i++) {
            second = i >= n;
            if (ray.cast(table, this, !fluid, self.x(), self.y() + eyes[i % n], self.z(), look.x * REACH,
                    look.y * REACH, look.z * REACH) && !found(found)) {
                hits[found] = ray.x;
                hits[found + 1] = ray.y;
                hits[found + 2] = ray.z;
                hits[found + 3] = ray.face;
                found += 4;
            }
        }
        second = false;
        for (int i = 0; i < found; i += 4) {
            int x = hits[i];
            int y = hits[i + 1];
            int z = hits[i + 2];
            int face = hits[i + 3];
            if (poured == 0) {
                int full = state(x, y, z);
                boolean empties = table.kind(full) == BlockTable.POWDER_SNOW || table.outline(full).length == 0;
                pours(x, y, z, empties ? 0 : BlockStates.UNKNOWN, number, now);
            } else if (!fluid) {
                pours(x, y + 1, z, poured, number, now);
            } else {
                if (!is(state(x, y, z), BlockTable.OUTLINE_CUBE)) {
                    pours(x, y, z, BlockStates.UNKNOWN, number, now); // waterlogged
                }
                x += face == 4 ? -1 : face == 5 ? 1 : 0;
                y += face == 0 ? -1 : face == 1 ? 1 : 0;
                z += face == 2 ? -1 : face == 3 ? 1 : 0;
                int before = state(x, y, z);
                if (!is(before, BlockTable.OUTLINE_CUBE)) {
                    pours(x, y, z, before == 0 || is(before, BlockTable.REPLACEABLE) ? poured : BlockStates.UNKNOWN,
                            number, now);
                }
            }
        }
        this.bukkitPlayer = null;
    }

    private boolean found(int n) {
        for (int i = 0; i < n; i += 4) {
            if (hits[i] == ray.x && hits[i + 1] == ray.y && hits[i + 2] == ray.z && hits[i + 3] == ray.face) {
                return true;
            }
        }
        return false;
    }

    private void pours(int x, int y, int z, int predicted, int number, long now) {
        // Not known which state: the block with water in it, or without.
        act(ClientBlocks.MAYBE, x, y, z, server.at(bukkitPlayer, x, y, z), predicted != BlockStates.UNKNOWN ? predicted
                : server.stateOfBlockAt(bukkitPlayer, x, y, z), number, now);
    }

    /** For the crosshair of {@link #used}: what the client may see in the cell, the server's block if nobody knows. */
    @Override
    public int state(int x, int y, int z) {
        int at = server.at(bukkitPlayer, x, y, z);
        int saw = saw(bukkitPlayer, x, y, z, at, usedAt);
        return saw == BlockStates.UNKNOWN ? at : second && BlockStates.twoStates(saw) ? BlockStates.second(saw)
                : BlockStates.first(saw);
    }

    private boolean is(int state, int trait) {
        return BlockTable.holds(state) && table.is(state, trait);
    }

    private void act(int kind, int x, int y, int z, int prior, int predicted, int number, long now) {
        LatencyTracker latency = player.latency();
        client.stands(player.self().baseX(), player.self().baseY(), player.self().baseZ());
        client.act(kind, x, y, z, prior, predicted, number, now, latency.ackedSequence(), latency.sentSequence());
    }
}
