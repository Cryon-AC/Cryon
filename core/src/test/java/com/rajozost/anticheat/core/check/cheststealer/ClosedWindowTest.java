package com.rajozost.anticheat.core.check.cheststealer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ChestStealerF: clicks in windows that are open, on their way, closed and never opened. */
class ClosedWindowTest {

    private static final long MS = 1_000_000L;

    private final List<Violation> raised = new ArrayList<>();
    private PlayerContext ctx;
    private long now;
    private short sent;
    private short answered;

    @BeforeEach
    void setUp() {
        ctx = new PlayerContext(new UUID(0, 1), "test");
        ctx.addListeners(new ClosedWindowChecks(CheckConfig::defaults, raised::add));
        ctx.clientVersion(0, 47);
        ctx.serverJoinGame(0, 1);
    }

    /** The server opens window {@code id}, or closes the last one with 0, between two transactions. */
    private void server(int id) {
        now += MS;
        ctx.serverTransaction(now, 0, --sent, false);
        if (id > 0) {
            ctx.serverOpenWindow(now, id);
        } else {
            ctx.serverCloseWindow(now, 0);
        }
        ctx.serverTransaction(now, 0, --sent, false);
    }

    private void answerAll() {
        while (answered > sent) {
            now += MS;
            ctx.clientTransaction(now, 0, --answered, true);
        }
    }

    private void click(int id) {
        now += 50 * MS;
        ctx.clientWindowClick(now, id, 3, 0, 1);
    }

    private void close(int id) {
        now += MS;
        ctx.clientCloseWindow(now, id);
    }

    @Test
    void openWindowsPass() {
        for (int id = 1; id < 60; id++) {
            server(id);
            answerAll();
            click(id);
            click(0);
            close(id);
        }
        assertEquals(0, raised.size());
    }

    @Test
    void whatTheClientHasNotHandledYetPasses() {
        server(1);
        answerAll();
        // The server replaces and closes; the clicks were on their way.
        server(2);
        click(1);
        server(0);
        click(1);
        answerAll();
        // A window opened while the client closes the one before.
        server(3);
        answerAll();
        server(4);
        close(3);
        answerAll();
        click(4);
        assertEquals(0, raised.size());
    }

    @Test
    void aWindowFromBeforeThePluginSawThePlayerPasses() {
        click(7);
        click(7);
        close(7);
        assertEquals(0, raised.size());
    }

    @Test
    void moreWindowsThanPlacesPass() {
        for (int id = 1; id <= 12; id++) {
            server(id);
        }
        for (int id = 1; id <= 12; id++) {
            click(id);
        }
        answerAll();
        click(12);
        assertEquals(0, raised.size());
    }

    @Test
    void closedAndUnknownWindowsFail() {
        server(1);
        answerAll();
        close(1);
        click(1);
        click(1);
        assertEquals(1, raised.size());
        server(2);
        answerAll();
        server(0);
        answerAll();
        click(2);
        assertEquals(2, raised.size());
        assertTrue(raised.get(1).confirmed);
        assertEquals(CheckType.CHESTSTEALER_F, raised.get(1).check);
        click(55);
        assertEquals(3, raised.size());
    }
}
