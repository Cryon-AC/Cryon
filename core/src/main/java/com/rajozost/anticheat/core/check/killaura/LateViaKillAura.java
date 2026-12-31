package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * KillAura for a client whose version is named after it joined ({@code LateViaCombat}): idle until {@code active} says
 * it is a 1.9+ client, then made by {@code factory} and fed everything {@link KillAuraChecks} listens to, as for a client
 * the server's own ViaVersion translates. A use or dig from before that is not known, so it is not judged. Network
 * thread, no allocation per packet.
 */
public final class LateViaKillAura implements AttackListener, PlayerContext.TickListener, PlayerContext.FlagListener,
        PlayerContext.ItemUseListener, PlayerContext.PlaceListener, PlayerContext.InteractListener,
        PlayerContext.DigListener {

    private final BooleanSupplier active;
    private Supplier<KillAuraChecks> factory;
    private KillAuraChecks checks;

    public LateViaKillAura(BooleanSupplier active, Supplier<KillAuraChecks> factory) {
        this.active = active;
        this.factory = factory;
    }

    private boolean ready() {
        if (!active.getAsBoolean()) {
            return false;
        }
        if (factory != null) {
            checks = factory.get();
            factory = null;
        }
        return true;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        if (ready()) {
            checks.onAttack(player, attack);
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (ready()) {
            checks.onClientTick(player, nanos);
        }
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (ready()) {
            checks.onFlagPacket(player, cause, target);
        }
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        if (ready()) {
            checks.onItemUse(player, kind);
        }
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        if (ready()) {
            checks.onItemUseEnd(player, fromServer);
        }
    }

    @Override
    public void onServerSlot(PlayerContext player) {
        if (ready()) {
            checks.onServerSlot(player);
        }
    }

    @Override
    public void onServerUseFlag(PlayerContext player, boolean using) {
        if (ready()) {
            checks.onServerUseFlag(player, using);
        }
    }

    @Override
    public void onOwnStackChange(PlayerContext player) {
        if (ready()) {
            checks.onOwnStackChange(player);
        }
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        if (ready()) {
            checks.onBlockPlace(player, face, nanos);
        }
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        if (ready()) {
            checks.onPlaceTarget(player, x, y, z, cursorX, cursorY, cursorZ);
        }
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z) {
        if (ready()) {
            checks.onInteract(player, nanos, entityId, at, x, y, z);
        }
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        if (ready()) {
            checks.onDig(player, action, nanos);
        }
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (ready()) {
            checks.onDigTarget(player, x, y, z, blockId, itemId, efficiency);
        }
    }
}
