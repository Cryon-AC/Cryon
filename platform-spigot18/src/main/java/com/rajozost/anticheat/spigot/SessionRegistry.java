package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.player.User;

import java.util.Collection;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * All live sessions, keyed by PacketEvents user (identity), by UUID for commands, and by exact name for the anti-ESP
 * name spoof (which must recognise player names in scoreboard packets on network threads).
 */
public final class SessionRegistry {

    private final ConcurrentHashMap<User, Session> byUser = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Session> byUuid = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Session> byName = new ConcurrentHashMap<>();
    private final CheckService checks;

    SessionRegistry(CheckService checks) {
        this.checks = checks;
    }

    Session create(User user) {
        Session session = new Session(user);
        checks.attach(session);
        byUser.put(user, session);
        if (user.getUUID() != null) {
            byUuid.put(user.getUUID(), session);
        }
        if (user.getName() != null) {
            byName.put(user.getName(), session);
        }
        return session;
    }

    void remove(User user) {
        Session session = byUser.remove(user);
        if (session != null && user.getUUID() != null) {
            byUuid.remove(user.getUUID(), session);
        }
        if (session != null && user.getName() != null) {
            byName.remove(user.getName(), session);
        }
    }

    public Session get(User user) {
        return byUser.get(user);
    }

    public Session get(UUID uuid) {
        return byUuid.get(uuid);
    }

    /** UUID of the connected player with exactly this name, or null. Any thread. */
    UUID onlineUuid(String name) {
        Session session = name == null ? null : byName.get(name);
        return session == null ? null : session.user().getUUID();
    }

    public Collection<Session> all() {
        return byUser.values();
    }

    void clear() {
        byUser.clear();
        byUuid.clear();
        byName.clear();
    }
}
