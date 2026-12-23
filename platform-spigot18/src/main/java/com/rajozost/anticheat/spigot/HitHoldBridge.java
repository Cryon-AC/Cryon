package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.netty.buffer.UnpooledByteBufAllocationHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.perf.Perf;

/**
 * Server-side hit validation ({@code mitigation.validate-hits}), registered last ({@code MONITOR}) so every other
 * listener has seen the packets first. A native 1.8.9 client sends a tick's attacks before the flying packet that
 * carries the tick's rotation, so an attack's ray is known only when that flying packet arrives. Each attack that
 * reached the checks uncancelled is therefore held, with every packet after it (keeping the server's order: a sprint
 * stop after a hit must not reach the server before it), until the flying packet that ends its tick; by then
 * {@link HitValidator} has its verdict and only hits that connect go on to the server, right before that flying packet.
 * The delay is the time between a click and the end of the same client tick, normally under a millisecond on the wire.
 *
 * <p>Not active ({@link #HOLD}): it has never held an attack so far (#247).
 *
 * <p>Via-translated clients are not held (1.9+ skip idle flying packets). A packet another plugin rewrote is not
 * copied: what is held goes on first, unjudged attacks included, and the packet passes as it is.
 */
final class HitHoldBridge implements PacketListener {

    /**
     * Whether attacks are held at all. False keeps today's behaviour: up to the switch to {@code reEncodeByDefault(false)}
     * every packet counted as rewritten, so nothing was ever held.
     */
    static final boolean HOLD = false;

    private final SessionRegistry sessions;
    private final CheckService checks;

    HitHoldBridge(SessionRegistry sessions, CheckService checks) {
        this.sessions = sessions;
        this.checks = checks;
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        Session session = sessions.get(event.getUser());
        if (session == null) {
            return;
        }
        long serial = session.takeAttackToHold();
        HitHold hold = session.hitHold();
        if (serial < 0 && !hold.holding()) {
            return;
        }
        long t0 = System.nanoTime();
        try {
            handle(event, session, hold, serial);
        } finally {
            Perf.record(Perf.Section.INBOUND, System.nanoTime() - t0);
        }
    }

    private void handle(PacketReceiveEvent event, Session session, HitHold hold, long serial) {
        Object channel = event.getUser().getChannel();
        HitValidator validator = session.check(HitValidator.class);
        if (!checks.settings().validateHits() || validator == null || !session.fullChecks()) {
            if (hold.holding()) {
                hold.release(channel, null, false);
            }
            return;
        }
        PacketTypeCommon type = event.getPacketType();
        if (hold.holding() && isFlying(type)
                && session.context().attacksSettledThrough() >= hold.lastAttackSerial()) {
            // The tick is over and every held attack has its verdict. The flying packet itself follows them.
            hold.release(channel, validator, false);
            return;
        }
        if (event.isCancelled()) {
            // Never reaches the server, so it has no place in the order.
            return;
        }
        // Never held so far: while PacketEvents re-encoded every read packet by default, needsReEncode() was always
        // true here. Holding stays off until it has been tested live (HOLD).
        Object copy = HOLD && !event.needsReEncode() ? copy(event) : null;
        if (copy == null) {
            hold.release(channel, validator, false);
            return;
        }
        event.setCancelled(true);
        hold.add(copy, serial);
        if (hold.full()) {
            // No flying packet in time: a client that never ends its tick. Attacks without a verdict are dropped.
            hold.release(channel, validator, true);
        }
    }

    private static boolean isFlying(PacketTypeCommon type) {
        return type == PacketType.Play.Client.PLAYER_FLYING
                || type == PacketType.Play.Client.PLAYER_POSITION
                || type == PacketType.Play.Client.PLAYER_ROTATION
                || type == PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION;
    }

    /**
     * The whole frame as the server's decoder expects it (packet id, then the fields), or null if the buffer does not
     * start with the packet's id. The buffer's reader index may have moved past fields other listeners read, so the
     * frame is taken from index 0, where the splitter and decompressor put it.
     */
    static Object copy(PacketReceiveEvent event) {
        Object buf = event.getByteBuf();
        int end = ByteBufHelper.writerIndex(buf);
        if (end <= 0) {
            return null;
        }
        byte[] bytes = new byte[end];
        ByteBufHelper.getBytes(buf, 0, bytes);
        if (readVarInt(bytes) != event.getPacketId()) {
            return null;
        }
        return UnpooledByteBufAllocationHelper.wrappedBuffer(bytes);
    }

    /** The VarInt at the start of {@code bytes}, or -1 if it is malformed. */
    static int readVarInt(byte[] bytes) {
        int value = 0;
        for (int i = 0; i < 5 && i < bytes.length; i++) {
            int b = bytes[i];
            value |= (b & 0x7F) << (7 * i);
            if ((b & 0x80) == 0) {
                return value;
            }
        }
        return -1;
    }
}
