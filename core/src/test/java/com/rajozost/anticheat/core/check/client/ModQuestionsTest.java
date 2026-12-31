package com.rajozost.anticheat.core.check.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** ClientJ: when a client is asked for forbidden mods, and what its answers say. */
class ModQuestionsTest {

    private static final String METEOR = "key.meteor-client.open-gui";
    private static final UnaryOperator<String> HONEST = key -> "";

    private static final int BINDINGS = (int) ClientRules.DEFAULT_MOD_TEXTS.stream()
            .filter(t -> t.contains("=" + ModQuestions.BINDING)).count();
    /** The key a binding is on, of a client without any of them: its name. */
    private UnaryOperator<String> bindings = name -> name;
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private ClientRules rules = ClientRules.DEFAULTS;
    private ClientChecks checks;
    private long now;
    private float yaw;
    private double x;

    private void join(int protocol, String brand) {
        checks = ClientChecks.onModernServer(CheckConfig::defaults, () -> rules, raised::add, protocol, false);
        ctx.addTickListener(checks);
        byte[] text = (" " + brand).getBytes(StandardCharsets.UTF_8);
        text[0] = (byte) brand.length();
        checks.onPluginMessage(ctx, ClientChecks.BRAND, text);
        ctx.clientFlying(now, true, x, 64, 0, true, 0F, 0F, true);
    }

    private List<ModQuestion> tick(double step, float turn) {
        now += 50_000_000L;
        x += step;
        yaw += turn;
        ctx.clientFlying(now, step != 0.0D, x, 64, 0, turn != 0F, yaw, 0F, true);
        return checks.takeModQuestions();
    }

    /** Stands still, then turns. */
    private List<ModQuestion> calmTurn() {
        for (int i = 0; i < ModQuestions.CALM_TICKS; i++) {
            assertTrue(tick(0, 0F).isEmpty());
        }
        assertTrue(tick(0, 3F).isEmpty(), "one turn may be a teleport's");
        return tick(0, 3F);
    }

    /** The client's side: writes each name out, as much as the field holds. */
    private void answer(List<ModQuestion> questions, UnaryOperator<String> language) {
        for (ModQuestion q : questions) {
            StringBuilder name = new StringBuilder(q.mark);
            q.texts.forEach(key -> name.append(language.apply(key)));
            name.append(q.binding == null ? "" : bindings.apply(q.binding));
            assertTrue(checks.onItemName(ctx, name.substring(0, Math.min(name.length(), ModQuestions.FIELD))));
        }
    }

    private void neverAsked() {
        for (int i = 0; i < 3; i++) {
            assertTrue(calmTurn().isEmpty());
        }
    }

    @Test
    void aClientWithoutThemIsAskedOnce() {
        join(Protocols.V1_21_11, "fabric");
        List<ModQuestion> all = calmTurn();
        assertEquals(1 + BINDINGS, all.size());
        assertEquals(ClientRules.DEFAULT_MOD_TEXTS.size() - BINDINGS, all.get(0).texts.size());
        assertTrue(checks.summary().contains("forbidden mods: not answered"), checks.summary());
        answer(all, HONEST);
        assertTrue(checks.summary().contains("forbidden mods: none"), checks.summary());
        neverAsked();
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void aForbiddenModIsNamed() {
        join(Protocols.V1_21_11, "fabric");
        UnaryOperator<String> meteor = key -> key.equals(METEOR) ? "Open GUI" : "";
        answer(calmTurn(), meteor);
        assertTrue(raised.isEmpty(), "the first answer may be anything");
        List<ModQuestion> each = calmTurn();
        assertEquals(ClientRules.DEFAULT_MOD_TEXTS.size() + 2, each.size());
        answer(each, meteor);
        assertEquals(CheckType.CLIENT_J, raised.get(0).check);
        assertEquals(1, raised.stream().filter(v -> v.check == CheckType.CLIENT_J).count());
        assertTrue(raised.get(0).detail.contains("Meteor Client"), raised.get(0).detail);
        assertTrue(checks.summary().contains("forbidden mods: Meteor Client"), checks.summary());
        neverAsked();
    }

    @Test
    void aModWithoutTextsIsNamedByItsKeyBinding() {
        join(Protocols.V1_21_11, "fabric");
        bindings = name -> name.equals("Restore Screen") ? "V" : name;
        answer(calmTurn(), HONEST);
        assertTrue(raised.isEmpty(), raised.toString());
        answer(calmTurn(), HONEST);
        assertEquals(1, raised.stream().filter(v -> v.check == CheckType.CLIENT_J).count());
        assertTrue(raised.get(0).detail.contains("UI Utils (a key is bound to 'Restore Screen')"), raised.get(0).detail);
        neverAsked();
    }

    @Test
    void aClientWithAKeyForEveryBindingHasNone() {
        join(Protocols.V1_21_11, "fabric");
        bindings = name -> "V";
        answer(calmTurn(), HONEST);
        answer(calmTurn(), HONEST);
        assertTrue(raised.isEmpty(), raised.toString());
        assertTrue(checks.summary().contains("forbidden mods: none"), checks.summary());
    }

    @Test
    void aClientThatHidesItsTextsOrMakesThemUpHasNone() {
        for (UnaryOperator<String> language : Arrays.<UnaryOperator<String>>asList(
                key -> key, key -> "?", key -> " ")) {
            join(Protocols.V1_21_11, "fabric");
            answer(calmTurn(), language);
            answer(calmTurn(), language);
            assertTrue(raised.isEmpty(), raised.toString());
            assertTrue(checks.summary().contains("forbidden mods: none"), checks.summary());
        }
    }

    @Test
    void aPlayerWhoDoesAnythingIsLeftAlone() {
        join(Protocols.V1_21_11, "vanilla");
        for (int i = 0; i < 100; i++) {
            assertTrue(tick(0.1D, 3F).isEmpty(), "walks");
        }
        for (int i = 0; i < 100; i++) {
            assertTrue(tick(0, 0F).isEmpty(), "may have a screen open");
        }
        for (int i = 0; i < 100; i++) {
            ctx.clientSwing(now);
            assertTrue(tick(0, 3F).isEmpty(), "clicks");
        }
        ctx.serverOpenWindow(now, 3);
        for (int i = 0; i < 100; i++) {
            assertTrue(tick(0, 3F).isEmpty(), "a window is on its way");
        }
    }

    @Test
    void whoIsNotAsked() {
        join(Protocols.V1_19_4 - 1, "fabric");
        neverAsked();
        join(Protocols.V1_21_11, "Geyser");
        neverAsked();
        rules = ClientRules.DEFAULTS.withoutQuestions();
        join(Protocols.V1_21_11, "fabric");
        neverAsked();
    }

    @Test
    void anItemTheClientNamesItselfGoesToTheServer() {
        join(Protocols.V1_21_11, "vanilla");
        assertFalse(checks.onItemName(ctx, "Excalibur"));
        calmTurn();
        assertFalse(checks.onItemName(ctx, "Excalibur"));
        assertFalse(checks.onItemName(ctx, ""));
    }
}
