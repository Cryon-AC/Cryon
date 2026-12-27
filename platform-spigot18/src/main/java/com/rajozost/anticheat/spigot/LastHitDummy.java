package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.rajozost.anticheat.core.check.killaura.LastHitChecks;
import com.rajozost.anticheat.core.check.killaura.LastHitVerdict;
import com.rajozost.anticheat.core.shield.ShieldSettings;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

/**
 * {@code /cryon probe <player> lasthit}: the last-hit trap without a guard. One client is shown a guard of its own that
 * strafes in front of it, first healthy, then about to die, with the same copy a real guard gets ({@link LastHitCopy}).
 * No hit reaches the server and nothing is reported but the result, to the staff member who asked.
 */
final class LastHitDummy {

    private static final int WEAK_AT_TICK = 80;
    private static final int END_TICK = 280;
    private static final double DISTANCE = 2.6D;
    /** Blocks per tick to one side, for this many ticks at a time. */
    private static final double STRAFE = 0.1D;
    private static final int STRAFE_TICKS = 15;
    private static final float WEAK_HEALTH = 4.0F;
    private static final int HURT = 2;
    private static final long HURT_NANOS = 500_000_000L;

    private final Session session;
    private final User user;
    private final CopyIdentity guard;
    private final LastHitCopy copy;
    private final int fixedX;
    private final int fixedY;
    private final int fixedZ;
    private final float yaw;
    // Network thread; the main thread reads them when the test is over.
    private int movedX;
    private int movedZ;
    private long hurtNanos;
    private volatile int guardHits;
    private volatile int copyHits;
    private volatile int proven;

    private LastHitDummy(Session session, CopyIdentity guard, CopyIdentity copy, Location at,
                         Supplier<ShieldSettings> shield) {
        this.session = session;
        this.user = session.user();
        this.guard = guard;
        double turn = Math.toRadians(at.getYaw());
        fixedX = fixed(at.getX() - Math.sin(turn) * DISTANCE);
        fixedY = fixed(at.getY());
        fixedZ = fixed(at.getZ() + Math.cos(turn) * DISTANCE);
        yaw = at.getYaw() + 180.0F;
        this.copy = new LastHitCopy(session, copy, guard.entityId, yaw, 0.0F, 20.0F, true, shield,
                (verdict, flags) -> judged(verdict));
    }

    /** Main thread. Starts the test on {@code target}; null, or why it cannot. */
    static String start(JavaPlugin plugin, Session session, Player target, Supplier<ShieldSettings> shield,
                        CommandSender staff) {
        if (session.user() == null || session.check(LastHitChecks.class) == null) {
            return "this client is not checked";
        }
        if (target.isDead() || target.isInsideVehicle() || target.getGameMode() == GameMode.SPECTATOR) {
            return "the player is dead, riding or a spectator";
        }
        if (session.lastHitCopy() != null && !session.lastHitCopy().gone()) {
            return "the player is in a fight with a guard";
        }
        List<TextureProperty> skin = CopyLooks.skin(target);
        CopyIdentity guard = CopyIdentity.create(target, null, skin, -1);
        CopyIdentity copy = CopyIdentity.create(target, target, skin, -1);
        if (guard == null || copy == null) {
            return "this PacketEvents cannot write the packets";
        }
        LastHitDummy dummy = new LastHitDummy(session, guard, copy, target.getLocation(), shield);
        List<Equipment> gear = CopyLooks.iron();
        session.setLastHitDummy(dummy);
        session.setLastHitCopy(dummy.copy);
        dummy.run(() -> dummy.spawn(gear));
        dummy.schedule(plugin, target.getName(), Math.cos(Math.toRadians(target.getLocation().getYaw())),
                Math.sin(Math.toRadians(target.getLocation().getYaw())), staff);
        return null;
    }

    private void schedule(JavaPlugin plugin, String name, double sideX, double sideZ, CommandSender staff) {
        new BukkitRunnable() {
            private int tick;
            private double side;

            @Override
            public void run() {
                tick++;
                if (tick >= END_TICK || copy.gone()) {
                    cancel();
                    boolean ran = tick > WEAK_AT_TICK;
                    LastHitDummy.this.run(LastHitDummy.this::despawn);
                    // The last hits are judged with the client's next tick.
                    Bukkit.getScheduler().runTaskLater(plugin, () -> report(staff, name, ran), 10L);
                    return;
                }
                side += tick / STRAFE_TICKS % 2 == 0 ? STRAFE : -STRAFE;
                double at = side;
                LastHitDummy.this.run(() -> move(at * sideX, at * sideZ));
                if (tick == WEAK_AT_TICK) {
                    LastHitDummy.this.run(LastHitDummy.this::weaken);
                }
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    private void run(Runnable task) {
        ChannelHelper.runInEventLoop(user.getChannel(), task);
    }

    private static int fixed(double blocks) {
        return (int) Math.floor(blocks * 32.0D);
    }

    private static EntityData<?> health(float health) {
        return new EntityData<>(6, EntityDataTypes.FLOAT, health);
    }

    private void spawn(List<Equipment> gear) {
        guard.writeJoin(user);
        List<EntityData<?>> data = new ArrayList<>(3);
        data.add(new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0));
        data.add(health(20.0F));
        data.add(new EntityData<>(10, EntityDataTypes.BYTE, (byte) 0x7F));
        user.sendPacketSilently(new WrapperPlayServerSpawnPlayer(guard.entityId, guard.uuid,
                new Vector3d(fixedX / 32.0D, fixedY / 32.0D, fixedZ / 32.0D), yaw, 0.0F, data));
        for (Equipment piece : gear) {
            user.sendPacketSilently(new WrapperPlayServerEntityEquipment(guard.entityId,
                    Collections.singletonList(piece)));
        }
        user.sendPacketSilently(new WrapperPlayServerEntityHeadLook(guard.entityId, yaw));
        // Tracked like a real player, so the copy is placed behind it and proven against it.
        session.sink().serverSpawnPlayer(System.nanoTime(), guard.entityId, fixedX, fixedY, fixedZ);
        copy.spawn((byte) 0, gear);
    }

    private void move(double x, double z) {
        int toX = fixed(x);
        int toZ = fixed(z);
        int dx = toX - movedX;
        int dz = toZ - movedZ;
        if (dx == 0 && dz == 0) {
            return;
        }
        movedX = toX;
        movedZ = toZ;
        user.sendPacketSilently(new WrapperPlayServerEntityRelativeMove(guard.entityId, dx / 32.0D, 0.0D, dz / 32.0D,
                true));
        session.sink().serverEntityRelativeMove(System.nanoTime(), guard.entityId, dx, 0, dz, true);
    }

    private void weaken() {
        user.sendPacketSilently(new WrapperPlayServerEntityMetadata(guard.entityId,
                Collections.<EntityData<?>>singletonList(health(WEAK_HEALTH))));
        copy.guardHealth(WEAK_HEALTH);
        copy.move(true);
    }

    private void despawn() {
        copy.despawn();
        user.sendPacketSilently(new WrapperPlayServerDestroyEntities(guard.entityId));
        guard.writeLeave(user);
        session.sink().serverDestroyEntities(System.nanoTime(), new int[]{guard.entityId});
    }

    private void judged(LastHitVerdict verdict) {
        copyHits++;
        proven += verdict.proven() ? 1 : 0;
    }

    /** Network thread, a click on an entity: true if it was on the dummy. The server does not know it. */
    boolean takes(WrapperPlayClientInteractEntity click, PacketReceiveEvent event, long now) {
        if (click.getEntityId() != guard.entityId) {
            return false;
        }
        event.setCancelled(true);
        if (click.getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
            session.sink().clientHiddenAttack(now, guard.entityId);
            guardHits++;
            if (now - hurtNanos >= HURT_NANOS) {
                hurtNanos = now;
                user.sendPacketSilently(new WrapperPlayServerEntityStatus(guard.entityId, HURT));
            }
        }
        return true;
    }

    private void report(CommandSender staff, String name, boolean ran) {
        staff.sendMessage(ChatTheme.PREFIX + "Last-hit test on " + ChatColor.AQUA + name + ChatColor.WHITE + ": "
                + result(ran, guardHits, copyHits, proven));
        staff.sendMessage(ChatColor.WHITE + " Hits: guard " + ChatColor.AQUA + guardHits + ChatColor.WHITE + ", copy "
                + ChatColor.AQUA + copyHits + ChatColor.WHITE + " (" + ChatColor.AQUA + proven + ChatColor.WHITE
                + " proven)");
    }

    static String result(boolean ran, int guardHits, int copyHits, int proven) {
        if (!ran) {
            return LastHitFight.word(ChatColor.YELLOW, "DID NOT RUN") + "the player left, died or got too far away.";
        }
        if (proven > 0) {
            return LastHitFight.word(ChatColor.RED, "CAUGHT") + "it hit the hidden copy through the guard. No normal"
                    + " player can.";
        }
        if (copyHits > 0) {
            return LastHitFight.word(ChatColor.YELLOW, "UNCLEAR") + "it hit the copy, but only where a normal player can"
                    + " too. Try again.";
        }
        return guardHits > 0 ? LastHitFight.word(ChatColor.GREEN, "NOT CAUGHT") + "it only hit the guard in front."
                : LastHitFight.word(ChatColor.YELLOW, "NO HITS") + "it hit neither the guard nor the copy.";
    }
}
