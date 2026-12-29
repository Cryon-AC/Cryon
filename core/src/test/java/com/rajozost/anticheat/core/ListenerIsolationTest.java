package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackListener;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A check whose listener throws must not stop the checks registered after it: for every packet, every listener
 * interface, the next listener still gets the call, and the failure goes to {@link ListenerFailures} exactly once.
 */
class ListenerIsolationTest {

    private static final Class<?>[] ALL = {
            AttackListener.class, PlayerContext.TickListener.class, PlayerContext.TransactionListener.class,
            PlayerContext.KeepAliveListener.class, PlayerContext.FlagListener.class,
            PlayerContext.MotionListener.class, PlayerContext.ItemUseListener.class, PlayerContext.DigListener.class,
            PlayerContext.PlaceListener.class, PlayerContext.FishListener.class, PlayerContext.WindowListener.class,
            PlayerContext.HealthListener.class, PlayerContext.DeathListener.class,
            PlayerContext.TeleportAnswerListener.class, PlayerContext.VehicleListener.class,
            PlayerContext.StatusListener.class, PlayerContext.InteractListener.class,
            PlayerContext.PacketFieldListener.class, PlayerContext.EntityMoveListener.class,
            PlayerContext.SocketListener.class,
    };

    private final List<String> failed = new ArrayList<>();
    private final List<String> reached = new ArrayList<>();

    @AfterEach
    void uninstall() {
        ListenerFailures.install(null);
    }

    private static Object listener(java.util.function.Consumer<Method> onEvent) {
        return Proxy.newProxyInstance(ListenerIsolationTest.class.getClassLoader(), ALL, (proxy, m, args) -> {
            if (m.getDeclaringClass() == Object.class) {
                switch (m.getName()) {
                    case "hashCode":
                        return System.identityHashCode(proxy);
                    case "equals":
                        return proxy == args[0];
                    default:
                        return "listener";
                }
            }
            if (m.getReturnType() == boolean.class) {
                return Boolean.TRUE; // acceptsMobs and the like: take everything
            }
            if (m.getReturnType() != void.class) {
                return null;
            }
            onEvent.accept(m);
            return null;
        });
    }

    @Test
    void aThrowingListenerNeverStopsTheNextOne() {
        ListenerFailures.install((l, failure) -> failed.add(failure.getMessage()));
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.addListeners(listener(m -> {
            throw new IllegalStateException(m.getDeclaringClass().getSimpleName() + "." + m.getName());
        }));
        ctx.addListeners(listener(m -> reached.add(m.getDeclaringClass().getSimpleName() + "." + m.getName())));

        long t = 1;
        ctx.serverJoinGame(t++, 1);
        ctx.serverPlayerPosLook(t++, 0.5, 64, 0.5, 0F, 0F, 0);
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 0F, 0F, false);
        ctx.serverTransaction(t++, 0, (short) -1, false);
        ctx.serverSpawnPlayer(t++, 7, 48, 64 * 32, 16);
        ctx.serverSpawnMob(t++, 8, 54, 80, 64 * 32, 16);
        ctx.serverTransaction(t++, 0, (short) -2, false);
        ctx.serverKeepAlive(t++, 42L);
        ctx.clientTransaction(t++, 0, (short) -1, true);
        ctx.clientTransaction(t++, 0, (short) -2, true);
        ctx.clientKeepAlive(t++, 42L);
        for (int i = 0; i < 3; i++) {
            ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 0F, 0F, true);
        }
        ctx.serverEntityRelativeMove(t++, 7, 4, 0, 0, true);
        ctx.serverEntityTeleport(t++, 8, 90, 64 * 32, 16, true);
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, 7);
        ctx.clientInteractEntity(t++, 7, true, 0.1F, 1.0F, 0.1F);
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 0F, 0F, true);
        ctx.clientEntityAction(t++, 3);
        ctx.clientEntityAction(t++, 0);
        ctx.clientHeldItemChange(t++, 2);
        ctx.clientBlockPlace(t++, 255);
        ctx.clientDigging(t++, 5);
        ctx.clientDigging(t++, 0);
        ctx.clientBlockPlace(t++, 1);
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 0F, 0F, true);
        ctx.serverOpenWindow(t++, 3);
        ctx.clientWindowClick(t++, 3, 5, 0, 0);
        ctx.clientCloseWindow(t++, 3);
        ctx.clientStatus(t++, 2);
        ctx.serverEntityVelocity(t++, 1, 0, 3000, 0);
        ctx.serverExplosion(t++, 0.1F, 0.2F, 0.1F);
        ctx.serverHealth(t++, 10F, 20);
        ctx.serverFishBite(t++);
        ctx.serverAbilities(t++, 0, 0.05F, 0.1F);
        ctx.clientAbilities(t++, 0);
        ctx.serverSelfFlags(t++, 8);
        ctx.clientRawFields(t++, 0, 1, 2, 3, 4, 5);
        ctx.serverAttachEntity(t++, 1, 8);
        ctx.clientSteerVehicle(t++, 0F, 0.98F, false, false);
        ctx.serverAttachEntity(t++, 1, -1);
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, 0F, 0F, true);
        ctx.serverPlayerPosLook(t++, 3.5, 64, 3.5, 0F, 0F, 0);
        ctx.clientFlying(t++, true, 3.5, 64, 3.5, true, 0F, 0F, false);
        ctx.serverDestroyEntities(t++, new int[]{7});
        ctx.serverSelfDeath(t++);
        ctx.serverRespawn(t++);
        ctx.clientTickEnd(t++);
        ctx.clientFlying(t++, true, 3.5, 64, 3.5, true, 0F, 0F, true);
        ctx.socketSample(t++, t, ConnectionEvents.PEER_PLAYER, Long.MIN_VALUE, Long.MAX_VALUE, -1, 0);
        ctx.serverTransactionWaits(t++);

        assertEquals(reached, failed, "every failed call reached the next listener, in the same order");
        java.util.Set<String> interfaces = new java.util.TreeSet<>();
        for (String r : reached) {
            interfaces.add(r.substring(0, r.indexOf('.')));
        }
        // Every interface is reached, so a dispatch loop without its try/catch cannot hide behind a shorter script.
        assertEquals(ALL.length, interfaces.size(), "interfaces reached: " + interfaces);
    }

    @Test
    void withoutAHandlerTheFailureIsThrownOn() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.addListeners((PlayerContext.FlagListener) (p, cause, target) -> {
            throw new IllegalStateException("flag");
        });
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> ctx.clientEntityAction(1, 3));
    }
}
