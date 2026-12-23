package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.api.CryonApi;
import com.rajozost.anticheat.core.check.Check;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** {@link CryonApi} over the live sessions. */
final class ApiService implements CryonApi {

    private static final long TICK_NANOS = TimeUnit.MILLISECONDS.toNanos(50L);
    /** The drained checks judge a tick up to this long after it arrived, and a frame may be late. */
    private static final long JUDGED_WITHIN_NANOS = TimeUnit.MILLISECONDS.toNanos(500L);
    /** More ping than this does not lengthen an exemption: a client decides its own ping. */
    private static final long MAX_PING_NANOS = TimeUnit.SECONDS.toNanos(1L);

    private final SessionRegistry sessions;
    private final List<String> names;

    private ApiService(SessionRegistry sessions) {
        this.sessions = sessions;
        List<String> all = new ArrayList<>();
        for (Check check : Check.values()) {
            all.add(check.label());
        }
        this.names = Collections.unmodifiableList(all);
    }

    /** Offers the API to other plugins; Bukkit withdraws it when {@code plugin} is disabled. */
    static void register(Plugin plugin, SessionRegistry sessions) {
        plugin.getServer().getServicesManager().register(CryonApi.class, new ApiService(sessions), plugin,
                ServicePriority.Normal);
    }

    @Override
    public List<String> getChecks() {
        return names;
    }

    @Override
    public boolean exempt(Player player, String check, int ticks) {
        Check named = check(check);
        if (ticks < 1 || ticks > MAX_EXEMPT_TICKS) {
            throw new IllegalArgumentException("ticks must be 1 to " + MAX_EXEMPT_TICKS + ": " + ticks);
        }
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            return false;
        }
        session.exemptions.exempt(named, exemptNanos(ticks, session.context().latency().medianRttNanos()));
        return true;
    }

    /** How long the moves of the next {@code ticks} server ticks can still be judged. */
    static long exemptNanos(int ticks, long pingNanos) {
        return ticks * TICK_NANOS + Math.min(MAX_PING_NANOS, Math.max(0L, pingNanos)) + JUDGED_WITHIN_NANOS;
    }

    @Override
    public int getConfirmedFlags(Player player, String check) {
        Check named = check(check);
        Session session = sessions.get(player.getUniqueId());
        return session == null ? 0 : session.penalties.flags(named);
    }

    @Override
    public int getPing(Player player) {
        Session session = sessions.get(player.getUniqueId());
        return session == null ? -1 : ApiEvents.millis(session.context().latency().medianRttNanos());
    }

    private static Check check(String name) {
        Check check = Check.byName(name);
        if (check == null) {
            throw new IllegalArgumentException("Cryon has no check named " + name);
        }
        return check;
    }
}
