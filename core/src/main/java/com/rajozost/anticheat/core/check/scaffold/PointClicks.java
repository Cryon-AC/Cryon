package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.BlockPick;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;

/**
 * ScaffoldE for clicks that name their point to a float (1.11+ clients on a server that reads it): the look and the eye
 * height whose ray meets the point are the click's own ({@link AnchorRule}). A point on no ray the pick may have used is
 * InteractF's, and ends the chain here. One click a tick, the last. No allocation.
 */
final class PointClicks {

    /** How far the ray may pass the point: its floats, a sine table of another formula, a push the pick came before. */
    private static final double ON_RAY = 0.01D;

    private final AnchorRule rule;
    private final BlockPick pick = new BlockPick();
    private final FaceClick click = new FaceClick();
    private final float[] yaws = new float[BlockPick.MAX_ROTATIONS];
    private final float[] pitches = new float[BlockPick.MAX_ROTATIONS];
    private boolean waits;
    private boolean known;
    private double feet;
    private double scale;
    private float yaw;
    private float pitch;
    private float tickYaw;
    private float tickPitch;

    PointClicks(AnchorRule rule) {
        this.rule = rule;
    }

    /** A click at a point {@code cx, cy, cz} from the block's corner; its tick's flying packet comes after it. */
    void click(PlayerContext player, int x, int y, int z, int face, float cx, float cy, float cz) {
        SelfState self = player.self();
        ModernSelf modern = player.modernSelf();
        waits = true;
        known = face >= 0 && face < 6 && player.protocol() >= Protocols.V1_11 // older ones name a cell
                && self.hasPosition() && self.hasLook() && !player.selfPossiblyRiding()
                && !player.gameMode().possiblyAtPick(GameModeTracker.SPECTATOR, false)
                && (modern == null || modern.scale().sure());
        if (!known) {
            return;
        }
        pick.follow(player);
        click.face = face;
        click.block[0] = y;
        click.block[1] = z;
        click.block[2] = x;
        click.namesPoint(cy, cz, cx);
        click.eye[1] = self.baseZ();
        click.eye[2] = self.baseX();
        click.slack = pick.positionSlack(self);
        feet = self.baseY();
        scale = modern == null ? 1.0D : modern.scale().applied();
        yaw = self.yaw();
        pitch = self.pitch();
        tickYaw = self.tickYaw();
        tickPitch = self.tickPitch();
    }

    /** The end of the client's tick {@code now}; {@code blind}: its look may not be the player's own. */
    void tick(PlayerContext player, long now, boolean blind) {
        if (!waits) {
            return;
        }
        waits = false;
        if (blind || !known || !findRay(player)) {
            rule.reset();
        } else {
            rule.click(player, click, now);
        }
    }

    /** The eye height and look of the ray that passes closest to the point. */
    private boolean findRay(PlayerContext player) {
        int rotations = pick.rotations(yaw, pitch, player.self().yaw(), player.self().pitch(), tickYaw, tickPitch,
                player.skipsTicks(), yaws, pitches);
        double best = ON_RAY + click.slack;
        double eye = Double.NaN;
        int rotation = 0;
        for (int r = 0; r < rotations; r++) {
            click.look(pick.lookFormula(), 0, yaws[r], pitches[r]);
            for (int pose = 0; pose < BlockPick.MAX_EYES; pose++) {
                click.eye[0] = feet + scale * (pose == 0 ? SelfState.EYE_HEIGHT
                        : pose == 1 ? pick.sneakEye() : BlockPick.SWIM_EYE_HEIGHT);
                double miss = click.miss(click.look);
                if (miss <= best) {
                    best = miss;
                    eye = click.eye[0];
                    rotation = r;
                }
            }
        }
        click.eye[0] = eye;
        click.look(pick.lookFormula(), 0, yaws[rotation], pitches[rotation]);
        return eye == eye;
    }
}
