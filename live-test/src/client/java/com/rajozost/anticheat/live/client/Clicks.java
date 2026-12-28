package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.interact.BlockClickChecks;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.tracking.ClientWorld;

import java.util.Random;

/**
 * Right clicks and digs of a real client: on whatever its own {@code Entity.pick} finds under its crosshair, for
 * {@link BlockClickChecks} to find again.
 */
final class Clicks implements ClientBlocks.World {

    /** {@code BLOCK_INTERACTION_RANGE}. */
    private static final double RANGE = 4.5D;

    record Click(RealClient.Pick on, boolean dig) {
    }

    private final BlockClickChecks checks;
    private final PlayerContext player;
    private final SharedBlocks shown;
    private final ClientBlocks blocks;
    private final ClientWorld world;
    private final Random random;
    long made;

    Clicks(PlayerContext player, SharedBlocks shown, CheckConfig config, ViolationSink sink, Random random) {
        this.player = player;
        this.shown = shown;
        this.random = random;
        checks = new BlockClickChecks(() -> config, sink);
        player.addListeners(checks);
        blocks = new ClientBlocks(shown.table());
        player.readsBlocks(blocks);
        world = new ClientWorld(shown.table(), this).of(blocks, shown.protocol());
    }

    /** {@code Minecraft.handleKeybinds}: a click of the tick, or null. */
    Click click(RealClient client) throws ReflectiveOperationException {
        RealClient.Pick on = random.nextInt(3) > 0 ? null : client.pick(RANGE);
        if (on == null) {
            return null;
        }
        made++;
        return new Click(on, random.nextInt(3) == 0);
    }

    /** As {@code ModernInboundBridge} tells it. */
    void arrives(long nanos, Click click) {
        RealClient.Pick on = click.on;
        if (click.dig) {
            int action = random.nextBoolean() ? ConnectionEvents.DIG_START : ConnectionEvents.DIG_FINISH;
            player.clientRawFields(nanos, ConnectionEvents.RAW_DIG, action, on.x(), on.y(), on.z(), on.side());
            player.clientDigging(nanos, action);
            player.digTarget(nanos, on.x(), on.y(), on.z(), -1, 0, 0);
        } else {
            player.clientClickPoint(nanos, false, on.x(), on.y(), on.z(), on.side(), (float) (on.atX() - on.x()),
                    (float) (on.atY() - on.y()), (float) (on.atZ() - on.z()));
            player.clientBlockPlace(nanos, on.side());
        }
    }

    void drain() {
        blocks.settle(this, player.latency().ackedSequence(), true, checks.answeredBefore());
        checks.drain(world);
    }

    long judged() {
        return checks.judged();
    }

    @Override
    public int state(int x, int y, int z) {
        return shown.state(x, y, z);
    }

    @Override
    public boolean unsent(int x, int y, int z) {
        return false;
    }

    @Override
    public boolean breaks(int x, int y, int z) {
        return false;
    }

    @Override
    public int block(int x, int y, int z) {
        return 0;
    }

    @Override
    public int handled() {
        return -1;
    }
}
