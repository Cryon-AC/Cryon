package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCamera;
import com.rajozost.anticheat.replay.clip.FightClip;
import com.rajozost.anticheat.replay.clip.Playhead;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A fight played on one client ({@code /cryon play}): figures no other client is told of and the server has no entity
 * for. Made on the main thread; everything else runs on the connection's network thread ({@link #run}).
 */
final class PlaybackStage {

    /** The client gets the place first, then the figures. */
    private static final int WAIT_TICKS = 20;
    private static final int BAR_EVERY_TICKS = 2;
    /** The same check is not told again this soon. */
    private static final int FLAG_QUIET_FRAMES = 2 * FightClip.FRAMES_PER_SECOND;
    /** How long the bar shows a hit. */
    private static final int HIT_FRAMES = FightClip.FRAMES_PER_SECOND;

    final Session session;
    private final User user;
    private final int selfId;
    private final FightClip clip;
    private final List<PlaybackFigure> figures;
    private final Playhead playhead;
    /** One tick is waiting on the network thread: a slow connection skips ticks instead of piling them up. */
    private final AtomicBoolean ticking = new AtomicBoolean();
    private final Map<String, Integer> told = new HashMap<>();
    private int ticks;
    /** Whose eyes the client looks through; -1: its own. */
    private int eyes = -1;
    private int lastHit = -1;
    private boolean ended;

    PlaybackStage(Session session, int selfId, FightClip clip, List<PlaybackFigure> figures) {
        this.session = session;
        this.user = session.user();
        this.selfId = selfId;
        this.clip = clip;
        this.figures = figures;
        this.playhead = new Playhead(clip.frames);
    }

    /** Any thread: {@code task} on the connection's network thread, unless the stage has ended. */
    private void run(Runnable task) {
        ChannelHelper.runInEventLoop(user.getChannel(), () -> {
            if (!ended) {
                task.run();
                user.flushPackets();
            }
        });
    }

    /** Main thread, once per tick. */
    void tick() {
        if (ticking.compareAndSet(false, true)) {
            ChannelHelper.runInEventLoop(user.getChannel(), () -> {
                ticking.set(false);
                if (!ended) {
                    play();
                    user.flushPackets();
                }
            });
        }
    }

    private void play() {
        if (++ticks < WAIT_TICKS) {
            return;
        }
        if (ticks == WAIT_TICKS) {
            for (PlaybackFigure f : figures) {
                f.identity.writeJoin(user);
            }
            PlaybackText.buttons(user, "Watching " + clip.player);
        }
        int reached = playhead.advance();
        for (PlaybackFigure f : figures) {
            f.stand(user, playhead.frame(), playhead.between());
        }
        if (reached >= 0) {
            reach(reached);
        }
        if (eyes >= 0 && !figures.get(eyes).shown()) {
            look(-1);
        }
        if (ticks % BAR_EVERY_TICKS == 0) {
            PlaybackText.bar(user, clip, playhead, lastHit);
        }
    }

    private void reach(int frame) {
        for (PlaybackFigure f : figures) {
            f.act(user, frame);
        }
        if (!Float.isNaN(clip.hit(frame))) {
            lastHit = frame;
        } else if (frame - lastHit > HIT_FRAMES) {
            lastHit = -1;
        }
        for (FightClip.Flag flag : clip.flags) {
            if (flag.frame != frame) {
                continue;
            }
            Integer before = told.get(flag.check);
            if (before == null || frame - before >= FLAG_QUIET_FRAMES || frame == clip.focus) {
                told.put(flag.check, frame);
                PlaybackText.flag(user, clip, flag);
            }
        }
        if (playhead.atEnd()) {
            PlaybackText.buttons(user, "The replay is over");
        }
    }

    // ---- what the staff member asks for -------------------------------------------------------------------------------

    void pause() {
        run(playhead::togglePause);
    }

    void slow() {
        run(playhead::toggleSlow);
    }

    void again() {
        run(() -> {
            playhead.restart();
            told.clear();
            lastHit = -1;
        });
    }

    /** Through the eyes of the next player in the fight, after the last one back to its own. */
    void nextEyes() {
        run(() -> {
            for (int i = eyes + 1; i < figures.size(); i++) {
                if (figures.get(i).shown()) {
                    look(i);
                    return;
                }
            }
            look(-1);
        });
    }

    /** The sneak key leaves another's eyes, as it does for the server's own spectators. */
    void ownEyes() {
        run(() -> look(-1));
    }

    private void look(int figure) {
        if (figure == eyes) {
            return;
        }
        eyes = figure;
        // Not silently: the client sends no movement while it looks through another, which the checks have to know.
        user.writePacket(new WrapperPlayServerCamera(figure < 0 ? selfId : figures.get(figure).identity.entityId));
    }

    /** Network thread: a click on an entity; true if it was a figure, which the server does not know. */
    static boolean takes(Session session, WrapperPlayClientInteractEntity click, PacketReceiveEvent event) {
        PlaybackStage stage = session.playbackStage();
        return stage != null && stage.takes(click, event);
    }

    private boolean takes(WrapperPlayClientInteractEntity click, PacketReceiveEvent event) {
        for (int i = 0; i < figures.size(); i++) {
            if (figures.get(i).identity.entityId == click.getEntityId()) {
                event.setCancelled(true);
                if (!ended && figures.get(i).shown()
                        && click.getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
                    look(i);
                    user.flushPackets();
                }
                return true;
            }
        }
        return false;
    }

    /** Any thread: takes everything off the client again. */
    void end() {
        run(() -> {
            look(-1);
            for (PlaybackFigure f : figures) {
                f.hide(user);
                if (ticks >= WAIT_TICKS) {
                    f.identity.writeLeave(user);
                }
            }
            ended = true;
        });
    }
}
