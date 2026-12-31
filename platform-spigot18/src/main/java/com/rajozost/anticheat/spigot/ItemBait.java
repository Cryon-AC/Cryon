package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.BaitWindows;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.DelayDraws;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Look-alikes among the items of one client: when a check asks, all of one kind are written anew, half of the time as another
 * item with their picture, name and size ({@link #draw}). The server's inventory is never touched, so a click does what it always does, and
 * what the server writes there meanwhile is rewritten to match. Only plain items, in survival, and not while something else
 * of the server's covers them.
 *
 * <p>Network thread. Costs nothing but a look at the server's packets about the inventory.
 */
abstract class ItemBait implements BaitWindows.Table, PlayerContext.WindowListener, PlayerContext.TickListener {

    /** The rule it is for, the item's 1.8 id ({@link ConnectionEvents}), and what an event about it says besides. */
    private final CheckType rule;
    protected final int item;
    private final int kind;
    /** The first so many slots of the inventory, the hotbar's before the others, and the off hand's or not. */
    private final int slots;
    private final boolean offHand;
    protected final Session session;
    private final Supplier<CheckConfig> config;
    private final WatchOnly watch;
    protected final WindowClicks clicks;
    /** The Bukkit player, as the server's packets name it. */
    protected Object player;
    /** The client's items are ours, look-alikes or not, in this look. */
    protected boolean ours;
    protected boolean fake;
    private int look;
    /** Something may still show a look-alike, though the items were written anew. */
    private boolean unsure;
    /** Our own packet passes the bridge. */
    private boolean writing;

    ItemBait(CheckType rule, int item, int kind, int slots, boolean offHand, Session session,
             Supplier<CheckConfig> config, WatchOnly watch) {
        this.rule = rule;
        this.item = item;
        this.kind = kind;
        this.slots = slots;
        this.offHand = offHand;
        this.session = session;
        this.config = config;
        this.watch = watch;
        this.clicks = new WindowClicks(session);
    }

    /** {@link Lookalikes}. */
    protected abstract ItemStack stack(boolean fake, int look, int amount);

    /** The server has what a window needs; asked every tick while one is wanted. */
    protected abstract boolean ready();

    // ---- the server's packets --------------------------------------------------------------------------------------

    /** The server writes this slot of the inventory; {@code amount}: of plain ones, 0 for anything else. */
    void sent(PacketSendEvent event, int slot, int amount) {
        player = event.getPlayer();
        if (!writing && ours && amount > 0) {
            if (event.getPacketType() == PacketType.Play.Server.SET_SLOT) {
                new WrapperPlayServerSetSlot(event).setItem(stack(fake(slot), look, amount));
            } else {
                new WrapperPlayServerSetPlayerInventory(event).setStack(stack(fake(slot), look, amount));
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

    // ---- the client's ----------------------------------------------------------------------------------------------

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
        if (!clicks.done() || !allowed() || !ready() || !evenInHand && inHand()) {
            return false;
        }
        draw();
        look ^= 1;
        ours = true;
        unsure = false;
        writeAll(-1);
        tell(System.nanoTime());
        session.packets.sendTransaction();
        return true;
    }

    /** What they are this time. */
    protected void draw() {
        fake = ThreadLocalRandom.current().nextDouble() < DelayDraws.FAKES;
    }

    /** The one in this slot is a look-alike. */
    protected boolean fake(int slot) {
        return fake;
    }

    /** The checks hear what the client has: ours or the server's own. */
    protected void tell(long now) {
        session.sink().serverHotbarItems(now, !ours ? kind : kind | ConnectionEvents.HOTBAR_SHOWN
                | (fake ? ConnectionEvents.HOTBAR_LOOKALIKE : 0));
    }

    @Override
    public boolean putBack(boolean evenInHand) {
        if (!ours && !unsure) {
            return true;
        }
        if (!clicks.done() || !evenInHand && inHand()) {
            return false;
        }
        realAgain(-1);
        return true;
    }

    /** The server's own are written; {@code click}: the slot of one that is being used, -1 for none. */
    protected final void realAgain(int click) {
        fake = false;
        look = 0;
        writeAll(click);
        unsure = false;
        over(System.nanoTime());
        session.packets.sendTransaction();
    }

    private void writeAll(int click) {
        for (int slot = 0; slot < slots; slot++) {
            write(slot, slot == click);
        }
        if (offHand) {
            write(ServerEngine.SLOT_OFFHAND, ServerEngine.SLOT_OFFHAND == click);
        }
    }

    private void write(int slot, boolean click) {
        int amount = amount(slot) - (click ? 1 : 0);
        if (amount > 0) {
            write(slot, amount);
        }
    }

    /** What is written from here on is the server's own. */
    protected void over(long now) {
        if (ours) {
            ours = false;
            tell(now);
        }
    }

    protected final void write(int slot, int amount) {
        writing = true;
        try {
            session.user().sendPacket(new WrapperPlayServerSetPlayerInventory(slot, stack(fake(slot), look, amount)));
        } finally {
            writing = false;
        }
        clicks.wrote();
    }

    protected boolean allowed() {
        GameModeTracker mode = session.context().gameMode();
        return player != null && config.get().get(rule).enabled && !watch.on()
                && session.versionHold.settled()
                && !mode.possibly(GameModeTracker.CREATIVE) && !mode.possibly(GameModeTracker.SPECTATOR);
    }

    /** What the server has. */
    protected final int amount(int slot) {
        return session.engine().plain(player, slot, item);
    }

    private boolean inHand() {
        int slot = session.heldSlot();
        return slot < 0 || amount(slot) > 0 || offHand && amount(ServerEngine.SLOT_OFFHAND) > 0;
    }
}
