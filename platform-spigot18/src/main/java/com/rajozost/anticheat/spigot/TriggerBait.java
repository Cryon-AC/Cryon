package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.killaura.TriggerTrapChecks;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * KillAuraP's trap on one client. {@link TriggerTrapChecks} says how likely one may come this tick and judges the clicks;
 * the main thread draws the lot ({@link #draw}), and the network thread shows an {@link UnseenPlayer} right before the
 * tick's first transaction and takes it back {@value #STAYS} ticks later, or as soon as it is hit or the player walks
 * towards it ({@link #begin}). The server never hears of a click on it.
 *
 * <p>A tick without a lot costs a volatile read; a lot that wins, a walk through the blocks before the player's eyes.
 */
final class TriggerBait {

    /** Server ticks it stays: as many of the client's are judged. */
    private static final int STAYS = 4;
    /** Nothing may be in the player's hands' way: a door, a chest, a block to build against. */
    private static final double CLEAR = 4.5D;
    private static final double STEP = 0.25D;
    private static final Set<Material> CLEAR_BLOCKS = EnumSet.noneOf(Material.class);

    static {
        for (Material type : Material.values()) {
            String name = type.name();
            if (name.equals("AIR") || name.equals("CAVE_AIR") || name.equals("VOID_AIR") || name.endsWith("_GRASS")) {
                CLEAR_BLOCKS.add(type);
            }
        }
    }

    private final Session session;
    /** The one the main thread's lot won, and how likely that was; the network thread takes it. */
    private volatile UnseenPlayer next;
    private volatile double drawn;
    /** Network thread: the one shown last, and the ticks it still stays. */
    private UnseenPlayer shown;
    private int left;

    TriggerBait(Session session) {
        this.session = session;
    }

    /** Main thread, once a tick, before {@link #begin}. {@link Pinger} asks {@link WatchOnly} first. */
    void draw() {
        TriggerTrapChecks check = session.check(TriggerTrapChecks.class);
        double chance = check == null ? 0D : check.chance();
        if (chance > 0D && ThreadLocalRandom.current().nextDouble() < chance && fits()) {
            drawn = chance;
            next = new UnseenPlayer();
        }
    }

    private boolean fits() {
        Player player = Bukkit.getPlayer(session.context().uuid());
        if (player == null || player.isDead() || player.isInsideVehicle() || player.hasPermission(Permissions.BYPASS)
                || player.getGameMode() != GameMode.SURVIVAL && player.getGameMode() != GameMode.ADVENTURE) {
            return false;
        }
        Location eye = player.getEyeLocation();
        Vector look = eye.getDirection();
        World world = eye.getWorld();
        for (double d = 0D; d <= CLEAR; d += STEP) {
            int x = floor(eye.getX() + look.getX() * d);
            int z = floor(eye.getZ() + look.getZ() * d);
            if (!world.isChunkLoaded(x >> 4, z >> 4) || !CLEAR_BLOCKS.contains(
                    world.getBlockAt(x, floor(eye.getY() + look.getY() * d), z).getType())) {
                return false;
            }
        }
        return true;
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }

    /** Network thread, right before the transaction that begins a server tick; {@code lots}: the main thread draws them. */
    void begin(boolean lots) {
        UnseenPlayer won = next;
        next = null;
        TriggerTrapChecks check = lots || left > 0 ? session.check(TriggerTrapChecks.class) : null;
        if (left > 0 && (--left == 0 || check == null || check.nearing(session.context()))) {
            hide();
        }
        if (!lots || check == null || check.chance() == 0D) {
            return;
        }
        session.sink().serverDecoy(System.nanoTime(), ConnectionEvents.DECOY_LOT, 0, -1, 0);
        if (won != null && check.fits(session.context(), drawn)) {
            show(won, check);
        }
    }

    private void show(UnseenPlayer won, TriggerTrapChecks check) {
        shown = won;
        left = STAYS;
        session.sink().serverDecoy(System.nanoTime(), ConnectionEvents.DECOY_UNSEEN, won.entityId, -1, 0);
        won.show(session.user(), session.engine().protocol(), check.fixed(0) / 32D, check.fixed(1) / 32D,
                check.fixed(2) / 32D);
    }

    private void hide() {
        left = 0;
        if (session.engine().plays(session.user())) {
            shown.hide(session.user(), session.engine().protocol()); // else its world is gone
        }
        session.sink().serverDecoy(System.nanoTime(), ConnectionEvents.DECOY_GONE, shown.entityId, -1, 0);
    }

    /** Network thread: a click on an entity; true if it was on the trap, and dealt with. */
    boolean takes(WrapperPlayClientInteractEntity click, PacketReceiveEvent event, long now) {
        return takes(click.getEntityId(), click.getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK,
                event, now);
    }

    /** The same; {@code attack}: with the left button. */
    boolean takes(int entityId, boolean attack, PacketReceiveEvent event, long now) {
        if (shown == null || entityId != shown.entityId) {
            return false;
        }
        event.setCancelled(true);
        if (attack) {
            session.sink().clientHiddenAttack(now, entityId);
        }
        if (left > 0) {
            // Either hand may mean what is behind it.
            hide();
        }
        return true;
    }

    /** Main thread: the client stays when the plugin goes. */
    void stop() {
        User user = session.user();
        if (user != null) {
            ChannelHelper.runInEventLoop(user.getChannel(), () -> {
                next = null;
                if (left > 0) {
                    hide();
                }
            });
        }
    }
}
