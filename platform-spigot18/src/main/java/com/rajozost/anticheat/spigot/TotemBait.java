package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.autototem.TotemBaitChecks;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * AutoTotemB's look-alikes, for one client: a totem that comes into its off hand is written as a recovery compass with the
 * totem's picture, name, rarity and size {@link TotemBaitChecks#FAKES} of the time, and one more whenever the check asks.
 * Neither item does anything when used, and the server's inventory is never touched, so a hit that would kill still pops the
 * totem. Only plain totems, in survival.
 *
 * <p>Network thread. Costs nothing but a look at the server's packets about the off hand.
 */
final class TotemBait implements TotemBaitChecks.Table, PlayerContext.WindowListener, PlayerContext.TickListener {

    /** Window 0's off-hand slot, and the button of a swap with it. */
    static final int OFFHAND = 45;
    private static final int OFFHAND_BUTTON = 40;
    private static final int HOTBAR = 9;

    private final Session session;
    private final Supplier<CheckConfig> config;
    private final WatchOnly watch;
    /** The Bukkit player, as the server's packets name it. */
    private Object player;
    /** The off hand shows a totem, real or not, as far as the server's packets and the client's clicks tell. */
    private boolean filled;
    /** ... a look-alike. */
    private boolean fake;
    /** The checks were told of one it shows. */
    private boolean told;
    /** Which of two equal looks it has: an item only dips and comes up again when it changes. */
    private int look;
    /** Our own packet passes the bridge. */
    private boolean writing;
    private final WindowClicks clicks;
    /** The real totem has to come back once the server has one there again and has done the client's clicks. */
    private boolean owed;
    /** Staff asks about this player, whose totem may have come before anything was known of it. */
    private volatile Object askedOf;

    TotemBait(Session session, Supplier<CheckConfig> config, WatchOnly watch) {
        this.session = session;
        this.config = config;
        this.watch = watch;
        this.clicks = new WindowClicks(session);
    }

    // ---- the server's packets --------------------------------------------------------------------------------------

    /** The server writes the off hand's item; {@code totem}: one with nothing of its own. */
    void sent(PacketSendEvent event, boolean totem, long now) {
        if (writing) {
            return;
        }
        player = event.getPlayer();
        boolean came = totem && !filled;
        filled = totem;
        if (!totem || !allowed()) {
            over(now);
        } else if (came) {
            look = 0;
            shows(!asking() && ThreadLocalRandom.current().nextDouble() < TotemBaitChecks.FAKES,
                    ConnectionEvents.TOTEM_SHOWN, now);
            OutboundBridge.schedulePostTransaction(event, session);
        }
        if (fake) {
            rewrite(event);
        }
    }

    /** The server writes the whole inventory, or the client is in a new world. */
    void allSent(long now) {
        filled = player != null && covered();
        if (filled && (told || allowed())) {
            shows(false, ConnectionEvents.TOTEM_SHOWN, now);
        } else {
            over(now);
        }
    }

    private void rewrite(PacketSendEvent event) {
        ItemStack item = Lookalikes.totem(true, look);
        if (event.getPacketType() == PacketType.Play.Server.SET_SLOT) {
            new WrapperPlayServerSetSlot(event).setItem(item);
        } else {
            new WrapperPlayServerSetPlayerInventory(event).setStack(item);
        }
        event.markForReEncode(true);
    }

    /** What the client has in its off hand from here on. */
    private void shows(boolean lookalike, int flags, long now) {
        fake = lookalike;
        owed = false;
        told = true;
        session.sink().serverOffhandTotem(now, flags | (lookalike ? ConnectionEvents.TOTEM_LOOKALIKE : 0)
                | (more() ? ConnectionEvents.TOTEM_MORE : 0));
    }

    /** ... something that is no window's: the server's own item. */
    private void over(long now) {
        fake = false;
        owed = false;
        if (told) {
            told = false;
            session.sink().serverOffhandTotem(now, 0);
        }
    }

    @Override
    public void onWindowClick(PlayerContext context, int windowId, int slot, int button, int mode, long nanos) {
        if (windowId == 0 && slot == OFFHAND || button == OFFHAND_BUTTON) {
            filled = false; // the client moved it itself, and the server says nothing about that
        }
        clicks.clicked();
    }

    @Override
    public void onClientTick(PlayerContext context, long nanos) {
        if (clicks.crossed()) {
            session.engine().resendInventory(player);
        }
        if (askedOf != null) {
            player = askedOf;
            askedOf = null;
            if (!told && allowed() && covered()) {
                shows(false, ConnectionEvents.TOTEM_SHOWN, nanos); // since it joined, and nobody had told the checks
            }
        }
        if (owed || fake && !allowed()) {
            putBack(); // in creative mode the client would tell the server that it has the look-alike
        }
    }

    // ---- for staff -------------------------------------------------------------------------------------------------

    /** Why this player cannot be asked now, or null. Main thread. */
    String problem(Object of) {
        return !config.get().get(CheckType.AUTOTOTEM_B).enabled ? "AutoTotemB is off"
                : !allowed() ? "not in watch-only mode, nor in creative or spectator mode"
                : session.engine().plain(of, ServerEngine.SLOT_OFFHAND, ConnectionEvents.ITEM_TOTEM) != 1
                ? "it needs a totem in the off hand" : !more(of) ? "it needs another totem in the hotbar" : null;
    }

    /** Before {@link TotemBaitChecks#ask}. Main thread. */
    void asks(Object of) {
        askedOf = of;
    }

    // ---- our own ---------------------------------------------------------------------------------------------------

    @Override
    public boolean deal() {
        if (!clicks.done() || !allowed() || !covered() || !more()) {
            return false;
        }
        look ^= 1;
        write(Lookalikes.totem(true, look));
        shows(true, ConnectionEvents.TOTEM_SHOWN | ConnectionEvents.TOTEM_ASKED, System.nanoTime());
        session.packets.sendTransaction();
        return true;
    }

    @Override
    public void putBack() {
        // A totem that pops and a swap in one server tick: the server ends with what the client has, and writes nothing.
        owed = fake && (!clicks.done() || !covered());
        if (fake && !owed) {
            look = 0;
            write(Lookalikes.totem(false, 0));
            if (allowed()) {
                shows(false, ConnectionEvents.TOTEM_SHOWN, System.nanoTime());
            } else {
                over(System.nanoTime());
            }
            session.packets.sendTransaction();
        }
    }

    private void write(ItemStack item) {
        writing = true;
        try {
            session.user().sendPacket(new WrapperPlayServerSetPlayerInventory(ServerEngine.SLOT_OFFHAND, item));
        } finally {
            writing = false;
        }
        clicks.wrote();
        filled = true;
    }

    /** Whoever is asked has the real one until then. */
    private boolean asking() {
        TotemBaitChecks check = session.check(TotemBaitChecks.class);
        return check != null && check.asking();
    }

    private boolean allowed() {
        GameModeTracker mode = session.context().gameMode();
        return config.get().get(CheckType.AUTOTOTEM_B).enabled && !watch.on() && session.versionHold.settled()
                && !mode.possibly(GameModeTracker.CREATIVE) && !mode.possibly(GameModeTracker.SPECTATOR);
    }

    /** The server has a plain totem in the off hand. */
    private boolean covered() {
        return session.engine().plain(player, ServerEngine.SLOT_OFFHAND, ConnectionEvents.ITEM_TOTEM) == 1;
    }

    /** A module that misses one finds another in the hotbar. */
    private boolean more() {
        SpareTotems spares = session.check(SpareTotems.class);
        return (spares == null || !spares.hidden()) && more(player);
    }

    private boolean more(Object of) {
        for (int slot = 0; slot < HOTBAR; slot++) {
            if (session.engine().heldItemId(of, slot) == ConnectionEvents.ITEM_TOTEM) {
                return true;
            }
        }
        return false;
    }
}
