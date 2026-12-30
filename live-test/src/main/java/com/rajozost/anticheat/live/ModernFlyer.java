package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.movement.PhysicsPlayer;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.SpecialMotion;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;

/**
 * A {@link ModernRunner} with an elytra, rockets in the first slot and a Riptide trident in the second, out in the rain:
 * it leaps or is thrown off the ground, glides, burns rockets, runs into what stands about and into others, lands and
 * leaves again. Client thread.
 */
public final class ModernFlyer extends ModernRunner {

    /** How it flies; also a player name in the live test. */
    public enum Way {
        HONEST,
        /** Does not sink. */
        LEVEL,
        /** Gets 3 % faster in every tick. */
        FASTER,
        /** Glides without an elytra. */
        BARE,
        /** Says that it glides, which no fall hurts, and falls. */
        PRETENDS,
        /** Is carried by a rocket more than it has. */
        ROCKETLESS,
        /** Thrown by a trident drawn for four ticks. */
        EARLY,
        /** Thrown half as far again. */
        FAR
    }

    private static final int S_ADD_ENTITY = 0x01;
    private static final int S_CONTAINER_SET_CONTENT = 0x12;
    private static final int S_CONTAINER_SET_SLOT = 0x14;
    private static final int S_REMOVE_ENTITIES = 0x4B;
    private static final int C_PLAYER_COMMAND = 0x29;
    private static final int START_FALL_FLYING = 6;
    private static final int ROCKET_TYPE = 53;
    /** The slot of its own window for the elytra. All before it are empty. */
    private static final int CHEST = 6;
    private static final int ROCKETS = 0;
    private static final int TRIDENT = 1;
    /** {@code TridentItem.THROW_THRESHOLD_TIME}. */
    private static final int DRAWN = 10;
    /** {@code Minecraft.rightClickDelay}. */
    private static final int DELAY = 4;
    /** From the middle of where it flies, and over the ground. */
    private static final double FAR_OUT = 40.0D;
    private static final double HIGH = 45.0D;
    /** How near somebody is at whom it throws itself. */
    private static final double AIMS = 20.0D;
    /** How high above it the rain may be kept off. */
    private static final int ROOF = 40;
    private static final int CHEATS_OF_100 = 40;
    /** {@code Entity.FLAG_SPRINTING}. */
    private static final int SPRINTS = 1 << 3;

    private final Random random;
    private final Way way;
    private final Set<Integer> rockets = new HashSet<>();
    private final Aabb before = new Aabb();
    private double middleX;
    private double middleY;
    private double middleZ;
    private double toX;
    private double toZ;
    private float toPitch;
    private int legTicks;
    private float strength;
    /** The use key is down since the trident was drawn, until it was so for this many ticks. */
    private boolean draws;
    private int throwsAt;
    private int delay;
    /** {@code Player.attackStrengthTicker}, and how many ticks charge what it holds. */
    private int charge;
    private double fullCharge;
    private Connection wire;
    private boolean elytra;
    private volatile boolean rains;
    private volatile int glided;
    private volatile int thrown;
    private volatile int carried;
    private volatile int turnedAround;

    public ModernFlyer(long seed, Way way) {
        super(1.0F, seed, Cheat.NONE);
        random = new Random(seed + 4000L);
        this.way = way;
    }

    /** Where it flies, the ground being at {@code y}, and the level of its trident. */
    void field(ModernStates states, int x, int y, int z, int riptide) {
        region(states, x, y, z, 1, 1, 1);
        middleX = x;
        middleY = y;
        middleZ = z;
        strength = SpecialMotion.riptideStrength(Connection.BOTS, riptide) * (way == Way.FAR ? 1.5F : 1.0F);
    }

    void rains(boolean now) {
        rains = now;
    }

    /** Glides it began, throws by its trident, rockets that carried it, and players it ran into while it spun. */
    String flown() {
        return glided + " svæv, " + thrown + " kast, " + carried + " raketter, " + turnedAround + " sammenstød";
    }

    int glided() {
        return glided;
    }

    int thrown() {
        return thrown;
    }

    int carried() {
        return carried;
    }

    @Override
    public void packet(int id, Buf in) {
        super.packet(id, Buf.wrap(in.array(), in.readerIndex(), in.readable()));
        if (id == S_ADD_ENTITY) {
            int entity = in.readVarInt();
            in.readUuid();
            if (in.readVarInt() == ROCKET_TYPE) {
                in.skip(3 * 8);
                in.readMotion();
                in.skip(3);
                // Whose it is; it carries whoever lights it while gliding.
                if (in.readVarInt() == self) {
                    rockets.add(entity);
                    carried++;
                    note("rocket " + entity);
                }
            }
        } else if (id == S_REMOVE_ENTITIES) {
            for (int n = in.readVarInt(); n > 0; n--) {
                int entity = in.readVarInt();
                if (rockets.remove(entity)) {
                    note("burnt out " + entity);
                }
            }
        } else if ((id == S_CONTAINER_SET_CONTENT || id == S_CONTAINER_SET_SLOT) && Connection.BOTS >= Protocols.V1_21) {
            wears(id == S_CONTAINER_SET_CONTENT, in);
        }
    }

    /** What is in the chest's slot of its own window, if the packet says it. */
    private void wears(boolean all, Buf in) {
        if (in.readVarInt() != 0) {
            return;
        }
        in.readVarInt();
        int slot = all ? 0 : in.readShort();
        if (all) {
            in.readVarInt();
            while (slot < CHEST && in.readVarInt() == 0) {
                slot++;
            }
        }
        if (slot == CHEST) {
            chest(in.readVarInt() > 0);
        }
    }

    @Override
    void chest(boolean wears) {
        elytra = wears;
        note("elytra " + elytra);
    }

    // ---- What it does ----------------------------------------------------------------------------------------------

    @Override
    void hands() {
        if (!moves) {
            keys = 0;
            return;
        }
        if (random.nextInt(10) == 0) {
            keys = random.nextInt(5) > 0 ? PhysicsPlayer.FORWARD : 0;
            keys |= random.nextInt(4) > 0 ? 0 : random.nextInt(3) * PhysicsPlayer.LEFT;
            keys |= random.nextInt(3) > 0 ? PhysicsPlayer.SPRINT : 0;
            keys |= random.nextInt(12) > 0 ? 0 : PhysicsPlayer.SHIFT;
        }
        boolean air = !player.body.onGround && !player.body.inWater;
        if (random.nextInt(player.glides() ? 30 : air ? 3 : 12) == 0) {
            keys ^= PhysicsPlayer.JUMP;
        }
        steers();
    }

    /** The mouse: towards a point of the field, up and down. */
    private void steers() {
        PlayerPhysics p = player.body;
        double x = toX - p.x;
        double z = toZ - p.z;
        if (legTicks-- <= 0 || x * x + z * z < 36.0D) {
            legTicks = 40 + random.nextInt(80);
            // Every other time to the middle, where it meets others.
            double out = random.nextBoolean() ? FAR_OUT : 6.0D;
            toX = middleX + (random.nextDouble() * 2.0D - 1.0D) * out;
            toZ = middleZ + (random.nextDouble() * 2.0D - 1.0D) * out;
        }
        if (random.nextInt(25) == 0) {
            toPitch = player.using() ? -80.0F + 50.0F * random.nextFloat() : -45.0F + 85.0F * random.nextFloat();
        }
        if (p.y > middleY + HIGH) {
            toPitch = Math.max(toPitch, 20.0F);
        }
        Aabb near = player.using() ? nearest() : null;
        if (near != null) {
            x = (near.minX + near.maxX) / 2.0D - p.x;
            z = (near.minZ + near.maxZ) / 2.0D - p.z;
            toPitch = (float) -Math.toDegrees(Math.atan2(near.minY - p.y, Math.hypot(x, z)));
        }
        float turn = (float) (Math.toDegrees(Math.atan2(z, x)) - 90.0D - yaw) % 360.0F;
        turn = turn > 180.0F ? turn - 360.0F : turn < -180.0F ? turn + 360.0F : turn;
        yaw += limit(turn, 12.0F) + (float) random.nextGaussian();
        pitch = limit(pitch + limit(toPitch - pitch, 8.0F) + (float) random.nextGaussian(), 90.0F);
    }

    /** Whom it throws itself at. */
    private Aabb nearest() {
        Aabb nearest = null;
        double least = AIMS * AIMS;
        for (Aabb box : beside) {
            double x = box.minX + 0.3D - player.body.x;
            double y = box.minY - player.body.y;
            double z = box.minZ + 0.3D - player.body.z;
            if (x * x + y * y + z * z < least) {
                least = x * x + y * y + z * z;
                nearest = box;
            }
        }
        return nearest;
    }

    private static float limit(float v, float most) {
        return Math.max(-most, Math.min(most, v));
    }

    @Override
    void uses(Connection out) throws IOException {
        wire = out;
        delay -= delay > 0 ? 1 : 0;
        if (player.using()) {
            // The server's answer to the start of a use that is over has the client begin again, for one tick.
            int drawn = player.drawn();
            if (!draws || drawn >= throwsAt) {
                draws = false;
                releases(out);
                if (drawn >= (way == Way.EARLY ? throwsAt : DRAWN) && wet()) {
                    player.thrown(world.seen(), yaw, pitch, strength);
                    thrown++;
                    cheated += way == Way.EARLY || way == Way.FAR ? 1 : 0;
                    note("thrown after " + drawn);
                }
            }
        } else if (moves && delay == 0 && looksAt(0) == null) {
            if (player.glides() && rockets.size() < 2 && random.nextInt(25) == 0) {
                takes(out, ROCKETS);
                useItem(out, 0);
                swing(out);
                delay = DELAY;
            } else if (random.nextInt(player.glides() ? 80 : 15) == 0 && wet()) {
                takes(out, TRIDENT);
                useItem(out, 0);
                player.startUse();
                draws = true;
                throwsAt = way == Way.EARLY ? DRAWN / 2 - 1 : DRAWN + random.nextInt(DRAWN);
                delay = DELAY;
            }
        }
    }

    private void takes(Connection out, int slot) throws IOException {
        double full = slot == TRIDENT ? 20.0D / 1.1D : 5.0D;
        charge = full == fullCharge ? charge : 0;
        fullCharge = full;
        hold(out, slot);
    }

    /** {@code Entity.isInWaterOrRain}. */
    private boolean wet() {
        PlayerPhysics p = player.body;
        return p.inWater || rains && (open(p.x, p.y, p.z) || open(p.x, p.y + player.height(), p.z));
    }

    private boolean open(double x, double y, double z) {
        int from = (int) Math.floor(y);
        for (int up = from; up < from + ROOF; up++) {
            if (world.state((int) Math.floor(x), up, (int) Math.floor(z)) != 0) {
                return false;
            }
        }
        return true;
    }

    @Override
    public ModernClient.Move move(int tick) throws IOException {
        PlayerPhysics p = player.body;
        double x = p.x;
        double y = p.y;
        double z = p.z;
        double tall = player.height();
        boolean glides = player.glides();
        boolean leaps = (keys & PhysicsPlayer.JUMP) != 0 && (sentKeys & PhysicsPlayer.JUMP) == 0;
        if (way == Way.PRETENDS) {
            pretends(tick);
        } else if (!glides && !p.onLadder && (way == Way.BARE ? !p.onGround : leaps && elytra)) {
            player.glide();
        }
        player.tick(world.seen(), keys, yaw, pitch);
        if (!glides && player.glides()) {
            saysGlides();
        }
        unsure += player.unsure() ? 1 : 0;
        cheats(tick, y);
        before.set(Math.min(x, p.x) - 0.3D, Math.min(y, p.y), Math.min(z, p.z) - 0.3D, Math.max(x, p.x) + 0.3D,
                Math.max(y + tall, p.y + player.height()), Math.max(z, p.z) + 0.3D);
        if (player.spun(meets(before), charge + 0.5D > 0.9D * fullCharge)) {
            turnedAround++;
            note("turned around, charge " + charge);
            charge = 0;
        } else {
            charge++;
        }
        pushed();
        int lit = rockets.size();
        if (way == Way.ROCKETLESS && player.glides() && tick % 100 < CHEATS_OF_100) {
            lit++;
            cheated++;
        }
        player.rockets(lit);
        walked += p.x != x || p.y != y || p.z != z ? 1 : 0;
        tells(tick);
        return new ModernClient.Move(p.x, p.y, p.z, p.onGround, p.collidedHorizontally);
    }

    private void saysGlides() throws IOException {
        note("glides");
        glided++;
        wire.send(C_PLAYER_COMMAND, new Buf().writeVarInt(self).writeVarInt(START_FALL_FLYING).writeVarInt(0));
    }

    private void pretends(int tick) throws IOException {
        PlayerPhysics p = player.body;
        player.flags(player.sprinting() ? SPRINTS : 0); // whatever the server says
        if (!p.onGround && !p.inWater && p.motionY < -0.2D && elytra) {
            cheated++;
            if (tick % 10 == 0) {
                saysGlides();
            }
        }
    }

    private void cheats(int tick, double y) {
        PlayerPhysics p = player.body;
        if (!player.glides() || tick % 100 >= CHEATS_OF_100) {
            return;
        }
        if (way == Way.LEVEL && p.y < y && !p.onGround) {
            p.y = y;
            p.motionY = 0.0D;
            cheated++;
        } else if (way == Way.FASTER && Math.hypot(p.motionX, p.motionZ) > 0.3D && Math.hypot(p.motionX, p.motionZ) < 2.0D) {
            p.motionX *= 1.03D;
            p.motionZ *= 1.03D;
            cheated++;
        } else if (way == Way.BARE) {
            cheated++;
        }
    }

    private boolean meets(Aabb swept) {
        for (Aabb box : beside) {
            if (box.minX < swept.maxX && box.maxX > swept.minX && box.minY < swept.maxY && box.maxY > swept.minY
                    && box.minZ < swept.maxZ && box.maxZ > swept.minZ) {
                return true;
            }
        }
        return false;
    }
}
