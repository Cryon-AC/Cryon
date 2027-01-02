package com.rajozost.anticheat.core.check;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Rules that moved to another family. Their former IDs stay in old histories, traces, ban waves and config files, so
 * every lookup still finds the rule; a former ID is never given to a new one.
 */
public final class RenamedRules {

    /** Former ID to the rule it is now. */
    public static final Map<String, CheckType> FORMER;

    static {
        Map<String, CheckType> former = new LinkedHashMap<>();
        former.put("KillAuraE", CheckType.AUTOBLOCK_C);
        former.put("KillAuraJ", CheckType.AUTOBLOCK_D);
        former.put("KillAuraI", CheckType.TRIGGERBOT_A);
        former.put("KillAuraO", CheckType.TRIGGERBOT_B);
        former.put("KillAuraP", CheckType.TRIGGERBOT_C);
        FORMER = Collections.unmodifiableMap(former);
    }

    private RenamedRules() {
    }

    /** Case-insensitive; null if no rule ever had it. */
    static CheckType byFormerId(String id) {
        for (Map.Entry<String, CheckType> e : FORMER.entrySet()) {
            if (e.getKey().equalsIgnoreCase(id)) {
                return e.getValue();
            }
        }
        return null;
    }
}
