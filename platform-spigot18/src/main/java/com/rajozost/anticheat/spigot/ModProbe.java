package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.nbt.NBTString;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.adventure.AdventureSerializer;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientNameItem;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBundle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCloseWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.client.ModQuestion;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;

/**
 * Asks the client of a modern server for forbidden mods (ClientJ). It opens an anvil, puts one item after the other in it
 * and closes it, all in one bundle: the client goes through a bundle at once, so no frame shows the window. An anvil's
 * window sends the name of its item back as the client reads it. The server and its plugins see none of it. When and what:
 * {@code ModQuestions}. Network thread.
 */
final class ModProbe {

    /** No server's: those count from 1 to 100. */
    private static final int WINDOW = 119;

    private ModProbe() {
    }

    /** After a client's tick. */
    static void ask(Session session) {
        ClientChecks client = session.check(ClientChecks.class);
        int server = Protocols.rules(session.engine().protocol());
        if (client == null || !session.versionHold.settled() || server > Protocols.V26_4) {
            return; // a newer server may count its windows otherwise
        }
        List<ModQuestion> questions = client.takeModQuestions(session.context());
        if (questions.isEmpty()) {
            return;
        }
        User user = session.user();
        user.writePacketSilently(new WrapperPlayServerBundle());
        user.writePacketSilently(new WrapperPlayServerOpenWindow(WINDOW, anvil(server), Component.empty()));
        for (ModQuestion question : questions) {
            user.writePacketSilently(new WrapperPlayServerSetSlot(WINDOW, 0, 0, item(question, server)));
        }
        user.writePacketSilently(new WrapperPlayServerCloseWindow(WINDOW));
        user.sendPacketSilently(new WrapperPlayServerBundle());
    }

    /** A {@code NAME_ITEM}: one that answers us never reaches the server. */
    static void named(PacketReceiveEvent event, Session session) {
        ClientChecks client = session.check(ClientChecks.class);
        if (client != null && client.onItemName(session.context(), new WrapperPlayClientNameItem(event).getItemName())) {
            event.setCancelled(true);
        }
    }

    /** {@code MenuType.ANVIL}: 1.20.3 has the crafter before it, 26.4 the jukebox too. */
    static int anvil(int server) {
        return server >= Protocols.V26_4 ? 9 : server >= Protocols.V1_20_3 ? 8 : 7;
    }

    private static ItemStack item(ModQuestion question, int server) {
        TextComponent.Builder name = Component.text().content(question.mark);
        for (String text : question.texts) {
            name.append(Component.translatable().key(text).fallback(""));
        }
        if (question.binding != null) {
            name.append(Component.keybind(question.binding));
        }
        ItemStack.Builder item = ItemStack.builder().type(ItemTypes.PAPER).amount(1);
        if (server >= Protocols.V1_20_5) {
            return item.component(ComponentTypes.CUSTOM_NAME, name.build()).build();
        }
        NBTCompound display = new NBTCompound();
        display.setTag("Name", new NBTString(AdventureSerializer.serializer().asJson(name.build())));
        NBTCompound tag = new NBTCompound();
        tag.setTag("display", display);
        return item.nbt(tag).build();
    }
}
