package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * A bot that joins as a 1.7.10 client (protocol 5, through ViaRewind on the server), with that client's own rules
 * ({@code docs/CLIENT-1.7.md}): the server's packets are handled in the tick after its pick, the pick uses the current yaw
 * and an eye that comes up slowly after sneaking ({@code ySize}), a right click on an entity is one packet, a teleport
 * is answered with the rotation as sent and its ground flag, and mobs move by themselves ({@link RemoteMob}). Movement is
 * the core's {@code PlayerPhysics} with its 1.7 branch, which the 1.7.10 oracle holds to Mojang's code.
 */
public final class LegacyBot extends Bot {

    public static final int V1_7_10 = Protocols.V1_7_6;
    /** {@code EntityPlayer.yOffset}. */
    private static final double EYE = (double) 1.62F;

    private double lastX;
    private double lastY;
    private double lastZ;
    private float lastYaw;
    private float lastPitch;
    private int positionTicks;

    public LegacyBot(String name, long seed, Script script) {
        super(name, seed, script);
        world.protocol = V1_7_10;
        pickCurrentYaw = true;
    }

    @Override
    protected Connection open(String host, int port) throws IOException {
        return Connection.login(host, port, name, V1_7_10);
    }

    @Override
    protected boolean packetsInTick() {
        return true;
    }

    @Override
    public float eyeHeight() {
        return 1.62F - p.ySize;
    }

    // ---- inbound -------------------------------------------------------------------------------------------------

    @Override
    protected void receive(int id, Buf in) {
        if (id == 0x00) { // answered on the network thread (S00PacketKeepAlive.hasPriority)
            sendRaw(0x00, new Buf().writeInt(in.readInt()));
            return;
        }
        if (id == 0x40) {
            disconnectReason = "kicked (1.7.10): " + in.readString();
            return;
        }
        int known = LegacyPackets.id18(id);
        if (known >= 0) {
            deliver(known, known < 0x100 ? LegacyPackets.to18(id, in) : in);
        }
    }

    @Override
    protected void handle(int id, Buf in) {
        switch (id) {
            case LegacyPackets.TELEPORT:
                teleport(in);
                break;
            case LegacyPackets.CHUNK:
                LegacyPackets.chunk(in, world);
                break;
            case LegacyPackets.CHUNK_BULK:
                LegacyPackets.bulk(in, world);
                break;
            case LegacyPackets.MULTI_BLOCK:
                LegacyPackets.multiBlock(in, world);
                break;
            case LegacyPackets.BLOCK:
                LegacyPackets.block(in, world);
                break;
            case 0x01:
            case 0x07:
                super.handle(id, in);
                newReports();
                break;
            default:
                super.handle(id, in);
                break;
        }
    }

    /** A new {@code EntityClientPlayerMP} has reported nothing: {@code oldPosX} and the rest are 0. */
    private void newReports() {
        lastX = 0.0D;
        lastY = 0.0D;
        lastZ = 0.0D;
        lastYaw = 0.0F;
        lastPitch = 0.0F;
        positionTicks = 0;
        p.ySize = 0.0F;
    }

    /** {@code NetHandlerPlayClient.handlePlayerPosLook}: the eye's height, everything absolute, the motion gone. */
    @Override
    protected void teleport(Buf in) {
        double x = in.readDouble();
        double eye = in.readDouble();
        double z = in.readDouble();
        float toYaw = in.readFloat();
        float toPitch = in.readFloat();
        boolean ground = in.readBoolean();
        teleportsReceived++;
        p.motionX = 0.0D;
        p.motionY = 0.0D;
        p.motionZ = 0.0D;
        p.ySize = 0.0F;
        p.x = x;
        p.y = eye - EYE;
        p.z = z;
        yaw = toYaw % 360.0F;
        pitch = toPitch % 360.0F;
        dropTurn();
        // The answer has the packet's own rotation and ground flag.
        sendRaw(0x06, new Buf().writeDouble(x).writeDouble(p.y).writeDouble(eye).writeDouble(z).writeFloat(toYaw)
                .writeFloat(toPitch).writeBoolean(ground));
        placed();
    }

    // ---- outbound ------------------------------------------------------------------------------------------------

    /** {@code EntityClientPlayerMP.sendMotionUpdates}: 1.8's rule, with the feet and the eye. */
    @Override
    protected void sendFlying(double x, double y, double z, float yawOut, float pitchOut, boolean ground) {
        double dx = x - lastX;
        double dy = y - lastY;
        double dz = z - lastZ;
        boolean pos = dx * dx + dy * dy + dz * dz > 9.0E-4D || positionTicks >= 20;
        boolean look = yawOut != lastYaw || pitchOut != lastPitch;
        Buf b = new Buf();
        if (pos) {
            b.writeDouble(x).writeDouble(y).writeDouble(y + EYE - (double) p.ySize).writeDouble(z);
        }
        if (look) {
            b.writeFloat(yawOut).writeFloat(pitchOut);
        }
        sendRaw(pos && look ? 0x06 : pos ? 0x04 : look ? 0x05 : 0x03, b.writeBoolean(ground));
        positionTicks++;
        if (pos) {
            lastX = x;
            lastY = y;
            lastZ = z;
            positionTicks = 0;
        }
        if (look) {
            lastYaw = yawOut;
            lastPitch = pitchOut;
        }
    }

    @Override
    public void send(int id, Buf in) {
        Buf out = new Buf();
        int[] at = new int[3];
        switch (id) {
            case C_CHAT:
            case C_TRANSACTION:
            case C_HELD_ITEM:
            case C_CLOSE_WINDOW:
                sendRaw(id, in);
                return;
            case C_USE_ENTITY: {
                int target = in.readVarInt();
                int type = in.readVarInt();
                if (type != 2) { // there is no INTERACT_AT
                    sendRaw(id, out.writeInt(target).writeByte(type));
                }
                return;
            }
            case C_DIGGING: {
                int status = in.readByte();
                in.readPosition(at);
                int face = in.readByte();
                sendRaw(id, out.writeByte(status).writeInt(at[0]).writeByte(at[1]).writeInt(at[2])
                        .writeByte(status == 1 || status == 5 ? 255 : face));
                return;
            }
            case C_PLACE: {
                in.readPosition(at);
                out.writeInt(at[0]).writeByte(at[1]).writeInt(at[2]).writeByte(in.readByte());
                item(in, out);
                sendRaw(id, out.writeByte(in.readByte()).writeByte(in.readByte()).writeByte(in.readByte()));
                return;
            }
            case C_ANIMATION:
                sendRaw(id, out.writeInt(entityId).writeByte(1));
                return;
            case C_ENTITY_ACTION: {
                int entity = in.readVarInt();
                int action = in.readVarInt() + 1;
                sendRaw(id, out.writeInt(entity).writeByte(action).writeInt(in.readVarInt()));
                return;
            }
            case C_CLICK_WINDOW:
                out.writeByte(in.readByte()).writeShort(in.readShort()).writeByte(in.readByte())
                        .writeShort(in.readShort()).writeByte(in.readByte());
                item(in, out);
                sendRaw(id, out);
                return;
            case C_SETTINGS:
                sendRaw(id, out.writeString("en_US").writeByte(8).writeByte(0).writeBoolean(true).writeByte(2)
                        .writeBoolean(true));
                return;
            case C_STATUS:
                sendRaw(id, out.writeByte(in.readVarInt()));
                return;
            case C_PLUGIN_MESSAGE: {
                byte[] brand = "vanilla".getBytes(StandardCharsets.UTF_8);
                sendRaw(id, out.writeString("MC|Brand").writeShort(brand.length).writeBytes(brand, 0, brand.length));
                return;
            }
            default:
                throw new IllegalArgumentException("a 1.7.10 client has no packet for " + id);
        }
    }

    private static void item(Buf in, Buf out) {
        int[] item = in.readItem();
        if (item[0] < 0) {
            out.writeShort(-1);
        } else {
            out.writeShort(item[0]).writeByte(item[1]).writeShort(item[2]).writeShort(-1);
        }
    }
}
