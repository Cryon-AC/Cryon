package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.self.GameModeTracker;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;

/** What the server told a client in its join, before its session began: taken from Bukkit instead. */
final class UnseenJoin {

    private UnseenJoin() {
    }

    /**
     * The server writes JOIN_GAME before the login event fires, so the session never sees it and would not know the
     * player's own entity id (PredictionA judges only the player's own S12) or game mode (a creative player would be
     * judged as survival: ScaffoldC/InteractC at 4.5 instead of 5.0). The client applied the join's game mode before any
     * transaction the session sends.
     */
    static void tell(SessionRegistry sessions, Session session, Player p) {
        int id = p.getEntityId();
        int mode = gameModeId(p.getGameMode());
        // Its S09 went out with the join too; a client in slot 0 never names its slot before it changes it.
        int hand = session.fullChecks() && session.engine().fullPlatform() ? p.getInventory().getHeldItemSlot() : -1;
        // So did a modern server's abilities: one that left flying comes back flying.
        int abilities = session.engine().fullPlatform() ? -1 : (p.isFlying() ? 2 : 0) | (p.getAllowFlight() ? 4 : 0);
        float flySpeed = p.getFlySpeed() / 2.0F;
        float walkSpeed = p.getWalkSpeed() / 2.0F;
        ChannelHelper.runInEventLoop(session.user().getChannel(), () -> {
            if (session.context().selfEntityId() == -1) {
                session.sink().serverJoinGame(System.nanoTime(), id);
            }
            if (mode != -1 && !session.context().gameMode().known()) {
                session.sink().serverGameMode(System.nanoTime(), mode);
            }
            if (hand >= 0 && session.context().hand().heldSlot() < 0) {
                session.setHeldSlot(hand);
                session.sink().serverHeldItemChange(System.nanoTime(), hand);
            }
            if (abilities >= 0) {
                session.sink().serverAbilities(System.nanoTime(), abilities, flySpeed, walkSpeed);
            }
            follow(session, sessions.takeChunkUnseen(session.user()));
        });
    }

    /**
     * Network thread, before anything the server writes after the join. The {@code S01} (or the {@code S07} of a world
     * change in a join listener) went out before the session existed, so the bridge could not follow its new world. The
     * client's chunks all come after it, except where the player was online before this session began or a chunk was
     * already sent ({@code chunksUnseen}): from here on a column sent nothing is empty on the client.
     */
    static void follow(Session session, boolean chunksUnseen) {
        if (chunksUnseen || session.startedLate() || !session.engine().fullPlatform() || !session.followsBlocks()) {
            return;
        }
        LatencyTracker latency = session.context().latency();
        if (session.blockSync().followJoin(latency.sentSequence())) {
            session.newOwnWorld(true);
            session.blockSync().traceColumns(session.sink(), System.nanoTime(), latency.ackedSequence());
        }
    }

    /** The protocol id of a Bukkit game mode (S01/S2B value), or -1. */
    private static int gameModeId(GameMode mode) {
        if (mode == null) {
            return -1;
        }
        switch (mode) {
            case SURVIVAL:
                return GameModeTracker.SURVIVAL;
            case CREATIVE:
                return GameModeTracker.CREATIVE;
            case ADVENTURE:
                return GameModeTracker.ADVENTURE;
            case SPECTATOR:
                return GameModeTracker.SPECTATOR;
            default:
                return -1;
        }
    }
}
