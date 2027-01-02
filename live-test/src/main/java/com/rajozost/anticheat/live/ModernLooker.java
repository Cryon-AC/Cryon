package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/**
 * A {@link ModernBuilder} that clicks as a client does ({@code Minecraft.handleKeybinds}): the block its own look stops
 * at, on the side and the point where it does. It turns to a block of its region now and then, and to nothing in
 * between. Client thread.
 */
abstract class ModernLooker extends ModernBuilder {

    /** What its clicks do that no client's can. */
    enum Hand {
        HONEST,
        /** Digs the block behind the one it looks at. */
        THROUGH,
        /** Clicks a block in the air. */
        AIR,
        /** Says that a block is broken at 70 % of its damage, which is what a server takes. */
        FAST,
        /** Clicks what its look is on, but always looks at the middle of that side. */
        MIDDLE,
        /** Clicks and digs through the other players. */
        PLAYERS
    }

    private static final int C_USE_ITEM = 0x40;
    private static final int MAIN_HAND = 0;
    private static final int OFF_HAND = 1;
    /** {@code BLOCK_INTERACTION_RANGE}. */
    private static final double RANGE = 4.5D;
    /** The most it turns to a block in a tick. */
    private static final float TURN = 18.0F;
    /** The cells it looks through for one to cheat with: most are air, and most blocks lie open. */
    private static final int TRIES = 12;
    /** Ticks it looks at a block through a player, who walks on. */
    private static final int AT_ONE = 8;
    /** Blocks that do something when they are clicked by a player that does not sneak. */
    private static final List<String> ANSWERS = Arrays.asList("oak_door", "oak_trapdoor", "oak_fence_gate", "chest",
            "ender_chest", "anvil", "hopper", "brewing_stand", "lectern", "bell", "stonecutter", "grindstone", "flower_pot",
            "daylight_detector", "enchanting_table", "cake", "decorated_pot", "white_bed", "repeater", "beehive",
            "sweet_berry_bush");

    float yaw;
    float pitch;
    private final Random random;
    private final Hand hand;
    private final Vec3 look = new Vec3();
    /** The point it turns to, for so many ticks. */
    private double[] target;
    private int targetTicks;
    /** The side that {@link Hand#MIDDLE} placed at last. */
    private int side = -1;
    /** Whom {@link Hand#PLAYERS} looked through at last. */
    private boolean through;
    private volatile int misclicks;
    private volatile int uses;

    ModernLooker(float speed, long seed, Hand hand) {
        super(false, speed, seed);
        random = new Random(seed + 3000L);
        this.hand = hand;
    }

    /** Clicks of its {@link Hand}. */
    final int misclicks() {
        return misclicks;
    }

    /** Right clicks on blocks of any kind. */
    final int uses() {
        return uses;
    }

    /** Where it stands. */
    abstract double[] at();

    /** Whether another player's box, or else that of a mob or a boat, is nearer than this on the ray. */
    abstract boolean someoneBefore(double[] eye, Vec3 ray, double distance, boolean player);

    private double[] eyes() {
        double[] at = at();
        at[1] += eye();
        return at;
    }

    @Override
    public final float yaw(int tick, float now) {
        return yaw;
    }

    @Override
    public final float pitch(int tick, float now) {
        return pitch;
    }

    @Override
    public final void turned(float toYaw, float toPitch) {
        yaw = toYaw;
        pitch = toPitch;
    }

    /** The mouse, before the clicks of the tick. False while it does not turn to a block. */
    final boolean turns() {
        if (targetTicks == 0) {
            if (hand == Hand.HONEST && random.nextInt(4) > 0) {
                return false;
            }
            target = hand == Hand.MIDDLE ? middle() : aim();
            if (target == null) {
                return false;
            }
            targetTicks = hand == Hand.PLAYERS ? AT_ONE : 10 + random.nextInt(40);
        }
        targetTicks--;
        double[] eye = eyes();
        double x = target[0] - eye[0];
        double y = target[1] - eye[1];
        double z = target[2] - eye[2];
        float turn = (float) (Math.toDegrees(Math.atan2(z, x)) - 90.0D - yaw) % 360.0F;
        turn = turn > 180.0F ? turn - 360.0F : turn < -180.0F ? turn + 360.0F : turn;
        if (hand == Hand.MIDDLE) {
            yaw += turn;
            pitch = (float) -Math.toDegrees(Math.atan2(y, Math.hypot(x, z)));
            return true;
        }
        yaw += limit(turn, TURN) + (float) random.nextGaussian();
        pitch = limit(pitch + limit((float) -Math.toDegrees(Math.atan2(y, Math.hypot(x, z))) - pitch, TURN)
                + (float) random.nextGaussian(), 90.0F);
        return true;
    }

    /** Cheats with its digs, for which it looks for blocks all the time. */
    private boolean digsWrong() {
        return hand == Hand.THROUGH || hand == Hand.FAST || hand == Hand.PLAYERS;
    }

    private double distance(double[] point) {
        double[] eye = eyes();
        return Math.sqrt((point[0] - eye[0]) * (point[0] - eye[0]) + (point[1] - eye[1]) * (point[1] - eye[1])
                + (point[2] - eye[2]) * (point[2] - eye[2]));
    }

    /** Where to look: in a cell of the region, or null. {@link Hand#THROUGH} if it can at a block behind another. */
    private double[] aim() {
        double[] aim = null;
        int through = hand == Hand.THROUGH ? 1 : 0;
        for (int tries = hand == Hand.PLAYERS ? 8 * TRIES : digsWrong() ? TRIES : 1; tries > 0 && !(meets(aim, through)
                && (hand != Hand.PLAYERS || someoneBefore(eyes(), look, distance(aim), true))); tries--) {
            int[] cell = aims();
            if (reaches(cell[0], cell[1], cell[2])) {
                aim = new double[] {cell[0] + random.nextDouble(), cell[1] + random.nextDouble(),
                        cell[2] + random.nextDouble()};
            }
        }
        return aim;
    }

    /** The middle of a side it sees, of the side it clicked last if it can: a scaffold places block after block so. */
    private double[] middle() {
        double[] middle = null;
        for (int tries = 4 * TRIES; tries > 0; tries--) {
            int[] cell = aims();
            if (reaches(cell[0], cell[1], cell[2]) && meets(new double[] {cell[0] + random.nextDouble(),
                    cell[1] + random.nextDouble(), cell[2] + random.nextDouble()}, 0)) {
                BlockHit at = BlockHit.pick(world, eyes(), look, RANGE, 0);
                int[] out = BlockHit.FACES[at.face];
                middle = new double[] {at.x + 0.5D + 0.5D * out[0], at.y + 0.5D + 0.5D * out[1], at.z + 0.5D + 0.5D * out[2]};
                if (at.face == side) {
                    break;
                }
            }
        }
        return middle;
    }

    /** Whether who looks there has a block of the region under the crosshair, behind so many others. */
    private boolean meets(double[] aim, int through) {
        if (aim == null) {
            return false;
        }
        double[] eye = eyes();
        double length = Math.sqrt((aim[0] - eye[0]) * (aim[0] - eye[0]) + (aim[1] - eye[1]) * (aim[1] - eye[1])
                + (aim[2] - eye[2]) * (aim[2] - eye[2]));
        look.x = (aim[0] - eye[0]) / length;
        look.y = (aim[1] - eye[1]) / length;
        look.z = (aim[2] - eye[2]) / length;
        BlockHit at = BlockHit.pick(world, eye, look, RANGE, through);
        return at != null && inRegion(at.x, at.y, at.z);
    }

    private static float limit(float v, float most) {
        return Math.max(-most, Math.min(most, v));
    }

    /**
     * {@code Entity.pick} from where the last tick ended, through the first {@code through} blocks; null too if the
     * crosshair is on another player ({@link Hand#PLAYERS} looks through those, the only ones InteractB knows), a mob or a
     * boat.
     */
    final BlockHit looksAt(int through) {
        LookVector.variant(Protocols.lookFormula(Connection.BOTS), 0, yaw, pitch, look);
        BlockHit at = BlockHit.pick(world, eyes(), look, RANGE, through);
        this.through = at != null && someoneBefore(eyes(), look, distance(at.point()), true);
        return this.through && hand != Hand.PLAYERS
                || at != null && someoneBefore(eyes(), look, distance(at.point()), false) ? null : at;
    }

    @Override
    BlockHit stillAt(BlockHit digging) {
        BlockHit at = looksAt(0);
        if (hand == Hand.THROUGH && (at == null || !at.sameBlock(digging))) {
            at = looksAt(1);
        }
        return at;
    }

    @Override
    float breaksAt() {
        return hand == Hand.FAST ? 0.7F : 1.0F;
    }

    @Override
    void click(Connection out) throws IOException {
        if (random.nextInt(3) == 0) {
            return;
        }
        if ((hand == Hand.THROUGH || hand == Hand.AIR && random.nextInt(2) == 0) && misclick(out)) {
            misclicks++;
            return;
        }
        BlockHit at = looksAt(0);
        if (at == null || hand == Hand.MIDDLE && !at.middle()) {
            targetTicks = hand == Hand.MIDDLE ? 0 : targetTicks; // another block is in front of it
            return;
        }
        boolean before = through;
        int digs = hand == Hand.FAST ? 1 : hand == Hand.MIDDLE ? 4 : 2;
        if (inRegion(at.x, at.y, at.z) && random.nextInt(digs) == 0) {
            misclicks += dig(out, at) && before ? 1 : 0;
        } else if (inRegion(at.besideX(), at.besideY(), at.besideZ()) && !answers(at)
                && world.open(world.state(at.besideX(), at.besideY(), at.besideZ()))) {
            misclicks += place(out, at, at.besideX(), at.besideY(), at.besideZ()) && before ? 1 : 0;
            if (hand == Hand.MIDDLE && targetTicks > 0) {
                misclicks++;
                side = at.face;
                targetTicks = 0; // on to the next block
            }
        }
    }

    private boolean misclick(Connection out) throws IOException {
        if (hand == Hand.THROUGH) {
            BlockHit at = looksAt(1);
            if (at == null || !inRegion(at.x, at.y, at.z)) {
                return false;
            }
            return dig(out, at);
        }
        looksAt(0);
        BlockHit at = BlockHit.cell(eyes(), look, 1.5D + 2.0D * random.nextDouble());
        return at != null && inRegion(at.x, at.y, at.z) && world.open(world.state(at.x, at.y, at.z))
                && place(out, at, at.x, at.y, at.z);
    }

    private boolean answers(BlockHit at) {
        return ANSWERS.contains(world.name(world.state(at.x, at.y, at.z)).split("\\[")[0]);
    }

    /**
     * {@code Minecraft.startUseItem} with the pickaxe and a shield: each hand clicks the block it looks at, then the
     * item is used. False if the block would answer the first click.
     */
    final boolean raisesShield(Connection out) throws IOException {
        BlockHit at = looksAt(0);
        if (at != null && answers(at) && !sneaks()) {
            return false;
        }
        hold(out, 0);
        for (int h = MAIN_HAND; h <= OFF_HAND; h++) {
            if (at != null) {
                int number = world.predict();
                world.predicted();
                useOn(out, h, at, number);
                uses++;
            }
            useItem(out, h);
        }
        return true;
    }

    /** {@code MultiPlayerGameMode.useItem}. */
    final void useItem(Connection out, int inHand) throws IOException {
        int number = world.predict();
        world.predicted();
        Buf use = new Buf().writeVarInt(inHand).writeVarInt(number).writeFloat(yaw).writeFloat(pitch);
        if (Connection.BOTS < Protocols.V1_21) {
            double[] stands = at(); // for OldItems
            use.writeDouble(stands[0]).writeDouble(stands[1]).writeDouble(stands[2]).writeBoolean(grounded());
        }
        out.send(C_USE_ITEM, use);
    }
}
