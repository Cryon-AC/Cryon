package com.rajozost.anticheat.spigot.menu;

import static com.rajozost.anticheat.spigot.menu.MenuItems.button;
import static com.rajozost.anticheat.spigot.menu.MenuItems.num;
import static com.rajozost.anticheat.spigot.menu.MenuItems.onOff;
import static com.rajozost.anticheat.spigot.menu.MenuItems.prefix;
import static com.rajozost.anticheat.spigot.menu.MenuItems.stat;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.check.RuleGroups;
import com.rajozost.anticheat.spigot.CheckService;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.EnumMap;
import java.util.Map;

/** Every check at once: strictness, on or off, alerts, the preset and reset. */
final class BulkPage {

    private static final int BULK_STRICT = 10;
    private static final int BULK_NORMAL = 12;
    private static final int BULK_MILD = 14;
    private static final int BULK_LENIENT = 16;
    private static final int BULK_ALL_ON = 19;
    private static final int BULK_ALL_OFF = 21;
    private static final int BULK_ALERTS_ON = 23;
    private static final int BULK_ALERTS_OFF = 25;
    private static final int BULK_RESET = 31;
    private static final int BULK_CLAUDE = 29;

    private final CheckService checks;

    BulkPage(CheckService checks) {
        this.checks = checks;
    }

    void render(Inventory inv) {
        inv.setItem(inv.getSize() - 1, button(Icon.BOOK, "All detections", "Actions here affect all "
                + Check.values().length + " checks and all their rules. Strictness changes threshold and"
                + " decay, not margin."
                + " Normal is the release's own value for every rule.", null));
        inv.setItem(BULK_STRICT, presetButton(Preset.STRICT, Icon.RED_WOOL));
        inv.setItem(BULK_NORMAL, presetButton(Preset.DEFAULT, Icon.YELLOW_WOOL));
        inv.setItem(BULK_MILD, presetButton(Preset.RELAXED, Icon.LIME_WOOL));
        inv.setItem(BULK_LENIENT, presetButton(Preset.LENIENT, Icon.WHITE_WOOL));
        inv.setItem(BULK_ALL_ON, button(Icon.LIME_DYE, "All checks on", "Turns all checks on.",
                "Click to turn on"));
        inv.setItem(BULK_ALL_OFF, button(Icon.GRAY_DYE, "All checks off", "Turns all checks off.",
                "Click to turn off"));
        inv.setItem(BULK_ALERTS_ON, button(Icon.PAPER, "All alerts on", "Chat alerts for all checks."
                + " Violations are always logged.", "Click to turn on"));
        inv.setItem(BULK_ALERTS_OFF, button(Icon.MAP, "All alerts off", "No chat alerts."
                + " Violations are still logged in violations.log.", "Click to turn off"));
        inv.setItem(BULK_RESET, button(Icon.LAVA_BUCKET, "Reset to default", "Sets threshold, decay"
                + " and margin for all checks back to default. On/off and alerts are kept.",
                "Shift-click to reset"));
        inv.setItem(BULK_CLAUDE, button(Icon.NETHER_STAR, ClaudeConfig.NAME, "The strictest config the corpus"
                + " allows (0 legit failures): Reach/Hitbox confirm after 2 hits and remember about 100 hits,"
                + " other checks"
                + " threshold 2.1 and 40 % decay. Advanced auto-ban (points, decay, combination) with escalation"
                + " 1 h, 1 day, 7 days, permanent. Cancel impossible hits and lag hits on. Auto-ban on/off is"
                + " not touched.",
                "Shift-click to apply"));
    }

    void click(Player player, int slot, ClickType click) {
        Map<CheckType, CheckSettings> changed = new EnumMap<>(CheckType.class);
        String message;
        switch (slot) {
            case BULK_STRICT:
            case BULK_NORMAL:
            case BULK_MILD:
            case BULK_LENIENT:
                Preset preset = slot == BULK_STRICT ? Preset.STRICT : slot == BULK_NORMAL ? Preset.DEFAULT
                        : slot == BULK_MILD ? Preset.RELAXED : Preset.LENIENT;
                for (CheckType type : CheckType.values()) {
                    changed.put(type, preset.apply(type, checks.rules().config().get(type)));
                }
                message = "All checks now have strictness " + ChatColor.AQUA + preset.label;
                break;
            case BULK_ALL_ON:
            case BULK_ALL_OFF:
                boolean enabled = slot == BULK_ALL_ON;
                for (CheckType type : CheckType.values()) {
                    changed.put(type, checks.rules().config().get(type).withEnabled(enabled));
                }
                message = "All checks are now " + onOff(enabled);
                break;
            case BULK_ALERTS_ON:
            case BULK_ALERTS_OFF:
                boolean alerts = slot == BULK_ALERTS_ON;
                for (CheckType type : CheckType.values()) {
                    changed.put(type, checks.rules().config().get(type).withAlerts(alerts));
                }
                message = "Alerts for all checks are now " + onOff(alerts);
                break;
            case BULK_CLAUDE:
                if (!click.isShiftClick()) {
                    player.sendMessage(prefix() + "Shift-click to apply " + ClaudeConfig.NAME + ".");
                    return;
                }
                checks.applyClaudeConfig(player.getName());
                player.sendMessage(prefix() + ClaudeConfig.NAME + " is applied. Auto-ban is "
                        + onOff(checks.settings().autoBan()) + ChatColor.WHITE + ".");
                return;
            case BULK_RESET:
                if (!click.isShiftClick()) {
                    player.sendMessage(prefix() + "Shift-click to reset all checks.");
                    return;
                }
                for (CheckType type : CheckType.values()) {
                    CheckSettings s = checks.rules().config().get(type);
                    CheckSettings d = CheckConfig.defaultSettings(type);
                    changed.put(type, new CheckSettings(s.enabled, s.alerts, d.threshold, d.decay, d.margin));
                }
                message = "All checks are reset to default";
                break;
            default:
                return;
        }
        checks.rules().updateAll(changed, player.getName());
        player.sendMessage(prefix() + message);
    }

    private ItemStack presetButton(Preset preset, Icon wool) {
        int count = 0;
        for (CheckType type : RuleGroups.leads()) {
            count += Preset.of(type, checks.rules().config().get(type)) == preset ? 1 : 0;
        }
        String threshold = preset == Preset.STRICT ? num(ClaudeConfig.THRESHOLD) + " for " + num(CheckSettings.DEFAULT.threshold)
                : num(preset.thresholdFactor) + "x";
        return button(wool, "All: " + preset.label, "Threshold " + threshold
                        + ", decay " + num(preset.decayFactor) + "x the rule's default.", "Click to apply",
                stat("Used by", count + "/" + RuleGroups.leads().size() + " rules"));
    }
}
