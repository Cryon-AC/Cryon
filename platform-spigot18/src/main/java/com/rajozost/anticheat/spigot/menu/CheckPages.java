package com.rajozost.anticheat.spigot.menu;

import static com.rajozost.anticheat.spigot.menu.MenuItems.bullet;
import static com.rajozost.anticheat.spigot.menu.MenuItems.button;
import static com.rajozost.anticheat.spigot.menu.MenuItems.columns;
import static com.rajozost.anticheat.spigot.menu.MenuItems.glow;
import static com.rajozost.anticheat.spigot.menu.MenuItems.nav;
import static com.rajozost.anticheat.spigot.menu.MenuItems.num;
import static com.rajozost.anticheat.spigot.menu.MenuItems.onOff;
import static com.rajozost.anticheat.spigot.menu.MenuItems.prefix;
import static com.rajozost.anticheat.spigot.menu.MenuItems.stat;
import static com.rajozost.anticheat.spigot.menu.MenuItems.strictness;
import static com.rajozost.anticheat.spigot.menu.MenuItems.toggle;

import com.rajozost.anticheat.core.check.Mitigation;
import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.check.RuleGroups;
import com.rajozost.anticheat.core.shield.BehindWalls;
import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.spigot.CheckService;
import com.rajozost.anticheat.spigot.RuleSettings;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One check with its rules. */
final class CheckPages {

    /** Rules per check page and the bottom-row slots that turn its pages. */
    private static final int RULES_PER_PAGE = 9;
    private static final int RULES_PREVIOUS = 39;
    private static final int RULES_NEXT = 41;
    /** The whole check's own buttons, in the top row. */
    private static final int CHECK_ENABLED = 1;
    private static final int CHECK_ALERTS = 3;
    private static final int CHECK_MITIGATE = 5;
    private static final int CHECK_BAN_VL = 7;
    private static final int[] BAN_VLS = {0, 5, 10, 20, 40, 80};

    private final CheckService checks;
    private final ShownRules shown;

    CheckPages(CheckService checks, ShownRules shown) {
        this.checks = checks;
        this.shown = shown;
    }

    static void toggleCheck(CheckService checks, Player player, Check check) {
        boolean on = !checks.rules().enabled(check);
        checks.rules().setCheck(check, "enabled", on, player.getName());
        player.sendMessage(prefix() + check.label() + " is now " + onOff(on));
    }

    static String counts(CheckService checks, CheckType type) {
        return ChatColor.GOLD.toString() + checks.failedCount(type) + ChatColor.GRAY + " failed, " + ChatColor.RED
                + checks.confirmedCount(type) + ChatColor.GRAY + " confirmed";
    }

    private static ItemStack turn(String name, int page, int pages, CheckType first) {
        return nav(Icon.BLUE_STAINED_GLASS, name, "Page " + page + " of " + pages + ": " + Check.rule(first) + " ...");
    }

    void renderCheck(Inventory inv, Page page) {
        List<CheckType> all = shown.of(page.check);
        List<CheckType> types = rulePage(page);
        CheckConfig cfg = checks.rules().config();
        renderWhole(inv, page.check);
        inv.setItem(inv.getSize() - 1, button(Category.icon(page.check), page.check.label(), page.check.text()
                + " Its rules, one per column, judge on their own; an alert names the rule in brackets."
                + CategoryPages.unusedHere(shown.hidden(page.check)), null));
        int pages = (all.size() + RULES_PER_PAGE - 1) / RULES_PER_PAGE;
        int current = page.offset / RULES_PER_PAGE + 1;
        if (current > 1) {
            inv.setItem(RULES_PREVIOUS, turn("Previous page", current - 1, pages,
                    all.get(page.offset - RULES_PER_PAGE)));
        }
        if (current < pages) {
            inv.setItem(RULES_NEXT, turn("Next page", current + 1, pages, all.get(page.offset + RULES_PER_PAGE)));
        }
        int[] columns = columns(types.size());
        for (int i = 0; i < columns.length; i++) {
            CheckType type = types.get(i);
            CheckSettings s = cfg.get(type);
            Preset preset = Preset.of(type, s);
            Preset next = Preset.next(type, s);
            inv.setItem(9 + columns[i], glow(button(Icon.block(s.enabled), Check.label(type),
                    MenuTexts.ruleText(type, shown.signs(type)), null,
                    stat("Status", onOff(s.enabled)),
                    stat("Strictness", strictness(preset) + ChatColor.WHITE + " " + (preset != null ? preset.label
                            : sameSettings(s, ClaudeConfig.settings(type)) ? ClaudeConfig.NAME : "Custom")),
                    stat("Threshold", num(s.threshold)),
                    stat("Decay", num(s.decay)),
                    stat("Margin", num(s.margin)),
                    stat("Ban-VL", banVl(checks.rules().banRules().banVl(type))),
                    stat("Ban-point", num(checks.rules().banRules().weight(type))),
                    ChatColor.GRAY + "Since start: " + counts(checks, type),
                    "",
                    bullet("Click: turn " + (s.enabled ? "off" : "on")),
                    bullet("Shift-click: strictness " + next.label),
                    bullet("Right-click: ban VL "
                            + banVl(nextBanVl(checks.rules().banRules().banVl(type))))), s.enabled));
            inv.setItem(18 + columns[i], toggle("Alerts", s.alerts, Check.label(type)));
            Mitigation kind = mitigation(type);
            if (kind == Mitigation.NONE) {
                inv.setItem(27 + columns[i], button(Icon.GRAY_DYE, "Mitigation", "Nothing to cancel for"
                        + " this check; only alerts and auto-ban.", null, ChatColor.GRAY + Check.label(type)));
            } else {
                boolean on = mitigates(type);
                inv.setItem(27 + columns[i], glow(button(Icon.toggle(on),
                        kind == Mitigation.HITS ? "Cancel hits"
                                : kind == Mitigation.FALL_DAMAGE ? "Give fall damage" : "Setback",
                        kind == Mitigation.HITS ? "On confirmed cheating, the player's hits are dropped for "
                                + checks.settings().cancelHitsMillis() + " ms."
                                : kind == Mitigation.FALL_DAMAGE ? "A fall with NoFall deals the fall damage"
                                + " 1.8.9 would deal for the real fall, once the physics engine sees the landing."
                                : "On confirmed cheating, the player is set back to the last safe position.",
                        "Click to turn " + (on ? "off" : "on"), stat("Status", onOff(on)),
                        ChatColor.GRAY + Check.label(type)), on));
            }
        }
    }

    void clickCheck(Player player, Page page, int slot, ClickType click) {
        if (clickWhole(player, page.check, slot, click)) {
            return;
        }
        int total = shown.of(page.check).size();
        if (slot == RULES_PREVIOUS && page.offset >= RULES_PER_PAGE) {
            page.offset -= RULES_PER_PAGE;
            return;
        }
        if (slot == RULES_NEXT && page.offset + RULES_PER_PAGE < total) {
            page.offset += RULES_PER_PAGE;
            return;
        }
        if (slot >= 36) {
            return;
        }
        List<CheckType> types = rulePage(page);
        int[] columns = columns(types.size());
        int index = -1;
        for (int i = 0; i < columns.length; i++) {
            if (columns[i] == slot % 9) {
                index = i;
            }
        }
        if (index < 0) {
            return;
        }
        CheckType type = types.get(index);
        CheckSettings s = checks.rules().config().get(type);
        switch (slot / 9) {
            case 1:
                if (click.isRightClick() && !click.isShiftClick()) {
                    int vl = nextBanVl(checks.rules().banRules().banVl(type));
                    checks.rules().setBanVl(type, vl, player.getName());
                    player.sendMessage(prefix() + Check.label(type) + " ban-VL " + ChatColor.AQUA + banVl(vl));
                } else if (click.isShiftClick()) {
                    Preset next = Preset.next(type, s);
                    setStrictness(type, next, player.getName());
                    player.sendMessage(prefix() + Check.label(type) + " strictness " + ChatColor.AQUA + next.label
                            + ChatColor.WHITE + " (threshold " + num(next.threshold(type)) + ", decay "
                            + num(next.decay(type)) + ")");
                } else {
                    checks.rules().setEnabled(type, !s.enabled, player.getName());
                    player.sendMessage(prefix() + Check.label(type) + " is now " + onOff(!s.enabled));
                }
                break;
            case 2:
                checks.rules().setAlerts(type, !s.alerts, player.getName());
                player.sendMessage(prefix() + Check.label(type) + " alerts " + onOff(!s.alerts));
                break;
            case 3:
                if (mitigation(type) != Mitigation.NONE) {
                    boolean mitigate = !mitigates(type);
                    checks.rules().setMitigate(type, mitigate, player.getName());
                    player.sendMessage(prefix() + Check.label(type) + " mitigation " + onOff(mitigate));
                }
                break;
            default:
                break;
        }
    }

    /** The rule and its further signs, each from its own default. */
    private void setStrictness(CheckType rule, Preset preset, String actor) {
        CheckConfig now = checks.rules().config();
        Map<CheckType, CheckSettings> changed = new EnumMap<>(CheckType.class);
        changed.put(rule, preset.apply(rule, now.get(rule)));
        for (CheckType sign : RuleGroups.others(rule)) {
            changed.put(sign, preset.apply(sign, now.get(sign)));
        }
        checks.rules().updateAll(changed, actor);
    }

    /** What the rule can do to a player, by itself or by one of its signs. */
    private static Mitigation mitigation(CheckType rule) {
        Mitigation kind = rule.rule().mitigation;
        for (CheckType sign : RuleGroups.others(rule)) {
            kind = kind == Mitigation.NONE ? sign.rule().mitigation : kind;
        }
        return kind;
    }

    private boolean mitigates(CheckType rule) {
        boolean on = acts(rule);
        for (CheckType sign : RuleGroups.others(rule)) {
            on |= acts(sign);
        }
        return on;
    }

    private boolean acts(CheckType type) {
        return type.rule().mitigation != Mitigation.NONE && checks.rules().punishments().mitigate(type);
    }

    /** The four buttons that act on every rule of the check. */
    private void renderWhole(Inventory inv, Check check) {
        boolean on = checks.rules().enabled(check);
        inv.setItem(CHECK_ENABLED, glow(button(Icon.block(on), check.label(), "The whole check. A"
                        + " rule turned off below stays off when the check is on.", "Click to turn "
                                + (on ? "off" : "on"),
                stat("Status", onOff(on)), stat("Rules on", shown.on(check) + "/" + shown.of(check).size())), on));
        boolean alerts = anyAlerts(check);
        inv.setItem(CHECK_ALERTS, toggle("All alerts", alerts, check.label()));
        if (mitigates(check)) {
            boolean mitigate = anyMitigate(check);
            inv.setItem(CHECK_MITIGATE, toggle("All mitigation", mitigate, check.label()));
        }
        int vl = sharedBanVl(check);
        inv.setItem(CHECK_BAN_VL, vl == -2
                ? button(Icon.BARRIER, "Ban VL", "No rule of this check bans by default. Set one per"
                        + " rule below.",
                        null)
                : button(Icon.BARRIER, "Ban VL", "Confirmed flags before auto-ban, for every rule of this check"
                        + " that can ban.", null, stat("Now", vl == -1 ? "set per rule" : banVl(vl)), "",
                        bullet("Click: " + banVl(nextBanVl(Math.max(0, vl)))),
                        bullet("Shift-click: default per rule")));
    }

    /** A click on one of the buttons for the whole check; false if {@code slot} is not one. */
    private boolean clickWhole(Player player, Check check, int slot, ClickType click) {
        switch (slot) {
            case CHECK_ENABLED:
                toggleCheck(checks, player, check);
                return true;
            case CHECK_ALERTS:
                boolean alerts = !anyAlerts(check);
                checks.rules().setCheck(check, "alerts", alerts, player.getName());
                player.sendMessage(prefix() + check.label() + " alerts " + onOff(alerts));
                return true;
            case CHECK_MITIGATE:
                if (mitigates(check)) {
                    boolean mitigate = !anyMitigate(check);
                    checks.rules().setCheck(check, "mitigate", mitigate, player.getName());
                    player.sendMessage(prefix() + check.label() + " mitigation " + onOff(anyMitigate(check)));
                }
                return true;
            case CHECK_BAN_VL:
                int vl = sharedBanVl(check);
                if (vl != -2) {
                    Integer next = click.isShiftClick() ? null : (Integer) nextBanVl(Math.max(0, vl));
                    checks.rules().setCheck(check, "ban-vl", next, player.getName());
                    player.sendMessage(prefix() + check.label() + " ban-VL " + ChatColor.AQUA
                            + (next == null ? "default per rule" : banVl(next)));
                }
                return true;
            default:
                return false;
        }
    }

    /** The rules on this check page. */
    private List<CheckType> rulePage(Page page) {
        List<CheckType> all = shown.of(page.check);
        int from = Math.max(0, Math.min(page.offset, all.size() - 1));
        return all.subList(from, Math.min(all.size(), from + RULES_PER_PAGE));
    }

    private boolean anyAlerts(Check check) {
        for (CheckType rule : shown.of(check)) {
            if (checks.rules().config().get(rule).alerts) {
                return true;
            }
        }
        return false;
    }

    private boolean mitigates(Check check) {
        for (CheckType rule : shown.of(check)) {
            if (mitigation(rule) != Mitigation.NONE) {
                return true;
            }
        }
        return false;
    }

    private boolean anyMitigate(Check check) {
        for (CheckType rule : shown.of(check)) {
            if (mitigates(rule)) {
                return true;
            }
        }
        return false;
    }

    /** The ban VL the rules that can ban share; -1 if they differ, -2 if none of them bans by default. */
    private int sharedBanVl(Check check) {
        int shared = -2;
        for (CheckType rule : shown.of(check)) {
            if (RuleSettings.bansByDefault(rule)) {
                int vl = checks.rules().banRules().banVl(rule);
                shared = shared == -2 || shared == vl ? vl : -1;
            }
        }
        return shared;
    }

    private static boolean sameSettings(CheckSettings a, CheckSettings b) {
        return Math.abs(a.threshold - b.threshold) < 1e-9 && Math.abs(a.decay - b.decay) < 1e-9
                && Math.abs(a.margin - b.margin) < 1e-9;
    }

    private static int nextBanVl(int current) {
        for (int v : BAN_VLS) {
            if (v > current) {
                return v;
            }
        }
        return BAN_VLS[0];
    }

    private static String banVl(int vl) {
        return vl == 0 ? "never" : String.valueOf(vl);
    }
}
