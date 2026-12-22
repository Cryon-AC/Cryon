package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A bot that joins as a 1.12.2 or 1.21.4 client (through ViaVersion on the server): its own handshake, login and
 * (1.21.4) configuration phase, its own packet ids and layouts, and its release's client rules where they differ from
 * 1.8.9 ({@code docs/CLIENT-1.9.md}, {@link Protocols}): the movement packet only when something changed (1.21.4: and
 * a tick end packet every tick), a position at least every 20 ticks, the move threshold, the motion cutoff 0.003, the
 * attack before its swing, the sprint hit only with a charged attack, the pick without the 0.1 border and with the
 * current yaw (1.13+ look formula for 1.21.4), the teleport confirmed before its answer, transactions as pings
 * (1.17+), the input packet (1.21.2+) and the chunk batch acknowledgement (1.20.2+).
 *
 * <p>The game logic is {@link Bot}'s: packets are read into the 1.8 layout the bot handles, and the bot's 1.8 packets
 * are written in this release's layout. It does not decode the newer chunk formats: the world is flat
 * ({@link ClientWorld#flatTop}), so it plays only on flat ground (fights, walking); block changes are not seen.
 */
public final class ModernBot extends Bot {

    public static final int V1_12_2 = 340;
    public static final int V1_21_4 = 769;

    public final int protocol;
    private final boolean v21;
    /** Ping ids (1.17+) by the transaction action the bot was handed for them. */
    private final Map<Short, Integer> pings = new ConcurrentHashMap<>();
    private short nextPing;
    /** Teleport ids in arrival order, confirmed as the bot answers each teleport. */
    private final java.util.concurrent.ConcurrentLinkedQueue<Integer> teleportIds =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private boolean loadedSent;
    private int chunkBatches;
    // LocalPlayer.sendPosition state
    private double lastX = Double.NaN;
    private double lastY;
    private double lastZ;
    private float lastYaw;
    private float lastPitch;
    private boolean lastGround;
    private boolean lastCollision;
    private int positionReminder;
    private int lastInput = -1;
    /** Attribute registry ids seen in 1.21.4 attribute updates, with their base values (for the report). */
    public final Map<Integer, Double> attributeBases = new ConcurrentHashMap<>();

    public ModernBot(String name, long seed, Script script, int protocol) {
        super(name, seed, script);
        if (protocol != V1_12_2 && protocol != V1_21_4) {
            throw new IllegalArgumentException("protocol " + protocol);
        }
        this.protocol = protocol;
        this.v21 = protocol == V1_21_4;
        tickBeforeSpawn = false;
        pickBorder = Protocols.pickBorder(protocol);
        pickCurrentYaw = !Protocols.picksWithHeadYaw(protocol);
        lookFormula = Protocols.lookFormula(protocol);
        swingAfterAttack = Protocols.swingsAfterAttack(protocol);
        p.motionCutoff = Protocols.motionCutoff(protocol);
        world.flatTop = 4;
    }

    @Override
    protected Connection open(String host, int port) throws IOException {
        return Connection.login(host, port, name, protocol);
    }

    // ---- inbound: the release's packets into the 1.8 layout ------------------------------------------------------

    @Override
    protected void receive(int id, Buf in) {
        if (v21) {
            receive21(id, in);
        } else {
            receive12(id, in);
        }
    }

    private void receive12(int id, Buf in) {
        switch (id) {
            case 0x1F: // Keep Alive: answered on the network thread
                sendRaw(0x0B, new Buf().writeLong(in.readLong()));
                break;
            case 0x1A: // Disconnect
                disconnectReason = "kicked: " + in.readString();
                break;
            case 0x23: { // Join Game
                int eid = in.readInt();
                int mode = in.readUnsignedByte();
                deliver(0x01, new Buf().writeInt(eid).writeByte(mode));
                break;
            }
            case 0x2F: { // Player Position And Look
                double x = in.readDouble();
                double y = in.readDouble();
                double z = in.readDouble();
                float yw = in.readFloat();
                float pt = in.readFloat();
                int flags = in.readByte();
                teleportIds.add(in.readVarInt());
                deliver(0x08, new Buf().writeDouble(x).writeDouble(y).writeDouble(z).writeFloat(yw).writeFloat(pt)
                        .writeByte(flags));
                break;
            }
            case 0x11: // Confirm Transaction: same layout
                deliver(0x32, in);
                break;
            case 0x05: { // Spawn Player
                int eid = in.readVarInt();
                UUID uuid = in.readUuid();
                spawn(eid, uuid, in.readDouble(), in.readDouble(), in.readDouble());
                break;
            }
            case 0x26: // Entity Relative Move
                relMove(0x15, in, false);
                break;
            case 0x27: // Entity Look And Relative Move
                relMove(0x17, in, true);
                break;
            case 0x28: // Entity Look
                deliver(0x16, new Buf().writeVarInt(in.readVarInt()));
                break;
            case 0x4C: { // Entity Teleport
                int eid = in.readVarInt();
                teleportEntity(eid, in.readDouble(), in.readDouble(), in.readDouble());
                break;
            }
            case 0x32: // Destroy Entities: same layout
                deliver(0x13, in);
                break;
            case 0x3E: // Entity Velocity: same layout
                deliver(0x12, in);
                break;
            case 0x41: // Update Health
                deliver(0x06, new Buf().writeFloat(in.readFloat()).writeVarInt(in.readVarInt()));
                break;
            case 0x3A: // Held Item Change
                deliver(0x09, new Buf().writeByte(in.readByte()));
                break;
            case 0x4E: // Entity Properties: the 1.8 layout and keys
                attributes12(in);
                break;
            case 0x3C: // Entity Metadata
                metadata(in);
                break;
            default:
                break; // chunks (flat world), sounds, chat, tab list, ...
        }
    }

    private void receive21(int id, Buf in) {
        switch (id) {
            case 0x27: // Keep Alive
                sendRaw(0x1A, new Buf().writeLong(in.readLong()));
                break;
            case 0x1D: // Disconnect (an NBT text component)
                disconnectReason = "kicked (1.21.4)";
                break;
            case 0x2C: { // Login (play)
                int eid = in.readInt();
                in.readBoolean(); // hardcore
                int dims = in.readVarInt();
                for (int i = 0; i < dims; i++) {
                    in.readString();
                }
                in.readVarInt(); // max players
                in.readVarInt(); // view distance
                in.readVarInt(); // simulation distance
                in.readBoolean();
                in.readBoolean();
                in.readBoolean();
                in.readVarInt(); // dimension type
                in.readString(); // dimension name
                in.readLong(); // hashed seed
                int mode = in.readUnsignedByte();
                deliver(0x01, new Buf().writeInt(eid).writeByte(mode));
                break;
            }
            case 0x42: { // Synchronize Player Position (1.21.2+)
                int tid = in.readVarInt();
                double x = in.readDouble();
                double y = in.readDouble();
                double z = in.readDouble();
                double vx = in.readDouble();
                double vy = in.readDouble();
                double vz = in.readDouble();
                float yw = in.readFloat();
                float pt = in.readFloat();
                int flags = in.readInt();
                teleportIds.add(tid);
                // The translator sends no motion: an absolute axis ends at 0, as in 1.8 (the bot zeroes it).
                deliver(0x08, new Buf().writeDouble(x).writeDouble(y).writeDouble(z).writeFloat(yw).writeFloat(pt)
                        .writeByte(flags & 0x1F));
                break;
            }
            case 0x37: { // Ping: the 1.8 server's transaction
                int pid = in.readInt();
                short action = nextPing++;
                pings.put(action, pid);
                deliver(0x32, new Buf().writeByte(0).writeShort(action).writeBoolean(false));
                break;
            }
            case 0x01: { // Add Entity: players only (offline UUIDs are version 3)
                int eid = in.readVarInt();
                UUID uuid = in.readUuid();
                in.readVarInt(); // type
                double x = in.readDouble();
                double y = in.readDouble();
                double z = in.readDouble();
                if (uuid.version() == 3) {
                    spawn(eid, uuid, x, y, z);
                }
                break;
            }
            case 0x2F: // Move Entity Pos
                relMove(0x15, in, false);
                break;
            case 0x30: // Move Entity Pos Rot
                relMove(0x17, in, true);
                break;
            case 0x32: // Move Entity Rot
                deliver(0x16, new Buf().writeVarInt(in.readVarInt()));
                break;
            case 0x20: // Entity Position Sync (1.21.2+)
            case 0x77: { // Teleport Entity (1.21.2+: position, motion, rotation, relatives, onGround)
                int eid = in.readVarInt();
                teleportEntity(eid, in.readDouble(), in.readDouble(), in.readDouble());
                break;
            }
            case 0x47: // Remove Entities: same layout
                deliver(0x13, in);
                break;
            case 0x5F: // Set Entity Motion: same layout
                deliver(0x12, in);
                break;
            case 0x62: // Set Health
                deliver(0x06, new Buf().writeFloat(in.readFloat()).writeVarInt(in.readVarInt()));
                break;
            case 0x63: // Set Held Slot
                deliver(0x09, new Buf().writeByte(in.readVarInt()));
                break;
            case 0x7C: // Update Attributes
                attributes21(in);
                break;
            case 0x5D: // Set Entity Data
                metadata(in);
                break;
            case 0x0C: // Chunk Batch Finished: acknowledged on the client thread
                deliver(0x101, new Buf());
                break;
            default:
                break;
        }
    }

    private void spawn(int eid, UUID uuid, double x, double y, double z) {
        deliver(0x0C, new Buf().writeVarInt(eid).writeUuid(uuid).writeInt(fixed(x)).writeInt(fixed(y))
                .writeInt(fixed(z)));
    }

    private void teleportEntity(int eid, double x, double y, double z) {
        deliver(0x18, new Buf().writeVarInt(eid).writeInt(fixed(x)).writeInt(fixed(y)).writeInt(fixed(z)));
    }

    /** 1.9+ moves are in 1/4096; the 1.8 server's are 1/32, so ViaVersion's are whole multiples of 128. */
    private void relMove(int id18, Buf in, boolean look) {
        int eid = in.readVarInt();
        int dx = Math.round(in.readShort() / 128.0F);
        int dy = Math.round(in.readShort() / 128.0F);
        int dz = Math.round(in.readShort() / 128.0F);
        deliver(id18, new Buf().writeVarInt(eid).writeByte(dx).writeByte(dy).writeByte(dz));
    }

    private static int fixed(double v) {
        return (int) Math.floor(v * 32.0D + 0.5D);
    }

    /** 1.12 Entity Properties: the 1.8 layout ({@code generic.movementSpeed}, the sprint modifier's UUID). */
    private void attributes12(Buf in) {
        int start = in.readerIndex();
        int eid = in.readVarInt();
        int n = in.readInt();
        for (int i = 0; i < n; i++) {
            String key = in.readString();
            double base = in.readDouble();
            if (eid == entityId && key.equals("generic.attackSpeed")) {
                attackSpeed = base;
            }
            int mods = in.readVarInt();
            in.skip(mods * 25);
        }
        deliver(0x20, Buf.wrap(in.array(), start, in.readerIndex() - start));
    }

    /**
     * 1.21.4 Update Attributes: registry ids and resource-location modifier ids. The movement speed is the attribute
     * with a player's base 0.1, the attack speed the one {@link #ATTACK_SPEED_ID} names; the sprint modifier is
     * {@code minecraft:sprinting}. Written into the 1.8 layout for the bot.
     */
    private void attributes21(Buf in) {
        int eid = in.readVarInt();
        int n = in.readVarInt();
        Buf out = new Buf().writeVarInt(eid);
        int count = 0;
        Buf body = new Buf();
        for (int i = 0; i < n; i++) {
            int attr = in.readVarInt();
            double base = in.readDouble();
            int mods = in.readVarInt();
            if (eid == entityId) {
                attributeBases.put(attr, base);
            }
            boolean speed = Math.abs(base - 0.10000000149011612D) < 1.0E-9D;
            if (eid == entityId && attr == ATTACK_SPEED_ID) {
                attackSpeed = base;
            }
            if (speed) {
                body.writeString("generic.movementSpeed").writeDouble(base).writeVarInt(mods);
                count++;
            }
            for (int m = 0; m < mods; m++) {
                String mid = in.readString();
                double amount = in.readDouble();
                int op = in.readByte();
                if (speed) {
                    UUID u = mid.equals("minecraft:sprinting") ? SPRINT_UUID
                            : UUID.nameUUIDFromBytes(mid.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    body.writeUuid(u).writeDouble(amount).writeByte(op);
                }
            }
        }
        out.writeInt(count);
        out.writeBytes(body.array(), 0, body.readable());
        deliver(0x20, out);
    }

    /** 1.21.4's attack speed in the attribute registry (logged per run in {@link #attributeBases}). */
    static final int ATTACK_SPEED_ID = 4;
    private static final UUID SPRINT_UUID = UUID.fromString("662A6B8D-DA3E-4C1C-8813-96A4A62F2B9F");

    /** Entity metadata: only the own entity's flags (index 0, a byte), which carry the server's sprint flag. */
    private void metadata(Buf in) {
        int eid = in.readVarInt();
        if (eid != entityId) {
            return;
        }
        int index = in.readUnsignedByte();
        if (index != 0) {
            return;
        }
        int type = in.readVarInt();
        if (type != 0) {
            return;
        }
        int flags = in.readByte();
        deliver(0x1C, new Buf().writeVarInt(eid).writeByte(0).writeByte(flags).writeByte(0x7F));
    }

    @Override
    protected void handle(int id, Buf in) {
        if (id == 0x101) {
            // ChunkBatchSizeCalculator: 7 ms of work over the measured nanoseconds per chunk (3.5 at first).
            float rate = chunkBatches++ == 0 ? 3.5F : 20.0F + random.nextInt(40);
            sendRaw(0x09, new Buf().writeFloat(rate));
            return;
        }
        super.handle(id, in);
    }

    // ---- outbound: the bot's 1.8 packets in the release's layout ---------------------------------------------------

    @Override
    public void send(int id, Buf in) {
        switch (id) {
            case C_KEEP_ALIVE:
            case C_CHAT:
            case C_CLICK_WINDOW:
                return; // keep-alives are answered above; no chat or window clicks in the modern scenarios
            case C_CLOSE_WINDOW: {
                int window = in.readByte();
                sendRaw(v21 ? 0x11 : 0x08, v21 ? new Buf().writeVarInt(window) : new Buf().writeByte(window));
                return;
            }
            case C_USE_ENTITY: {
                int target = in.readVarInt();
                int type = in.readVarInt();
                Buf out = new Buf().writeVarInt(target).writeVarInt(type);
                if (type == 2) {
                    out.writeFloat(in.readFloat()).writeFloat(in.readFloat()).writeFloat(in.readFloat());
                }
                if (type != 1) {
                    out.writeVarInt(0); // main hand
                }
                if (v21) {
                    out.writeBoolean(sneakKey); // 1.16+: the shift key
                }
                sendRaw(v21 ? 0x18 : 0x0A, out);
                return;
            }
            case C_POSITION_LOOK: { // only the teleport answer comes here (sendFlying is the release's own)
                Buf out = new Buf().writeDouble(in.readDouble()).writeDouble(in.readDouble())
                        .writeDouble(in.readDouble()).writeFloat(in.readFloat()).writeFloat(in.readFloat());
                if (v21) {
                    out.writeByte(0);
                } else {
                    out.writeBoolean(false);
                }
                sendRaw(v21 ? 0x1D : 0x0E, out);
                if (v21 && !loadedSent) {
                    // LevelLoadStatusManager: the level counts as loaded once the position is known (flat world).
                    loadedSent = true;
                    sendRaw(0x2A, new Buf());
                }
                return;
            }
            case C_DIGGING: {
                int status = in.readByte();
                int[] pos = new int[3];
                in.readPosition(pos);
                int face = in.readByte();
                Buf out = new Buf().writeVarInt(status).writePosition(pos[0], pos[1], pos[2]).writeByte(face);
                if (v21) {
                    out.writeVarInt(0); // sequence
                }
                sendRaw(v21 ? 0x27 : 0x14, out);
                return;
            }
            case C_PLACE: {
                int[] pos = new int[3];
                in.readPosition(pos);
                int face = in.readUnsignedByte();
                if (face == 255) {
                    sendRaw(v21 ? 0x3D : 0x20, v21 ? new Buf().writeVarInt(0).writeVarInt(0).writeFloat(yaw)
                            .writeFloat(pitch) : new Buf().writeVarInt(0));
                    return;
                }
                in.readItem();
                float cx = in.readByte() / 16.0F;
                float cy = in.readByte() / 16.0F;
                float cz = in.readByte() / 16.0F;
                Buf out = v21 ? new Buf().writeVarInt(0).writePosition(pos[0], pos[1], pos[2]).writeVarInt(face)
                        .writeFloat(cx).writeFloat(cy).writeFloat(cz).writeBoolean(false).writeBoolean(false)
                        .writeVarInt(0)
                        : new Buf().writePosition(pos[0], pos[1], pos[2]).writeVarInt(face).writeVarInt(0)
                        .writeFloat(cx).writeFloat(cy).writeFloat(cz);
                sendRaw(v21 ? 0x3C : 0x1F, out);
                return;
            }
            case C_HELD_ITEM:
                sendRaw(v21 ? 0x33 : 0x1A, in);
                return;
            case C_ANIMATION:
                sendRaw(v21 ? 0x3A : 0x1D, new Buf().writeVarInt(0));
                return;
            case C_ENTITY_ACTION: // the same actions 0-4 (sneak, leave bed, sprint)
                sendRaw(v21 ? 0x28 : 0x15, in);
                return;
            case C_TRANSACTION: {
                if (v21) {
                    in.readByte();
                    Integer pid = pings.remove((short) in.readShort());
                    if (pid != null) {
                        sendRaw(0x2B, new Buf().writeInt(pid));
                    }
                } else {
                    sendRaw(0x05, in);
                }
                return;
            }
            case C_SETTINGS:
                if (!v21) { // 1.21.4 sent it while configuring
                    sendRaw(0x04, new Buf().writeString("en_us").writeByte(8).writeVarInt(0).writeBoolean(true)
                            .writeByte(0x7F).writeVarInt(1));
                }
                return;
            case C_PLUGIN_MESSAGE:
                if (!v21) {
                    sendRaw(0x09, new Buf().writeString("MC|Brand").writeString("vanilla"));
                }
                return;
            case C_STATUS: {
                int action = in.readVarInt();
                if (action <= 1) {
                    sendRaw(v21 ? 0x0A : 0x03, new Buf().writeVarInt(action));
                }
                return;
            }
            default:
                // A flying packet from a script would be the 1.8 rule: the release's own goes through sendFlying.
                return;
        }
    }

    @Override
    protected void beforeTeleportAnswer() {
        Integer tid = teleportIds.poll();
        if (tid != null) {
            sendRaw(0x00, new Buf().writeVarInt(tid));
        }
    }

    @Override
    protected void beforeMovementPackets(int keyForward, int keyStrafe, boolean keyJump, boolean keySneak,
                                         boolean keySprint) {
        if (!v21) {
            return;
        }
        // 1.21.2+ LocalPlayer.tick: the keys, when they changed, before sendPosition.
        int input = (keyForward > 0 ? 1 : 0) | (keyForward < 0 ? 2 : 0) | (keyStrafe > 0 ? 4 : 0)
                | (keyStrafe < 0 ? 8 : 0) | (keyJump ? 16 : 0) | (keySneak ? 32 : 0) | (keySprint ? 64 : 0);
        if (input != lastInput) {
            lastInput = input;
            sendRaw(0x29, new Buf().writeByte(input));
        }
    }

    /**
     * {@code LocalPlayer.sendPosition} of 1.9+: the reminder counts first, a position at 20 or past the threshold, a
     * rotation when it changed, otherwise a status packet only when onGround (1.21.2+: or the horizontal collision)
     * changed, else nothing.
     */
    @Override
    protected void sendFlying(double x, double y, double z, float yawOut, float pitchOut, boolean ground) {
        boolean collision = p.collidedHorizontally;
        positionReminder++;
        double dx = x - lastX;
        double dy = y - lastY;
        double dz = z - lastZ;
        boolean pos = Double.isNaN(lastX) || dx * dx + dy * dy + dz * dz > Protocols.movementThresholdSquared(protocol)
                || positionReminder >= 20;
        boolean look = (double) (yawOut - lastYaw) != 0.0D || (double) (pitchOut - lastPitch) != 0.0D;
        int flags = (ground ? 1 : 0) | (collision ? 2 : 0);
        if (pos && look) {
            Buf b = new Buf().writeDouble(x).writeDouble(y).writeDouble(z).writeFloat(yawOut).writeFloat(pitchOut);
            sendRaw(v21 ? 0x1D : 0x0E, end(b, ground, flags));
        } else if (pos) {
            Buf b = new Buf().writeDouble(x).writeDouble(y).writeDouble(z);
            sendRaw(v21 ? 0x1C : 0x0D, end(b, ground, flags));
        } else if (look) {
            Buf b = new Buf().writeFloat(yawOut).writeFloat(pitchOut);
            sendRaw(v21 ? 0x1E : 0x0F, end(b, ground, flags));
        } else if (ground != lastGround || v21 && collision != lastCollision) {
            sendRaw(v21 ? 0x1F : 0x0C, end(new Buf(), ground, flags));
        }
        if (pos) {
            lastX = x;
            lastY = y;
            lastZ = z;
            positionReminder = 0;
        }
        if (look) {
            lastYaw = yawOut;
            lastPitch = pitchOut;
        }
        lastGround = ground;
        lastCollision = collision;
    }

    private Buf end(Buf b, boolean ground, int flags) {
        return v21 ? b.writeByte(flags) : b.writeBoolean(ground);
    }

    /** 1.21.2+: {@code Minecraft.tick} ends with the tick end packet, every tick. */
    @Override
    protected void afterTick() {
        if (v21 && spawned) {
            sendRaw(0x0B, new Buf());
        }
    }
}
