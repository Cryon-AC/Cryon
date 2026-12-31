package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.User;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.xray.XrayChecks;
import com.rajozost.anticheat.spigot.engine.HiddenRock;
import org.bukkit.Location;
import org.bukkit.World;

/**
 * The hidden places of one player at a time ({@link OreBaitService}). Each is a hole of one block in the rock, which only
 * its client has; over the drawn one lie two blocks of ore, over the others the rock that is really there. So a map mod
 * that draws caves shows them all alike. Main thread, but for what is marked.
 */
final class OrePlaces {

    /** From one place to the next, so that no dig is near two of them. */
    static final int APART = 2 * XrayChecks.REACH + 3;
    /** The cells beside the hole and the ones over it, as x, y, z from the hole. */
    private static final int[][] SIDES = {{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, -1, 0}, {0, 1, 0}, {1, 1, 0}};
    private static final int OVER = 5;

    final Session session;
    final World world;
    final HiddenRock.Cover cover;
    /** Where the player was when the search began. */
    final int fromX;
    final int fromY;
    final int fromZ;
    /** The search ends, or the places go, at this tick. */
    int until;
    private final HiddenRock rock;
    private final XrayChecks xray;
    private final int[] at = new int[3 * XrayChecks.MOST];
    private int count;
    private int ore;
    /** A bit for each place that the client still has. */
    private int shown;
    /** Set on the network thread once the client was sent them and the check knows of them. */
    private volatile boolean told;

    OrePlaces(Session session, XrayChecks xray, HiddenRock rock, HiddenRock.Cover cover, Location from, int until) {
        this.session = session;
        this.xray = xray;
        this.rock = rock;
        this.cover = cover;
        this.world = from.getWorld();
        this.fromX = from.getBlockX();
        this.fromY = from.getBlockY();
        this.fromZ = from.getBlockZ();
        this.until = until;
    }

    int count() {
        return count;
    }

    boolean shown() {
        return shown != 0;
    }

    // ---- the search ------------------------------------------------------------------------------------------------

    /** Takes the place with its hole there if it is deep in plain rock and far enough from the others. */
    void consider(int x, int y, int z) {
        for (int i = 0; i < count; i++) {
            if (Math.abs(x - at[3 * i]) < APART && Math.abs(y - at[3 * i + 1]) < APART
                    && Math.abs(z - at[3 * i + 2]) < APART) {
                return;
            }
        }
        if (covered(x, y, z)) {
            at[3 * count] = x;
            at[3 * count + 1] = y;
            at[3 * count + 2] = z;
            count++;
        }
    }

    private boolean covered(int x, int y, int z) {
        int r = XrayChecks.REACH;
        return rock.ore(world, x, y + 1, z) >= 0 && rock.ore(world, x + 1, y + 1, z) >= 0
                && rock.solid(world, x - r, y - r, z - r, x + 1 + r, y + 1 + r, z + r);
    }

    /** Before the draw: leaves out what has been opened since, and what the player has come too near to. */
    void prune(Location player, int nearest) {
        int kept = 0;
        for (int i = 0; i < count; i++) {
            int x = at[3 * i];
            int y = at[3 * i + 1];
            int z = at[3 * i + 2];
            if (Math.max(Math.abs(x - player.getBlockX()), Math.abs(z - player.getBlockZ())) >= nearest
                    && covered(x, y, z)) {
                at[3 * kept] = x;
                at[3 * kept + 1] = y;
                at[3 * kept + 2] = z;
                kept++;
            }
        }
        count = kept;
    }

    // ---- what the client is shown ----------------------------------------------------------------------------------

    /** Shows all of them, the ore at number {@code drawn}. */
    void show(int drawn, int until) {
        this.ore = drawn;
        this.until = until;
        shown = (1 << count) - 1;
        int[] blocks = new int[4 * count * (1 + SIDES.length)];
        int n = 0;
        for (int i = 0; i < count; i++) {
            n = add(blocks, n, i, 0, 0, 0, rock.air());
            for (int s = 0; s < SIDES.length; s++) {
                int[] side = SIDES[s];
                boolean isOre = i == ore && s >= OVER;
                if (isOre || cover == HiddenRock.Cover.NOISE) {
                    int x = at[3 * i] + side[0];
                    int y = at[3 * i + 1] + side[1];
                    int z = at[3 * i + 2] + side[2];
                    n = add(blocks, n, i, side[0], side[1], side[2],
                            isOre ? rock.ore(world, x, y, z) : rock.block(world, x, y, z));
                }
            }
        }
        int length = n;
        run(() -> {
            write(blocks, length);
            BlockFeed feed = session.blocks();
            if (feed != null) {
                feed.follow(this);
            }
            long now = System.nanoTime();
            for (int i = 0; i < count; i++) {
                record(now, ConnectionEvents.ORE_PLACE, i);
            }
            record(now, ConnectionEvents.ORE_DRAWN, ore);
            told = true;
        });
    }

    /** Gives the client the rock back where a place was reached or opened; true once none is left. */
    boolean restore() {
        if (!told) {
            return false;
        }
        int gone = shown & ~xray.open();
        if (gone != 0) {
            restore(gone);
        }
        return shown == 0;
    }

    /** Ends all of them without a result; {@code sameWorld}: the client still has the blocks. */
    void end(boolean sameWorld) {
        run(() -> record(System.nanoTime(), ConnectionEvents.ORE_OVER, 0));
        if (sameWorld && shown != 0) {
            restore(shown);
        }
        shown = 0;
    }

    private void restore(int gone) {
        int[] blocks = new int[4 * 3 * Integer.bitCount(gone)];
        int n = 0;
        for (int i = 0; i < count; i++) {
            if ((gone & 1 << i) != 0) {
                n = back(blocks, n, i, 0, 0, 0);
                if (i == ore) {
                    n = back(blocks, n, i, 0, 1, 0);
                    n = back(blocks, n, i, 1, 1, 0);
                }
            }
        }
        shown &= ~gone;
        int length = n;
        run(() -> write(blocks, length));
    }

    private int back(int[] blocks, int n, int i, int dx, int dy, int dz) {
        return add(blocks, n, i, dx, dy, dz, rock.block(world, at[3 * i] + dx, at[3 * i + 1] + dy, at[3 * i + 2] + dz));
    }

    private int add(int[] blocks, int n, int i, int dx, int dy, int dz, int state) {
        if (state < 0) {
            return n; // the chunk is not loaded, so no client has it
        }
        blocks[n] = at[3 * i] + dx;
        blocks[n + 1] = at[3 * i + 1] + dy;
        blocks[n + 2] = at[3 * i + 2] + dz;
        blocks[n + 3] = state;
        return n + 4;
    }

    private void run(Runnable packets) {
        User user = session.user();
        if (user != null) {
            ChannelHelper.runInEventLoop(user.getChannel(), packets);
        }
    }

    /** Network thread: one flush for all of them, with the transaction. */
    private void write(int[] blocks, int length) {
        for (int i = 0; i < length; i += 4) {
            session.packets.write(blocks[i], blocks[i + 1], blocks[i + 2], blocks[i + 3]);
        }
        session.packets.sendTransaction();
    }

    private void record(long now, int action, int i) {
        session.sink().serverOreBait(now, action, i, at[3 * i], at[3 * i + 1], at[3 * i + 2]);
    }

    // ---- what the server sends the client meanwhile, network thread -------------------------------------------------

    /** Something there is no whole block any more. */
    void opened(int x, int y, int z) {
        int open = xray.open();
        for (int i = 0; open != 0 && i < count; i++) {
            if ((open & 1 << i) != 0 && XrayChecks.near(x, y, z, at[3 * i], at[3 * i + 1], at[3 * i + 2])) {
                record(System.nanoTime(), ConnectionEvents.ORE_OPENED, i);
            }
        }
    }

    /** The client gets the chunk again, or loses it: what it was shown there is gone. */
    void chunk(int chunkX, int chunkZ) {
        int open = xray.open();
        for (int i = 0; open != 0 && i < count; i++) {
            if ((open & 1 << i) != 0 && at[3 * i + 2] >> 4 == chunkZ
                    && (at[3 * i] >> 4 == chunkX || at[3 * i] + 1 >> 4 == chunkX)) {
                record(System.nanoTime(), ConnectionEvents.ORE_OPENED, i);
            }
        }
    }
}
