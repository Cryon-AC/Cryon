package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LateViaKillAuraTest {

    /** A hook the wrapper does not pass on is one the checks never hear of on a client named late. */
    @Test
    void passesOnEveryHook() {
        List<String> missing = new ArrayList<>();
        int hooks = 0;
        for (Method hook : KillAuraChecks.class.getDeclaredMethods()) {
            Class<?>[] args = hook.getParameterTypes();
            if (hook.isSynthetic() || !hook.getName().startsWith("on") || args.length == 0
                    || args[0] != PlayerContext.class) {
                continue;
            }
            hooks++;
            try {
                LateViaKillAura.class.getDeclaredMethod(hook.getName(), args);
            } catch (NoSuchMethodException e) {
                missing.add(hook.getName());
            }
        }
        assertTrue(hooks > 8, "hooks found: " + hooks);
        assertEquals(new ArrayList<String>(), missing);
    }
}
