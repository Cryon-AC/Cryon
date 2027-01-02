package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.netty.buffer.UnpooledByteBufAllocationHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.perf.Perf;

import java.util.function.BooleanSupplier;

/**
 * Server-side hit validation ({@code mitigation.validate-hits}), registered last ({@code MONITOR}) so every other
 * listener has seen the packets first. A native 1.8.9 client sends a tick's attacks before the flying packet that
 * carries the tick's rotation, so an attack's ray is known only when that flying packet arrives. Each attack that
 * reached the checks uncancelled is therefore held, with every packet after it (keeping the server's order: a sprint
 * stop after a hit must not reach the server before it), until the flying packet that ends its tick; by then
 * {@link HitValidator} has its verdict and only hits that connect go on to the server, right before that flying packet.
 * The delay is the time between a click and the end of the same client tick, normally under a millisecond on the wire, but
 * a lost packet's if that is the flying packet. So an attack that connects as the client last aimed, which is most of an
 * honest player's, does not wait at all ({@link #goesOnAtOnce}).
 *
 * <p>On a modern server a 1.21.2+ client's attacks are held too: it says when each of its ticks ends ({@link
 * #tickDone}), also one without a movement packet. Other 1.9+ clients skip the flying packets of idle ticks: they answer
 * the ping of every tick between two of their own, so an attack that waits does so for that at most. A packet another
 * plugin rewrote is not copied: what is held goes on first, unjudged attacks included, and the packet passes as it is.
 */
final class HitHoldBridge implements PacketListener {

    private final SessionRegistry sessions;
    private final BooleanSupplier validates;
    private final WatchOnly watch;

    /** {@code validates}: {@code mitigation.validate-hits}. */
    HitHoldBridge(SessionRegistry sessions, BooleanSupplier validates, WatchOnly watch) {
        this.sessions = sessions;
        this.validates = validates;
        this.watch = watch;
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
        if (!validates.getAsBoolean() || validator == null || !tellsTicks(session)) {
            if (hold.holding()) {
                hold.release(channel, null, false);
            }
            return;
        }
        if (goesOnAtOnce(event, session, hold, validator)) {
            return;
        }
        if (watch.on()) {
            watch(event, session, hold, serial, validator);
            return;
        }
        if (tickOver(event, session, hold)) {
            // The tick is over and every held attack has its verdict. The flying packet itself follows them.
            hold.release(channel, validator, false);
            return;
        }
        if (event.isCancelled()) {
            // Never reaches the server, so it has no place in the order.
            return;
        }
        // True only when a listener changed the packet: PacketEvents runs with reEncodeByDefault(false).
        Object copy = event.needsReEncode() ? null : copy(event);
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

    /**
     * The client says when a tick is over: a 1.8 or 1.7 one by its flying packet, a 1.21.2+ one by itself. One that
     * skips the flying packets of idle ticks says it with its next answer, which it gives between two ticks.
     */
    private static boolean tellsTicks(Session session) {
        return session.fullChecks() || session.context().tickEndReported() || session.context().skipsTicks();
    }

    /**
     * Whether the packet does not wait for the end of its tick. A hit that connects as the client last aimed does not, and
     * neither does a keep-alive, which the client's network thread answers, whatever the game waits for. A client that ends
     * every tick waits on a modern server: that applies a hit the moment it comes, before {@link WallChecks} knows how it was
     * aimed. A 1.8 server applies it with its next tick.
     */
    private static boolean goesOnAtOnce(PacketReceiveEvent event, Session session, HitHold hold, HitValidator validator) {
        PlayerContext player = session.context();
        if (event.isCancelled() || !player.skipsTicks() && player.modernSelf() != null) {
            return false;
        }
        if (hold.holding()) {
            return event.getPacketType() == PacketType.Play.Client.KEEP_ALIVE;
        }
        AttackResult hit = player.attackIfIdle();
        if (!validator.passes(hit)) {
            return false;
        }
        WallChecks walls = player.skipsTicks() ? null : session.check(WallChecks.class);
        if (walls != null) {
            walls.onEarlyAttack(player, hit);
        }
        hold.passedAtOnce++;
        return true;
    }

    /** Network thread: a 1.21.2+ client ended its tick ({@link ClientTicks}). */
    void tickDone(Session session) {
        HitHold hold = session.hitHold();
        if (!hold.holding() || !settled(session, hold)) {
            return;
        }
        HitValidator validator = session.check(HitValidator.class);
        if (hold.holdsPackets()) {
            hold.release(session.user().getChannel(), watch.on() ? null : validator, false);
        } else {
            countRefused(session, hold.judge(validator, false));
        }
    }

    /** The flying packet that ends the tick of every held attack, or an answer after it, so that each has its verdict. */
    private static boolean tickOver(PacketReceiveEvent event, Session session, HitHold hold) {
        return hold.holding() && (isFlying(event.getPacketType()) || session.context().skipsTicks())
                && settled(session, hold);
    }

    private static boolean settled(Session session, HitHold hold) {
        return session.context().attacksSettledThrough() >= hold.lastAttackSerial();
    }

    /** Watch-only mode: every packet goes on as it comes; the attacks are noted, and the refused ones counted. */
    private void watch(PacketReceiveEvent event, Session session, HitHold hold, long serial, HitValidator validator) {
        if (hold.holdsPackets()) {
            // Turned on in the middle of this tick.
            hold.release(event.getUser().getChannel(), null, false);
        }
        int refused = 0;
        if (tickOver(event, session, hold)) {
            refused = hold.judge(validator, false);
        } else if (serial >= 0 && !event.isCancelled()) {
            hold.add(null, serial);
            refused = hold.full() ? hold.judge(validator, true) : 0;
        }
        countRefused(session, refused);
    }

    private void countRefused(Session session, int refused) {
        for (int i = 0; i < refused; i++) {
            watch.allows(WatchOnly.Act.HIT, session);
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
