package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CorpusTest#run} hears what the plugin hears: every check it wires is on the list of every listener interface it
 * implements, as {@code Session.register} puts it there. A check that misses a list judges less in the corpus, the
 * simulator, the red team and the fuzzer than on a server, and nothing else would show it.
 */
class ReplayWiringTest {

    @Test
    void everyCheckIsOnEveryListItImplements() throws Exception {
        ByteArrayOutputStream trace = new ByteArrayOutputStream();
        try (TraceWriter w = new TraceWriter(trace, "sim", new UUID(1, 2), "wiring")) {
            w.serverJoinGame(1L, 1);
        }
        PlayerContext[] replayed = new PlayerContext[1];
        CorpusTest.run("", "wiring", () -> new ByteArrayInputStream(trace.toByteArray()), "legit", "-",
                CheckConfig::defaults, new CorpusTest.Probe() {
                    @Override
                    public void onViolation(Violation v) {
                    }

                    @Override
                    public ConnectionEvents tap() {
                        return new NoOpConnectionEvents();
                    }

                    @Override
                    public void attach(PlayerContext ctx) {
                        replayed[0] = ctx;
                    }

                    @Override
                    public void summary(String line) {
                    }
                });
        Map<Class<?>, Collection<?>> lists = lists(replayed[0]);
        Set<Object> checks = new LinkedHashSet<>();
        for (Collection<?> list : lists.values()) {
            for (Object listener : list) {
                if (listener.getClass().getName().startsWith("com.rajozost.anticheat.core.check.")) {
                    checks.add(listener);
                }
            }
        }
        assertTrue(checks.size() > 10, "only " + checks.size() + " checks found");
        Set<String> missing = new TreeSet<>();
        for (Object check : checks) {
            lists.forEach((type, list) -> {
                if (type.isInstance(check) && !list.contains(check)) {
                    missing.add(check.getClass().getSimpleName() + " is not on the " + type.getSimpleName() + " list");
                }
            });
        }
        assertEquals("[]", missing.toString(), "wire it with ctx.addListeners");
    }

    /** The listener lists of {@code ctx} by the interface they hold ({@code ContextListeners}). */
    private static Map<Class<?>, Collection<?>> lists(PlayerContext ctx) throws ReflectiveOperationException {
        Field field = PlayerContext.class.getDeclaredField("listeners");
        field.setAccessible(true);
        Object listeners = field.get(ctx);
        Map<Class<?>, Collection<?>> out = new LinkedHashMap<>();
        for (Field list : listeners.getClass().getDeclaredFields()) {
            if (list.getType() == CopyOnWriteArrayList.class) {
                list.setAccessible(true);
                out.put((Class<?>) ((ParameterizedType) list.getGenericType()).getActualTypeArguments()[0],
                        (Collection<?>) list.get(listeners));
            }
        }
        assertTrue(out.size() > 15, "the listener lists moved");
        return out;
    }
}
