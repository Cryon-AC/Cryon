package com.rajozost.anticheat.spigot.menu;

import static com.rajozost.anticheat.spigot.menu.MenuItems.bullet;
import static com.rajozost.anticheat.spigot.menu.MenuItems.button;
import static com.rajozost.anticheat.spigot.menu.MenuItems.glow;
import static com.rajozost.anticheat.spigot.menu.MenuItems.onOff;
import static com.rajozost.anticheat.spigot.menu.MenuItems.prefix;
import static com.rajozost.anticheat.spigot.menu.MenuItems.stat;

import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.spigot.CheckService;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;

import java.util.ArrayList;
import java.util.List;

/** The Anti-ESP switches. */
final class ShieldPage {

    private static final int SHIELD_FIRST = 19;

    private final CheckMenu menu;
    private final CheckService checks;

    ShieldPage(CheckMenu menu, CheckService checks) {
        this.menu = menu;
        this.checks = checks;
    }

    void render(Inventory inv) {
        inv.setItem(inv.getSize() - 1, button(Material.BOOK, 0, Category.SHIELD_TILE, "The server sends fake"
                + " or empty values about"
                + " other players, so ESP cheats cannot read them.", null));
        ShieldOption[] options = ShieldOption.values();
        for (int i = 0; i < options.length && i < 7; i++) {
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
            }
            extra.add("");
            extra.add(bullet("Click to turn " + (on ? "off" : "on")));
            inv.setItem(SHIELD_FIRST + i, glow(button(Material.INK_SACK, on ? 10 : 1, MenuTexts.shieldName(option),
                    MenuTexts.shieldText(option), null, extra.toArray(new String[0])), on));
        }
    }

    void click(Player player, int slot) {
        int index = slot - SHIELD_FIRST;
        ShieldOption[] options = ShieldOption.values();
        if (index < 0 || index >= options.length || index >= 7) {
            return;
        }
        ShieldOption option = options[index];
        boolean value = !checks.settings().shield().get(option);
        checks.settings().setShield(option, value, player.getName());
        player.sendMessage(prefix() + "Anti-ESP " + MenuTexts.shieldName(option) + " " + onOff(value)
                + (option == ShieldOption.NAMES ? ChatColor.WHITE + " (for players who join from now on)" : ""));
    }
}
