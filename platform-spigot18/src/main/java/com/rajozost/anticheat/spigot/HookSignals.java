package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerParticle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSoundEffect;
import com.rajozost.anticheat.core.ConnectionEvents;
import org.bukkit.Location;
import org.bukkit.entity.Entity;

/**
 * What the server sends about the player's own fishing hook ({@link FishHooks}): its bite, for AutoFishA, and for the
 * trace every sound and particle near it. Network thread; reads the hook's position off the main thread: a stale one is
 * at most a tick old.
 */
final class HookSignals {

    /** Sounds and particles this far (blocks) from the hook go into the trace. */
    private static final double SIGNAL_RANGE = 3.0D;
    /** And bite splashes this far count; the hook may have moved since it played the sound. */
    private static final double BITE_RANGE = 1.5D;

    private HookSignals() {
    }

    /** The bite ({@code EntityFishHook.onUpdate}) plays a splash of its own at the hook. */
    static void sound(PacketSendEvent event, Session session, long now) {
        Entity hook = session.fishHook();
        if (hook == null || !hook.isValid()) {
            return;
        }
        WrapperPlayServerSoundEffect sound = new WrapperPlayServerSoundEffect(event);
        double off = distance(hook, sound.getPosition());
        if (off > SIGNAL_RANGE || sound.getSound() == null) {
            return;
        }
        // As Object: ResourceLocation implements an Adventure interface that is not on the compile classpath.
        Object id = sound.getSound().getSoundId();
        String name = String.valueOf(id);
        session.sink().serverFishSignal(now, ConnectionEvents.FISH_SOUND, hook.getEntityId(),
                Math.round(sound.getVolume() * 1000.0F), name.hashCode(), (int) (off * 100.0D));
        if (off <= BITE_RANGE && (name.endsWith("random.splash") || name.endsWith("bobber.splash"))) {
            session.sink().serverFishBite(now);
            OutboundBridge.schedulePostTransaction(event, session);
        }
    }

    static void particle(PacketSendEvent event, Session session, long now) {
        Entity hook = session.fishHook();
        if (hook == null || !hook.isValid()) {
            return;
        }
        WrapperPlayServerParticle particle = new WrapperPlayServerParticle(event);
        double off = distance(hook, particle.getPosition());
        if (off > SIGNAL_RANGE || particle.getParticle() == null) {
            return;
        }
        // As Object: see sound().
        Object name = particle.getParticle().getType().getName();
        session.sink().serverFishSignal(now, ConnectionEvents.FISH_PARTICLE, hook.getEntityId(),
                particle.getParticleCount(), String.valueOf(name).hashCode(), (int) (off * 100.0D));
    }

    private static double distance(Entity hook, Vector3d p) {
        Location at = hook.getLocation();
        double dx = p.getX() - at.getX();
        double dy = p.getY() - at.getY();
        double dz = p.getZ() - at.getZ();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
