package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.HitPointResult;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Reach/Hitbox, KillAura and AutoClicker for a client whose version is named after it joined (ViaVersion on the
 * proxy): it was attached as 1.8, so this stays idle until {@code active} says it is a 1.9+ client, and then passes its
 * attacks and ticks to the delegate as for a client the server's own ViaVersion translates. The geometry follows the
 * version by itself ({@code PlayerContext.clientVersion}), and so do the ticks it may skip
 * ({@code PlayerContext.coverSkippedTicks}: the proxy's ViaVersion is not known to end 1.21.2+ ticks with a flying
 * packet, so those count as skipping too). Mob attacks reach it as unknown targets (1.9+ mobs have other boxes). A
 * {@link #lazy} delegate is made when the client turns out to be 1.9+, so a 1.8 client behind the proxy carries none.
 * No allocation per packet.
 */
public final class LateViaCombat implements AttackListener, PlayerContext.TickListener, PlayerContext.InteractListener {

    private final BooleanSupplier active;
    private AttackListener attacks;
    private PlayerContext.TickListener ticks;
    /** The delegate's right clicks and hit points (ReachC, HitboxD, ReachD, MisplaceA), if it judges them. */
    private PlayerContext.InteractListener interacts;
    /** Makes the delegate(s) once the client is 1.9+ (network thread: single writer), then null. */
    private Runnable factory;

    /**
     * {@code delegate}: the Reach/Hitbox checks ({@link CombatChecks}), which also listen to ticks and, if it is an
     * {@link PlayerContext.InteractListener}, to right clicks.
     */
    public <T extends AttackListener & PlayerContext.TickListener> LateViaCombat(BooleanSupplier active, T delegate) {
        this.active = active;
        this.attacks = delegate;
        this.ticks = delegate;
        this.interacts = delegate instanceof PlayerContext.InteractListener
                ? (PlayerContext.InteractListener) delegate : null;
    }

    private LateViaCombat(BooleanSupplier active) {
        this.active = active;
    }

    /** Checks that listen to attacks and ticks (KillAura's), made by {@code factory} once the client is 1.9+. */
    public static <T extends AttackListener & PlayerContext.TickListener> LateViaCombat lazy(BooleanSupplier active,
                                                                                            Supplier<T> factory) {
        LateViaCombat route = new LateViaCombat(active);
        route.factory = () -> {
            T made = factory.get();
            route.attacks = made;
            route.ticks = made;
        };
        return route;
    }

    /** Checks that listen to ticks only (AutoClicker's), made by {@code factory} once the client is 1.9+. */
    public static LateViaCombat lazyTicks(BooleanSupplier active,
                                          Supplier<? extends PlayerContext.TickListener> factory) {
        LateViaCombat route = new LateViaCombat(active);
        route.factory = () -> route.ticks = factory.get();
        return route;
    }

    /** False while the client is not known to be 1.9+; makes a lazy delegate the first time it is. */
    private boolean ready() {
        if (!active.getAsBoolean()) {
            return false;
        }
        if (factory != null) {
            factory.run();
            factory = null;
        }
        return true;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (ready() && ticks != null) {
            // Releases the reports CombatChecks holds while an attack's owner is undecided.
            ticks.onClientTick(player, nanos);
        }
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        if (ready() && attacks != null) {
            attacks.onAttack(player, attack);
        }
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z) {
        if (ready() && interacts != null) {
            interacts.onInteract(player, nanos, entityId, at, x, y, z);
        }
    }

    @Override
    public void onHitPoint(PlayerContext player, HitPointResult result) {
        if (ready() && interacts != null) {
            interacts.onHitPoint(player, result);
        }
    }
}
