package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.api.CryonBanEvent;
import com.rajozost.anticheat.api.CryonFlagEvent;
import com.rajozost.anticheat.api.CryonSetbackEvent;
import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.punish.BanWave;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;

import java.util.concurrent.ArrayBlockingQueue;

/** Tells other plugins what Cryon does ({@code com.rajozost.anticheat.api}). Costs nothing while none listens. */
final class ApiEvents {

    /** Flags between two ticks beyond this are left out: more only come from a flood or a stalled main thread. */
    private static final int MAX_FLAGS = 4096;
    /** Violations from the network threads and the drains, for the next tick. */
    private final ArrayBlockingQueue<Violation> flags = new ArrayBlockingQueue<>(MAX_FLAGS);

    /** Any thread, never blocks: {@code v} is told in the next tick. */
    void flagged(Violation v) {
        if (heard(CryonFlagEvent.getHandlerList())) {
            flags.offer(v);
        }
    }

    /** Main thread, every tick: the flags since the last one. */
    void drain() {
        // Not more than there are now: a listener must not keep this loop running.
        for (int n = flags.size(); n > 0; n--) {
            Violation v = flags.poll();
            Bukkit.getPluginManager().callEvent(new CryonFlagEvent(v.player, v.playerName, Check.of(v.check).label(),
                    v.check.id(), v.confirmed, v.count, v.detail, millis(v.pingNanos)));
        }
    }

    /** Main thread: false if a plugin stops this setback. */
    static boolean allowsSetback(Player player, CheckType by, Location to) {
        if (!heard(CryonSetbackEvent.getHandlerList())) {
            return true;
        }
        CryonSetbackEvent event = new CryonSetbackEvent(player, Check.of(by).label(), to);
        Bukkit.getPluginManager().callEvent(event);
        return !event.isCancelled();
    }

    /** Main thread: false if a plugin stops this ban. */
    static boolean allowsBan(BanWave.Entry ban) {
        if (!heard(CryonBanEvent.getHandlerList())) {
            return true;
        }
        Check check = Check.byName(ban.trigger);
        CryonBanEvent event = new CryonBanEvent(ban.player, ban.name, check == null ? null : check.label(),
                ban.summary);
        Bukkit.getPluginManager().callEvent(event);
        return !event.isCancelled();
    }

    /** {@code nanos} as whole milliseconds; -1 for unknown. */
    static int millis(long nanos) {
        return nanos < 0L ? -1 : (int) Math.round(nanos / 1e6);
    }

    private static boolean heard(HandlerList handlers) {
        return handlers.getRegisteredListeners().length > 0;
    }
}
