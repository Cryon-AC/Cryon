package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.blocks.PlayerBlocks;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.movement.BlockHardness;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.PistonMove;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.self.ClientBorder;
import com.rajozost.anticheat.core.util.BoxSet;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.NumericBlocks;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Boat;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Ghast;
import org.bukkit.entity.Giant;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.entity.Slime;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import static com.rajozost.anticheat.core.movement.PlayerPhysics.floor;

/**
 * The server's blocks for PredictionA, read while the main thread waits for the drains (one instance per drain lane): {@code id << 4 | data}, or {@link #UNKNOWN} where the chunk is
 * not loaded or the client may not hold the server's state ({@link BlockSync}, a recent block event). A predicted
 * tick reads a few hundred cells, mostly the same ones for every input tried: each cell is looked up once per client
 * tick in a window around the player ({@link #WINDOW}), without allocating, and only blocks whose shape depends on
 * their data cost a {@code getBlockAt}.
 */
final class BukkitPredictionWorld implements PredictionWorld, BlockSync.StartBreaks {

    /** Window half-size around the player (cells): the moves of one tick reach at most about two blocks. */
    private static final int WINDOW = 4;
    private static final int SIDE = WINDOW * 2 + 1;
    private static final int HEIGHT = 10;

    /** {@code HASTE} on a newer server, which still knows it by this name. */
    private static final PotionEffectType HASTE = PotionEffectType.getByName("FAST_DIGGING");

    private final NumericBlocks numbers;
    private final RecentChanges recent;
    private Player player;
    private World world;
    private BlockSync sync;
    /** The client's own blocks, or null where they are not followed; {@link #own} where the checks read them. */
    private OwnBlocks ownWorld;
    private PlayerBlocks own;
    private long now;
    private long acked;
    private long tickNanos;
    private java.util.UUID self;
    /** A cell of this generation was not simply the world's state: it may depend on the tick's time (a dig). */
    private boolean timeDependent;
    /** Haste amplifier now (-1 none), read once per drain when a dug block needs it; {@code Integer.MIN_VALUE} unread. */
    private int haste = Integer.MIN_VALUE;
    /** The highest Haste amplifier the client may still have in this tick ({@link #clientHaste}). */
    private int clientHaste = -1;
    private int ox;
    private int oy;
    private int oz;
    private final int[] cache = new int[SIDE * SIDE * HEIGHT];
    private final int[] stamp = new int[SIDE * SIDE * HEIGHT];
    private int generation;
    /** The generation {@link #untouched} was asked for. */
    private int askedGeneration;
    /** {@link BlockSync#untouched} for the whole window. */
    private boolean untouched;
    private final BorderCells border = new BorderCells();
    /** Fallback ({@link ClientBorder#NOT_KNOWN}): blocks outside the server's border are stone ({@link BorderCells#walled}). */
    private boolean walled;
    /** The client's border at the tick ({@link ClientBorder#at}). */
    private ClientBorder clientBorder;
    private int borderInside = ClientBorder.NOT_KNOWN;
    /** {@link #borderInside} was read for this player's drain. */
    private boolean borderRead;
    private final double[] borderBounds = new double[8];
    private final double[] borderPrevious = new double[8];
    /**
     * When each player was last outside the world border: its client may count it outside for a while after. Shared
     * by every drain lane (a player may be drained on any of them).
     */
    private final java.util.Map<java.util.UUID, Long> outsideBorder;
    private static final long OUTSIDE_NANOS = 10_000_000_000L;
    /** Depth Strider of the armor, read once per drain ({@code -1} unread). */
    private int strider = -1;
    /** Per drain: 1 if a hotbar item has Knockback, 0 if none, -1 not read yet. */
    private int knockback = -1;
    private boolean aloneKnown;
    private boolean pushKnown;
    /** Boxes of the players and mobs near the player, grown by their margin ({@link #pushFree}). Read once per drain. */
    private final BoxSet pushers = new BoxSet();
    /**
     * How far the client's copy of a player or mob may be from the server's: interpolation (3 ticks) and the ping
     * behind it, plus the entity's speed for that long.
     */
    private static final double PUSHER_MARGIN = 1.0D;
    /** Half width and height that hold every other mob's box (iron golem 1.4 wide, enderman 2.9 high). */
    private static final double PUSHER_HALF = 0.7D;
    private static final double PUSHER_HEIGHT = 3.0D;
    /** A player's velocity on the server says nothing of its walk: up to a sprint-jump for 2 ticks of delay. */
    private static final double PLAYER_MARGIN = 1.0D;
    /** Boats and minecarts this far from the player (the moves drained plus their size) may block its move. */
    private static final double ALONE_REACH = 8.0D;
    /**
     * How far the client's copy of a boat or minecart may be from the server's: it interpolates towards each position
     * over 3 ticks (boats 5 more with a rider) and moves it itself meanwhile; plus the entity's speed for the ping.
     */
    private static final double OBSTACLE_MARGIN = 1.0D;
    private static final double OBSTACLE_SPEED_TICKS = 10.0D;
    /**
     * A boat or minecart at rest ({@link #parked}): the client's copy is where the last position packet put it, which
     * the tracker sends only after 4/32 of a move (EntityTrackerEntry), in 1/32 steps, and has long stopped
     * interpolating towards it.
     */
    private static final double PARKED_MARGIN = 5.0D / 32.0D;
    /** At rest: the server's position has not changed for this long (any ping, the 3-5 ticks of interpolation). */
    private static final long PARKED_NANOS = 3_000_000_000L;
    /** Vehicles whose rest this lane follows; beyond it the oldest seen is forgotten (and counts as moving). */
    private static final int PARKED_SLOTS = 64;
    private final int[] parkedId = new int[PARKED_SLOTS];
    private final double[] parkedPos = new double[PARKED_SLOTS * 3];
    private final long[] parkedSince = new long[PARKED_SLOTS];
    private final long[] parkedSeen = new long[PARKED_SLOTS];
    private int parkedUsed;
    /** Boxes of the boats and minecarts near the player, grown by their margin. Read once per drain. */
    private final BoxSet obstacles = new BoxSet();
    private int[] obstacleIds = new int[16];
    private int clientProtocol;
    /** {@link #knownBoats}. */
    private int[] knownIds;
    private int knownBoats;
    /** Filled by {@code getLocation(Location)} instead of a new Location per drain. */
    private final Location here = new Location(null, 0, 0, 0);

    private final PistonCells pistons;
    /** Piston moves followed at once ({@link #pistonMoves}); more and the ticks near them are not judged. */
    private static final int MAX_MOVES = 4;
    /** Moves read from {@link BlockSync} at once (the client is sent every move within 64 blocks). */
    private static final int READ_MOVES = 32;
    /**
     * Blocks from the player to a piston beyond which its move is not followed: 12 pushed blocks and the head, plus
     * the farthest a player gets in the move's 3 ticks.
     */
    private static final double NEAR = 20.0D;
    private final PistonMove[] listedMoves = new PistonMove[READ_MOVES];
    private final int[] listedEvents = new int[READ_MOVES * 3];
    private final long[] listedKeys = new long[MAX_MOVES];
    /** Listed moves for the tick, or {@code MAX_MOVES + 1} for more than can be followed. */
    private int listed;

    BukkitPredictionWorld(NumericBlocks numbers, RecentChanges recent, PistonCells pistons,
                          java.util.Map<java.util.UUID, Long> outsideBorder) {
        this.numbers = numbers;
        this.recent = recent;
        this.pistons = pistons;
        this.outsideBorder = outsideBorder;
    }

    void use(Player player, int protocol, BlockSync sync, OwnBlocks ownWorld, ClientBorder clientBorder, long now) {
        clientProtocol = protocol;
        this.ownWorld = ownWorld;
        this.own = ownWorld != null && ownWorld.used ? ownWorld.blocks : null;
        this.clientBorder = clientBorder;
        borderRead = false;
        this.player = player;
        this.self = player.getUniqueId();
        this.world = player.getWorld();
        this.sync = sync;
        this.now = now;
        listed = 0;
        Location l = player.getLocation(here);
        walled = border.walled(world, l.getX(), l.getZ(), now);
        if (!walled) {
            outsideBorder.put(self, now);
        } else if (!outsideBorder.isEmpty()) {
            Long out = outsideBorder.get(self);
            if (out != null && now - out < OUTSIDE_NANOS) {
                walled = false;
            } else if (out != null) {
                outsideBorder.remove(self);
            }
        }
        ox = floor(l.getX()) - WINDOW;
        oy = floor(l.getY()) - 4;
        oz = floor(l.getZ()) - WINDOW;
        generation++;
        timeDependent = false;
        // A reader before PredictionA (PhaseC/D, peek) may have left its last tick here: PredictionA's first tick is
        // always counted.
        tickNanos = Long.MIN_VALUE;
        haste = Integer.MIN_VALUE;
        aloneKnown = false;
        pushKnown = false;
        strider = -1;
        knockback = -1;
    }

    @Override
    public void at(long ackedSequence) {
        at(ackedSequence, tickNanos);
    }

    @Override
    public void at(long ackedSequence, long tickNanos) {
        if (tickNanos != this.tickNanos) {
            sync.clientTick();
        }
        peek(ackedSequence, tickNanos);
    }

    @Override
    public void peek(long ackedSequence, long tickNanos) {
        if ((!borderRead || tickNanos != this.tickNanos) && borderChanged(tickNanos)) {
            generation++;
        }
        borderRead = true;
        if (ackedSequence != acked || (timeDependent && tickNanos != this.tickNanos)) {
            acked = ackedSequence;
            generation++;
            timeDependent = false;
        }
        this.tickNanos = tickNanos;
        if (ownWorld != null) {
            ownWorld.read(ackedSequence, tickNanos);
        }
        listPistons();
    }

    /**
     * The piston moves this client may be in the middle of: those {@link BlockSync#pistonList} gives whose every cell
     * only that move changed in the window ({@link PistonCells}). A move with a cell another change touched is left
     * out: its cells stay {@link #UNKNOWN} as before.
     */
    private void listPistons() {
        int n = sync.pistonList(acked, now, listedMoves, listedEvents, READ_MOVES);
        if (n < 0) {
            if (listed != MAX_MOVES + 1) {
                generation++;
            }
            listed = MAX_MOVES + 1;
            return;
        }
        int kept = 0;
        Location l = player.getLocation(here);
        for (int i = 0; i < n; i++) {
            PistonMove m = listedMoves[i];
            long key = PistonCells.key(m.x, m.y, m.z);
            if (Math.abs(m.x + 0.5D - l.getX()) > NEAR || Math.abs(m.y + 0.5D - l.getY()) > NEAR
                    || Math.abs(m.z + 0.5D - l.getZ()) > NEAR || !onlyThisMove(m, key)) {
                continue;
            }
            if (kept == MAX_MOVES) {
                // More than can be followed: their ticks are not judged (PistonHypotheses).
                if (listed != MAX_MOVES + 1) {
                    generation++;
                }
                listed = MAX_MOVES + 1;
                return;
            }
            listedMoves[kept] = m;
            listedKeys[kept] = key;
            System.arraycopy(listedEvents, i * 3, listedEvents, kept * 3, 3);
            kept++;
        }
        for (int i = kept; i < n; i++) {
            listedMoves[i] = null;
        }
        if (kept != listed) {
            generation++;
        }
        listed = kept;
    }

    private boolean onlyThisMove(PistonMove m, long key) {
        int ox = PistonMove.offsetX(m.facing);
        int oy = PistonMove.offsetY(m.facing);
        int oz = PistonMove.offsetZ(m.facing);
        if (pistons.piston(world, m.x, m.y, m.z) != key || pistons.piston(world, m.x + ox, m.y + oy, m.z + oz) != key) {
            return false;
        }
        for (int i = 0; i < m.blocks(); i++) {
            if (pistons.piston(world, m.blockX(i), m.blockY(i), m.blockZ(i)) != key
                    || pistons.piston(world, m.cellX(i), m.cellY(i), m.cellZ(i)) != key) {
                return false;
            }
        }
        for (int i = 0; i < m.brokenBlocks(); i++) {
            if (pistons.piston(world, m.brokenX(i), m.brokenY(i), m.brokenZ(i)) != key) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int pistonMoves() {
        return listed;
    }

    @Override
    public PistonMove pistonMove(int i) {
        return listedMoves[i];
    }

    @Override
    public int pistonEvent(int i, int event) {
        return listedEvents[i * 3 + event];
    }

    @Override
    public void clientHaste(int amplifier) {
        if (amplifier != clientHaste) {
            clientHaste = amplifier;
            // Cached cells may hold a dug block's answer for the other level.
            generation++;
        }
    }

    /**
     * Riding or sleeping only: flight is predicted from the client's own packets (C13, S39; see ClientFlight), so a
     * player who may fly or flies is judged.
     */
    @Override
    public boolean flying() {
        return player.isInsideVehicle() || player.isSleeping();
    }

    /**
     * True if no boat or minecart (the only entities the 1.8.9 client collides with: {@code getCollisionBox}; players
     * and mobs never push the client's own player) may be in the box: their boxes near the player are read once per
     * drain (one entity scan per player and server tick) and grown by how far the client's copy may be.
     */
    @Override
    public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (!aloneKnown) {
            aloneKnown = true;
            obstacles.clear();
            for (Entity e : EntityScans.near(player, ALONE_REACH, ALONE_REACH, ALONE_REACH)) {
                double half;
                double height;
                if (e instanceof Boat) {
                    half = 0.75D;
                    height = 0.6D;
                } else if (e instanceof Minecart && Protocols.newerThan18(clientProtocol)) {
                    // Before 1.9 the client's player walks through it: getCollisionBoundingBox is null, and only the
                    // server pushes.
                    half = 0.49D;
                    height = 0.7D;
                } else {
                    continue;
                }
                Location l = e.getLocation(here);
                org.bukkit.util.Vector v = e.getVelocity();
                double speed = Math.sqrt(v.getX() * v.getX() + v.getY() * v.getY() + v.getZ() * v.getZ());
                double m = (parked(e.getEntityId(), l) ? PARKED_MARGIN : OBSTACLE_MARGIN)
                        + OBSTACLE_SPEED_TICKS * speed;
                if (obstacles.size() == obstacleIds.length) {
                    obstacleIds = java.util.Arrays.copyOf(obstacleIds, 2 * obstacles.size());
                }
                obstacleIds[obstacles.size()] = e.getEntityId();
                obstacles.add(l.getX() - half - m, l.getY() - m, l.getZ() - half - m,
                        l.getX() + half + m, l.getY() + height + m, l.getZ() + half + m);
            }
        }
        for (int i = 0; i < obstacles.size(); i++) {
            if (!known(obstacleIds[i]) && obstacles.overlaps(i, minX, minY, minZ, maxX, maxY, maxZ)) {
                return false;
            }
        }
        return !obstacles.merged();
    }

    private boolean known(int id) {
        for (int i = 0; i < knownBoats; i++) {
            if (knownIds[i] == id) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void knownBoats(int[] ids, int n) {
        knownIds = ids;
        knownBoats = n;
    }

    /**
     * The boxes of the players and mobs near {@code player} that a 1.9+ client may push its own player away from, grown
     * by how far the client's copy of each may be from the server's ({@link #pushFree}).
     * Main thread or a drain lane (entity scans through {@link EntityScans}).
     */
    static void scanPushers(Player player, Location here, BoxSet out) {
        out.clear();
        for (Entity e : EntityScans.near(player, ALONE_REACH, ALONE_REACH, ALONE_REACH)) {
            if (!(e instanceof LivingEntity) || e instanceof ArmorStand || e == player) {
                continue;
            }
            Location l = e.getLocation(here);
            double half = PUSHER_HALF;
            double height = PUSHER_HEIGHT;
            if (e instanceof Slime) {
                // 1.8 EntitySlime.setSize: 0.51F x size wide and high (magma cubes too).
                int size = ((Slime) e).getSize();
                half = 0.255D * size;
                height = 0.51D * size;
            } else if (e instanceof Ghast) {
                half = 2.0D;
                height = 4.0D;
            } else if (e instanceof Giant || e instanceof EnderDragon) {
                half = 8.0D;
                height = 12.0D;
            }
            double m;
            if (e instanceof Player) {
                m = PLAYER_MARGIN;
            } else {
                org.bukkit.util.Vector v = e.getVelocity();
                double speed = Math.sqrt(v.getX() * v.getX() + v.getY() * v.getY() + v.getZ() * v.getZ());
                m = PUSHER_MARGIN + OBSTACLE_SPEED_TICKS * speed;
            }
            out.add(l.getX() - half - m, l.getY() - m, l.getZ() - half - m,
                    l.getX() + half + m, l.getY() + height + m, l.getZ() + half + m);
        }
    }

    /**
     * {@code LivingEntity.pushEntities} of a 1.9+ client: every living entity but armor stands may push its own player
     * (other players too: whether the translator turns collisions off is not known here). Entity scans go through
     * {@link EntityScans} (lanes, #144).
     */
    @Override
    public boolean pushFree(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (!pushKnown) {
            pushKnown = true;
            scanPushers(player, here, pushers);
        }
        return !pushers.overlaps(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * True if this vehicle's position has stayed the same for {@link #PARKED_NANOS} as far as this lane has seen it
     * (seen first, or moved since: not yet). Per lane: any lane's view of a vehicle only starts the rest later.
     */
    private boolean parked(int id, Location l) {
        double x = l.getX();
        double y = l.getY();
        double z = l.getZ();
        int slot = -1;
        for (int k = 0; k < parkedUsed; k++) {
            if (parkedId[k] == id) {
                slot = k;
                break;
            }
        }
        if (slot < 0) {
            if (parkedUsed < PARKED_SLOTS) {
                slot = parkedUsed++;
            } else {
                slot = 0;
                for (int k = 1; k < PARKED_SLOTS; k++) {
                    if (parkedSeen[k] < parkedSeen[slot]) {
                        slot = k;
                    }
                }
            }
            parkedId[slot] = id;
            parkedPos[slot * 3] = Double.NaN;
        }
        parkedSeen[slot] = now;
        int i = slot * 3;
        if (parkedPos[i] != x || parkedPos[i + 1] != y || parkedPos[i + 2] != z) {
            parkedPos[i] = x;
            parkedPos[i + 1] = y;
            parkedPos[i + 2] = z;
            parkedSince[slot] = now;
            return false;
        }
        return now - parkedSince[slot] >= PARKED_NANOS;
    }

    @Override
    public boolean knockbackItem() {
        if (knockback < 0) {
            knockback = 0;
            org.bukkit.inventory.PlayerInventory inventory = player.getInventory();
            for (int slot = 0; slot < 9; slot++) {
                ItemStack item = inventory.getItem(slot);
                if (item != null && item.getEnchantmentLevel(Enchantment.KNOCKBACK) > 0) {
                    knockback = 1;
                    break;
                }
            }
        }
        return knockback == 1;
    }

    @Override
    public int depthStrider() {
        if (strider >= 0) {
            return strider;
        }
        // EnchantmentHelper.getDepthStriderModifier: the highest level on any armor piece (EntityPlayer.getInventory
        // is the armor), capped at 3 by moveEntityWithHeading.
        int level = 0;
        for (ItemStack piece : player.getInventory().getArmorContents()) {
            if (piece != null) {
                level = Math.max(level, piece.getEnchantmentLevel(Enchantment.DEPTH_STRIDER));
            }
        }
        strider = Math.min(3, level);
        return strider;
    }

    @Override
    public int bootsStrider() {
        if (depthStrider() == 0) {
            return 0;
        }
        ItemStack boots = player.getInventory().getBoots();
        return boots == null ? 0 : Math.min(3, boots.getEnchantmentLevel(Enchantment.DEPTH_STRIDER));
    }

    @Override
    public int state(int x, int y, int z) {
        int cx = x - ox;
        int cy = y - oy;
        int cz = z - oz;
        if (cx < 0 || cy < 0 || cz < 0 || cx >= SIDE || cy >= HEIGHT || cz >= SIDE) {
            return read(x, y, z, false);
        }
        int i = (cy * SIDE + cz) * SIDE + cx;
        if (stamp[i] != generation) {
            if (askedGeneration != generation) {
                askedGeneration = generation;
                untouched = sync.untouched(ox, oy, oz, ox + SIDE - 1, oy + HEIGHT - 1, oz + SIDE - 1, acked, now);
            }
            cache[i] = read(x, y, z, untouched);
            stamp[i] = generation;
        }
        return cache[i];
    }

    @Override
    public boolean serverAt(double[] out) {
        Location l = player.getLocation(here);
        out[0] = l.getX();
        out[1] = l.getY();
        out[2] = l.getZ();
        return true;
    }

    @Override
    public boolean ultraWarm() {
        return world.getEnvironment() == org.bukkit.World.Environment.NETHER;
    }

    /**
     * False where the client certainly has no chunk ({@link BlockSync#column}): an empty one, all air, in which
     * 1.8.9 lets the player sink at 0.1 a tick. Cached for the last column asked in this generation.
     */
    @Override
    public boolean columnLoaded(int x, int z) {
        return own != null ? own.column(x, z, acked, tickNanos) != PlayerBlocks.EMPTY : columnSynced(x, z);
    }

    @Override
    public boolean noted(long ackedSequence, long tickNanos) {
        return own == null || ownWorld.noted(ackedSequence, tickNanos);
    }

    @Override
    public boolean columnInFlight(int x, int z) {
        return own != null && own.column(x, z, acked, tickNanos) == PlayerBlocks.MAYBE;
    }

    /** {@link #columnLoaded} as {@link BlockSync} has it. */
    private boolean columnSynced(int x, int z) {
        long key = (long) (x >> 4) << 32 | ((z >> 4) & 0xFFFFFFFFL);
        if (columnGeneration != generation || columnKey != key) {
            columnGeneration = generation;
            columnKey = key;
            columnState = sync.column(x, z, acked);
        }
        return columnState != BlockSync.COLUMN_EMPTY;
    }

    @Override
    public long decidedBy(int x, int y, int z) {
        return own != null ? own.decidedBy(x, y, z, acked, tickNanos) : 0L;
    }

    @Override
    public long columnDecidedBy(int x, int z) {
        return own != null ? own.columnDecidedBy(x, z, acked, tickNanos) : 0L;
    }

    private int columnGeneration = -1;
    private long columnKey;
    private int columnState;

    /**
     * Reads the client's border for the tick at {@code tickNanos}: true if it differs from the last tick's (cached
     * cells may hold the other).
     */
    private boolean borderChanged(long tickNanos) {
        int before = borderInside;
        System.arraycopy(borderBounds, 0, borderPrevious, 0, 8);
        borderInside = clientBorder == null ? ClientBorder.NOT_KNOWN : clientBorder.at(tickNanos, borderBounds);
        if (borderInside != before) {
            return true;
        }
        if (borderInside == ClientBorder.OUTSIDE || borderInside == ClientBorder.NOT_KNOWN) {
            return false;
        }
        for (int k = 0; k < 8; k++) {
            if (borderBounds[k] != borderPrevious[k]) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code World.getCollidingBoundingBoxes}: stone outside the border while the client counts the player inside,
     * even where it has no chunk. 1 stone, 0 the world's block, -1 not known. From the client's own border at the
     * tick ({@link ClientBorder}); where that is not known, the server's border with its time windows.
     */
    @Override
    public int borderWall(int x, int z) {
        return borderCell(x, z);
    }

    private int borderCell(int x, int z) {
        if (borderInside == ClientBorder.NOT_KNOWN) {
            return border.inside(world, x, z, now) ? 0 : walled ? 1 : -1;
        }
        return ClientBorder.wall(borderInside, borderBounds, x, z);
    }

    @Override
    public int serverState(int x, int y, int z) {
        if (y < 0 || y > 255) {
            return 0;
        }
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return UNKNOWN;
        }
        int id = numbers.id(world, x, y, z);
        return BlockShapes.dataMatters(id) ? id << 4 | numbers.data(world, x, y, z) : id << 4;
    }

    private int read(int x, int y, int z, boolean untouched) {
        if (y < 0 || y > 255) {
            // World.getBlockState: air outside World.isValid, on the client as on the server.
            return 0;
        }
        boolean piston = ownWorld != null && recent.changedByOther(world, x, y, z, now, self)
                && recent.pistonOnly(world, x, y, z);
        int state;
        if (own == null) {
            state = readWorld(x, y, z, untouched, untouched || columnSynced(x, z));
        } else if (piston) {
            boolean loaded = untouched || columnLoaded(x, z);
            timeDependent |= !loaded;
            state = readWorld(x, y, z, untouched, loaded);
        } else {
            state = own.state(x, y, z, acked, tickNanos);
            timeDependent |= own.timed();
        }
        if (BlocksShadow.ON && ownWorld != null && !piston && (untouched || columnSynced(x, z))) {
            BlocksShadow.compare(ownWorld.blocks, player.getName(), x, y, z,
                    own == null ? state : readWorld(x, y, z, untouched, true), acked, tickNanos);
        }
        return state;
    }

    /** The world's block, or what {@link BlockSync} says the client has instead; air where no column is {@code loaded}. */
    private int readWorld(int x, int y, int z, boolean untouched, boolean loaded) {
        if (!loaded) {
            return 0;
        }
        if (!world.isChunkLoaded(x >> 4, z >> 4)) {
            return UNKNOWN;
        }
        int id = numbers.id(world, x, y, z);
        int state = BlockShapes.dataMatters(id) ? id << 4 | numbers.data(world, x, y, z) : id << 4;
        if (recent.changedByOther(world, x, y, z, now, self) && recent.pistonOnly(world, x, y, z)) {
            long piston = pistons.piston(world, x, y, z);
            if (piston != Long.MIN_VALUE) {
                return pistonCell(x, y, z, state, piston);
            }
            // Next to a piston's move but not changed by it: the world's state.
        } else if (recent.changedByOther(world, x, y, z, now, self)) {
            if (sync.answered(x, y, z, state, acked, now, tickNanos)) {
                return state;
            }
            // Another player placed or broke it once: the old state or the new one until the change is answered.
            int prior = recent.prior(world, x, y, z);
            if (prior < 0) {
                return UNKNOWN;
            }
            int sent = sync.otherChange(x, y, z, state, prior, recent.changedAt(world, x, y, z), acked, now);
            return sent < 0 ? UNKNOWN : sent > 0 ? state : BlockStates.either(state, prior);
        }
        if (untouched) {
            return recent.unsent(x, y, z) ? UNKNOWN : state;
        }
        // The world's state, or what only this player's own digs, placements and clicks left on its client
        // (BlockSync.clientState: before, during and after each, maybe two states).
        int client = sync.clientState(x, y, z, state, this, acked, now, tickNanos);
        if (client != state || sync.lastTimed()) {
            timeDependent = true;
        } else if (recent.unsent(x, y, z)) {
            // Changed without an event and not sent yet: the client still has the block before it, which is not known.
            return UNKNOWN;
        }
        return client < 0 ? UNKNOWN : client;
    }

    /**
     * A cell only a piston changed in the window: the state before the move while the client has certainly not
     * handled the piston's {@code S24}, the world's once its TileEntityPiston has certainly placed the blocks (and the
     * server's has too), unknown while it may be moving them (the moving block's box and the pushes depend on the
     * tick it handled it in) or if this client was not sent the move.
     */
    private int pistonCell(int x, int y, int z, int state, long piston) {
        if (piston < 0) {
            return UNKNOWN;
        }
        for (int i = 0; i < listed && i < MAX_MOVES; i++) {
            if (listedKeys[i] == piston) {
                // PredictionA plays the move from the cell's state before it (PistonMotion).
                return pistons.before(world, x, y, z);
            }
        }
        int phase = sync.pistonPhase(PistonCells.keyX(piston), PistonCells.keyY(piston), PistonCells.keyZ(piston),
                acked);
        if (phase == BlockSync.PISTON_BEFORE) {
            return pistons.before(world, x, y, z);
        }
        if (phase == BlockSync.PISTON_DONE && state >>> 4 != 36 && sync.pistonSettled(x, y, z, state, acked)) {
            return state;
        }
        // Moving: decided again next tick even with the same answered transaction.
        timeDependent = true;
        return UNKNOWN;
    }

    /** {@link BlockHardness#mayBreakAtStart} with the player's Haste (read once per drain, only for a dug block). */
    @Override
    public boolean mayBreakAtStart(int state) {
        int id = state >> 4;
        if (haste == Integer.MIN_VALUE) {
            haste = -1;
            for (PotionEffect e : player.getActivePotionEffects()) {
                if (HASTE.equals(e.getType())) {
                    haste = Math.max(haste, e.getAmplifier());
                }
            }
        }
        // Haste removed (or lowered) on the server stays on the client until it processes the packet.
        return BlockHardness.mayBreakAtStart(id, Math.max(haste, clientHaste));
    }
}
