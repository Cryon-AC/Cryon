package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.player.User;

import java.util.Collection;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** All live sessions, keyed by PacketEvents user (identity) and by UUID for commands. */
public final class SessionRegistry {

    private final ConcurrentHashMap<User, Session> byUser = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Session> byUuid = new ConcurrentHashMap<>();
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
        return session;
    }

    void remove(User user) {
        Session session = byUser.remove(user);
        if (session != null && user.getUUID() != null) {
            byUuid.remove(user.getUUID(), session);
        }
    }

    public Session get(User user) {
        return byUser.get(user);
    }

    public Session get(UUID uuid) {
        return byUuid.get(uuid);
    }

    public Collection<Session> all() {
        return byUser.values();
    }

    void clear() {
        byUser.clear();
        byUuid.clear();
    }
}
