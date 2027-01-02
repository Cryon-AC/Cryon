package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.chat.ChatTypes;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.adventure.AdventureSerializer;
import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.replay.clip.FightClip;
import com.rajozost.anticheat.replay.clip.Playhead;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

import java.util.Locale;

/** What {@code /cryon play} writes: the line above the hotbar, the flags as they fire and the buttons. */
final class PlaybackText {

    private static final String[][] BUTTONS = {
            {"Pause", "pause", "Stop the time, or let it run again"},
            {"Slow", "slow", "A quarter of the speed, or full speed again"},
            {"Again", "again", "From the start"},
            {"Eyes", "eyes", "See through the next player's eyes.\nOr click a player. Sneak to leave."},
            {"Leave", "stop", "Back to where you were"},
    };

    private PlaybackText() {
    }

    /** {@code -3.2 s | 11 clicks/s | ping 43 ms | Hit 2.87 blocks}. */
    static String bar(FightClip clip, Playhead at, int lastHit) {
        int frame = at.frame();
        StringBuilder m = new StringBuilder(96).append(ChatColor.AQUA)
                .append(String.format(Locale.ROOT, "%+.1f s", (frame - clip.focus) / (double) FightClip.FRAMES_PER_SECOND));
        separate(m).append(clip.clicksPerSecond(frame)).append(" clicks/s");
        if (clip.ping(frame) >= 0) {
            separate(m).append("ping ").append(clip.ping(frame)).append(" ms");
        }
        if (lastHit >= 0) {
            separate(m).append(hit(clip.hit(lastHit)));
        }
        if (at.atEnd()) {
            separate(m).append("The end");
        } else if (at.paused()) {
            separate(m).append("Paused");
        } else if (at.slow()) {
            separate(m).append("Slow");
        }
        return m.toString();
    }

    private static StringBuilder separate(StringBuilder m) {
        return m.append(ChatColor.GRAY).append(" | ").append(ChatColor.WHITE);
    }

    /** {@link FightClip#hit} in words. */
    static String hit(float reach) {
        if (reach < 0.0F) {
            return ChatColor.RED + String.format(Locale.ROOT, "Hit %.2f blocks away without aiming at the player", -reach);
        }
        return (reach > AttackResult.SURVIVAL_REACH ? ChatColor.RED : ChatColor.GREEN)
                + String.format(Locale.ROOT, "Hit from %.2f blocks", reach);
    }

    /** With the colour codes in the text: a 1.8 client shows only the bare text of a component there. */
    static void bar(User user, FightClip clip, Playhead at, int lastHit) {
        user.sendMessage(Component.text(bar(clip, at, lastHit)), ChatTypes.GAME_INFO);
    }

    static String flag(FightClip clip, FightClip.Flag flag) {
        return ChatTheme.PREFIX + ChatColor.AQUA + clip.player + ChatColor.WHITE + " flagged "
                + (flag.confirmed ? ChatColor.RED : ChatColor.GOLD) + Check.labelAndSign(flag.check) + ChatColor.WHITE + ": "
                + flag.detail;
    }

    static void flag(User user, FightClip clip, FightClip.Flag flag) {
        user.sendMessage(AdventureSerializer.fromLegacyFormat(flag(clip, flag)));
    }

    /** A replay was saved: {@code line}, with a button that opens it for those who may. */
    static void saved(Player to, String line, int number) {
        User user = to.hasPermission(Permissions.ADMIN) ? PacketEvents.getAPI().getPlayerManager().getUser(to) : null;
        if (user == null) {
            to.sendMessage(line);
            return;
        }
        user.sendMessage(Component.empty().append(AdventureSerializer.fromLegacyFormat(line + " "))
                .append(button("Play", "See the fight again. Only you see it.", "/cryon play " + number)));
    }

    static void buttons(User user, String title) {
        Component line = AdventureSerializer.fromLegacyFormat(ChatTheme.PREFIX + title + " ");
        for (String[] b : BUTTONS) {
            line = Component.empty().append(line).append(button(b[0], b[2], "/cryon play " + b[1]))
                    .append(Component.text(" "));
        }
        user.sendMessage(line);
    }

    /** {@code [label]}, which runs {@code command}. */
    static Component button(String label, String hover, String command) {
        return AlertText.component(ChatColor.DARK_AQUA + "[" + ChatColor.AQUA + label + ChatColor.DARK_AQUA + "]",
                ChatColor.WHITE + hover).clickEvent(ClickEvent.runCommand(command));
    }
}
