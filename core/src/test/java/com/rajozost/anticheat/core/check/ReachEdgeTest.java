package com.rajozost.anticheat.core.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.PickView;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.PickTarget;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Hits from as far away as the client itself allows: its own {@code getMouseOver}, copied here, picks the target from
 * the last double before it no longer would. All around the target, up and down, on every side of the box and right at
 * its edges, standing and sneaking, with each sine table and yaw a client aims with. Reach, Hitbox, Misplace, Backtrack
 * and hit validation must allow every one, and see it when the same client reaches a little further.
 */
class ReachEdgeTest {

    /** Where on a side of the box the hits land, as shares of its width and height. */
    private static final double[] SPOTS = {0.5D, 0.0D, 1.0e-7D, 0.13D, 1.0D, 0.77D, 1.0D - 1.0e-7D};
    /** Full turns the yaw has made, and blocks from the world's middle. */
    private static final int[] TURNS = {0, 1, -3, 40};
    private static final double[] PLACES = {0.0D, 137.40625D, -30_000.78125D, 29_999_000.5D};
    private static final CheckType[] RULES = {CheckType.REACH_A, CheckType.REACH_B, CheckType.HITBOX_A,
            CheckType.HITBOX_B, CheckType.MISPLACE_B, CheckType.BACKTRACK_E};

    @Test
    void everyHitTheClientAllowsPasses() {
        for (int protocol : new int[]{Protocols.V1_7_6, Protocols.V1_8, 210, 340, 774}) {
            for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                for (int source = Protocols.picksWithHeadYaw(protocol) ? 0 : 1; source < 2; source++) {
                    Client client = new Client(protocol, trig, source);
                    client.hitAllAround(0.0D);
                    String who = protocol + " with table " + trig + (source == 0 ? ", previous yaw" : ", current yaw");
                    assertTrue(client.hits > 9_000, who + ": " + client.hits + " hits");
                    assertEquals(client.hits, client.within, who + ": hits within reach as the client aimed");
                    assertEquals(0, client.refused, who + ": hits refused");
                    for (CheckType rule : RULES) {
                        assertEquals(0, client.checks.failures(rule), who + ": " + client.raised);
                    }
                }
            }
        }
    }

    /**
     * The limit itself stays: 0.0001 blocks further away the same hits are beyond reach as the client aimed, but for
     * looks almost along the side they enter by. Another table or yaw explains some; MisplaceB counts the rest.
     */
    @Test
    void aLittleFurtherIsSeen() {
        for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
            Client client = new Client(Protocols.V1_8, trig, 0);
            client.hitAllAround(0.0001D);
            String who = "table " + trig + ": of " + client.hits + " hits ";
            assertTrue(client.within < 0.03D * client.hits, who + client.within + " within reach");
            assertTrue(client.checks.failures(CheckType.MISPLACE_B) > 0.4D * client.hits,
                    who + client.checks.failures(CheckType.MISPLACE_B) + " counted");
        }
    }

    /** One client's release, sine table and yaw, its {@code getMouseOver}, and the checks that judge its hits. */
    private static final class Client {
        private final int protocol;
        private final int trig;
        private final int source;
        private final double border;
        private final AttackGeometry geometry = new AttackGeometry();
        private final AttackResult out = new AttackResult();
        private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
        private final List<Violation> raised = new ArrayList<>();
        private final CombatChecks checks = new CombatChecks(CheckConfig::defaults, raised::add);
        private final Vec3 look = new Vec3();
        private final Aabb target = new Aabb();
        private final Aabb box = new Aabb();
        private final double[] feet = new double[3];
        private int hits;
        /** Hits within reach by the client's own table and yaw. */
        private int within;
        private int refused;

        Client(int protocol, int trig, int source) {
            this.protocol = protocol;
            this.trig = trig;
            this.source = source;
            geometry.setVersion(protocol, true);
            geometry.eyeSlack().setSpan(true);
            geometry.nativeItems();
            border = Protocols.pickBorder(protocol);
        }

        /** Hits from {@code further} blocks beyond the client's own limit, at every angle. */
        void hitAllAround(double further) {
            int n = 0;
            for (float pitch = -89.3F; pitch < 90.0F; pitch += 5.1F) {
                for (float yaw = -180.0F; yaw < 180.0F; yaw += 3.7F) {
                    for (int axis = 0; axis < 3; axis++) {
                        hit(n++, axis, yaw, pitch, further);
                    }
                }
            }
        }

        /** Hit {@code n}, through the side across {@code axis} that the look enters by. */
        private void hit(int n, int axis, float yaw, float pitch, double further) {
            float own = yaw + 360.0F * TURNS[n / 5 % TURNS.length];
            float other = own + (n % 41 - 20) * 1.3F;
            LookVector.variant(Protocols.lookFormula(protocol), trig, own, pitch, look);
            double place = PLACES[n / 3 % PLACES.length];
            target.setPlayer(place, 64.0D + n % 32 / 32.0D, -place / 3.0D);
            box.copyFrom(target).expand(border);
            boolean sneaking = n % 2 == 1;
            double eye = sneaking ? Protocols.sneakEyeHeight(protocol) : SelfState.EYE_HEIGHT;
            double u = SPOTS[n % SPOTS.length];
            double v = SPOTS[n / SPOTS.length % SPOTS.length];
            double x = axis == 0 ? look.x > 0.0D ? box.minX : box.maxX : box.minX + u * (box.maxX - box.minX);
            double y = axis == 1 ? look.y > 0.0D ? box.minY : box.maxY : box.minY + v * (box.maxY - box.minY);
            double z = axis == 2 ? look.z > 0.0D ? box.minZ : box.maxZ
                    : box.minZ + (axis == 0 ? u : v) * (box.maxZ - box.minZ);

            // The last distance the client still hits from, down to neighbouring doubles.
            double near = 2.99D;
            double far = 3.01D;
            if (!picksFrom(x, y, z, near, eye) || picksFrom(x, y, z, far, eye)) {
                return;
            }
            for (double middle = (near + far) / 2.0D; middle > near && middle < far; middle = (near + far) / 2.0D) {
                if (picksFrom(x, y, z, middle, eye)) {
                    near = middle;
                } else {
                    far = middle;
                }
            }
            stand(x, y, z, near + further, eye);
            hits++;
            float previous = source == 0 ? own : other;
            float current = source == 0 ? other : own;
            judge(new PickView().at(feet[0], feet[1], feet[2], true).sneaking(sneaking, false)
                    .looking(previous, pitch, current, pitch, previous, pitch));
        }

        private void judge(PickView view) {
            geometry.evaluate(view, new Still(target), geometry.border(), AttackResult.SURVIVAL_REACH, out);
            within += out.reachInterpretations >> source * LookVector.TRIG_VARIANTS + trig & 1;
            // As for a player whose answers are held in hit after hit, on a target that stands still.
            out.freshAsShown();
            out.floorNanos = 0L;
            out.windowNanos = 0L;
            out.answersHeld = true;
            out.heldOften = true;
            out.heldSerial = hits;
            out.ackedSequenceAtArrival = hits;
            out.arrivalNanos = hits * 500_000_000L;
            if (HitValidator.verdict(CheckConfig.defaults(), out) != HitValidator.ALLOW) {
                refused++;
            }
            checks.onAttack(player, out);
        }

        /** Puts the client's feet where its eye is {@code distance} blocks back along its look from the point. */
        private void stand(double x, double y, double z, double distance, double eye) {
            double t = distance / look.length();
            feet[0] = x - look.x * t;
            feet[1] = y - look.y * t - eye;
            feet[2] = z - look.z * t;
        }

        private boolean picksFrom(double x, double y, double z, double distance, double eye) {
            stand(x, y, z, distance, eye);
            return picks(feet[0], feet[1] + eye, feet[2]);
        }

        /**
         * {@code EntityRenderer.getMouseOver}: 1.7.10's ray is 3.0 looks long; from 1.8 on it is longer, and its hit
         * point at most 3.0 blocks away, a float.
         */
        private boolean picks(double ex, double ey, double ez) {
            boolean legacy = Protocols.legacy(protocol);
            double length = legacy ? 3.0D : 4.5D;
            double[] from = {ex, ey, ez};
            double[] to = {ex + look.x * length, ey + look.y * length, ez + look.z * length};
            double[] min = {box.minX, box.minY, box.minZ};
            double[] max = {box.maxX, box.maxY, box.maxZ};
            double best = Double.POSITIVE_INFINITY;
            for (int side = 0; side < 6; side++) {
                best = Math.min(best, intercept(from, to, min, max, side));
            }
            return best != Double.POSITIVE_INFINITY && (legacy || (float) Math.sqrt(best) <= 3.0F);
        }

        /** {@code AxisAlignedBB.calculateIntercept} for one side: the squared distance to where the ray meets it. */
        private double intercept(double[] from, double[] to, double[] min, double[] max, int side) {
            int axis = side / 2;
            double along = to[axis] - from[axis];
            double t = ((side % 2 == 0 ? min : max)[axis] - from[axis]) / along;
            if (along * along < 1.0000000116860974E-7D || !(t >= 0.0D && t <= 1.0D)) {
                return Double.POSITIVE_INFINITY;
            }
            // 1.13+ (AABB.clip) lets the ray pass this far beside the box.
            double beside = protocol >= Protocols.V1_13 ? 1.0e-7D : 0.0D;
            double squared = 0.0D;
            for (int i = 0; i < 3; i++) {
                double at = from[i] + (to[i] - from[i]) * t;
                if (i != axis && (at < min[i] - beside || at > max[i] + beside)) {
                    return Double.POSITIVE_INFINITY;
                }
                squared += (at - from[i]) * (at - from[i]);
            }
            return squared;
        }
    }

    /** A target whose position is known exactly. */
    private static final class Still implements PickTarget {
        private final Aabb box;

        Still(Aabb box) {
            this.box = box;
        }

        @Override
        public int branchCount() {
            return 1;
        }

        @Override
        public Aabb branchBox(int index, Aabb out) {
            return out.copyFrom(box);
        }

        @Override
        public double branchRadius(int index) {
            return 0.0D;
        }

        @Override
        public boolean lowResolution() {
            return false;
        }
    }
}
