package com.rajozost.anticheat.spigot;

import org.bukkit.ChatColor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The last-hit trap's rules outside the packets: when a guard is about to die, who is tested, what staff is told. */
class LastHitTest {

    private static LastHitFight fight() {
        return new LastHitFight(UUID.randomUUID(), "guard");
    }

    @Test
    void aGuardIsWeakAtLowHealthOrWhenTheHardestHitWouldKillIt() {
        LastHitFight fight = fight();
        fight.hit(1.0D, 0L);
        assertFalse(fight.weak(4.5D, 4.0D));
        assertTrue(fight.weak(4.0D, 4.0D));
        LastHitFight hard = fight();
        hard.hit(7.0D, 0L);
        assertFalse(hard.weak(7.5D, 4.0D));
        assertTrue(hard.weak(7.0D, 4.0D));
    }

    @Test
    void aGuardThatHealsALittleStaysWeak() {
        LastHitFight fight = fight();
        assertTrue(fight.weak(4.0D, 4.0D));
        assertTrue(fight.weak(5.5D, 4.0D));
        assertFalse(fight.weak(6.5D, 4.0D));
        assertFalse(fight.weak(5.5D, 4.0D));
    }

    @Test
    void theFightEndsAWhileAfterTheLastHit() {
        LastHitFight fight = fight();
        fight.hit(1.0D, 5L);
        assertFalse(fight.over(5L + LastHitFight.OVER_NANOS));
        assertTrue(fight.over(6L + LastHitFight.OVER_NANOS));
        fight.met(6L + LastHitFight.OVER_NANOS);
        assertFalse(fight.over(7L + LastHitFight.OVER_NANOS));
    }

    private static String verdict(boolean tested, int copyHits, int proven, int flags) {
        LastHitFight.Result r = new LastHitFight.Result("player");
        r.tested = tested;
        for (int i = 0; i < copyHits; i++) {
            r.hit(i < proven, flags);
        }
        return ChatColor.stripColor(LastHitFight.verdict(r)).split(" {1}[a-z]")[0];
    }

    @Test
    void theVerdictFollowsTheProvenHits() {
        assertEquals("NOT TESTED", verdict(false, 0, 0, 0));
        assertEquals("CLEAN", verdict(true, 0, 0, 0));
        assertEquals("CLEAN", verdict(true, 3, 0, 0));
        assertEquals("SUSPICIOUS", verdict(true, 3, 1, 0));
        assertEquals("KILLAURA", verdict(true, 3, 2, 1));
    }

    @Test
    void theCopyIsAlwaysWeakerAndAlive() {
        assertEquals(3.0F, LastHitCopy.weaker(4.0F, 1.0F));
        assertEquals(0.25F, LastHitCopy.weaker(0.5F, 1.0F));
    }

    @Test
    void chosenPlayersSurviveTheFile() {
        Map<UUID, String> chosen = new LinkedHashMap<>();
        chosen.put(UUID.randomUUID(), "One");
        chosen.put(UUID.randomUUID(), "Two_2");
        Map<UUID, String> read = new LinkedHashMap<>();
        LastHitPlayers.read(read, LastHitPlayers.lines(chosen));
        assertEquals(chosen, read);
        LastHitPlayers.read(read, Arrays.asList("", "nonsense", "not-a-uuid name"));
        assertEquals(chosen, read);
    }

    @Test
    void nobodyIsTestedUntilStaffSaysSo() {
        LastHitSettings settings = new LastHitSettings(new YamlConfiguration());
        assertFalse(settings.everyone);
        assertEquals(Permissions.LASTHIT, settings.guardPermissions.get(0));
    }

    @Test
    void namesAreValid() {
        for (int i = 0; i < 2000; i++) {
            String name = CopyIdentity.randomName(ThreadLocalRandom.current());
            assertTrue(name.matches("[A-Za-z0-9_]{3,16}"), name);
        }
    }
}
