package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowConfirmation;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One connection: its PacketEvents user, its core context and the sink that receives its packets. The sink and the
 * context are only touched on the connection's network thread; fields used from other threads are atomic/volatile.
 */
public final class Session {

    private final User user;
    private final PlayerContext context;
    private final boolean nativeClient;
    private final AtomicInteger transactionCounter = new AtomicInteger();
    private final AtomicBoolean postTransactionScheduled = new AtomicBoolean();
    private volatile ConnectionEvents sink;
    private volatile boolean inWorld;
    private volatile CombatChecks combatChecks;
    private final AtomicInteger cancelledAttacks = new AtomicInteger();
    private volatile TimerChecks timerChecks;

    Session(User user) {
        this.user = user;
        this.context = new PlayerContext(user.getUUID(), user.getName());
        this.sink = context;
        ClientVersion version = user.getClientVersion();
        // Protocol 47 covers 1.8 - 1.8.9. Other versions join through ViaVersion and behave differently.
        this.nativeClient = version != null && version.getProtocolVersion() == ClientVersion.V_1_8.getProtocolVersion();
    }

    public User user() {
        return user;
    }

    public PlayerContext context() {
        return context;
    }

    /** True for 1.8.x clients, the only ones the combat model is built for. */
    public boolean nativeClient() {
        return nativeClient;
    }

    /** The combat checks running on this connection, or null when the client is not a native 1.8 client. */
    public CombatChecks combatChecks() {
        return combatChecks;
    }

    void countCancelledAttack() {
        cancelledAttacks.incrementAndGet();
    }

    /** Attacks dropped before the server processed them because they were impossible. */
    public int cancelledAttacks() {
        return cancelledAttacks.get();
    }

    void setCombatChecks(CombatChecks checks) {
        this.combatChecks = checks;
    }

    /** The timer checks running on this connection, or null when the client is not a native 1.8 client. */
    public TimerChecks timerChecks() {
        return timerChecks;
    }

    void setTimerChecks(TimerChecks checks) {
        this.timerChecks = checks;
    }

    ConnectionEvents sink() {
        return sink;
    }

    void setSink(ConnectionEvents sink) {
        this.sink = sink;
    }

    /**
     * Writes one own transaction ping. Ids are negative, cycling through -1 .. -32767, which keeps them apart from
     * inventory transactions (positive) and lets {@code LatencyTracker} recognise them.
     */
    void sendTransaction() {
        if (!inWorld) {
            // Before the client has a player entity (before its first movement packet), an S32 would crash it:
            // handleConfirmTransaction dereferences thePlayer.
            return;
        }
        int n = transactionCounter.getAndIncrement() & 0x7FFFFFFF;
        short id = (short) -(1 + n % 32767);
        user.sendPacket(new WrapperPlayServerWindowConfirmation(0, id, false));
    }

    /** Marks that the client has a world and player entity (its first movement packet arrived). */
    void markInWorld() {
        inWorld = true;
    }

    /** Claims the right to schedule a post-burst transaction; false if one is already scheduled. */
    boolean claimPostTransaction() {
        return postTransactionScheduled.compareAndSet(false, true);
    }

    void releasePostTransaction() {
        postTransactionScheduled.set(false);
    }
}
