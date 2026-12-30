package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.movement.Body;
import com.rajozost.anticheat.core.movement.PhysicsPlayer;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.Worn;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;
import com.rajozost.anticheat.live.net.OldItems;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * What a {@link ModernClient} does that runs, jumps, sneaks, swims, climbs and raises a shield at random, moved as a
 * 1.21.11 client's player is ({@link PhysicsPlayer}) by its keys, the blocks it was sent and what the server's packets do
 * to it: teleports, motion, explosions, effects, attributes, its own flags and pose. It also builds and digs what it
 * looks at. Client thread.
 */
public class ModernRunner extends ModernLooker implements ModernWorld.Body {

    /** What it does to its own move or with its hand, now and then ({@link #cheated}). */
    public enum Cheat {
        NONE,
        DIG_THROUGH,
        CLICK_AIR,
        /** 8 % faster on the ground. */
        SPEED,
        /** Hangs in the air for half a second on the way down. */
        HOVER,
        /** Jumps a tenth higher. */
        HIGH_JUMP,
        /** Takes no motion from the server. */
        NO_KNOCKBACK,
        /** Goes up a wall it runs into. */
        CLIMB,
        /** {@link Hand#FAST}. */
        FAST_BREAK,
        /** {@link Hand#MIDDLE}. */
        MIDDLE,
        /** {@link Hand#PLAYERS}. */
        CLICK_PLAYERS,
        /** Five blocks up in one tick and back in the next, a fall for a mace (MaceKill). */
        FAKE_FALL,
        /** In the air by its word in the tick it lands, so that its falls add up. */
        KEEP_FALL,
        /** On the ground by its word all the way down, so that no fall hurts. */
        NO_FALL,
        /** Walks as fast behind its shield as without. */
        NO_SLOW
    }

    private static final int S_LOGIN = 0x30;
    private static final int S_EXPLODE = 0x24;
    private static final int S_POSITION = 0x46;
    private static final int S_REMOVE_MOB_EFFECT = 0x4C;
    private static final int S_SET_ENTITY_DATA = 0x61;
    private static final int S_SET_ENTITY_MOTION = 0x63;
    private static final int S_SET_HEALTH = 0x66;
    private static final int S_UPDATE_ATTRIBUTES = 0x81;
    private static final int S_UPDATE_MOB_EFFECT = 0x82;
    private static final int C_PLAYER_ACTION = 0x28;
    private static final int RELEASE_USE_ITEM = 5;
    private static final int JUMP_BOOST = 7;
    private static final int LEVITATION = 24;
    private static final int SLOW_FALLING = 27;
    private static final int MINING_EFFICIENCY = 20;
    private static final int MOVEMENT_EFFICIENCY = 21;
    private static final int MOVEMENT_SPEED = 22;
    private static final int SNEAKING_SPEED = 26;
    private static final int WATER_MOVEMENT_EFFICIENCY = 32;
    /** Data serializers and fields of {@code ClientboundSetEntityDataPacket}. */
    private static final int BYTE = 0;
    private static final int INT = 1;
    private static final int OPTIONAL_COMPONENT = 6;
    private static final int BOOLEAN = 8;
    private static final int POSE = 20;
    private static final int SHARED_FLAGS = 0;
    private static final int LIVING_FLAGS = 8;
    /** To the middle of a block that it turns to. */
    private static final double REACH = 4.0D;
    private static final int HOVER_TICKS = 10;
    private static final int FALL_EVERY = 20;
    private static final double FALL_HEIGHT = 5.0D;
    private static final int KEPT = 400;

    final PhysicsPlayer player = new PhysicsPlayer();
    private final Random random;
    private final Cheat cheat;
    int self;
    /** What a client up to 1.20.6 reads off its armor. */
    private int soulSpeed;
    private int strider;
    private int swiftSneak;
    private double teleportX;
    private double teleportY;
    private double teleportZ;
    int keys;
    /** Of the tick before. */
    int sentKeys;
    private int stands;
    /** How far it turned last. */
    private float turned;
    private boolean useKey;
    private int useDelay;
    private int hovers;
    /** Everybody else, as the client shows them in this tick. */
    final List<Aabb> beside = new ArrayList<>();
    /** Those of them that are boats, told right after. */
    private final List<Aabb> boats = new ArrayList<>();
    private final List<Aabb> pushes = new ArrayList<>();
    boolean moves;
    volatile int walked;
    volatile int unsure;
    volatile int cheated;
    /** Its ticks on a boat. */
    volatile int onBoats;
    private float health = 20.0F;
    /** Health it lost. */
    private volatile float hurt;
    private volatile int knocked;
    private volatile int used;
    /** Its last ticks, for whoever reads why the test failed. */
    private final ArrayDeque<String> ticks = new ArrayDeque<>();

    public ModernRunner(float speed, long seed, Cheat cheat) {
        super(speed, seed, cheat == Cheat.DIG_THROUGH ? Hand.THROUGH : cheat == Cheat.CLICK_AIR ? Hand.AIR
                : cheat == Cheat.FAST_BREAK ? Hand.FAST : cheat == Cheat.MIDDLE ? Hand.MIDDLE
                : cheat == Cheat.CLICK_PLAYERS ? Hand.PLAYERS : Hand.HONEST);
        random = new Random(seed + 2000L);
        this.cheat = cheat;
        world.body(this);
    }

    /** What its shield leaves of the keys ({@code use_effects}). */
    public void usePace(float pace) {
        player.own.usePace = pace;
    }

    /** Ticks in which it moved, those whose move the engine is not sure of, and those it cheated in. */
    public int walked() {
        return walked;
    }

    public int unsure() {
        return unsure;
    }

    float hurt() {
        return hurt;
    }

    public int cheated() {
        return cheated + misclicks() + brokenEarly();
    }

    /** The rod that holds it now and then. */
    public final Hooked hooked = new Hooked();

    /** Motions and explosions the server sent it. */
    public int onBoats() {
        return onBoats;
    }

    public int knocked() {
        return knocked;
    }

    /** Clicks on a block when it raised the shield. */
    public int clickedOn() {
        return uses();
    }

    /** How often it raised the shield. */
    public int used() {
        return used;
    }

    List<String> ticks() {
        synchronized (ticks) {
            return new ArrayList<>(ticks);
        }
    }

    final void note(String line) {
        synchronized (ticks) {
            if (ticks.size() == KEPT * 100) {
                ticks.poll();
            }
            ticks.add(line);
        }
    }

    // ---- What the server sends -------------------------------------------------------------------------------------

    @Override
    public void packet(int id, Buf in) {
        super.packet(id, Buf.wrap(in.array(), in.readerIndex(), in.readable()));
        PlayerPhysics p = player.body;
        if (id == S_LOGIN) {
            self = in.readInt();
        } else if (id == S_POSITION) {
            in.readVarInt();
            in.skip(3 * 8);
            double x = in.readDouble();
            double y = in.readDouble();
            double z = in.readDouble();
            boolean turned = in.readFloat() != 0.0F | in.readFloat() != 0.0F;
            int relative = in.readInt();
            // Trampled farmland lifts who stands on it with every flag set (Entity.teleportRelative): a turn by nothing.
            if ((relative & 1 << 8) != 0 && (turned || (relative & 24) != 24)) {
                throw new IllegalStateException("a teleport that turns the motion");
            }
            teleportX = ((relative & 1 << 5) != 0 ? p.motionX : 0.0D) + x;
            teleportY = ((relative & 1 << 6) != 0 ? p.motionY : 0.0D) + y;
            teleportZ = ((relative & 1 << 7) != 0 ? p.motionZ : 0.0D) + z;
            note("teleport, relative " + relative);
        } else if (id == S_SET_ENTITY_MOTION) {
            if (in.readVarInt() == self) {
                double[] m = Protocols.lowPrecisionVelocity(Connection.BOTS) ? in.readMotion()
                        : new double[] {in.readDouble(), in.readDouble(), in.readDouble()}; // OlderClient's
                note("motion " + m[0] + " " + m[1] + " " + m[2]);
                knocked++;
                if (cheat != Cheat.NO_KNOCKBACK) {
                    p.motionX = m[0];
                    p.motionY = m[1];
                    p.motionZ = m[2];
                } else {
                    cheated++;
                }
            }
        } else if (id == S_EXPLODE) {
            in.skip(3 * 8 + 4 + 4);
            if (in.readBoolean()) {
                p.motionX += in.readDouble();
                p.motionY += in.readDouble();
                p.motionZ += in.readDouble();
                note("explosion");
                knocked++;
            }
        } else if (id == S_SET_HEALTH) {
            float now = in.readFloat();
            hurt += Math.max(0.0F, health - now);
            health = now;
            player.food = in.readVarInt();
        } else if (id == S_UPDATE_MOB_EFFECT || id == S_REMOVE_MOB_EFFECT) {
            if (in.readVarInt() == self) {
                int effect = in.readVarInt();
                effect(effect, id == S_REMOVE_MOB_EFFECT ? 0 : in.readVarInt() + 1);
            }
        } else if (id == S_UPDATE_ATTRIBUTES) {
            if (in.readVarInt() == self) {
                attributes(in);
            }
        } else if ((id == OldItems.SLOT || id == OldItems.CONTENT) && Connection.BOTS < Protocols.V1_21) {
            armor(in);
        } else if (id == S_SET_ENTITY_DATA) {
            int entity = in.readVarInt();
            if (entity == self) {
                data(in);
            } else {
                hooked.data(entity, in, self);
            }
        } else if (id == Hooked.ENTITY_EVENT && hooked.event(in, p)) {
            note("pulled");
        }
    }

    private void attributes(Buf in) {
        for (int n = in.readVarInt(); n > 0; n--) {
            int attribute = in.readVarInt();
            double base = in.readDouble();
            Map<String, double[]> modifiers = new HashMap<>();
            for (int m = in.readVarInt(); m > 0; m--) {
                String id = in.readString(); // ViaVersion leaves the namespace out
                modifiers.put(id.indexOf(':') < 0 ? "minecraft:" + id : id, new double[] {in.readDouble(), in.readVarInt()});
            }
            if (attribute == MOVEMENT_SPEED) {
                player.speed(base, modifiers);
                note("speed " + base + " " + modifiers.keySet());
            } else if (attribute == SNEAKING_SPEED) {
                player.own.sneakSpeed = (float) PhysicsPlayer.value(base, modifiers.values());
                note("sneaking speed " + player.own.sneakSpeed);
            } else if (attribute == MOVEMENT_EFFICIENCY) {
                player.own.movementEfficiency = (float) PhysicsPlayer.value(base, modifiers.values());
                note("movement efficiency " + player.own.movementEfficiency);
            } else if (attribute == WATER_MOVEMENT_EFFICIENCY) {
                player.own.waterEfficiency = (float) PhysicsPlayer.value(base, modifiers.values());
                note("water movement efficiency " + player.own.waterEfficiency);
            } else if (attribute == MINING_EFFICIENCY) {
                efficiency = (float) PhysicsPlayer.sum(base, modifiers.values());
                note("mining efficiency " + efficiency);
            }
        }
    }

    /** Whether it wears something there. */
    void chest(boolean wears) {
    }

    /** {@link OldItems#armor}. */
    private void armor(Buf in) {
        for (int n = in.readVarInt(); n > 0; n--) {
            int slot = in.readVarInt();
            boolean wears = in.readBoolean();
            if (slot == OldItems.CHEST) {
                chest(wears);
                in.readVarInt();
                in.readVarInt();
                in.readVarInt();
            } else if (slot == OldItems.BOOTS) {
                soulSpeed = in.readVarInt();
                strider = in.readVarInt();
                in.readVarInt();
            } else {
                in.readVarInt();
                in.readVarInt();
                swiftSneak = in.readVarInt();
            }
        }
        player.own.wears(Connection.BOTS, Worn.of(false, soulSpeed, strider, swiftSneak), 0);
        player.body.depthStrider = strider;
        note("soul speed " + soulSpeed + ", depth strider " + strider + ", swift sneak " + swiftSneak);
    }

    /** {@code level}: from 1 on, 0 when it is over. */
    private void effect(int effect, int level) {
        if (effect == JUMP_BOOST) {
            player.body.jumpBoost = level;
        } else if (effect == LEVITATION) {
            player.own.levitation = level;
        } else if (effect == SLOW_FALLING) {
            player.own.slowFalling = level > 0;
        }
        note("effect " + effect + " level " + level);
    }

    private void data(Buf in) {
        for (int field = in.readUnsignedByte(); field <= LIVING_FLAGS; field = in.readUnsignedByte()) {
            int serializer = in.readVarInt();
            if (serializer == BYTE) {
                int flags = in.readByte();
                if (field == SHARED_FLAGS) {
                    player.flags(flags);
                    note("flags " + flags);
                } else if (field == LIVING_FLAGS) {
                    player.usesItem((flags & 1) != 0);
                    player.spins((flags & 4) != 0);
                    note("uses " + flags);
                }
            } else if (serializer == POSE) {
                int pose = in.readVarInt();
                player.pose(pose == ModernPlayer.CROUCHING ? Body.CROUCHING : pose == ModernPlayer.SWIMMING ? Body.SWIMMING
                        : pose == ModernPlayer.FALL_FLYING ? Body.LYING
                        : pose == ModernPlayer.SPIN_ATTACK ? Body.LYING | Body.SPUN : Body.STANDING);
                note("pose " + pose);
            } else if (serializer == BOOLEAN) {
                in.readByte();
            } else if (serializer == INT) {
                in.readVarInt();
            } else if (serializer != OPTIONAL_COMPONENT || in.readBoolean()) {
                throw new IllegalStateException("entity data field " + field + " with serializer " + serializer);
            }
        }
    }

    @Override
    public void placed(double x, double y, double z) {
        player.placed(x, y, z, teleportX, teleportY, teleportZ);
        note("placed " + x + " " + y + " " + z + " motion " + teleportX + " " + teleportY + " " + teleportZ);
    }

    // ---- What it does ----------------------------------------------------------------------------------------------

    /** Runs from now on, or stands. */
    public void moves(boolean moves) {
        this.moves = moves;
    }

    @Override
    public void tick(int tick, Connection out) throws IOException {
        sentKeys = keys;
        hands();
        super.tick(tick, out);
        uses(out);
    }

    /** The use key. */
    void uses(Connection out) throws IOException {
        if (useDelay > 0) {
            useDelay--;
        }
        if (player.using()) {
            if (!useKey) {
                releases(out);
            }
        } else if (useKey && useDelay == 0 && raisesShield(out)) {
            player.startUse();
            useDelay = USE_DELAY;
            used++;
        }
    }

    final void releases(Connection out) throws IOException {
        out.send(C_PLAYER_ACTION, new Buf().writeVarInt(RELEASE_USE_ITEM).writePosition14(0, 0, 0).writeByte(0)
                .writeVarInt(0));
        player.stopUse();
    }

    /** The keys and the mouse of the tick. */
    void hands() {
        if (!moves) {
            keys = 0;
            useKey = false;
            return;
        }
        if (stands > 0) {
            stands--;
            turns();
            return;
        }
        if (random.nextInt(8) == 0) {
            keys &= ~(PhysicsPlayer.FORWARD | PhysicsPlayer.BACKWARD | PhysicsPlayer.LEFT | PhysicsPlayer.RIGHT);
            keys |= random.nextInt(5) > 0 ? PhysicsPlayer.FORWARD : random.nextInt(4);
            keys |= random.nextInt(2) == 0 ? 0 : random.nextInt(3) * PhysicsPlayer.LEFT;
        }
        if (random.nextInt(10) == 0) {
            boolean jumps = cheat == Cheat.HIGH_JUMP ? random.nextInt(4) > 0 : random.nextInt(2) == 0;
            keys = jumps ? keys | PhysicsPlayer.JUMP : keys & ~PhysicsPlayer.JUMP;
        }
        if (random.nextInt(25) == 0) {
            keys = random.nextInt(4) == 0 ? keys | PhysicsPlayer.SHIFT : keys & ~PhysicsPlayer.SHIFT;
        }
        if (random.nextInt(30) == 0) {
            keys = random.nextInt(3) > 0 ? keys | PhysicsPlayer.SPRINT : keys & ~PhysicsPlayer.SPRINT;
        }
        if (random.nextInt(useKey ? 12 : cheat == Cheat.NO_SLOW ? 10 : 60) == 0) {
            useKey = !useKey;
        }
        if (!turns() && random.nextInt(3) > 0) {
            float turn = (float) (random.nextGaussian() * 9.0D);
            // No hand turns far and is back where it was a tick later.
            turned = Math.abs(turned) > 15.0F && Math.abs(turned + turn) < 4.0F ? -turn : turn;
            yaw += turned;
            pitch = Math.max(-60.0F, Math.min(60.0F, pitch + (float) random.nextGaussian() * 4.0F));
        }
        if (random.nextInt(120) == 0) {
            keys = 0;
            stands = 5 + random.nextInt(30);
        }
    }

    @Override
    public ModernClient.Move move(int tick) throws IOException {
        PlayerPhysics p = player.body;
        double x = p.x;
        double y = p.y;
        double z = p.z;
        boolean ground = p.onGround;
        boolean fast = cheat == Cheat.SPEED && tick % 100 < 40;
        player.boost = fast ? 1.08F : 1.0F;
        underWater = world.underWater(x, y + eye(), z);
        boolean slips = cheat == Cheat.NO_SLOW && player.using();
        if (slips) {
            player.stopUse();
        }
        player.tick(world.seen(), keys, yaw, pitch);
        if (slips) {
            player.startUse();
        }
        if (player.unsure()) {
            unsure++;
        }
        if ((fast || slips) && ground && Math.hypot(p.x - x, p.z - z) > 0.1D) {
            cheated++;
        } else if (cheat == Cheat.HOVER && !p.onGround && !p.inWater && !p.onLadder && p.y < y
                && (hovers > 0 || random.nextInt(8) == 0)) {
            hovers = hovers > 0 ? hovers - 1 : HOVER_TICKS;
            p.y = y;
            p.motionY = 0.0D;
            cheated++;
        } else if (cheat == Cheat.HIGH_JUMP && ground && p.y - y > 0.4D && p.y - y < 0.6D && !p.onGround) {
            p.y += 0.04D;
            p.motionY += 0.04D;
            cheated++;
        } else if (cheat == Cheat.CLIMB && !ground && p.collidedHorizontally && !p.onLadder && !p.inWater) {
            p.motionY = 0.2D;
            cheated++;
        }
        boolean falls = moves && cheat == Cheat.FAKE_FALL && tick % FALL_EVERY < 2;
        boolean up = falls && tick % FALL_EVERY == 0;
        boolean keeps = cheat == Cheat.KEEP_FALL && p.onGround && !ground;
        boolean lands = cheat == Cheat.NO_FALL && !p.onGround && p.y < y;
        if (up || keeps || lands) {
            cheated++;
        }
        pushed();
        if (p.x != x || p.y != y || p.z != z) {
            walked++;
        }
        tells(tick);
        return new ModernClient.Move(p.x, up ? p.y + FALL_HEIGHT : p.y, p.z, lands || p.onGround && !keeps && !falls,
                p.collidedHorizontally);
    }

    /** The others' {@code LivingEntity.pushEntities}. */
    final void pushed() {
        PlayerPhysics p = player.body;
        for (Aabb box : pushes) {
            if (!p.onLadder && box.minX < p.x + 0.3D && box.maxX > p.x - 0.3D && box.minZ < p.z + 0.3D
                    && box.maxZ > p.z - 0.3D && box.minY < p.y + player.height() && box.maxY > p.y) {
                player.pushedBy((box.minX + box.maxX) / 2.0D - p.x, (box.minZ + box.maxZ) / 2.0D - p.z);
                note("pushed");
            }
        }
        pushes.clear();
        beside.clear();
        boats.clear();
        world.boats.clear();
    }

    /** What the tick did. */
    final void tells(int tick) {
        PlayerPhysics p = player.body;
        note(tick + ": keys " + keys + " yaw " + yaw + (player.using() ? " uses" : "") + (player.sprinting() ? " sprints" : "")
                + " at " + p.x + " " + p.y + " " + p.z + " motion " + p.motionX + " " + p.motionY + " " + p.motionZ
                + (p.onGround ? " ground" : "") + (p.collidedHorizontally ? " wall" : "") + (p.inWater ? " water" : "")
                + " speed " + p.moveSpeed + " body " + p.body + (player.unsure() ? " UNSURE" : ""));
    }

    @Override
    boolean someoneBefore(double[] eye, Vec3 ray, double distance, boolean boat) {
        for (Aabb box : beside) {
            if (boats.contains(box) == boat && Intersections.rayEntryDistance(
                    eye[0], eye[1], eye[2], ray.x, ray.y, ray.z, box) < distance) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void beside(Aabb box) {
        beside.add(new Aabb().set(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ));
    }

    @Override
    public void stands(Aabb box) {
        boats.add(beside.get(beside.size() - 1));
        world.boats.add(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
        PlayerPhysics p = player.body;
        if (p.onGround && p.y == box.maxY && Math.abs(p.x - (box.minX + box.maxX) / 2.0D) < 0.9D
                && Math.abs(p.z - (box.minZ + box.maxZ) / 2.0D) < 0.9D) {
            onBoats++;
        }
    }

    @Override
    public void pushes(Aabb box) {
        pushes.add(box);
    }

    @Override
    public int heldKeys() {
        return keys;
    }

    @Override
    public boolean sprints() {
        return player.sprinting();
    }

    // ---- Where it builds -------------------------------------------------------------------------------------------

    @Override
    boolean busy() {
        return player.using() || useKey;
    }

    @Override
    double[] at() {
        return feet();
    }

    /** By the pose of the last tick. */
    @Override
    public double eye() {
        return player.height() > 1.7D ? 1.62F : player.height() > 1.0D ? 1.27F : 0.4F;
    }

    @Override
    public boolean sneaks() {
        return (sentKeys & PhysicsPlayer.SHIFT) != 0;
    }

    @Override
    boolean reaches(int x, int y, int z) {
        double dx = x + 0.5D - player.body.x;
        double dy = y + 0.5D - player.body.y - 1.62D;
        double dz = z + 0.5D - player.body.z;
        return dx * dx + dy * dy + dz * dz < REACH * REACH;
    }

    @Override
    boolean grounded() {
        return player.body.onGround;
    }

    @Override
    boolean inTheWay(int x, int y, int z, int state) {
        return stands(x, y, z, world.boxes(state));
    }

    /** {@code Entity.isColliding}. */
    private boolean stands(int x, int y, int z, double[] boxes) {
        PlayerPhysics p = player.body;
        double height = player.height();
        for (int i = 0; i < boxes.length; i += 6) {
            if (x + boxes[i] < p.x + 0.3D && x + boxes[i + 3] > p.x - 0.3D && y + boxes[i + 1] < p.y + height
                    && y + boxes[i + 4] > p.y && z + boxes[i + 2] < p.z + 0.3D && z + boxes[i + 5] > p.z - 0.3D) {
                return true;
            }
        }
        return false;
    }

    @Override
    public double[] feet() {
        return new double[] {player.body.x, player.body.y, player.body.z};
    }

    @Override
    public void restored(int x, int y, int z, double[] feet) {
        if (stands(x, y, z, world.boxes(x, y, z))) {
            player.body.x = feet[0];
            player.body.y = feet[1];
            player.body.z = feet[2];
            player.body.placed();
            note("put back to " + feet[0] + " " + feet[1] + " " + feet[2]);
        }
    }
}
