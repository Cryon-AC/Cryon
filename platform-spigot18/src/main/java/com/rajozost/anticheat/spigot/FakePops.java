package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.autototem.TotemPopTrial;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

/**
 * Totem pops only one client sees ({@link TotemPopTrial}): the pop and an empty off hand. The server's own totem stays, so
 * a hit that would kill still pops that one, and in the end the client gets the server's inventory again. The packets
 * pass the bridge as the server's own do: the checks know what the client has. Network thread, except where noted.
 */
final class FakePops implements TotemPopTrial.Table {

    /** The whole inventory without armour. */
    private static final int SLOTS = 36;
    /** {@code ClientboundContainerSetSlotPacket}: a slot of the inventory itself, whatever window is open. */
    private static final int PLAYER_INVENTORY = -2;

    private final Session session;
    private final WatchOnly watch;
    /** The Bukkit player asked about. */
    private volatile Object player;

    FakePops(Session session, WatchOnly watch) {
        this.session = session;
        this.watch = watch;
    }

    /** Why this player cannot be asked now, or null. Main thread. */
    String problem(Object of) {
        return !session.versionHold.settled() || session.protocol() < Protocols.V1_11 ? "only 1.11+ clients have totems"
                : !allowed() ? "not in watch-only mode, nor in creative or spectator mode"
                : !totem(of, ServerEngine.SLOT_OFFHAND) ? "it needs a totem in the off hand"
                : !more(of) ? "it needs another totem in the inventory" : null;
    }

    /** Before {@link TotemPopTrial#ask}. Main thread. */
    void asks(Object of) {
        player = of;
    }

    @Override
    public boolean pop() {
        Object of = player;
        // A totem in the main hand would pop first.
        if (!allowed() || !totem(of, ServerEngine.SLOT_OFFHAND) || !more(of)
                || totem(of, session.context().hand().heldSlot())) {
            return false;
        }
        session.user().sendPacket(new WrapperPlayServerEntityStatus(session.context().selfEntityId(),
                ModernOutboundBridge.TOTEM_POP));
        session.user().sendPacket(session.engine().protocol() >= Protocols.V1_21_2
                ? new WrapperPlayServerSetPlayerInventory(ServerEngine.SLOT_OFFHAND, ItemStack.EMPTY)
                : new WrapperPlayServerSetSlot(PLAYER_INVENTORY, 0, ServerEngine.SLOT_OFFHAND, ItemStack.EMPTY));
        session.packets.sendTransaction();
        return true;
    }

    @Override
    public void restore() {
        session.engine().resendInventory(player);
    }

    private boolean allowed() {
        GameModeTracker mode = session.context().gameMode();
        return !watch.on() && !mode.possibly(GameModeTracker.CREATIVE) && !mode.possibly(GameModeTracker.SPECTATOR);
    }

    private boolean more(Object of) {
        for (int slot = 0; slot < SLOTS; slot++) {
            if (totem(of, slot)) {
                return true;
            }
        }
        return false;
    }

    private boolean totem(Object of, int slot) {
        return session.engine().heldItemId(of, slot) == ConnectionEvents.ITEM_TOTEM;
    }
}
