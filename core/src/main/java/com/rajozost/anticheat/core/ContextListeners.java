package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.PlayerContext.CrystalListener;
import com.rajozost.anticheat.core.PlayerContext.DeathListener;
import com.rajozost.anticheat.core.PlayerContext.DigListener;
import com.rajozost.anticheat.core.PlayerContext.EntityMoveListener;
import com.rajozost.anticheat.core.PlayerContext.FishListener;
import com.rajozost.anticheat.core.PlayerContext.FlagListener;
import com.rajozost.anticheat.core.PlayerContext.HealthListener;
import com.rajozost.anticheat.core.PlayerContext.IdlePacketListener;
import com.rajozost.anticheat.core.PlayerContext.InteractListener;
import com.rajozost.anticheat.core.PlayerContext.ItemUseListener;
import com.rajozost.anticheat.core.PlayerContext.KeepAliveListener;
import com.rajozost.anticheat.core.PlayerContext.BlockClickListener;
import com.rajozost.anticheat.core.PlayerContext.LeftClickListener;
import com.rajozost.anticheat.core.PlayerContext.MotionListener;
import com.rajozost.anticheat.core.PlayerContext.PacketFieldListener;
import com.rajozost.anticheat.core.PlayerContext.PlaceListener;
import com.rajozost.anticheat.core.PlayerContext.OffhandListener;
import com.rajozost.anticheat.core.PlayerContext.StatusListener;
import com.rajozost.anticheat.core.PlayerContext.TeleportAnswerListener;
import com.rajozost.anticheat.core.PlayerContext.TickListener;
import com.rajozost.anticheat.core.PlayerContext.TransactionListener;
import com.rajozost.anticheat.core.PlayerContext.UseRotationListener;
import com.rajozost.anticheat.core.PlayerContext.VehicleListener;
import com.rajozost.anticheat.core.PlayerContext.WindowListener;
import com.rajozost.anticheat.core.combat.AttackListener;

import java.util.concurrent.CopyOnWriteArrayList;

/** The listener lists of one {@link PlayerContext}, one per listener interface, each in registration order. */
final class ContextListeners {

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
}
