package com.rajozost.anticheat.spigot.menu;

import static com.rajozost.anticheat.spigot.menu.MenuItems.bullet;
import static com.rajozost.anticheat.spigot.menu.MenuItems.button;
import static com.rajozost.anticheat.spigot.menu.MenuItems.glow;
import static com.rajozost.anticheat.spigot.menu.MenuItems.onOff;
import static com.rajozost.anticheat.spigot.menu.MenuItems.prefix;
import static com.rajozost.anticheat.spigot.menu.MenuItems.stat;

import com.rajozost.anticheat.core.shield.BehindWalls;
import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.spigot.CheckService;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;

import java.util.ArrayList;
import java.util.List;

/** The Anti-ESP switches. */
final class ShieldPage {

    private static final int SHIELD_FIRST = 19;
    private static final int WALLS = SHIELD_FIRST + 6;

    private final CheckService checks;

    ShieldPage(CheckService checks) {
        this.checks = checks;
    }

    void render(Inventory inv) {
        inv.setItem(inv.getSize() - 1, button(Icon.BOOK, Category.SHIELD_TILE, "The server sends fake"
                + " or empty values about"
                + " other players, so ESP cheats cannot read them.", null));
        ShieldOption[] options = ShieldOption.values();
        for (int i = 0; i < options.length && SHIELD_FIRST + i < WALLS; i++) {
            ShieldOption option = options[i];
            boolean on = checks.settings().shield().get(option);
            List<String> extra = new ArrayList<>();
            extra.add(stat("Status", onOff(on)));
            extra.add(ChatColor.GRAY + "anti-esp." + option.key() + " (default " + (option.defaultValue()
                    ? "on" : "off") + ")");
            if (option == ShieldOption.NAMES) {
                extra.add(ChatColor.RED + "Applies to players who join afterwards.");
                extra.add(ChatColor.GRAY + "Cheats see " + checks.settings().shield().fakeName() + " on everyone;");
                extra.add(ChatColor.GRAY + "legit players see the real name.");
                extra.add(ChatColor.GRAY + "Only on a 1.8.8 server; newer ones show the names.");
            }
            extra.add("");
            extra.add(bullet("Click to turn " + (on ? "off" : "on")));
            inv.setItem(SHIELD_FIRST + i, glow(button(Icon.toggle(on), MenuTexts.shieldName(option),
                    MenuTexts.shieldText(option), null, extra.toArray(new String[0])), on));
        }
        renderWalls(inv);
    }

    private void renderWalls(Inventory inv) {
        BehindWalls now = checks.settings().shield().behindWalls();
        inv.setItem(WALLS, glow(button(Icon.toggle(now != BehindWalls.OFF), "Behind walls", now.description()
                        + " (only on a 1.8.8 server).", null, stat("Status", now.key()),
                ChatColor.GRAY + "anti-esp." + BehindWalls.KEY + " (default " + BehindWalls.DEFAULT.key() + ")", "",
                bullet("Click for " + now.next().key())), now != BehindWalls.OFF));
    }

    void click(Player player, int slot) {
        if (slot == WALLS) {
            BehindWalls next = checks.settings().shield().behindWalls().next();
            checks.settings().setBehindWalls(next, player.getName());
            player.sendMessage(prefix() + "Anti-ESP behind walls: " + next.key());
            return;
        }
        int index = slot - SHIELD_FIRST;
        ShieldOption[] options = ShieldOption.values();
        if (index < 0 || index >= options.length || slot >= WALLS) {
            return;
        }
        ShieldOption option = options[index];
        boolean value = !checks.settings().shield().get(option);
        checks.settings().setShield(option, value, player.getName());
        player.sendMessage(prefix() + "Anti-ESP " + MenuTexts.shieldName(option) + " " + onOff(value)
                + (option == ShieldOption.NAMES ? ChatColor.WHITE + " (for players who join from now on)" : ""));
    }
}
