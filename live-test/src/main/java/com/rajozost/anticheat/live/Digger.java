package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.Buf;

/**
 * The attack key on blocks: {@code PlayerControllerMP.clickBlock}, {@code onPlayerDamageBlock} and
 * {@code resetBlockRemoving}, the same in every release up to 1.21.4 but for the place of the swing
 * ({@code docs/CLIENT-1.9.md}, "Interact, FastBreak, AutoTool and Nuker"). With an empty hand, in survival.
 */
final class Digger {

    private static final int START = 0;
    private static final int ABORT = 1;
    private static final int FINISH = 2;
    /** {@code blockHitDelay} after a break. */
    private static final int DELAY = 5;

    private final int[] block = new int[3];
    private boolean hitting;
    private float damage;
    private int delay;

    /** A press of the key on the block under the crosshair ({@code clickBlock}). */
    void press(Bot bot) {
        int[] at = bot.hitBlock;
        if (hitting && same(at)) {
            return;
        }
        if (hitting) {
            send(bot, ABORT, block, at[3]);
        }
        send(bot, START, at, at[3]);
        if (perTick(bot, at) >= 1.0F) {
            destroy(bot, at);
            return;
        }
        hitting = true;
        System.arraycopy(at, 0, block, 0, 3);
        damage = 0.0F;
    }

    /** The key is down on a block ({@code onPlayerDamageBlock}): swings. */
    void hold(Bot bot) {
        int[] at = bot.hitBlock;
        if (delay > 0) {
            delay--;
        } else if (hitting && same(at)) {
            damage += perTick(bot, at);
            if (damage >= 1.0F) {
                hitting = false;
                send(bot, FINISH, at, at[3]);
                destroy(bot, at);
                damage = 0.0F;
                delay = DELAY;
            }
        } else {
            press(bot);
        }
        bot.swing();
    }

    /** The key is up, or the crosshair on no block ({@code resetBlockRemoving}); true if it gave a block up. */
    boolean release(Bot bot) {
        if (!hitting) {
            return false;
        }
        send(bot, ABORT, block, 0);
        hitting = false;
        damage = 0.0F;
        return true;
    }

    private boolean same(int[] at) {
        return at[0] == block[0] && at[1] == block[1] && at[2] == block[2];
    }

    private void destroy(Bot bot, int[] at) {
        bot.world.set(at[0], at[1], at[2], 0);
        bot.blocksDug++;
    }

    private void send(Bot bot, int status, int[] at, int face) {
        bot.send(Bot.C_DIGGING, new Buf().writeByte(status).writePosition(at[0], at[1], at[2]).writeByte(face));
    }

    /** {@code Block.getPlayerRelativeBlockHardness} of an empty hand. */
    private float perTick(Bot bot, int[] at) {
        float hardness;
        switch (bot.world.state(at[0], at[1], at[2]) >>> 4) {
            case 2: // grass
            case 13: // gravel
                hardness = 0.6F;
                break;
            case 3: // dirt
            case 12: // sand
                hardness = 0.5F;
                break;
            default:
                throw new IllegalStateException("the bots dig dirt, grass, sand and gravel only");
        }
        float speed = bot.onGround() ? 1.0F : 1.0F / 5.0F;
        return speed / hardness / 30.0F;
    }
}
