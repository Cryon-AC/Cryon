package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.User;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.SwordWear;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.BooleanSupplier;

/**
 * One 1.7/1.8 client's slot packet for the wear of its sword, while {@link SwordWear} lets it wait
 * ({@code mitigation.sword-wear-waits}): at most one, the newest. Everything on the connection's network thread.
 */
final class WornSword implements PlayerContext.FlagListener, PlayerContext.WindowListener {

    /** A stack with more NBT than this is sent at once. */
    private static final int MAX_BYTES = 4096;
    private static final int HOTBAR = 9;

    private final User user;
    private final BooleanSupplier enabled;
    private final SwordWear wear = new SwordWear();
    private final WireStack stack = new WireStack();
    /** The body of the packet that waits. */
    private byte[] body = new byte[64];
    private int length;
    private int packetId;
    private boolean sending;

    WornSword(User user, BooleanSupplier enabled) {
        this.user = user;
        this.enabled = enabled;
    }

    /**
     * The server writes an {@code S2F}. True if it has to wait. Never for a 1.9+ client behind a proxy, which counts as a
     * 1.8 one until the proxy names its version.
     */
    boolean keeps(PacketSendEvent event, PlayerContext player, long now) {
        if (sending || Protocols.newerThan18(player.protocol())) {
            return false;
        }
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        try {
            int window = ByteBufHelper.readByte(buf);
            int slot = ByteBufHelper.readShort(buf) - ItemKeys.HOTBAR_FIRST_SLOT;
            if (window != 0 || slot < 0 || slot >= HOTBAR) {
                return false;
            }
            stack.read(buf);
            if (!wear.waits(now, slot, player.hand().heldSlot(), stack.id, stack.count, stack.damage, stack.tag)) {
                return false;
            }
            ByteBufHelper.readerIndex(buf, start);
            length = ByteBufHelper.readableBytes(buf);
            if (length > MAX_BYTES || !enabled.getAsBoolean()) {
                wear.sent();
                return false;
            }
            if (length > body.length) {
                body = new byte[Math.max(length, 2 * body.length)];
            }
            ByteBufHelper.readBytes(buf, body, 0, length);
            packetId = event.getPacketId();
            return true;
        } catch (RuntimeException unreadable) {
            wear.rewritten();
            return false;
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /** The server writes an {@code S30}: newer than what waits, whatever window it is for. */
    void rewritten(PacketSendEvent event) {
        wear.sent();
        Object buf = event.getByteBuf();
        int start = ByteBufHelper.readerIndex(buf);
        try {
            if (ByteBufHelper.readUnsignedByte(buf) != 0) {
                return;
            }
            wear.rewritten();
            int slots = ByteBufHelper.readShort(buf);
            for (int i = 0; i < slots && i <= ItemKeys.HOTBAR_LAST_SLOT; i++) {
                stack.read(buf);
                if (i >= ItemKeys.HOTBAR_FIRST_SLOT) {
                    wear.holds(i - ItemKeys.HOTBAR_FIRST_SLOT, stack.id, stack.count, stack.damage, stack.tag);
                }
            }
        } catch (RuntimeException unreadable) {
            wear.rewritten();
        } finally {
            ByteBufHelper.readerIndex(buf, start);
        }
    }

    /** The server writes an {@code S07}: the client's new player has nothing until the {@code S30} behind it. */
    void respawned() {
        wear.rewritten();
    }

    /** Behind a client tick: sends the packet if it waits for nothing any more, or the option was turned off meanwhile. */
    void send(long now) {
        if (!wear.waiting() || !wear.due(now) && enabled.getAsBoolean()) {
            return;
        }
        wear.sent();
        Object buf = ChannelHelper.pooledByteBuf(user.getChannel());
        ByteBufHelper.writeVarInt(buf, packetId);
        ByteBufHelper.writeBytes(buf, body, 0, length);
        sending = true;
        try {
            user.sendPacket(buf); // through the bridges like any other
        } finally {
            sending = false;
        }
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        switch (cause) {
            case ATTACK:
                wear.attacked();
                break;
            case USE_ITEM:
                wear.used();
                break;
            case RELEASE_ITEM:
                wear.stopped();
                break;
            case HELD_ITEM:
                if (!player.hand().slotRepeated()) {
                    wear.stopped();
                }
                break;
            default:
                break;
        }
    }

    @Override
    public void onServerOpenWindow(PlayerContext player, int windowId, long nanos) {
        wear.window();
    }

    @Override
    public void onOpenInventory(PlayerContext player, long nanos) {
        wear.window();
    }

    @Override
    public void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos) {
        wear.window();
    }
}
