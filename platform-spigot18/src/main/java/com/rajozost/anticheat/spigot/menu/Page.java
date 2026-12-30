package com.rajozost.anticheat.spigot.menu;

import com.rajozost.anticheat.core.check.Check;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** One open page: what it shows. The inventory's holder, so no other plugin takes it for a chest. */
final class Page implements InventoryHolder {

    enum Kind { MAIN, DETECTIONS, CATEGORY, BULK, CHECK, SETTINGS, SECTION, SHIELD }

    final Kind kind;
    /** CHECK: the check whose rules are shown. */
    final Check check;
    /** CATEGORY: the category shown. */
    final Category category;
    /** SECTION: the settings group shown. */
    SettingsPages.Section section;
    Inventory inventory;
    /** CHECK: index of the first rule shown (a check with more than nine rules has several pages). */
    int offset;

    Page(Kind kind, Check check) {
        this(kind, check, null);
    }

    Page(Kind kind, Check check, Category category) {
        this.kind = kind;
        this.check = check;
        this.category = category;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
