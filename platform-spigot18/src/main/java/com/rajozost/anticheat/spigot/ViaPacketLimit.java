package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

import java.util.UUID;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Keeps the answers to our own pings out of ViaVersion's packet limit, which kicks a client that sends more than 200 a
 * second ({@code packet-limiter} in its config, the mean of 5 seconds). ViaVersion counts what it makes of a packet as
 * well, so on a server before 1.17 every answer counts twice: some 70 a second, for pings the client never chose. A
 * 1.21.11 client in a boat on a lagging 1.8.8 server came past the limit with them, and stays under it without.
 *
 * <p>Right in front of ViaVersion's decoder. An answer passes with the limiter off, and only as many as we asked for:
 * a client cannot hide a flood in packets that look like answers.
 */
final class ViaPacketLimit extends ChannelInboundHandlerAdapter {

    static final String NAME = "cryon-limit";
    /** A pong: its id in one byte, an int. */
    private static final int PONG_BYTES = 5;
    /** A keep-alive: its id in one byte, a long. */
    private static final int KEEP_ALIVE_BYTES = 9;
    /** What ViaVersion makes of a transaction with window 0 for a 1.17+ client: bit 30, the window, the number. */
    private static final int FROM_TRANSACTION = 0x4000;

    private final IntSupplier asked;
    private final Supplier<ViaLimiter> find;
    /** How many answers were not counted. */
    private int passed;
    private ViaLimiter limiter;
    private boolean looked;

    ViaPacketLimit(IntSupplier asked, Supplier<ViaLimiter> find) {
        this.asked = asked;
        this.find = find;
    }

    /** Whether a client of {@code protocol} answers with pongs. */
    static boolean wanted(int protocol) {
        return protocol >= Protocols.V1_17;
    }

    /** Event loop: its own part of {@link ViaTaps#install}. */
    static void add(Session session, Channel ch) {
        UUID id = session.user().getUUID();
        ViaTaps.add(ch, ViaInputTap.VIA_DECODER, NAME,
                new ViaPacketLimit(session.packets::asked, () -> ViaLimiter.of(id)));
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (!(msg instanceof ByteBuf) || !answers((ByteBuf) msg) || asked.getAsInt() - passed <= 0 || !off()) {
            ctx.fireChannelRead(msg);
            return;
        }
        passed++;
        try {
            ctx.fireChannelRead(msg);
        } finally {
            limiter.set(true);
        }
    }

    /** Whether the limiter was on and now is off. */
    private boolean off() {
        if (!looked) {
            looked = true; // the first answer comes once the client plays: ViaVersion knows it by then
            limiter = find.get();
        }
        return limiter != null && limiter.on() && limiter.set(false);
    }

    /** Whether {@code frame} carries a number of ours ({@link OwnPackets}) where a pong or a keep-alive has it. */
    static boolean answers(ByteBuf frame) {
        int at = frame.readerIndex() + 1;
        int length = frame.writerIndex() - at + 1;
        if (length == PONG_BYTES) {
            int id = frame.getInt(at);
            return ModernInboundBridge.ownPing(id) || id >>> 16 == FROM_TRANSACTION && (short) id < 0;
        }
        return length == KEEP_ALIVE_BYTES && OwnPackets.probeId(frame.getLong(at));
    }
}
