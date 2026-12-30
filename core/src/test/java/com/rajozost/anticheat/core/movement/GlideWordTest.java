package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A client whose server says it glides and that it does not, while something pushes it unseen: its motion is learned
 * from where it went, and the closest way there may be that of the other.
 */
class GlideWordTest {

    private static final int TICKS = 1500;
    private static final int[] RELEASES = {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_4, Protocols.V1_21_11,
        Protocols.V26_4};
    private static final int FAR = 100_000;

    private static BlockStates air(int protocol) {
        return world(protocol, false);
    }

    /** Air, with a ladder here and there or none. */
    private static BlockStates world(int protocol, boolean ladders) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return ladders && (x * 31 + y * 17 + z * 7) % 9 == 0 ? 65 << 4 | 2 : y < 0 ? 1 << 4 : 0;
            }

            @Override
            public int protocol() {
                return protocol;
            }
        };
    }

    /** Ticks judged and failed; {@code hover}: it does not fall faster than a glide on the level. */
    private static int[] run(int protocol, long seed, boolean hover) {
        BlockStates w = air(protocol);
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 8.5D;
        client.y = FAR;
        client.z = 8.5D;
        client.moveSpeed = 0.1F;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = protocol;
        t.exact = true;
        t.itemUse = 2;
        ModernSelf said = new ModernSelf();
        boolean glides = false;
        boolean late = false;
        boolean posed = false;
        int judged = 0;
        int failed = 0;
        for (int i = 0; i < TICKS; i++) {
            if (late) {
                glide(client, glides, posed);
                late = false;
            } else if (i > 20 && r.nextInt(6) == 0) {
                // Sent just before the client's tick, and there in it or in the next one.
                glides = !glides;
                said.onFlags(glides ? ConnectionEvents.FLAG_GLIDING : 0, i);
                posed = r.nextBoolean();
                if (posed) {
                    said.onPose(glides ? ConnectionEvents.POSE_FALL_FLYING : ConnectionEvents.POSE_STANDING, i);
                }
                late = r.nextBoolean();
                if (!late) {
                    glide(client, glides, posed);
                }
            }
            t.word = said.word.tick(i);
            t.noJudge = i > 20 && r.nextInt(6) == 0;
            if (t.noJudge) {
                client.motionX += r.nextGaussian() * 0.2D;
                client.motionY += r.nextGaussian() * 0.2D;
                client.motionZ += r.nextGaussian() * 0.2D;
            }
            if (hover && i > 20) {
                client.motionY = Math.max(client.motionY, -0.1D);
            }
            client.yaw += (float) (r.nextGaussian() * 10.0D);
            client.pitch = 40.0F * (float) Math.sin(i * 0.1D);
            client.tick(w, 1, 0, false, false);
            client.endPose(w);
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = client.yaw;
            t.pitch = client.pitch;
            t.onGround = client.onGround;
            predictor.tick(w, t);
            if (i > 20 && predictor.judged()) {
                judged++;
                failed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
        return new int[] {judged, failed};
    }

    /**
     * The server's word on its glide waits several ticks for the answer that proves it came, and in one of them the
     * client begins a glide by itself, or a ladder ends one: before the word came or after it. {@code pushed}: somebody
     * pushes it as well, in ticks that are not judged. Ticks judged and failed.
     */
    private static int[] waiting(int protocol, long seed, boolean ladders, boolean pushed) {
        BlockStates w = world(protocol, ladders);
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 8.5D;
        client.y = FAR;
        client.z = 8.5D;
        client.moveSpeed = 0.1F;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = protocol;
        t.exact = true;
        t.itemUse = 2;
        ModernSelf said = new ModernSelf();
        long acked = 0L;
        int comes = -1;
        int starts = -1;
        int proven = 0;
        boolean glides = false;
        int[] seen = new int[2];
        for (int i = 0; i < TICKS; i++) {
            if (i == comes) {
                glide(client, glides, false);
            }
            if (i >= proven) {
                acked++;
                if (i > 20 && r.nextInt(4) == 0) {
                    glides = ladders && r.nextBoolean();
                    said.onFlags(glides ? ConnectionEvents.FLAG_GLIDING : 0, acked);
                    proven = i + 1 + r.nextInt(8);
                    comes = i + 1 + r.nextInt(proven - i);
                    starts = i + r.nextInt(proven - i);
                }
            }
            t.word = said.word.tick(acked);
            t.startsGlide = i == starts && (client.body & Body.GLIDES) == 0;
            client.startsGlide = t.startsGlide;
            t.noJudge = pushed && i > 20 && r.nextInt(6) == 0;
            if (t.noJudge) {
                client.motionX += r.nextGaussian() * 0.02D;
                client.motionZ += r.nextGaussian() * 0.02D;
            }
            client.yaw += (float) (r.nextGaussian() * 10.0D);
            client.pitch = 40.0F * (float) Math.sin(i * 0.1D);
            client.tick(w, 1, 0, false, false);
            client.endPose(w);
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = client.yaw;
            t.pitch = client.pitch;
            t.onGround = client.onGround;
            predictor.tick(w, t);
            if (i > 20 && predictor.judged()) {
                seen[0]++;
                seen[1] += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
        return seen;
    }

    /** {@code posed}: with its pose, as the server's own tick says it; a plugin's word goes out before that. */
    private static void glide(PlayerPhysics client, boolean glides, boolean posed) {
        client.body = client.body & ~Body.GLIDES | (glides ? Body.GLIDES : 0);
        if (posed) {
            client.body = client.body & ~Body.POSE | (glides ? Body.LYING : Body.STANDING);
        }
    }

    @Test
    void whatTheServerSaysOfAGlideIsNoCheat() {
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 8; seed++) {
                int[] o = run(protocol, seed, false);
                String name = protocol + " seed " + seed;
                assertEquals(0, o[1], name + ": failed");
                assertTrue(o[0] > TICKS / 3, name + ": judged " + o[0]);
            }
        }
    }

    @Test
    void aWordThatWaitsMayHaveComeBeforeWhatTheClientDid() {
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 8; seed++) {
                boolean ladders = seed > 4;
                int[] o = waiting(protocol, seed, ladders, false);
                String name = protocol + " seed " + seed + " ladders " + ladders;
                assertEquals(0, o[1], name + ": failed");
                assertTrue(o[0] > TICKS / 4, name + ": judged " + o[0]);
            }
        }
    }

    @Test
    void whoIsPushedWhileAWordWaitsMayGlideOn() {
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 8; seed++) {
                int[] o = waiting(protocol, seed, seed > 4, true);
                assertEquals(0, o[1], protocol + " seed " + seed + ": failed");
                assertTrue(o[0] > TICKS / 6, protocol + " seed " + seed + ": judged " + o[0]);
            }
        }
    }

    @Test
    void whoDoesNotFallIsSeenAllTheSame() {
        for (int protocol : RELEASES) {
            int[] o = run(protocol, 3, true);
            assertTrue(o[1] > 100, protocol + ": failed " + o[1] + " of " + o[0]);
        }
    }
}
