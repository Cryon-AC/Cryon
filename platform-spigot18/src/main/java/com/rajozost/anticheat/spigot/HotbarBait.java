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
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Look-alikes in one client's hotbar: when a check asks, all items of one kind there are written anew, half of the time as
 * another item with their picture, name and size. The server's inventory is never touched, so a click does what it always
 * does, and what the server writes there meanwhile is rewritten to match. Only plain items, in survival, and not while
 * something else of the server's covers the hotbar.
 *
 * <p>Network thread. Costs nothing but a look at the server's packets about the hotbar.
 */
abstract class HotbarBait implements BaitWindows.Table, PlayerContext.WindowListener, PlayerContext.TickListener,
        PlayerContext.PlaceListener, PlayerContext.BlockClickListener {

    /** Window 0's first hotbar slot. */
    static final int HOTBAR_SLOT = 36;
    static final int HOTBAR = 9;
    /** So many in one slot: a click that does nothing at the server shows one less for a moment. */
    private static final int LEAST = 4;
    private static final double FAKES = 0.5D;

    /** The rule it is for, the item's 1.8 id ({@link ConnectionEvents}), and what an event about it says besides. */
    private final CheckType rule;
    protected final int item;
    private final int kind;
    protected final Session session;
    private final Supplier<CheckConfig> config;
    private final WatchOnly watch;
    private final WindowClicks clicks;
    /** The Bukkit player, as the server's packets name it. */
    protected Object player;
    /** The client's items are ours, look-alikes or not, in this look. */
    protected boolean ours;
    protected boolean fake;
    private int look;
    /** Something may still show a look-alike, though the hotbar was written anew. */
    private boolean unsure;
    /** The client used one of ours in this slot, and the server has not written the slot since; -1: none. */
    private int used = -1;
    /** The number of the client's last click on a block, and of the one that used it: the server answers with it. */
    protected int number;
    private int usedNumber;
    /** Our own packet passes the bridge. */
    private boolean writing;

    HotbarBait(CheckType rule, int item, int kind, Session session, Supplier<CheckConfig> config, WatchOnly watch) {
        this.rule = rule;
        this.item = item;
        this.kind = kind;
        this.session = session;
        this.config = config;
        this.watch = watch;
        this.clicks = new WindowClicks(session);
    }

    /** {@link Lookalikes}. */
    protected abstract ItemStack stack(boolean fake, int look, int amount);

    // ---- the server's packets --------------------------------------------------------------------------------------

    /** The server writes a slot of the hotbar; {@code amount}: of plain ones, 0 for anything else. */
    void sent(PacketSendEvent event, int amount) {
        player = event.getPlayer();
        if (writing) {
            return;
        }
        used = -1;
        if (ours && amount > 0) {
            if (event.getPacketType() == PacketType.Play.Server.SET_SLOT) {
                new WrapperPlayServerSetSlot(event).setItem(stack(fake, look, amount));
            } else {
                new WrapperPlayServerSetPlayerInventory(event).setStack(stack(fake, look, amount));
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

    /** The server has carried out the client's clicks on blocks up to this number, and has written what changed. */
    void clicksDone(PacketSendEvent event, int last) {
        int slot = used;
        if (slot >= 0 && last >= usedNumber) {
            used = -1;
            event.getTasksAfterSend().add(() -> {
                int amount = clicks.done() ? amount(slot) : 0;
                if (amount > 0) {
                    write(slot, amount); // the client may show another count, if the click did nothing at the server
                }
            });
        }
    }

    // ---- the client's ----------------------------------------------------------------------------------------------

    @Override
    public void onClickPoint(PlayerContext context, boolean offHand, int x, int y, int z, int face, float cursorX,
                             float cursorY, float cursorZ, long nanos) {
        // only its number
    }

    @Override
    public void onBlockSequence(PlayerContext context, int sequence, long nanos) {
        number = sequence;
    }

    /** The click just told of was with one of ours, or of those that were. */
    protected final void used() {
        used = session.heldSlot();
        usedNumber = number;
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
                || session.engine().heldItemId(player, ServerEngine.SLOT_OFFHAND) == item) {
            return false;
        }
        fake = ThreadLocalRandom.current().nextDouble() < FAKES;
        look ^= 1;
        ours = true;
        unsure = false;
        for (int slot = 0; slot < HOTBAR; slot++) {
            int amount = amount(slot);
            if (amount > 0) {
                write(slot, amount);
            }
        }
        used = -1;
        session.sink().serverHotbarItems(System.nanoTime(), kind | ConnectionEvents.HOTBAR_SHOWN
                | (fake ? ConnectionEvents.HOTBAR_LOOKALIKE : 0));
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
        realAgain(-1);
        return true;
    }

    /** The server's own are written; {@code click}: the slot of one that is being used, -1 for none. */
    protected final void realAgain(int click) {
        fake = false;
        look = 0;
        for (int slot = 0; slot < HOTBAR; slot++) {
            int amount = amount(slot) - (slot == click ? 1 : 0);
            if (amount > 0) {
                write(slot, amount);
            }
        }
        unsure = false;
        over(System.nanoTime());
        session.packets.sendTransaction();
    }

    private void over(long now) {
        if (ours) {
            ours = false;
            used = -1;
            session.sink().serverHotbarItems(now, kind);
        }
    }

    private void write(int slot, int amount) {
        writing = true;
        try {
            session.user().sendPacket(new WrapperPlayServerSetPlayerInventory(slot, stack(fake, look, amount)));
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
    private int amount(int slot) {
        return session.engine().plain(player, slot, item);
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
