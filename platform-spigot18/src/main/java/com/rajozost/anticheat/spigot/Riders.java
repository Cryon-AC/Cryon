package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.util.IntObjectMap;

/**
 * Who rides what for one client of a modern server. Its {@code ClientboundSetPassengersPacket} lists every rider a
 * vehicle has from then on, and a vehicle's removal leaves its riders on foot ({@code Entity.setRemoved}); the core
 * takes each change on its own ({@link ConnectionEvents#serverAttachEntity}). Only the client itself, the players it
 * shows and the entities that may push it are followed. Network thread; no work for a client that sees no rider.
 */
final class Riders {

    private static final int[] NONE = new int[0];

    private final IntObjectMap<int[]> byVehicle = new IntObjectMap<>(8);

    /** The vehicle's riders from now on. Returns whether that changed anything for the core. */
    boolean set(PlayerContext context, ConnectionEvents sink, long now, int vehicle, int[] riders) {
        int[] before = byVehicle.get(vehicle);
        int followed = 0;
        for (int rider : riders) {
            if (follows(context, rider)) {
                followed++;
            }
        }
        if (before == null && followed == 0) {
            return false;
        }
        int[] after = followed == 0 ? NONE : new int[followed];
        for (int i = 0, n = 0; i < riders.length && n < followed; i++) {
            if (follows(context, riders[i])) {
                after[n++] = riders[i];
            }
        }
        boolean changed = false;
        if (before != null) {
            changed = leave(sink, now, before, after);
        }
        for (int rider : after) {
            if (before == null || !contains(before, rider)) {
                sink.serverAttachEntity(now, rider, vehicle);
                changed = true;
            }
        }
        if (followed == 0) {
            byVehicle.remove(vehicle);
        } else {
            byVehicle.put(vehicle, after);
        }
        return changed;
    }

    /** The client's world is a new one ({@code ClientboundRespawnPacket}), as in {@link ConnectionEvents#serverRespawn}. */
    void clear() {
        byVehicle.clear();
    }

    /** These entities are gone: whoever rode them is on foot. Before the core hears of it. */
    void removed(ConnectionEvents sink, long now, int[] entities) {
        if (byVehicle.size() == 0) {
            return;
        }
        for (int entity : entities) {
            int[] riders = byVehicle.get(entity);
            if (riders != null) {
                leave(sink, now, riders, NONE);
                byVehicle.remove(entity);
            }
        }
    }

    private static boolean leave(ConnectionEvents sink, long now, int[] before, int[] after) {
        boolean changed = false;
        for (int rider : before) {
            if (!contains(after, rider)) {
                sink.serverAttachEntity(now, rider, -1);
                changed = true;
            }
        }
        return changed;
    }

    /** Whether the client surely shows it. */
    static boolean follows(PlayerContext context, int entity) {
        return entity == context.selfEntityId() || context.entities().get(entity) != null || context.bodies().has(entity);
    }

    private static boolean contains(int[] ids, int id) {
        for (int i : ids) {
            if (i == id) {
                return true;
            }
        }
        return false;
    }
}
