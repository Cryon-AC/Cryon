package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.self.InputKeys;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a 1.21.2+ client cannot do with a screen open (BadPacketsH: the drop key, another hotbar slot) and around a close
 * (PacketOrderD: its own inventory again in the same tick). The client is {@code Minecraft.runTick}: the server's packets
 * and the mouse and keys of a frame, then the tick.
 */
class OpenScreenTest {

    private static final long TICK = 50_000_000L;
    private static final int NONE = -1;
    private static final int OWN = 0;

    private static final class Client {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final List<String> raised = new ArrayList<>();
        final PacketOrderChecks order = new PacketOrderChecks(CheckConfig::defaults, v -> raised.add(v.detail));
        final BadPacketsChecks bad = new BadPacketsChecks(CheckConfig::defaults, v -> raised.add(v.detail));
        /** What the server has written, and the tick in which it arrives. */
        final ArrayDeque<Runnable> way = new ArrayDeque<>();
        final ArrayDeque<Integer> due = new ArrayDeque<>();
        long now = TICK;
        int tick;
        int delay;
        short transaction = -1;
        double x;
        int screen = NONE;
        int selected;
        int carried;

        Client(int protocol, int delay) {
            this.delay = delay;
            ctx.addListeners(order);
            ctx.addListeners(bad);
            ctx.clientVersion(0, protocol);
            ctx.serverVersion(0, 774);
            ctx.clientTickEnd(0);
            ctx.clientInput(0, InputKeys.STATE);
            ctx.serverJoinGame(0, 1);
            for (int i = 0; i < 20; i++) {
                frame();
                tick();
            }
        }

        /** The server's tick, written behind {@code packet}. */
        void server(Runnable write, Runnable packet) {
            write.run();
            short id = transaction--;
            ctx.serverTransaction(now, 0, id, false);
            way.add(() -> {
                packet.run();
                ctx.clientTransaction(now, 0, id, true);
            });
            due.add(Math.max(tick + delay, due.isEmpty() ? 0 : due.peekLast()));
        }

        void selects(int slot) {
            server(() -> ctx.serverHeldItemChange(now, slot), () -> selected = slot);
        }

        void opens(int window) {
            server(() -> ctx.serverOpenWindow(now, window), () -> screen = window);
        }

        void closes() {
            server(() -> ctx.serverCloseWindow(now, 1), () -> screen = NONE);
        }

        void frame() {
            server(() -> { }, () -> { });
            while (!way.isEmpty() && due.peek() <= tick) {
                due.poll();
                way.poll().run();
            }
        }

        /** The mouse and the keys on a screen, between two ticks. */
        void click() {
            ctx.clientWindowClick(now, screen, 20, 0, 0);
        }

        void close() {
            ctx.clientCloseWindow(now, screen);
            screen = NONE;
        }

        void sync() {
            if (selected != carried) {
                carried = selected;
                ctx.clientHeldItemChange(now, selected);
            }
        }

        void drop() {
            ctx.clientDigging(now, ConnectionEvents.DIG_DROP_ITEM);
        }

        /** A glide, the key of a horse's inventory or a right click on an entity. */
        void world(int kind) {
            if (kind == 0) {
                ctx.clientEntityAction(now, ConnectionEvents.ACTION_START_GLIDING);
            } else if (kind == 1) {
                ctx.clientEntityAction(now, ConnectionEvents.ACTION_OPEN_HORSE_INVENTORY);
            } else {
                ctx.clientInteractEntity(now, 7, false, 0.0F, 0.0F, 0.0F);
            }
        }

        /** {@code keys}: what {@code handleKeybinds} does without a screen. */
        void tick(Runnable... keys) {
            sync();
            if (screen == NONE) {
                for (Runnable key : keys) {
                    key.run();
                }
            }
            x += 0.1D;
            ctx.clientFlying(now, true, x, 64.0D, 0.5D, true, (float) x, 10.0F, true);
            ctx.clientTickDone(now);
            now += TICK;
            tick++;
        }

        void next() {
            tick();
            frame();
        }

        /** Its own inventory, proven by a click. */
        void inventory() {
            tick(() -> screen = OWN);
            frame();
            click();
        }

        long h() {
            return bad.failures(CheckType.BADPACKETS_H);
        }

        long d() {
            return order.failures(CheckType.PACKETORDER_D);
        }
    }

    /** Slot keys and the wheel up to the moment a screen opens, drops, clicks and closes, and a server that does the same. */
    @Test
    void aHandPasses() {
        int slots = 0;
        for (int seed = 0; seed < 40; seed++) {
            Random r = new Random(seed);
            Client c = new Client(768 + seed % 12, seed % 5);
            for (int i = 0; i < 5_000; i++) {
                int happens = r.nextInt(60);
                if (happens < 3) {
                    c.selects(r.nextInt(9));
                } else if (happens == 3) {
                    c.opens(1 + r.nextInt(50));
                } else if (happens == 4) {
                    c.closes();
                }
                if (r.nextInt(8) == 0) {
                    c.delay = r.nextInt(6);
                }
                c.frame();
                for (int input = r.nextInt(4); input > 0; input--) {
                    if (c.screen == NONE) {
                        c.selected = r.nextInt(3) == 0 ? r.nextInt(9) : c.selected;
                    } else if (r.nextInt(6) == 0) {
                        c.close();
                    } else {
                        c.click();
                    }
                }
                int before = c.carried;
                c.tick(() -> c.selected = r.nextInt(3) == 0 ? r.nextInt(9) : c.selected,
                        () -> c.screen = r.nextInt(6) == 0 ? OWN : NONE,
                        () -> {
                            if (c.screen == NONE && r.nextInt(6) == 0) {
                                c.drop();
                            }
                            if (c.screen == NONE && r.nextInt(6) == 0) {
                                c.world(r.nextInt(3));
                            }
                        });
                slots += c.carried != before && c.ctx.window().certainlyOpen() ? 1 : 0;
            }
            assertEquals(0, c.h() + c.d(), seed + " " + c.raised);
        }
        assertTrue(slots > 1_000, "told of a slot behind a screen: " + slots);
    }

    @Test
    void theDropKeyBehindAScreenFailsH() {
        Client c = new Client(774, 1);
        c.inventory();
        c.drop();
        c.next();
        assertEquals(1, c.h(), c.raised.toString());
        c.drop();
        c.next();
        assertEquals(1, c.h(), "the window has to be proven again");
    }

    /** An elytra put on behind the screen and opened at once, a horse's inventory, a right click on an entity. */
    @Test
    void nothingElseReachesTheWorldBehindAScreen() {
        for (int kind = 0; kind < 3; kind++) {
            Client c = new Client(774, 1);
            c.inventory();
            c.world(kind);
            c.next();
            assertEquals(1, c.h(), kind + " " + c.raised);
        }
    }

    /** A module that takes a totem out of the hotbar while the player looks at its inventory. */
    @Test
    void anotherSlotBehindAScreenFailsH() {
        Client c = new Client(774, 1);
        c.inventory();
        c.next();
        c.ctx.clientHeldItemChange(c.now, 4);
        c.next();
        assertEquals(1, c.h(), c.raised.toString());
        c.click();
        c.next();
        c.ctx.clientHeldItemChange(c.now, 0);
        c.next();
        assertEquals(2, c.h(), c.raised.toString());
    }

    /** Its own inventory, two clicks and a close, all over again in the same tick: one for each item it moves. */
    @Test
    void itsOwnInventoryAgainInOneTickFailsD() {
        for (int clicks = 0; clicks < 2; clicks++) {
            Client c = new Client(768, 1);
            for (int item = 0; item < 2; item++) {
                for (int i = 0; i < clicks; i++) {
                    c.ctx.clientWindowClick(c.now, OWN, 20 + item, 0, 0);
                }
                c.ctx.clientCloseWindow(c.now, OWN);
            }
            c.next();
            assertEquals(1, c.d(), c.raised.toString());
        }
    }

    /** Up to 1.21.1 no packet tells where a tick ends. */
    @Test
    void anOlderClientIsNotJudged() {
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
        BadPacketsChecks bad = new BadPacketsChecks(CheckConfig::defaults, v -> { });
        PacketOrderChecks order = new PacketOrderChecks(CheckConfig::defaults, v -> { });
        player.addListeners(bad);
        player.addListeners(order);
        player.clientVersion(0, 767);
        for (int i = 1; i < 40; i++) {
            player.clientWindowClick(i * TICK, OWN, 20, 0, 0);
            player.clientDigging(i * TICK, ConnectionEvents.DIG_DROP_ITEM);
            player.clientHeldItemChange(i * TICK, i % 9);
            player.clientCloseWindow(i * TICK, OWN);
            player.clientCloseWindow(i * TICK, OWN);
            player.clientFlying(i * TICK, true, i * 0.1D, 64.0D, 0.5D, false, 0, 0, true);
        }
        assertEquals(0, bad.failures(CheckType.BADPACKETS_H) + order.failures(CheckType.PACKETORDER_D));
    }
}
