package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.PlayerEvents.CrystalListener;
import com.rajozost.anticheat.core.PlayerEvents.DeathListener;
import com.rajozost.anticheat.core.PlayerEvents.DigListener;
import com.rajozost.anticheat.core.PlayerEvents.EntityMoveListener;
import com.rajozost.anticheat.core.PlayerEvents.FishListener;
import com.rajozost.anticheat.core.PlayerEvents.FlagListener;
import com.rajozost.anticheat.core.PlayerEvents.HealthListener;
import com.rajozost.anticheat.core.PlayerEvents.IdlePacketListener;
import com.rajozost.anticheat.core.PlayerEvents.InteractListener;
import com.rajozost.anticheat.core.PlayerEvents.ItemUseListener;
import com.rajozost.anticheat.core.PlayerEvents.KeepAliveListener;
import com.rajozost.anticheat.core.PlayerEvents.BlockClickListener;
import com.rajozost.anticheat.core.PlayerEvents.LeftClickListener;
import com.rajozost.anticheat.core.PlayerEvents.MotionListener;
import com.rajozost.anticheat.core.PlayerEvents.PacketFieldListener;
import com.rajozost.anticheat.core.PlayerEvents.PlaceListener;
import com.rajozost.anticheat.core.PlayerEvents.OffhandListener;
import com.rajozost.anticheat.core.PlayerEvents.StatusListener;
import com.rajozost.anticheat.core.PlayerEvents.TeleportAnswerListener;
import com.rajozost.anticheat.core.PlayerEvents.TickListener;
import com.rajozost.anticheat.core.PlayerEvents.TransactionListener;
import com.rajozost.anticheat.core.PlayerEvents.UseRotationListener;
import com.rajozost.anticheat.core.PlayerEvents.VehicleListener;
import com.rajozost.anticheat.core.PlayerEvents.WindowListener;
import com.rajozost.anticheat.core.PlayerEvents.FlagCause;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.perf.Perf;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.LongAdder;

/**
 * The listener lists of one {@link PlayerContext}, one per listener interface, each in registration order, and a method
 * per event that calls them all. One that throws is reported ({@link ListenerFailures}) and does not stop the others.
 */
final class ContextListeners {

    private final PlayerContext player;
    private long flagNanos;

    final CopyOnWriteArrayList<AttackListener> attack = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<TickListener> tick = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<TransactionListener> transaction = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<KeepAliveListener> keepAlive = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<FlagListener> flag = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<MotionListener> motion = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<ItemUseListener> itemUse = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<DigListener> dig = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<PlaceListener> place = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<FishListener> fish = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<UseRotationListener> useRotation = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<IdlePacketListener> idlePacket = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<WindowListener> window = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<HealthListener> health = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<DeathListener> death = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<TeleportAnswerListener> teleportAnswer = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<VehicleListener> vehicle = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<StatusListener> status = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<InteractListener> interact = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<PacketFieldListener> packetField = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<EntityMoveListener> entityMove = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<CrystalListener> crystal = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<OffhandListener> offhand = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<LeftClickListener> leftClick = new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<BlockClickListener> blockClick = new CopyOnWriteArrayList<>();

    ContextListeners(PlayerContext player) {
        this.player = player;
    }

    /** Adds {@code listener} to the list of every listener interface it implements. */
    void addAll(Object listener) {
        if (listener instanceof AttackListener) {
            attack.add((AttackListener) listener);
        }
        if (listener instanceof TickListener) {
            tick.add((TickListener) listener);
        }
        if (listener instanceof TransactionListener) {
            transaction.add((TransactionListener) listener);
        }
        if (listener instanceof KeepAliveListener) {
            keepAlive.add((KeepAliveListener) listener);
        }
        if (listener instanceof MotionListener) {
            motion.add((MotionListener) listener);
        }
        if (listener instanceof FlagListener) {
            flag.add((FlagListener) listener);
        }
        if (listener instanceof ItemUseListener) {
            itemUse.add((ItemUseListener) listener);
        }
        if (listener instanceof DigListener) {
            dig.add((DigListener) listener);
        }
        if (listener instanceof PlaceListener) {
            place.add((PlaceListener) listener);
        }
        if (listener instanceof FishListener) {
            fish.add((FishListener) listener);
        }
        if (listener instanceof UseRotationListener) {
            useRotation.add((UseRotationListener) listener);
        }
        if (listener instanceof IdlePacketListener) {
            idlePacket.add((IdlePacketListener) listener);
        }
        if (listener instanceof WindowListener) {
            window.add((WindowListener) listener);
        }
        if (listener instanceof HealthListener) {
            health.add((HealthListener) listener);
        }
        if (listener instanceof DeathListener) {
            death.add((DeathListener) listener);
        }
        if (listener instanceof TeleportAnswerListener) {
            teleportAnswer.add((TeleportAnswerListener) listener);
        }
        if (listener instanceof StatusListener) {
            status.add((StatusListener) listener);
        }
        if (listener instanceof InteractListener) {
            interact.add((InteractListener) listener);
        }
        if (listener instanceof PacketFieldListener) {
            packetField.add((PacketFieldListener) listener);
        }
        if (listener instanceof EntityMoveListener) {
            entityMove.add((EntityMoveListener) listener);
        }
        if (listener instanceof OffhandListener) {
            offhand.add((OffhandListener) listener);
        }
        if (listener instanceof CrystalListener) {
            crystal.add((CrystalListener) listener);
        }
        if (listener instanceof LeftClickListener) {
            leftClick.add((LeftClickListener) listener);
        }
        if (listener instanceof BlockClickListener) {
            blockClick.add((BlockClickListener) listener);
        }
        if (listener instanceof VehicleListener) {
            vehicle.add((VehicleListener) listener);
        }
    }

    void onFlagPacket(long nanos, FlagCause cause, int target) {
        flagNanos = nanos;
        for (FlagListener listener : flag) {
            try {
                listener.onFlagPacket(player, cause, target);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onItemUseEnd(boolean fromServer) {
        for (ItemUseListener listener : itemUse) {
            try {
                listener.onItemUseEnd(player, fromServer);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onItemUseMayGoOn() {
        for (ItemUseListener listener : itemUse) {
            try {
                listener.onItemUseMayGoOn(player);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onItemUseMayEnd() {
        for (ItemUseListener listener : itemUse) {
            try {
                listener.onItemUseMayEnd(player);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onOwnStackChange() {
        for (ItemUseListener listener : itemUse) {
            try {
                listener.onOwnStackChange(player);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onClickPoint(boolean offHand, int x, int y, int z, int face, float cursorX, float cursorY, float cursorZ,
            long nanos) {
        for (BlockClickListener listener : blockClick) {
            try {
                listener.onClickPoint(player, offHand, x, y, z, face, cursorX, cursorY, cursorZ, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onBlockSequence(int sequence, long nanos) {
        for (BlockClickListener listener : blockClick) {
            try {
                listener.onBlockSequence(player, sequence, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onTotemPop(long nanos) {
        for (OffhandListener listener : offhand) {
            try {
                listener.onTotemPop(player, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onCrystalDestroy(int entityId) {
        for (CrystalListener listener : crystal) {
            try {
                listener.onCrystalDestroy(player, entityId);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onRawFields(int kind, int a, int b, int c, int d, int e, long nanos) {
        for (PacketFieldListener listener : packetField) {
            try {
                listener.onRawFields(player, kind, a, b, c, d, e, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onUnspawnedTarget(int entityId, boolean spawnWritten, long nanos) {
        for (PacketFieldListener listener : packetField) {
            try {
                listener.onUnspawnedTarget(player, entityId, spawnWritten, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onRemovedTarget(int entityId, boolean attack, long nanos) {
        for (PacketFieldListener listener : packetField) {
            try {
                listener.onRemovedTarget(player, entityId, attack, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onInteract(long nanos, int entityId, boolean at, float x, float y, float z) {
        for (InteractListener listener : interact) {
            try {
                listener.onInteract(player, nanos, entityId, at, x, y, z);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onRidingJump(long nanos, int boost) {
        for (VehicleListener listener : vehicle) {
            try {
                listener.onRidingJump(player, nanos, boost);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onServerVehicle(int entityId, int kind, float width, float height, float speed, double gravity) {
        for (VehicleListener listener : vehicle) {
            try {
                listener.onServerVehicle(player, entityId, kind, width, height, speed, gravity);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
        for (VehicleListener listener : vehicle) {
            try {
                listener.onVehicleMove(player, nanos, x, y, z, yaw, pitch);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onServerVehicleMove(double x, double y, double z) {
        for (VehicleListener listener : vehicle) {
            try {
                listener.onServerVehicleMove(player, x, y, z);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onServerVehicleMotion(int entityId, double x, double y, double z) {
        for (VehicleListener listener : vehicle) {
            try {
                listener.onServerVehicleMotion(player, entityId, x, y, z);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onSteerVehicle(long nanos, float strafe, float forward, boolean jump, boolean unmount) {
        for (VehicleListener listener : vehicle) {
            try {
                listener.onSteerVehicle(player, nanos, strafe, forward, jump, unmount);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onHealth(float health, int food, long nanos) {
        for (HealthListener listener : this.health) {
            try {
                listener.onHealth(player, health, food, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onIdlePacket(long nanos) {
        for (IdlePacketListener listener : idlePacket) {
            try {
                listener.onIdlePacket(player, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onDig(int action, long nanos) {
        for (DigListener listener : dig) {
            try {
                listener.onDig(player, action, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onDigTarget(int x, int y, int z, int blockId, int itemId, int efficiency) {
        for (DigListener listener : dig) {
            try {
                listener.onDigTarget(player, x, y, z, blockId, itemId, efficiency);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onPlaceTarget(int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        for (PlaceListener listener : place) {
            try {
                listener.onPlaceTarget(player, x, y, z, cursorX, cursorY, cursorZ);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onOffhandSwap(long nanos) {
        for (OffhandListener listener : offhand) {
            try {
                listener.onOffhandSwap(player, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onItemUse(int kind) {
        for (ItemUseListener listener : itemUse) {
            try {
                listener.onItemUse(player, kind);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onBlockPlace(int face, long nanos) {
        for (PlaceListener listener : place) {
            try {
                listener.onBlockPlace(player, face, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onItemUse(int kind, long nanos) {
        for (ItemUseListener listener : itemUse) {
            try {
                listener.onItemUse(player, kind, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onHorseInventory(long nanos) {
        for (VehicleListener listener : vehicle) {
            try {
                listener.onHorseInventory(player, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onTransactionAnomaly(int skipped, short actionId, long nanos) {
        for (TransactionListener listener : transaction) {
            try {
                listener.onTransactionAnomaly(player, skipped, actionId, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onTransactionAck(long sequence, long rttNanos, long nanos) {
        for (TransactionListener listener : transaction) {
            try {
                listener.onTransactionAck(player, sequence, rttNanos, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onIgnoredKeepAlive(long later, long nanos) {
        for (KeepAliveListener listener : keepAlive) {
            try {
                listener.onIgnoredKeepAlive(player, later, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onImpossibleAnswer(int kind, int windowId, short actionId, long nanos) {
        for (TransactionListener listener : transaction) {
            try {
                listener.onImpossibleAnswer(player, kind, windowId, actionId, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onKeepAliveAck(long rttNanos, long nanos) {
        for (KeepAliveListener listener : keepAlive) {
            try {
                listener.onKeepAliveAck(player, rttNanos, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onUnknownKeepAlive(long id, long nanos) {
        for (KeepAliveListener listener : keepAlive) {
            try {
                listener.onUnknownKeepAlive(player, id, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onUseRotation(long nanos, float yaw, float pitch) {
        for (UseRotationListener listener : useRotation) {
            try {
                listener.onUseRotation(player, nanos, yaw, pitch);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onCrystalSpawn(int entityId, int fixedX, int fixedY, int fixedZ) {
        for (CrystalListener listener : crystal) {
            try {
                listener.onCrystalSpawn(player, entityId, fixedX, fixedY, fixedZ);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onSelfDeath(long nanos) {
        for (DeathListener listener : death) {
            try {
                listener.onSelfDeath(player, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onServerSelfFlags(int flags) {
        for (MotionListener listener : motion) {
            try {
                listener.onServerSelfFlags(player, flags);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onServerUseFlag(boolean using) {
        for (ItemUseListener listener : itemUse) {
            try {
                listener.onServerUseFlag(player, using);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onFishBite(long nanos) {
        for (FishListener listener : fish) {
            try {
                listener.onFishBite(player, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onServerVelocity(double x, double y, double z) {
        for (MotionListener listener : motion) {
            try {
                listener.onServerVelocity(player, x, y, z);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onServerExplosion(double x, double y, double z) {
        for (MotionListener listener : motion) {
            try {
                listener.onServerExplosion(player, x, y, z);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onServerEffect(int effectId, int amplifier) {
        for (MotionListener listener : motion) {
            try {
                listener.onServerEffect(player, effectId, amplifier);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onServerMovementSpeed(double base, long[] uuidMost, long[] uuidLeast, double[] amounts, int[] operations) {
        for (MotionListener listener : motion) {
            try {
                listener.onServerMovementSpeed(player, base, uuidMost, uuidLeast, amounts, operations);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onTotemHeld(long nanos) {
        for (OffhandListener listener : offhand) {
            try {
                listener.onTotemHeld(player, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onWindowClick(int windowId, int slot, int button, int mode, long nanos) {
        for (WindowListener listener : window) {
            try {
                listener.onWindowClick(player, windowId, slot, button, mode, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onWindowClose(boolean fromServer) {
        for (WindowListener listener : window) {
            try {
                listener.onWindowClose(player, fromServer);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onOpenInventory(long nanos) {
        for (WindowListener listener : window) {
            try {
                listener.onOpenInventory(player, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onClientStatus(long nanos, int action) {
        for (StatusListener listener : status) {
            try {
                listener.onClientStatus(player, nanos, action);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onServerOpenWindow(int windowId, long nanos) {
        for (WindowListener listener : window) {
            try {
                listener.onServerOpenWindow(player, windowId, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onServerSlot() {
        for (ItemUseListener listener : itemUse) {
            try {
                listener.onServerSlot(player);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onClientAbilities(int flags) {
        for (MotionListener listener : motion) {
            try {
                listener.onClientAbilities(player, flags);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    void onServerAbilities(int flags, float flySpeed) {
        for (MotionListener listener : motion) {
            try {
                listener.onServerAbilities(player, flags, flySpeed);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /** A client tick ended; with {@code /ac perf detail} each check's share of it is measured. */
    void onClientTick(long nanos) {
        ConcurrentHashMap<Class<?>, LongAdder[]> perf = Perf.detail();
        for (TickListener listener : tick) {
            try {
                if (perf == null) {
                    listener.onClientTick(player, nanos);
                } else {
                    long start = System.nanoTime();
                    listener.onClientTick(player, nanos);
                    Perf.detail(perf, listener.getClass(), System.nanoTime() - start);
                }
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /** A tracked player moved. Indexed: the most frequent event, so it takes no iterator. */
    void onEntityMove(int entityId, long seqBefore, long nanos) {
        for (int i = 0, n = entityMove.size(); i < n; i++) {
            EntityMoveListener listener = entityMove.get(i);
            try {
                listener.onEntityMove(player, entityId, seqBefore, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /** An attack on {@code attacked}, or ({@code attack} false) a swing that is a click. */
    void onLeftClick(int attacked, boolean attack, long nanos) {
        for (LeftClickListener listener : leftClick) {
            try {
                if (attack) {
                    listener.onAttackClick(player, attacked, nanos);
                } else {
                    listener.onSwingClick(player, nanos);
                }
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /** When the packet of the current {@link FlagListener} call arrived. */
    long flagNanos() {
        return flagNanos;
    }
}
