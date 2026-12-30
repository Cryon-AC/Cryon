package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.particle.Particle;
import com.github.retrooper.packetevents.protocol.particle.type.ParticleTypes;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.sound.Sound;
import com.github.retrooper.packetevents.protocol.sound.SoundCategory;
import com.github.retrooper.packetevents.protocol.sound.Sounds;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBundle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerParticle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSoundEffect;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * What a fishing bait writes to its angler. Only the invisible ones ({@link #visible} false) are sent on their own and
 * count towards AutoFishB ({@link FishBaitService}); the others are staff tests ({@link FishBaitProbes}) that find out which
 * signal a client's AutoFish reels in on: their result is only reported. Event loop.
 */
enum FishBait {
    /**
     * Splash at volume 0 and a dip of {@link #SILENT_PULSE} held for one server tick, then the 1/8000 nudge: the
     * one-tick dip is too small to see, but a client tick sees it, and the nudge keeps x = z = 0, y != 0. Without
     * the splash for a 1.9+ client.
     */
    SILENT("silent", false, "silent splash + dip of 0.06 for one tick + 1/8000 nudge (invisible)"),
    /** The hook moved 1/32 block down and back up in the same flush. */
    MOVE("move", false, "hook moved 1/32 block down and back up in the same packet (invisible)"),
    /** A dip that stays: the hook's velocity -0.12, like a real bite. */
    DIP("dip", true, "visible dip of the hook (velocity -0.12) like a real bite"),
    /** The bite's splash at its real volume. */
    SPLASH("splash", true, "audible splash (volume 0.25) like a real bite"),
    /** The bite's bubble and wake particles. */
    PARTICLES("particles", true, "bubbles and wake at the hook like a real bite"),
    /** Everything a real bite writes: splash, particles and the dip. */
    REAL("real", true, "everything a real bite sends: splash, bubbles, wake and dip"),
    /**
     * A dip held for one client tick: the velocity set to the pulse's size, then the nudge one server tick later.
     * Not judged: finds the smallest dip a client reels in on.
     */
    PULSE("pulse", false, "dip held for one tick and corrected again"),
    /**
     * A modern server's: the hook says that a fish bites ({@code FishingHook.DATA_BITING}) for one server tick, with the
     * dip that the client makes of that taken back in the same bundle. What is left of it is smaller than
     * {@link #SILENT}'s. Never on 1.8.8, whose hook has no such field.
     */
    FLAG("flag", false, "the hook's own bite flag for one tick, without its dip (invisible)");

    /**
     * The silent bait's one-tick dip (block/tick). Vape V4 reeled in on 0.05 and not on 0.045 (live, 2026-11-24); 0.05
     * held for one tick was "almost impossible to spot".
     */
    static final double SILENT_PULSE = 0.06D;
    /** The real bite's dip, -0.2 * r * r on average -0.05; a clear one. */
    static final double DIP_Y = -0.12D;
    /** -1 in the S12's 1/8000 block/tick units (PacketEvents multiplies by 8000 and truncates). */
    private static final double NUDGE_Y = -1.5D / 8000.0D;
    /** One step of an entity move (1/32 block). */
    private static final double MOVE_STEP = 1.0D / 32.0D;
    /** {@code FishingHook.DATA_BITING}, behind the eight of every entity and the hooked one. */
    private static final int BITING_INDEX = 9;
    /** The 1.8 name, written as is in the 1.8 {@code S29}; looked up once PacketEvents runs. */
    private static volatile Sound splash;

    final String id;
    final boolean visible;
    final String text;

    FishBait(String id, boolean visible, String text) {
        this.id = id;
        this.visible = visible;
        this.text = text;
    }

    /** For staff: every one but {@link #FLAG}. */
    static FishBait of(String id) {
        for (FishBait v : values()) {
            if (v != FLAG && v.id.equalsIgnoreCase(id)) {
                return v;
            }
        }
        return null;
    }

    static List<String> ids() {
        List<String> out = new ArrayList<>();
        for (FishBait v : values()) {
            if (v != FLAG) {
                out.add(v.id);
            }
        }
        return out;
    }

    /** A client can tell it from nothing at all, or is asked how small a dip it can: no fail. */
    boolean counts() {
        return !visible && this != PULSE;
    }

    /** False if this PacketEvents cannot write what it needs. */
    boolean writable() {
        return this != SILENT && this != SPLASH && this != REAL || splash() != null;
    }

    /** How far down it pulls the hook (block/tick). */
    double dip(double pulse) {
        return this == SILENT ? SILENT_PULSE : this == PULSE ? pulse : 0.0D;
    }

    /**
     * Writes it and flushes at once, so the client handles it in one frame (a dip overwritten in the same flush never
     * reaches a client tick, only a listener on the packets). {@code newer}: a 1.9+ client.
     */
    void write(User user, boolean newer, int hook, Vector3d at, double pulse) {
        switch (this) {
            case PULSE:
                pull(user, hook, pulse);
                break;
            case SILENT:
                if (!newer) {
                    // A 1.9+ client shows the subtitle of a sound it does not play for its volume.
                    splash(user, at, 0.0F);
                }
                pull(user, hook, SILENT_PULSE);
                break;
            case FLAG:
                flag(user, hook, true);
                break;
            case MOVE:
                user.writePacketSilently(new WrapperPlayServerEntityRelativeMove(hook, 0.0D, -MOVE_STEP, 0.0D, false));
                user.writePacketSilently(new WrapperPlayServerEntityRelativeMove(hook, 0.0D, MOVE_STEP, 0.0D, false));
                break;
            case DIP:
                pull(user, hook, -DIP_Y);
                break;
            case SPLASH:
                splash(user, at, 0.25F);
                break;
            case PARTICLES:
                particles(user, at);
                break;
            default: // REAL
                splash(user, at, 0.25F);
                particles(user, at);
                pull(user, hook, -DIP_Y);
                break;
        }
        user.flushPackets();
    }

    /** One that lasts, a server tick later: again, or ({@code last}) its end. */
    void goOn(User user, int hook, double pulse, boolean last) {
        if (this == FLAG) {
            flag(user, hook, !last);
        } else {
            pull(user, hook, last ? -NUDGE_Y : dip(pulse));
        }
        user.flushPackets();
    }

    /** It is held for a server tick or more, and must end. */
    boolean lasts() {
        return this == PULSE || this == SILENT || this == FLAG;
    }

    private static void pull(User user, int hook, double down) {
        user.writePacketSilently(new WrapperPlayServerEntityVelocity(hook, new Vector3d(0.0D, -down, 0.0D)));
    }

    /** One bundle: the client never runs a tick between the flag, which makes a dip of its own, and the hook at rest. */
    private static void flag(User user, int hook, boolean biting) {
        user.writePacketSilently(new WrapperPlayServerBundle());
        user.writePacketSilently(new WrapperPlayServerEntityMetadata(hook,
                Collections.singletonList(new EntityData<>(BITING_INDEX, EntityDataTypes.BOOLEAN, biting))));
        pull(user, hook, -NUDGE_Y);
        user.writePacketSilently(new WrapperPlayServerBundle());
    }

    private static void splash(User user, Vector3d at, float volume) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        // The bite's own pitch: 1 + (r - r) * 0.4 (EntityFishHook.onUpdate).
        float pitch = 1.0F + (random.nextFloat() - random.nextFloat()) * 0.4F;
        user.writePacketSilently(new WrapperPlayServerSoundEffect(splash(), SoundCategory.NEUTRAL, at, volume, pitch));
    }

    /** The bite's particles (EntityFishHook: count 1 + width * 20 = 6, spread width 0.25, speed 0.2). */
    private static void particles(User user, Vector3d at) {
        Vector3f spread = new Vector3f(0.25F, 0.0F, 0.25F);
        user.writePacketSilently(new WrapperPlayServerParticle(new Particle<>(ParticleTypes.BUBBLE), false, at, spread,
                0.2F, 6));
        user.writePacketSilently(new WrapperPlayServerParticle(new Particle<>(ParticleTypes.FISHING), false, at, spread,
                0.2F, 6));
    }

    /** {@code random.splash} as PacketEvents writes it to a 1.8 client (the key, without namespace), or null. */
    private static Sound splash() {
        Sound s = splash;
        if (s == null) {
            try {
                s = Sounds.getByNameOrCreate("random.splash");
                // As Object: ResourceLocation implements an Adventure interface that is not on the compile classpath.
                Object id = s.getSoundId();
                if (!String.valueOf(id).endsWith("random.splash")) {
                    return null;
                }
            } catch (RuntimeException e) {
                return null;
            }
            splash = s;
        }
        return s;
    }
}
