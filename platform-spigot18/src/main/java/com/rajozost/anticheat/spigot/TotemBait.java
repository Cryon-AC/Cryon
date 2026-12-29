package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemModel;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemRarity;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.BlindTest;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.autototem.TotemBaitChecks;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import net.kyori.adventure.text.Component;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * AutoTotemB's look-alikes, for one client: a totem that comes into its off hand is written as a recovery compass with the
 * totem's picture, name, rarity and size {@link BlindTest#FAKES} of the time. Neither item does anything when used, and the
 * server's inventory is never touched, so a hit that would kill still pops the totem. Only plain totems, in survival.
 *
 * <p>Network thread. Costs nothing but a look at the server's packets about the off hand.
 */
final class TotemBait implements TotemBaitChecks.Table, PlayerContext.WindowListener, PlayerContext.TickListener {

    /** Window 0's off-hand slot, and the button of a swap with it. */
    static final int OFFHAND = 45;
    private static final int OFFHAND_BUTTON = 40;
    private static final int HOTBAR = 9;
    /**
     * Server ticks after which a click has been carried out; one that lags puts it off by 3. A client moves the items of a
     * click itself and the server only writes what it finds different, so an item of ours written before that could stay on
     * the screen in a slot that is empty.
     */
    static final int CLICK_TICKS = 10;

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
    /** The client clicked in a window, in this tick of the server, and the server may not have done it yet. */
    private boolean clicked;
    private int clickedAt;
    /** The real totem has to come back once that is over. */
    private boolean owed;

    TotemBait(Session session, Supplier<CheckConfig> config, WatchOnly watch) {
        this.session = session;
        this.config = config;
        this.watch = watch;
    }

    /** Items carry their picture's name from 1.21.2 on; the newest server whose clients were asked what they see is 26.3. */
    static boolean fits(int client, int server) {
        return Math.min(client, server) >= Protocols.V1_21_2 && server <= Protocols.V26_3;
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
        boolean allowed = totem && (came || fake) && allowed();
        if (!allowed) {
            over(now);
        } else if (came) {
            look = 0;
            shows(ThreadLocalRandom.current().nextDouble() < BlindTest.FAKES, ConnectionEvents.TOTEM_SHOWN, now);
            OutboundBridge.schedulePostTransaction(event, session);
        }
        if (fake) {
            rewrite(event);
        }
    }

    /** The server writes the whole inventory, or the client is in a new world. */
    void allSent(long now) {
        filled = player != null && covered();
        over(now);
    }

    private void rewrite(PacketSendEvent event) {
        ItemStack item = items(true)[look];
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
        told = true;
        session.sink().serverOffhandTotem(now, flags | (lookalike ? ConnectionEvents.TOTEM_LOOKALIKE : 0)
                | (more() ? ConnectionEvents.TOTEM_MORE : 0));
    }

    /** ... something that is no window's: the server's own item. */
    private void over(long now) {
        fake = false;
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
        clicked = true;
        clickedAt = session.packets.tick();
    }

    /** What the server holds is what the client has, or is on its way to it. */
    private boolean settled() {
        clicked &= session.packets.tick() - clickedAt < CLICK_TICKS;
        return !clicked;
    }

    @Override
    public void onClientTick(PlayerContext context, long nanos) {
        if (owed || fake && !allowed()) {
            putBack(); // in creative mode the client would tell the server that it has the look-alike
        }
    }

    // ---- our own ---------------------------------------------------------------------------------------------------

    @Override
    public boolean deal() {
        if (!settled() || !allowed() || !covered() || !more()) {
            return false;
        }
        boolean lookalike = ThreadLocalRandom.current().nextDouble() < BlindTest.FAKES;
        look ^= 1;
        write(items(lookalike)[look]);
        shows(lookalike, ConnectionEvents.TOTEM_SHOWN | ConnectionEvents.TOTEM_ASKED, System.nanoTime());
        session.packets.sendTransaction();
        return true;
    }

    @Override
    public void putBack() {
        owed = !settled();
        if (!owed && fake && covered()) {
            look = 0;
            write(items(false)[0]);
            over(System.nanoTime());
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
        filled = true;
    }

    private boolean allowed() {
        GameModeTracker mode = session.context().gameMode();
        return config.get().get(CheckType.AUTOTOTEM_B).enabled && !watch.on()
                && !mode.possibly(GameModeTracker.CREATIVE) && !mode.possibly(GameModeTracker.SPECTATOR);
    }

    /** The server has a plain totem in the off hand. */
    private boolean covered() {
        return session.engine().plainTotem(player, ServerEngine.SLOT_OFFHAND);
    }

    private boolean more() {
        for (int slot = 0; slot < HOTBAR; slot++) {
            if (session.engine().heldItemId(player, slot) == ConnectionEvents.ITEM_TOTEM) {
                return true;
            }
        }
        return false;
    }

    // ---- the items -------------------------------------------------------------------------------------------------

    /** Real totems or look-alikes: a plain one, and one that has been on an anvil, which nothing shows. */
    static ItemStack[] items(boolean lookalike) {
        return lookalike ? Items.LOOKALIKES : Items.TOTEMS;
    }

    /** Made at the first use, when the server's version is known. */
    private static final class Items {
        static final ItemStack[] TOTEMS = {totem(0), totem(1)};
        static final ItemStack[] LOOKALIKES = {lookalike(0), lookalike(1)};
    }

    private static ItemStack totem(int repairs) {
        ItemStack.Builder item = ItemStack.builder().type(ItemTypes.TOTEM_OF_UNDYING).amount(1);
        return (repairs == 0 ? item : item.component(ComponentTypes.REPAIR_COST, repairs)).build();
    }

    /** What a totem has of its own, but for what saves its holder: the server does that. */
    private static ItemStack lookalike(int repairs) {
        ItemStack.Builder item = ItemStack.builder().type(ItemTypes.RECOVERY_COMPASS).amount(1)
                .component(ComponentTypes.ITEM_MODEL, new ItemModel(ItemTypes.TOTEM_OF_UNDYING.getName()))
                .component(ComponentTypes.ITEM_NAME, Component.translatable("item.minecraft.totem_of_undying"))
                .component(ComponentTypes.RARITY, ItemRarity.UNCOMMON)
                .component(ComponentTypes.MAX_STACK_SIZE, 1);
        return (repairs == 0 ? item : item.component(ComponentTypes.REPAIR_COST, repairs)).build();
    }
}
