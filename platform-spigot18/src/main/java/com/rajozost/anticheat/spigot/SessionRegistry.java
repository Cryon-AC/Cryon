package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.User;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * All live sessions, keyed by PacketEvents user (identity), by UUID for commands, and by exact name for the anti-ESP
 * name spoof (which must recognise player names in scoreboard packets on network threads).
 */
public final class SessionRegistry {

    private final ConcurrentHashMap<User, Session> byUser = new ConcurrentHashMap<>();
    /** {@link WireUser#joined} of every 1.8 client of a modern server, whose session has the {@link WireUser}. */
    private final ConcurrentHashMap<User, WireUser> wires = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Session> byUuid = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Session> byName = new ConcurrentHashMap<>();
    private final CheckService checks;
    private final List<Consumer<Session>> removeListeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<Session>> createListeners = new CopyOnWriteArrayList<>();

    /** ViaVersion on this server ends each 1.21.2+ client tick with a flying packet (set once at enable). */
    private volatile boolean viaTickEnd;
    /** The options of ViaVersion on this server ({@code ViaSettings} bits), -1 without it (set once at enable). */
    private volatile int viaSettings = -1;
    /** The checks read each 1.8 client's own blocks ({@code client-blocks}; set once at enable). */
    private volatile boolean clientBlocks;
    /** The server engine (set once at enable, before the first session). */
    private volatile ServerEngine engine;

    SessionRegistry(CheckService checks) {
        this.checks = checks;
    }

    void viaTickEnd(boolean on) {
        viaTickEnd = on;
    }

    /** The attack speed ViaVersion on this server gives 1.9+ clients ({@code AntiCheatPlugin.viaAttackSpeed}). */
    private volatile float viaAttackSpeed;

    void viaAttackSpeed(float speed) {
        viaAttackSpeed = speed;
    }

    void viaSettings(int settings) {
        viaSettings = settings;
    }

    void clientBlocks(boolean on) {
        clientBlocks = on;
    }

    void engine(ServerEngine engine) {
        this.engine = engine;
    }

    ServerEngine engine() {
        return engine;
    }

    /** Players who were online before the plugin and whose sessions start in the middle of theirs (a {@code /reload}). */
    private final Set<UUID> online = ConcurrentHashMap.newKeySet();

    void alreadyOnline(UUID player) {
        online.add(player);
    }

    /** Whether this player's session is of a {@link WireUser}: a 1.8 client on a modern server. */
    boolean wired(User joined) {
        return own(joined) != engine;
    }

    WireUser wire(User joined) {
        return wires.computeIfAbsent(joined, WireUser::new);
    }

    /** Event loop: a client was told on a modern server that it is logged in. */
    void loggedIn(User joined) {
        Consumer<WireUser> l = loginListener;
        if (l != null && wired(joined)) {
            l.accept(wire(joined));
        }
    }

    /** Who plays another game than the checks model ({@link BedrockPlayers}; set once at enable). */
    private volatile Predicate<UUID> otherGame = player -> false;
    /** The connections of those online: no session, nothing judged. */
    private final Set<User> leftOut = ConcurrentHashMap.newKeySet();

    void leaveOut(Predicate<UUID> otherGame) {
        this.otherGame = otherGame;
    }

    /** Main thread: whether a player gets no session. */
    boolean leavesOut(UUID player) {
        return otherGame.test(player);
    }

    /** From here on this connection has no session; one it had ends. */
    void leaveOut(User user) {
        takeChunkUnseen(user);
        unregister(user);
        leftOut.add(user);
        if (!ChannelHelper.isOpen(user.getChannel())) {
            leftOut.remove(user); // closed meanwhile, see register
        }
    }

    /** Main thread, a moment after the join: {@link #leavesOut} once more. True if the user is to get a session now. */
    boolean askAgain(User user) {
        boolean out = leavesOut(user.getUUID());
        if (out && byUser.containsKey(user)) {
            leaveOut(user);
        }
        if (out || !leftOut.remove(user)) {
            return false;
        }
        alreadyOnline(user.getUUID()); // it begins in the middle of theirs
        return true;
    }

    /** Any thread: a connection without a session that gets none. */
    boolean leftOut(User user) {
        return !leftOut.isEmpty() && leftOut.contains(user);
    }

    private volatile Consumer<WireUser> loginListener;

    /** {@code listener}: called on the event loop for each 1.8 client that a modern server has logged in. */
    void onLogin(Consumer<WireUser> listener) {
        loginListener = listener;
    }

    private ServerEngine own(User joined) {
        return engine.forClient(Protocols.rules(ClientVersions.protocol(joined)));
    }

    /** {@code entityId}: the player's own, -1 if it is not known. */
    Session create(User joined, int entityId) {
        ServerEngine own = own(joined);
        User user = joined;
        if (own != engine) {
            user = wire(joined);
        }
        Session session = new Session(user, viaTickEnd, viaSettings, viaAttackSpeed, clientBlocks || own != engine, own);
        session.entityId = entityId;
        session.startedLate(user.getUUID() != null && online.remove(user.getUUID()));
        checks.registry().attach(session);
        for (Consumer<Session> l : createListeners) {
            l.accept(session);
        }
        register(user, session);
        return session;
    }

    /** The connection may close on its network thread meanwhile: whoever comes last, this or {@link #remove}, drops it. */
    void register(User user, Session session) {
        byUser.put(user, session);
        if (user.getUUID() != null) {
            byUuid.put(user.getUUID(), session);
        }
        if (user.getName() != null) {
            byName.put(user.getName(), session);
        }
        if (!ChannelHelper.isOpen(user.getChannel())) {
            unregister(user);
            if (user instanceof WireUser) {
                wires.remove(((WireUser) user).joined);
            }
        }
    }

    /** Called with every new session (network thread, before its first play packet). */
    void onCreate(Consumer<Session> listener) {
        createListeners.add(listener);
    }

    /** Called with every session that leaves (network thread), after it is unregistered. */
    void onRemove(Consumer<Session> listener) {
        removeListeners.add(listener);
    }

    /** Users who were sent a chunk before their session began (network threads); normally none, see {@link #chunkUnseen}. */
    private final Set<User> chunksUnseen = ConcurrentHashMap.newKeySet();

    /**
     * Network thread: chunk data went to a user without a session. The server sends a player's first chunks in the tick
     * after the join, when the session exists; where one was sent earlier (another server software), the join's world is
     * not followed ({@link UnseenJoin#follow}).
     */
    void chunkUnseen(User user) {
        if (wires.containsKey(user)) {
            return; // seen on its own side of ViaVersion
        }
        if (leftOut(user)) {
            return;
        }
        chunksUnseen.add(user);
    }

    /** Network thread: whether {@link #chunkUnseen} was called for the user; forgets it. */
    boolean takeChunkUnseen(User user) {
        return !chunksUnseen.isEmpty() && chunksUnseen.remove(user);
    }

    void remove(User joined) {
        User wire = wires.remove(joined);
        User user = wire == null ? joined : wire;
        takeChunkUnseen(user);
        leftOut.remove(user);
        checks.forget(user.getUUID());
        unregister(user);
    }

    private void unregister(User user) {
        Session session = byUser.remove(user);
        if (session != null) {
            for (Consumer<Session> l : removeListeners) {
                l.accept(session);
            }
        }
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

    /** The session of the player with exactly this name, or null; any thread. */
    Session named(String name) {
        return name == null ? null : byName.get(name);
    }

    public Collection<Session> all() {
        return byUser.values();
    }

    void clear() {
        byUser.clear();
        byUuid.clear();
        byName.clear();
        leftOut.clear();
    }
}
