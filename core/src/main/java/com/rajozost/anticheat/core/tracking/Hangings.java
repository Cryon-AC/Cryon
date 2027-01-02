package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.util.IntObjectMap;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Consumer;

/**
 * The paintings and item frames this client was sent. They hang still, and its crosshair picks them like a player, so
 * one in front of a target takes the click (WallB, WallE). Box and pick border per release, read from the clients:
 * {@code docs/checks/wall.md}. Written on the network thread; {@link #partial} may be read from any.
 */
public final class Hangings {

    /** {@code width} of an item frame. */
    public static final int FRAME = 0;
    /** Kept per client; {@link #partial} beyond it (a map wall of a lobby). */
    static final int MAX = 1024;
    /** Destroyed ones are kept until the client has answered; looked through once this many are. */
    private static final int SWEEP_AT = 32;
    /** The widest painting, for one whose picture is not known. */
    private static final int WIDEST = 4;

    /** One painting or item frame. */
    public static final class Hanging {
        final int id;
        final int width;
        final int height;
        final int x;
        final int y;
        final int z;
        final int facing;
        private final long spawnSeq;
        /** The transaction written before its destroy packet, or -1. */
        private long destroySeq = -1L;
        /** The client may not show it, or elsewhere: its chunk was sent again, a plugin moved it, no known picture. */
        private boolean unsure;
        /** Something moved it: the client has it in another place. */
        private boolean moved;
        /** The client was told once that this painting is where it hangs ({@link #onTeleport}). */
        private boolean told;
        /** An item frame's position as the client adds up its moves (1/32). */
        private int fixedX;
        private int fixedY;
        private int fixedZ;

        private Hanging(int id, int width, int height, int x, int y, int z, int facing, long spawnSeq) {
            this.id = id;
            this.unsure = width < 0;
            this.width = width < 0 ? WIDEST : width;
            this.height = width < 0 ? WIDEST : height;
            this.x = x;
            this.y = y;
            this.z = z;
            this.facing = facing;
            this.spawnSeq = spawnSeq;
            this.fixedX = x * 32;
            this.fixedY = y * 32;
            this.fixedZ = z * 32;
        }

        public int entityId() {
            return id;
        }

        public boolean itemFrame() {
            return width == FRAME;
        }

        /** True if a client that answered the transactions up to {@code acked} surely shows it where it was hung. */
        public boolean surelyOnClient(long acked) {
            return !unsure && acked > spawnSeq && (destroySeq < 0L || acked < destroySeq);
        }

        /** From its block to a point, along the axis it is furthest on. */
        public double distance(double px, double py, double pz) {
            return Math.max(Math.abs(px - x), Math.max(Math.abs(py - y), Math.abs(pz - z)));
        }

        /** The position of a painting that nothing has moved. */
        private boolean hangsAt(int fixedX, int fixedY, int fixedZ) {
            return !itemFrame() && !unsure
                    && fixedX == centre(x, normalX(facing), sideX(facing), width, false) * 32.0D
                    && fixedY == (y + 0.5D + shift(height)) * 32.0D
                    && fixedZ == centre(z, normalZ(facing), sideZ(facing), width, false) * 32.0D;
        }

        /** The column whose entity list the client keeps it in: its centre's. */
        private boolean inChunk(int chunkX, int chunkZ) {
            return (int) Math.floor(centre(x, normalX(facing), sideX(facing), width, false)) >> 4 == chunkX
                    && (int) Math.floor(centre(z, normalZ(facing), sideZ(facing), width, false)) >> 4 == chunkZ;
        }
    }

    private final IntObjectMap<Hanging> hangings = new IntObjectMap<>(8);
    private int destroyed;
    private int protocol = Protocols.V1_8;
    private volatile boolean modernServer;
    /** There were more than are kept. */
    private boolean full;
    /** How many were {@link Hanging#moved}. */
    private int moved;
    private volatile boolean partial;

    public void onSpawn(int id, int width, int height, int x, int y, int z, int facing, long seq, long acked) {
        if (destroyed >= SWEEP_AT) {
            sweep(acked);
        }
        Hanging old = hangings.get(id);
        if (old == null && hangings.size() >= MAX) {
            full = true;
            partial = true;
            return;
        }
        if (old != null) {
            forget(old); // the client puts the new one in its place
        }
        hangings.put(id, new Hanging(id, width, height, x, y, z, Math.abs(facing % 4), seq));
    }

    /** Forgets what the client has surely removed. */
    private void sweep(long acked) {
        int[] gone = new int[destroyed];
        int n = 0;
        for (int s = hangings.next(0); s >= 0; s = hangings.next(s + 1)) {
            Hanging h = hangings.valueAt(s);
            if (h.destroySeq >= 0L && acked > h.destroySeq) {
                gone[n++] = h.id;
            }
        }
        for (int i = 0; i < n; i++) {
            forget(hangings.remove(gone[i]));
        }
    }

    /** The client no longer has it. */
    private void forget(Hanging h) {
        if (h.destroySeq >= 0L) {
            destroyed--;
        }
        if (h.moved && --moved == 0) {
            partial = full;
        }
    }

    /**
     * {@code S14}-{@code S17}. The server sends an item frame moves of 0 when its item changes: from 1.8 on it stays in
     * its block, 1.7.10 gives it another box. A painting is thrown across the world by any move (1.8.9's
     * {@code EntityPainting.setPositionAndRotation2}).
     */
    public void onMove(int id, int deltaX, int deltaY, int deltaZ) {
        Hanging h = hangings.size() == 0 ? null : hangings.get(id);
        if (h != null) {
            moved(h, h.fixedX + deltaX, h.fixedY + deltaY, h.fixedZ + deltaZ);
        }
    }

    /**
     * {@code S18}. A modern server sends one for a painting it has just hung: 1.8.9 leaves its box, but takes the corner
     * of its block for its position from then on, so that a second one throws it.
     */
    public void onTeleport(int id, int fixedX, int fixedY, int fixedZ) {
        Hanging h = hangings.size() == 0 ? null : hangings.get(id);
        if (h == null) {
            return;
        }
        if (!h.told && !Protocols.legacy(protocol) && !Protocols.newerThan18(protocol)
                && h.hangsAt(fixedX, fixedY, fixedZ)) {
            h.told = true;
        } else {
            moved(h, fixedX, fixedY, fixedZ);
        }
    }

    private void moved(Hanging h, int fixedX, int fixedY, int fixedZ) {
        h.fixedX = fixedX;
        h.fixedY = fixedY;
        h.fixedZ = fixedZ;
        if (!h.itemFrame() || Protocols.legacy(protocol) || fixedX >> 5 != h.x || fixedY >> 5 != h.y || fixedZ >> 5 != h.z) {
            h.unsure = true;
            partial = true;
            if (!h.moved) {
                h.moved = true;
                moved++;
            }
        }
    }

    public void onDestroy(int id, long seq) {
        Hanging h = hangings.size() == 0 ? null : hangings.get(id);
        if (h != null && h.destroySeq < 0L) {
            h.destroySeq = seq;
            destroyed++;
        }
    }

    /**
     * A whole column was sent or taken away. 1.8.9 builds a new chunk for it with an empty entity list, and what hangs
     * still never enters that list again: the crosshair goes through it ({@code ChunkProviderClient.loadChunk}).
     */
    public void onChunk(int chunkX, int chunkZ) {
        for (int s = hangings.next(0); s >= 0; s = hangings.next(s + 1)) {
            Hanging h = hangings.valueAt(s);
            if (!h.unsure && h.inChunk(chunkX, chunkZ)) {
                h.unsure = true;
            }
        }
    }

    /** A new client world. */
    public void clear() {
        hangings.clear();
        destroyed = 0;
        moved = 0;
        full = false;
        partial = false;
    }

    public void setVersion(int protocol, int serverProtocol) {
        this.protocol = protocol;
        this.modernServer = serverProtocol != Protocols.V1_8;
    }

    public int size() {
        return hangings.size();
    }

    /** The client may show paintings or item frames that are not followed here. Any thread. */
    public boolean partial() {
        return partial || modernServer;
    }

    public void forEach(Consumer<Hanging> visitor) {
        for (int s = hangings.next(0); s >= 0; s = hangings.next(s + 1)) {
            visitor.accept(hangings.valueAt(s));
        }
    }

    /** What a trace or replay segment starts with: the ones the client surely keeps. */
    public void writeSpawns(ConnectionEvents out, long nanos) {
        forEach(h -> {
            if (!h.unsure && h.destroySeq < 0L) {
                out.serverSpawnHanging(nanos, h.id, h.width, h.height, h.x, h.y, h.z, h.facing);
            }
        });
    }

    /**
     * The box the client's pick tests, pick border included, into {@code out} (min x, y, z, max x, y, z), every side
     * moved out by {@code margin}. Below 0: the part that surely takes the look; above: all that may.
     */
    public void box(Hanging h, double margin, double[] out) {
        boolean legacy = Protocols.legacy(protocol);
        double half = h.itemFrame() ? legacy ? 9.0D / 32.0D : 0.375D : h.width / 2.0D;
        double halfUp = h.itemFrame() ? half : h.height / 2.0D;
        double deep = 0.03125D;
        double grow = margin;
        if (legacy) {
            // 1.7.10 takes 1/32 off every side of a box 1/32 thick, with a border for both; its centre is a float.
            deep = 0.015625D;
            double rounding = Math.ulp((float) Math.max(Math.abs(h.x), Math.abs(h.z)));
            grow += Protocols.pickBorder(protocol) - 0.03125D + Math.copySign(rounding, margin);
        } else if (!h.itemFrame()) {
            grow += Protocols.pickBorder(protocol);
        } else if (margin > 0.0D && Protocols.newerThan18(protocol)) {
            // The newest releases show a framed map a block wide.
            half = halfUp = 0.5D;
        }
        int normalX = normalX(h.facing);
        int normalZ = normalZ(h.facing);
        double x = centre(h.x, normalX, sideX(h.facing), h.width, legacy);
        double y = h.y + 0.5D + shift(h.height);
        double z = centre(h.z, normalZ, sideZ(h.facing), h.width, legacy);
        double reachX = (normalX != 0 ? deep : half) + grow;
        double reachZ = (normalZ != 0 ? deep : half) + grow;
        out[0] = x - reachX;
        out[1] = y - halfUp - grow;
        out[2] = z - reachZ;
        out[3] = x + reachX;
        out[4] = y + halfUp + grow;
        out[5] = z + reachZ;
    }

    /** One axis of the centre: 1/32 before the wall (1.7.10: 1/16), half a block aside for an even width. */
    private static double centre(int block, int normal, int side, int width, boolean legacy) {
        return block + 0.5D - normal * (legacy ? 0.4375D : 0.46875D) + side * shift(width);
    }

    private static double shift(int blocks) {
        return blocks != FRAME && (blocks & 1) == 0 ? 0.5D : 0.0D;
    }

    // Facing 0 south (+z), 1 west (-x), 2 north (-z), 3 east (+x); a wide picture goes on to its left (rotateYCCW).

    private static int normalX(int facing) {
        return facing == 3 ? 1 : facing == 1 ? -1 : 0;
    }

    private static int normalZ(int facing) {
        return facing == 0 ? 1 : facing == 2 ? -1 : 0;
    }

    private static int sideX(int facing) {
        return normalZ(facing);
    }

    private static int sideZ(int facing) {
        return -normalX(facing);
    }
}
