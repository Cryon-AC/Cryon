package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.PacketBlocks;
import com.rajozost.anticheat.spigot.engine.WorldBlocks;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.Arrays;

/**
 * The server's world for one drain lane, while the main thread waits for it: the chunks around the lane's players are
 * looked up once per drain, so a block costs a few reads and nothing is allocated.
 */
final class WorldReader implements WorldBlocks {

    private static final int CHUNKS = 64;
    /** The client may dig a little faster than the server knows: an effect that ends, a tool just taken. */
    private static final float AT_ONCE = 0.7F;
    /**
     * A dig is this much slower in the air, and as much again with the eyes under water. The server may take the player
     * for either when its client no longer does, or not yet: after a move that it refused, and while water or packets are
     * on their way.
     */
    private static final float SLOWER = 5.0F;
    private static final Object[] NONE = new Object[0];

    private final long[] keys = new long[CHUNKS];
    /** The chunk's sections, {@link #NONE} if it is not loaded; null if not looked up. */
    private final Object[][] sections = new Object[CHUNKS][];
    private final Object[][] changed = new Object[CHUNKS][];
    private World world;
    private Object level;
    private int minSection;
    private Player player;
    private final Armor armor = new Armor();
    /** What the player's client is shown. */
    private ClientView view;

    /** What was looked up in the last tick no longer holds. */
    @Override
    public void begin() {
        Arrays.fill(sections, null);
        Arrays.fill(changed, null);
        world = null;
        level = null;
        player = null;
    }

    @Override
    public void enter(Player player, PacketBlocks shown) {
        this.player = player;
        this.view = ((ServerPacketBlocks) shown).view;
        World w = player.getWorld();
        if (w != world) {
            begin();
            this.player = player;
            world = w;
            level = ServerBlocks.level(w);
            minSection = w.getMinHeight() >> 4;
        }
    }

    private int chunk(int x, int z) {
        int cx = x >> 4;
        int cz = z >> 4;
        int slot = (cx & 7) << 3 | cz & 7;
        long key = (long) cx << 32 | cz & 0xFFFFFFFFL;
        if (sections[slot] == null || keys[slot] != key) {
            Object[] found = ServerBlocks.sections(level, cx, cz);
            sections[slot] = found == null ? NONE : found;
            changed[slot] = found == null ? null : ServerBlocks.changed(level, cx, cz);
            keys[slot] = key;
        }
        return slot;
    }

    @Override
    public int state(int x, int y, int z) {
        Object[] s = sections[chunk(x, z)];
        return s == NONE ? BlockStates.UNKNOWN : view.state(ServerBlocks.id(s, minSection, x, y, z), y);
    }

    @Override
    public boolean unsent(int x, int y, int z) {
        Object[] c = changed[chunk(x, z)];
        return c != null && ServerBlocks.changed(c, minSection, x, y, z);
    }

    @Override
    public boolean breaks(int x, int y, int z) {
        Object[] s = sections[chunk(x, z)];
        if (s == NONE || player.getGameMode() == GameMode.CREATIVE) {
            return s != NONE;
        }
        int id = view.shown(ServerBlocks.id(s, minSection, x, y, z));
        return id < 0 || ServerBlocks.digging(player, level, ServerBlocks.byId(id), x, y, z) >= atOnce();
    }

    private float atOnce() {
        float dry = onGround() ? AT_ONCE : AT_ONCE / SLOWER;
        return ServerBlocks.underWater(player) ? dry / SLOWER : dry;
    }

    @Override
    public int block(int x, int y, int z) {
        Object[] s = sections[chunk(x, z)];
        return s == NONE ? -1 : view.block(ServerBlocks.id(s, minSection, x, y, z));
    }

    @Override
    public int handled() {
        return ServerBlocks.handled(player);
    }

    @Override
    public boolean away() {
        return player.isInsideVehicle() || player.isSleeping();
    }

    @Override
    public boolean glider() {
        return ServerEntities.glider(player);
    }

    @Override
    public int riptide() {
        return ModernItems.riptide(player.getInventory());
    }

    @Override
    public boolean rain(double x, double y, double z) {
        return player.getPlayerWeather() != null || ServerBlocks.rain(level, x, y, z);
    }

    @Override
    public int worn() {
        return armor.worn(player, view.protocol < Protocols.V1_21);
    }

    /** The attribute that makes lava run faster there is the nether's alone in vanilla. */
    @Override
    public boolean ultraWarm() {
        return world.getEnvironment() == World.Environment.NETHER;
    }

    @SuppressWarnings("deprecation") // the client's own word: that is what its dig went by
    private boolean onGround() {
        return player.isOnGround();
    }
}
