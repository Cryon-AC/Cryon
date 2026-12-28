package com.rajozost.anticheat.replay.clip;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.replay.NoOpConnectionEvents;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every frame of a trace, taken after the context has seen each record. A frame is a flying packet, so a burst after a lag
 * spike or a blink is seen tick by tick instead of in one jump; where the client sent nothing for a while, frames without
 * movement stand for the time it took.
 */
final class ClipFrames extends NoOpConnectionEvents implements AttackListener {

    /** Longer than any replay with the default window; a trace beyond it is shown up to here. */
    private static final int MAX_FRAMES = 3 * 60 * FightClip.FRAMES_PER_SECOND;
    private static final int MAX_PLAYERS = 128;
    private static final long FRAME_NANOS = 1_000_000_000L / FightClip.FRAMES_PER_SECOND;
    /** Ordinary jitter is not shown as a pause. */
    private static final long SLACK_NANOS = 3 * FRAME_NANOS;

    /** What is known of another player between two frames. */
    private static final class Other {
        final Figure figure;
        final double[] at = new double[6];
        boolean looked;
        float yaw;
        float pitch;
        int did;
        int pose;

        Other(int id) {
            figure = new Figure(id);
        }
    }

    private final PlayerContext context;
    final Figure flagged = new Figure(-1);
    private final Map<Integer, Other> others = new LinkedHashMap<>();
    final List<FightClip.Flag> flags = new ArrayList<>();
    /** The first frame of each world the player was in. */
    private final List<Integer> worlds = new ArrayList<>();
    float[] hits = new float[1024];
    int[] pings = new int[1024];
    private int frames;
    /** When the next frame is due if the client keeps its 20 ticks a second. */
    private long due;
    private int did;
    private float hit = Float.NaN;

    ClipFrames(PlayerContext context) {
        this.context = context;
        worlds.add(0);
    }

    int frames() {
        return frames;
    }

    boolean full() {
        return frames >= MAX_FRAMES;
    }

    /** The other players' figures, in the order they came. */
    Collection<Figure> others() {
        List<Figure> all = new ArrayList<>(others.size());
        for (Other o : others.values()) {
            all.add(o.figure);
        }
        return all;
    }

    /** The first frame of the world that {@code frame} is in. */
    int worldStart(int frame) {
        int start = 0;
        for (int w : worlds) {
            start = w <= frame ? w : start;
        }
        return start;
    }

    /** The end of the world that {@code frame} is in. */
    int worldEnd(int frame) {
        for (int w : worlds) {
            if (w > frame) {
                return w;
            }
        }
        return frames;
    }

    // ---- frames -------------------------------------------------------------------------------------------------------

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook, float yaw,
                             float pitch, boolean onGround) {
        SelfState self = context.self();
        if (!self.hasPosition() || !self.hasLook()) {
            return;
        }
        if (frames == 0) {
            due = nanos;
        }
        while (frames > 0 && nanos - due > SLACK_NANOS && !full()) {
            repeat();
            due += FRAME_NANOS;
        }
        if (full()) {
            return;
        }
        take(self);
        due += FRAME_NANOS;
    }

    private void take(SelfState self) {
        room();
        int pose = (self.sneaking() ? 2 : 0) | (self.sprinting() ? 8 : 0) | (context.hand().serverUsesItem() ? 16 : 0);
        flagged.put(frames, self.x(), self.y(), self.z(), self.yaw(), self.pitch(), Figure.SHOWN | did, pose);
        context.entities().forEach(this::meet);
        for (Other o : others.values()) {
            TrackedPlayer p = context.entities().get(o.figure.id);
            if (p != null && ClipReader.position(context, p, o.at)) {
                o.figure.put(frames, o.at[0], o.at[1], o.at[2], o.yaw, o.pitch, Figure.SHOWN | o.did, o.pose);
            } else {
                o.figure.put(frames, 0.0D, 0.0D, 0.0D, o.yaw, o.pitch, 0, 0);
            }
            o.did = 0;
        }
        hits[frames] = hit;
        long rtt = context.latency().medianRttNanos();
        pings[frames] = rtt <= 0L ? -1 : (int) (rtt / 1_000_000L);
        did = 0;
        hit = Float.NaN;
        frames++;
    }

    /** One more frame in which nothing the client did arrived. */
    private void repeat() {
        room();
        again(flagged);
        for (Other o : others.values()) {
            again(o.figure);
        }
        hits[frames] = Float.NaN;
        pings[frames] = pings[frames - 1];
        frames++;
    }

    private void again(Figure f) {
        int last = frames - 1;
        f.put(frames, f.x(last), f.y(last), f.z(last), f.yaw(last), f.pitch(last), f.has(last, Figure.SHOWN)
                ? Figure.SHOWN : 0, f.pose(last));
    }

    private void room() {
        if (frames == hits.length) {
            hits = Arrays.copyOf(hits, frames * 2);
            pings = Arrays.copyOf(pings, frames * 2);
        }
    }

    private void meet(TrackedPlayer p) {
        other(p.entityId());
    }

    /** Null when there are too many. */
    private Other other(int id) {
        Other o = others.get(id);
        if (o == null && others.size() < MAX_PLAYERS && context.entities().get(id) != null) {
            o = new Other(id);
            others.put(id, o);
            // Until its first look is known it looks at the flagged player.
            face(o);
        }
        return o;
    }

    private void face(Other o) {
        TrackedPlayer p = context.entities().get(o.figure.id);
        o.yaw = (float) Math.toDegrees(Math.atan2(-(context.self().x() - p.serverX()), context.self().z() - p.serverZ()));
    }

    // ---- what happens between them ---------------------------------------------------------------------------------------

    @Override
    public void clientSwing(long nanos) {
        did |= Figure.SWING;
    }

    /** During the flying packet that ends the attack's tick, before {@link #clientFlying} takes its frame. */
    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        Other o = other(attack.targetId);
        if (o == null) {
            return;
        }
        o.did |= Figure.ATTACKED;
        if (attack.status != AttackResult.Status.OK) {
            return;
        }
        boolean aimed = !Double.isInfinite(attack.minRayDistance) && !Double.isNaN(attack.minRayDistance);
        float reach = (float) (aimed ? attack.minRayDistance : -attack.minPointDistance);
        if (Float.isNaN(hit) || Math.abs(reach) > Math.abs(hit)) {
            hit = reach;
        }
    }

    @Override
    public void serverEntityLook(long nanos, int entityId, int yaw, int pitch) {
        Other o = other(entityId);
        if (o == null) {
            return;
        }
        o.yaw = yaw * 360.0F / 256.0F;
        o.pitch = pitch * 360.0F / 256.0F;
        if (!o.looked) {
            o.looked = true;
            o.figure.lookBefore(frames, o.yaw, o.pitch);
        }
    }

    @Override
    public void serverEntityCue(long nanos, int entityId, int cue) {
        int bit = cue == ConnectionEvents.CUE_SWING ? Figure.SWING : cue == ConnectionEvents.CUE_HURT ? Figure.HURT : 0;
        if (entityId == context.selfEntityId()) {
            // Its own swings are the ones it sent.
            did |= bit & Figure.HURT;
            return;
        }
        Other o = other(entityId);
        if (o != null) {
            o.did |= bit;
        }
    }

    @Override
    public void serverEntityFlags(long nanos, int entityId, int flags) {
        Other o = other(entityId);
        if (o != null) {
            o.pose = flags & (2 | 8 | 16);
        }
    }

    @Override
    public void serverRespawn(long nanos) {
        if (frames > 0) {
            worlds.add(frames);
        }
    }

    @Override
    public void traceFlag(long nanos, String check, boolean confirmed, int count, float magnitude, int pingMillis,
                          String detail) {
        flags.add(new FightClip.Flag(Math.max(0, frames - 1), check, confirmed, detail));
    }
}
