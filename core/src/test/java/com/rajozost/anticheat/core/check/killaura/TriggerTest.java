package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** KillAuraI: the target stands 2 blocks east of the player; yaw -90 is on it, -50 is off it. */
class TriggerTest {

    private static final int TARGET = 7;
    private static final float ON = -90.0F;
    private static final float OFF = -50.0F;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;
    private short transaction = -1;

    TriggerTest() {
        if (server() != 47) {
            ctx.serverVersion(0, server());
        }
        if (protocol() != 47) {
            ctx.clientVersion(0, protocol());
        }
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        if (server() != 47) {
            ctx.serverEntitySpawn(2, TARGET, -1, 2.5, 64, 0.5);
        } else {
            ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
        }
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        tick(0.0F);
        tick(0.0F);
    }

    /** The client's protocol: 1.8.9 here, a 1.9+ release in {@link ViaTriggerTest}. */
    int protocol() {
        return 47;
    }

    /** The server's protocol: 1.8.8 here, a modern one in {@link ViaTriggerTest}. */
    int server() {
        return 47;
    }

    private void tick(float yaw) {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, yaw, 0F, true);
    }

    /**
     * One tick: a click (hit if the crosshair was on the target at the end of the last tick), then the new yaw. 1.9+
     * attacks before its swing.
     */
    private void tick(float yaw, boolean click, boolean hit) {
        if (click) {
            boolean modern = Protocols.swingsAfterAttack(protocol());
            if (!modern) {
                ctx.clientSwing(t++);
            }
            if (hit) {
                ctx.clientAttack(t++, TARGET);
            }
            if (modern) {
                ctx.clientSwing(t++);
            }
        }
        tick(yaw);
    }

    @Test
    void triggerbotFails() {
        // The crosshair sweeps across the target: 4 ticks on, 4 off. The bot clicks only on target, every tick.
        float last = 0.0F;
        for (int i = 0; i < 240; i++) {
            float yaw = (i / 4) % 2 == 0 ? ON : OFF;
            tick(yaw, last == ON, true);
            last = yaw;
        }
        assertTrue(checks.failures(CheckType.KILLAURA_I) > 0, raised.toString());
        assertTrue(checks.violations(CheckType.KILLAURA_I) > 0);
    }

    @Test
    void humanWhoClicksThroughMissesPasses() {
        // Same sweep, clicks every other tick whether on target or not: off-target clicks swing into the air.
        float last = 0.0F;
        for (int i = 0; i < 240; i++) {
            float yaw = (i / 4) % 2 == 0 ? ON : OFF;
            tick(yaw, i % 2 == 0, last == ON);
            last = yaw;
        }
        assertEquals(0, checks.failures(CheckType.KILLAURA_I), raised.toString());
    }

    /** As {@link #humanWhoClicksThroughMissesPasses}, with a block behind the target: the misses click on that. */
    @Test
    void humanWhoseMissesClickOnABlockPasses() {
        boolean modern = Protocols.swingsAfterAttack(protocol());
        ctx.serverGameMode(t++, ConnectionEvents.GAME_MODE_SURVIVAL);
        float last = 0.0F;
        for (int i = 0; i < 480; i++) {
            float yaw = (i / 4) % 2 == 0 ? ON : OFF;
            if (i % 2 == 0 && last == OFF) {
                if (!modern) {
                    ctx.clientSwing(t++);
                }
                ctx.clientDigging(t++, ConnectionEvents.DIG_START);
                if (modern) {
                    ctx.clientSwing(t++);
                }
                ctx.clientDigging(t++, ConnectionEvents.DIG_ABORT);
                tick(yaw);
            } else {
                tick(yaw, i % 2 == 0, last == ON);
            }
            last = yaw;
        }
        assertEquals(0, checks.failures(CheckType.KILLAURA_I), raised.toString());
    }

    @Test
    void humanWhoseMissesHitAWallPasses() {
        // Clicks every other tick. The crosshair slips off for 12 ticks: two clicks on a block there, then one into the
        // air, after which 1.8.9 takes no click for 10 ticks (leftClickCounter).
        float last = 0.0F;
        for (int i = 0; i < 1300; i++) {
            int p = i % 26;
            if (p == 15 || p == 17) {
                wallClick();
            }
            tick(p < 14 ? ON : OFF, p >= 3 && p <= 13 && p % 2 == 1 || p == 19, last == ON);
            last = p < 14 ? ON : OFF;
        }
        assertEquals(0, checks.failures(CheckType.KILLAURA_I), raised.toString());
        assertTrue(checks.judged(CheckType.KILLAURA_I) > 100, "judged");
    }

    /** A click on a block, let go in the same tick: swing, START, ABORT (1.9+ swings after the START). */
    private void wallClick() {
        boolean modern = Protocols.swingsAfterAttack(protocol());
        if (!modern) {
            ctx.clientSwing(t++);
        }
        ctx.clientDigging(t++, 0);
        ctx.digTarget(t++, 2, 65, 2, 1, 0, 0);
        if (modern) {
            ctx.clientSwing(t++);
        }
        ctx.clientDigging(t++, 1);
    }

    @Test
    void mouseDelayFixFlickBackPasses() {
        // 2026-12-19, alfa at 15 CPS (Lunar): the crosshair slips off for one tick and is back in the next, whose click
        // hits with the live yaw (mouse delay fix). The end of the slipped tick is off, but the next tick's mouse-over
        // is not, so that hit is no evidence.
        for (int i = 0; i < 600; i++) {
            int p = i % 6;
            float yaw = p == 4 ? OFF : ON;
            tick(yaw, p != 4, true);
        }
        assertEquals(0, checks.failures(CheckType.KILLAURA_I), raised.toString());
    }

    @Test
    void stillTargetAllHitsPasses() {
        // On target the whole time: 50 hits in a row are a human on a still target, not a triggerbot.
        for (int i = 0; i < 200; i++) {
            tick(ON, i % 2 == 0, true);
        }
        assertEquals(0, checks.failures(CheckType.KILLAURA_I), raised.toString());
    }

    @Test
    void pausesBetweenBurstsPass() {
        // Clicks only on target, but stops 5 ticks before looking away and starts again 5 ticks after looking back:
        // a player pausing (an autoclicker released), not a bot whose clicking follows the crosshair.
        for (int i = 0; i < 400; i++) {
            int p = i % 28;
            float yaw = p >= 17 && p < 23 ? OFF : ON;
            tick(yaw, p < 12, true);
        }
        assertEquals(0, checks.failures(CheckType.KILLAURA_I), raised.toString());
    }

    @Test
    void triggerbotWithSlowerClicksFails() {
        // The bot clicks every third tick while on target; the crosshair leaves for 6 ticks and the next click comes
        // as soon as it is back.
        int sinceClick = 0;
        float last = 0.0F;
        for (int i = 0; i < 600; i++) {
            int p = i % 18;
            float yaw = p >= 12 ? OFF : ON;
            boolean click = last == ON && sinceClick >= 2;
            tick(yaw, click, true);
            sinceClick = click ? 0 : sinceClick + 1;
            last = yaw;
        }
        assertTrue(checks.failures(CheckType.KILLAURA_I) > 0, raised.toString());
    }

    @Test
    void triggerbotWithMissesOnTargetFails() {
        // As triggerbotFails, but every 7th click on target swings without an attack (an injected miss), so no window
        // of 50 clicks is miss-free; still no click ever comes while the crosshair is off the target.
        float last = 0.0F;
        int onClicks = 0;
        for (int i = 0; i < 600; i++) {
            float yaw = (i / 4) % 2 == 0 ? ON : OFF;
            boolean click = last == ON;
            tick(yaw, click, click && ++onClicks % 7 != 0);
            last = yaw;
        }
        assertTrue(checks.failures(CheckType.KILLAURA_I) > 0, raised.toString());
        assertTrue(raised.stream().anyMatch(v -> v.check == CheckType.KILLAURA_I
                && v.detail.contains("none while the crosshair was off")), "the second rule");
    }

    @Test
    void humanWithFewOffClicksPasses() {
        // Misses on target too, and one click in a while lands while the crosshair is off (a human's late click).
        float last = 0.0F;
        int onClicks = 0;
        for (int i = 0; i < 600; i++) {
            float yaw = (i / 4) % 2 == 0 ? ON : OFF;
            boolean click = last == ON || i % 40 == 5;
            tick(yaw, click, last == ON && ++onClicks % 7 != 0);
            last = yaw;
        }
        assertEquals(0, checks.failures(CheckType.KILLAURA_I), raised.toString());
    }
    @Test
    void handWhoseClicksMissAFewShortSlipsPasses() {
        // The live test's scripted hand (2026-12-20): about 8 clicks a second (gaps of 2 and 3 ticks), a miss on target
        // every 10th click, and the target slips out for 2 ticks once every 26 clicks, each time between two clicks:
        // 4 slips and 8 ticks off per 100 clicks with no click there, where its own rate expects 3.2.
        int n = 1200;
        boolean[] turnedOff = new boolean[n + 3];
        boolean[] clickAt = new boolean[n + 3];
        int c = 2;
        for (int k = 0; c < n; k++) {
            int gap = k % 2 == 0 ? 2 : 3;
            clickAt[c] = true;
            if (gap == 3 && k % 26 == 1) {
                // Off at the start of the next two ticks under either yaw, back for the click after.
                turnedOff[c] = true;
                turnedOff[c + 1] = true;
                turnedOff[c + 2] = true;
            }
            c += gap;
        }
        int clicks = 0;
        for (int j = 1; j < n; j++) {
            boolean hit = clickAt[j] && !(turnedOff[j - 1] && turnedOff[j]) && ++clicks % 10 != 0;
            tick(turnedOff[j] ? OFF : ON, clickAt[j], hit);
        }
        assertTrue(checks.judged(CheckType.KILLAURA_I) > 0);
        assertEquals(0, checks.failures(CheckType.KILLAURA_I), raised.toString());
    }

    @Test
    void handWhoseClicksAllHitAndMissAFewShortSlipsPasses() {
        // The live test's scripted hand again (2026-12-21, issue #191), now without misses on target: 50 hits in a row
        // while the target slips out for 2 ticks once every 16 clicks, between two clicks: 3 slips and 6 ticks off per
        // 50 clicks with no click there, where its own rate expects 2.4: no evidence without a hit while off.
        int n = 1200;
        boolean[] turnedOff = new boolean[n + 3];
        boolean[] clickAt = new boolean[n + 3];
        int c = 2;
        for (int k = 0; c < n; k++) {
            int gap = k % 2 == 0 ? 2 : 3;
            clickAt[c] = true;
            if (gap == 3 && k % 16 == 1) {
                turnedOff[c] = true;
                turnedOff[c + 1] = true;
                turnedOff[c + 2] = true;
            }
            c += gap;
        }
        for (int j = 1; j < n; j++) {
            boolean hit = clickAt[j] && !(turnedOff[j - 1] && turnedOff[j]);
            tick(turnedOff[j] ? OFF : ON, clickAt[j], hit);
        }
        assertTrue(checks.judged(CheckType.KILLAURA_I) > 0);
        assertEquals(0, checks.failures(CheckType.KILLAURA_I), raised.toString());
    }

    @Test
    void handWhoseClicksHitTheFloorBetweenHitsPasses() {
        // Fuzzer (2026-12-22): the target slips out over the floor and the hand keeps clicking: a START, its swing and
        // the ABORT of the released key, no attack and no miss. A triggerbot does not press the key there.
        assertEquals(0, hitsAndSlips(true), raised.toString());
        assertTrue(checks.judged(CheckType.KILLAURA_I) > 0);
    }

    @Test
    void triggerbotOverTheFloorFails() {
        assertTrue(hitsAndSlips(false) > 0);
    }

    /** Hits every 3rd tick, the target out of the crosshair for 12 of every 60 ticks. */
    private long hitsAndSlips(boolean clicksTheFloor) {
        for (int i = 0; i < 900; i++) {
            boolean off = i % 60 >= 46 && i % 60 < 58;
            if (off && clicksTheFloor && i % 60 == 51) {
                ctx.clientDigging(t++, 0);
                ctx.clientSwing(t++);
                ctx.clientDigging(t++, 1);
                tick(OFF);
            } else {
                tick(off ? OFF : ON, i % 3 == 0 && !off, true);
            }
        }
        return checks.failures(CheckType.KILLAURA_I);
    }

    /** A hand that fights zombies next to a friend: its hits on a zombie are not hits on a player it does not look at. */
    @Test
    void hitsOnAMobNextToAPlayerPass() {
        int zombie = 9;
        if (server() != 47) {
            ctx.serverEntitySpawn(t++, zombie, ConnectionEvents.SPAWN_OTHER, 2.5, 64, 2.5);
        } else {
            ctx.serverSpawnMob(t++, zombie, 54, 80, 64 * 32, 80);
        }
        assertEquals(0, fightNextToAFriend(zombie, false), raised.toString());
    }

    /** As with the zombie, for what the client moves itself or no check has a box of: a squid, a boat, a frame. */
    @Test
    void hitsOnAnythingElseNextToAPlayerPass() {
        if (server() != 47) {
            return;
        }
        int id = 20;
        ctx.serverSpawnMob(t++, id, 94, 80, 64 * 32, 80); // a squid
        assertEquals(0, fightNextToAFriend(id++, false), raised.toString());
        for (int type : new int[] {1, 10, 78}) { // a boat, a minecart, an armor stand
            ctx.serverSpawnObject(t++, id, type, 80, 64 * 32, 80, 0, 0, 0);
            assertEquals(0, fightNextToAFriend(id++, false), type + ": " + raised);
        }
        ctx.serverSpawnHanging(t++, id, 12, 12, 2, 65, 2, 0);
        assertEquals(0, fightNextToAFriend(id, false), raised.toString());
    }

    /** What the client was never sent, or has no more, is no other target: the attack is no excuse. */
    @Test
    void hitsOnNothingNextToAPlayerStillCount() {
        assertTrue(fightNextToAFriend(4711, true) > 0, raised.toString());
        long before = checks.failures(CheckType.KILLAURA_I);
        if (server() == 47) {
            ctx.serverSpawnObject(t++, 21, 78, 80, 64 * 32, 80, 0, 0, 0);
            ctx.serverDestroyEntities(t++, new int[] {21});
            answer();
            assertTrue(fightNextToAFriend(21, true) > before, raised.toString());
        }
    }

    private void answer() {
        short id = --transaction;
        ctx.serverTransaction(t++, 0, id, false);
        ctx.clientTransaction(t++, 0, id, true);
    }

    /**
     * Every third tick a hit, on {@code other} in the south-east (yaw -45); now and then the crosshair passes the
     * friend, who is hit too.
     */
    private long fightNextToAFriend(int other, boolean short_) {
        answer();
        boolean modern = Protocols.swingsAfterAttack(protocol());
        for (int i = 0; i < (short_ ? 300 : 1200); i++) {
            boolean friend = i % 24 < 3;
            if (i % 3 == 1) {
                int hit = (i + 23) % 24 < 3 ? TARGET : other;
                if (!modern) {
                    ctx.clientSwing(t++);
                }
                ctx.clientAttack(t++, hit);
                if (modern) {
                    ctx.clientSwing(t++);
                }
            }
            tick(friend ? ON : -45.0F);
        }
        return checks.failures(CheckType.KILLAURA_I);
    }

    /** In creative the client hits from up to 6 blocks: a look at a player 4 blocks away is on that player. */
    @Test
    void creativeHitsFromFarAwayPass() {
        if (server() != 47) {
            return;
        }
        int far = 8;
        ctx.serverGameMode(t++, ConnectionEvents.GAME_MODE_CREATIVE);
        ctx.serverSpawnPlayer(t++, far, 16, 64 * 32, 16 + 4 * 32); // 4 blocks south, yaw 0
        answer();
        boolean modern = Protocols.swingsAfterAttack(protocol());
        for (int i = 0; i < 1200; i++) {
            boolean near = i % 24 < 3;
            if (i % 3 == 1) {
                int hit = (i + 23) % 24 < 3 ? TARGET : far;
                if (!modern) {
                    ctx.clientSwing(t++);
                }
                ctx.clientAttack(t++, hit);
                if (modern) {
                    ctx.clientSwing(t++);
                }
            }
            tick(near ? ON : 0.0F);
        }
        assertEquals(0, checks.failures(CheckType.KILLAURA_I), raised.toString());
    }

    /**
     * One lucky stretch, 50 hits in a row while the target slips out five times, followed by plain hits on it: the
     * slips are evidence once, not again with every tenth click after them.
     */
    @Test
    void slipsAlreadyJudgedAreNoNewEvidence() {
        float last = 0.0F;
        for (int i = 0; i < 400; i++) {
            float yaw = i >= 100 && i < 160 && i % 12 >= 7 ? OFF : ON;
            tick(yaw, last == ON && i % 2 == 0, true);
            last = yaw;
        }
        assertEquals(1, checks.failures(CheckType.KILLAURA_I), raised.toString());
        assertEquals(0, checks.violations(CheckType.KILLAURA_I), raised.toString());
    }
}
