package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CrystalDraws;
import com.rajozost.anticheat.core.check.crystalaura.CrystalBaitChecks;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * CrystalAuraB's look-alikes, for one client: when the check asks, all end crystals of its hotbar are written anew, half of
 * the time as armor stands with their picture, name and size. The server's inventory is never touched, so a click on
 * obsidian places a crystal as before, and what the server writes there meanwhile is rewritten to match. Only plain
 * crystals, in survival, and not while something else of the server's covers the hotbar.
 *
 * <p>Network thread. Costs nothing but a look at the server's packets about the hotbar.
 */
final class CrystalBait implements CrystalBaitChecks.Table, PlayerContext.WindowListener, PlayerContext.TickListener,
        PlayerContext.PlaceListener {

    /** Window 0's first hotbar slot. */
    static final int HOTBAR_SLOT = 36;
    static final int HOTBAR = 9;
    /** So many in one slot: a click beside the obsidian shows one less for a moment. */
    private static final int LEAST = 4;
    private static final int CRYSTAL = ConnectionEvents.ITEM_END_CRYSTAL;

    private final Session session;
    private final Supplier<CheckConfig> config;
    private final WatchOnly watch;
    private final WindowClicks clicks;
    /** The Bukkit player, as the server's packets name it. */
    private Object player;
    /** The client's crystals are ours, look-alikes or not, in this look. */
    private boolean ours;
    private boolean fake;
    private int look;
    /** Something may still show a look-alike, though the hotbar was written anew. */
    private boolean unsure;
    /** The client used one of ours in this slot, and the server has not written the slot since; -1: none. */
    private int used = -1;
    /** Our own packet passes the bridge. */
    private boolean writing;

    CrystalBait(Session session, Supplier<CheckConfig> config, WatchOnly watch) {
        this.session = session;
        this.config = config;
        this.watch = watch;
        this.clicks = new WindowClicks(session);
    }

    // ---- the server's packets --------------------------------------------------------------------------------------

    /** The server writes a slot of the hotbar; {@code amount}: of plain end crystals, 0 for anything else. */
    void sent(PacketSendEvent event, int amount) {
        player = event.getPlayer();
        if (writing || !ours) {
            return;
        }
        used = -1;
        if (amount > 0) {
            if (event.getPacketType() == PacketType.Play.Server.SET_SLOT) {
                new WrapperPlayServerSetSlot(event).setItem(Lookalikes.crystals(fake, look, amount));
            } else {
                new WrapperPlayServerSetPlayerInventory(event).setStack(Lookalikes.crystals(fake, look, amount));
            }
            event.markForReEncode(true);
        }
    }

    /** The server writes every slot of a window. */
    void allSent(long now) {
        if (ours) {
            unsure = true;
            over(now);
        }
    }

    /** The server has carried out the client's clicks on blocks, and has written what changed. */
    void clickDone(PacketSendEvent event) {
        int slot = used;
        used = -1;
        if (ours && slot >= 0) {
            event.getTasksAfterSend().add(() -> {
                int amount = ours && clicks.done() ? amount(slot) : 0;
                if (amount > 0) {
                    write(slot, amount); // the client may show one less: beside the obsidian only a look-alike is used up
                }
            });
        }
    }

    // ---- the client's ----------------------------------------------------------------------------------------------

    @Override
    public void onBlockPlace(PlayerContext context, int face, long nanos) {
        if (ours && context.hand().usedItemId() == CRYSTAL) {
            used = session.heldSlot();
        }
    }

    @Override
    public void onWindowClick(PlayerContext context, int windowId, int slot, int button, int mode, long nanos) {
        clicks.clicked();
        if (ours) {
            unsure = true;
            over(nanos);
        }
    }

    @Override
    public void onClientTick(PlayerContext context, long nanos) {
        if (clicks.crossed()) {
            session.engine().resendInventory(player);
        }
        if (unsure || ours && !allowed()) {
            putBack(true);
        }
    }

    // ---- our own ---------------------------------------------------------------------------------------------------

    @Override
    public boolean deal(boolean evenInHand) {
        if (!clicks.done() || !allowed() || !evenInHand && inHand() || most() < LEAST
                || session.engine().heldItemId(player, ServerEngine.SLOT_OFFHAND) == CRYSTAL) {
            return false;
        }
        fake = ThreadLocalRandom.current().nextDouble() < CrystalDraws.FAKES;
        look ^= 1;
        ours = true;
        unsure = false;
        writeAll();
        session.sink().serverHotbarCrystals(System.nanoTime(), ConnectionEvents.CRYSTALS_SHOWN
                | (fake ? ConnectionEvents.CRYSTALS_LOOKALIKE : 0));
        session.packets.sendTransaction();
        return true;
    }

    @Override
    public boolean putBack(boolean evenInHand) {
        if (!ours && !unsure) {
            return true;
        }
        if (!clicks.done() || !evenInHand && inHand()) {
            return false;
        }
        fake = false;
        look = 0;
        writeAll();
        unsure = false;
        over(System.nanoTime());
        session.packets.sendTransaction();
        return true;
    }

    private void over(long now) {
        if (ours) {
            ours = false;
            used = -1;
            session.sink().serverHotbarCrystals(now, 0);
        }
    }

    private void writeAll() {
        for (int slot = 0; slot < HOTBAR; slot++) {
            int amount = amount(slot);
            if (amount > 0) {
                write(slot, amount);
            }
        }
        used = -1;
    }

    private void write(int slot, int amount) {
        writing = true;
        try {
            session.user().sendPacket(new WrapperPlayServerSetPlayerInventory(slot, Lookalikes.crystals(fake, look, amount)));
        } finally {
            writing = false;
        }
        clicks.wrote();
    }

    private boolean allowed() {
        GameModeTracker mode = session.context().gameMode();
        return player != null && config.get().get(CheckType.CRYSTALAURA_B).enabled && !watch.on()
                && session.versionHold.settled()
                && !mode.possibly(GameModeTracker.CREATIVE) && !mode.possibly(GameModeTracker.SPECTATOR);
    }

    /** What the server has. */
    private int amount(int slot) {
        return session.engine().plain(player, slot, CRYSTAL);
    }

    private int most() {
        int most = 0;
        for (int slot = 0; slot < HOTBAR; slot++) {
            most = Math.max(most, amount(slot));
        }
        return most;
    }

    private boolean inHand() {
        int slot = session.heldSlot();
        return slot < 0 || amount(slot) > 0;
    }
}
