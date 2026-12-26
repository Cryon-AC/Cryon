package com.rajozost.anticheat.spigot.menu;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.shield.ShieldOption;

/** What each Anti-ESP switch is called and does, and a rule's text. */
final class MenuTexts {

    /** A 1.9+ client (ViaVersion) is judged by the rule's version branch ({@code CheckRegistry.attachVia}). */
    static String ruleText(CheckType type) {
        return type.text() + " 1.9+ clients: judged with their version's rules.";
    }

    static String shieldName(ShieldOption option) {
        switch (option) {
            case HEALTH:
                return "Health";
            case EFFECTS:
                return "Effects";
            case EQUIPMENT:
                return "Equipment";
            case NAMES:
                return "Names";
            default:
                return option.key();
        }
    }

    static String shieldText(ShieldOption option) {
        switch (option) {
            case HEALTH:
                return "Fake health and absorption for other players.";
            case EFFECTS:
                return "Hide other players' potion effects.";
            case EQUIPMENT:
                return "Strip durability, amount and enchants from others' equipment (the glint stays).";
            case NAMES:
                return "Nametags and Teams modules see one shared fake name on everyone.";
            default:
                return option.description() + ".";
        }
    }

    private MenuTexts() {
    }
}
