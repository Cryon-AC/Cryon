package com.rajozost.anticheat.core.shield;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NameTagsTest {

    private static final UUID ALICE = new UUID(1, 1);

    @Test
    void labelIsPrefixNameSuffixOfTheTeam() {
        NameTags t = new NameTags();
        assertEquals("Alice", t.label("Alice"));
        t.createTeam("red", "\u00a7c", "\u00a7r*", NameTags.Visibility.ALWAYS, false, Collections.singletonList("Alice"));
        assertEquals("\u00a7cAlice\u00a7r*", t.label("Alice"));
        t.updateTeam("red", "[R] ", "", NameTags.Visibility.ALWAYS, false);
        assertEquals("[R] Alice", t.label("Alice"));
        t.removeMembers("red", Collections.singletonList("Alice"));
        assertEquals("Alice", t.label("Alice"));
    }

    @Test
    void joiningAnotherTeamLeavesTheFirstLikeVanilla() {
        NameTags t = new NameTags();
        t.createTeam("red", "R", "", NameTags.Visibility.ALWAYS, false, Collections.singletonList("Alice"));
        t.createTeam("blue", "B", "", NameTags.Visibility.ALWAYS, false, Collections.emptyList());
        t.addMembers("blue", Collections.singletonList("Alice"));
        assertEquals("BAlice", t.label("Alice"));
        // Removing Alice from red (she is no longer in it) changes nothing.
        t.removeMembers("red", Collections.singletonList("Alice"));
        assertEquals("BAlice", t.label("Alice"));
        t.removeTeam("blue");
        assertEquals("Alice", t.label("Alice"));
    }

    @Test
    void visibilityFollowsVanilla() {
        NameTags t = new NameTags();
        assertTrue(t.shown("Alice", 0, "Viewer"));
        assertFalse(t.shown("Alice", NameTags.FLAG_INVISIBLE, "Viewer"));
        t.createTeam("red", "", "", NameTags.Visibility.HIDE_FOR_OTHER_TEAMS, true, Arrays.asList("Alice", "Mate"));
        t.createTeam("blue", "", "", NameTags.Visibility.ALWAYS, false, Collections.singletonList("Viewer"));
        assertFalse(t.shown("Alice", 0, "Viewer"));
        assertTrue(t.shown("Alice", 0, "Mate"));
        // A viewer in no team sees hideForOtherTeams names (vanilla: team1 == null).
        assertTrue(t.shown("Alice", 0, "Nobody"));
        // Friendly invisibles: only a teammate sees the name.
        assertTrue(t.shown("Alice", NameTags.FLAG_INVISIBLE, "Mate"));
        assertFalse(t.shown("Alice", NameTags.FLAG_INVISIBLE, "Nobody"));
        t.updateTeam("red", "", "", NameTags.Visibility.NEVER, true);
        assertFalse(t.shown("Alice", 0, "Mate"));
        t.updateTeam("red", "", "", NameTags.Visibility.HIDE_FOR_OWN_TEAM, false);
        assertFalse(t.shown("Alice", 0, "Mate"));
        assertTrue(t.shown("Alice", 0, "Viewer"));
    }

    @Test
    void refreshReportsOnlyChanges() {
        NameTags t = new NameTags();
        NameTags.Tag tag = t.spawned(42, "Alice", 0, 0, 64 * 32, 0);
        assertTrue(t.refresh(tag, "Viewer"));
        assertEquals("Alice", tag.sentLabel());
        assertTrue(tag.sentShown());
        assertEquals(NameTags.FLAG_INVISIBLE, tag.sentFlags());
        assertFalse(t.refresh(tag, "Viewer"));
        // Sprinting (0x08) is not mirrored; sneaking is.
        t.flags(tag, 0x08);
        assertFalse(t.refresh(tag, "Viewer"));
        assertEquals(58, tag.standOffset());
        t.flags(tag, NameTags.FLAG_SNEAKING);
        assertTrue(t.refresh(tag, "Viewer"));
        assertEquals(NameTags.FLAG_INVISIBLE | NameTags.FLAG_SNEAKING, tag.sentFlags());
        assertEquals(54, tag.standOffset());
        t.flags(tag, NameTags.FLAG_INVISIBLE);
        assertTrue(t.refresh(tag, "Viewer"));
        assertFalse(tag.sentShown());
        t.createTeam("red", "\u00a7c", "", NameTags.Visibility.ALWAYS, false, Collections.singletonList("Alice"));
        t.flags(tag, 0);
        assertTrue(t.refresh(tag, "Viewer"));
        assertEquals("\u00a7cAlice", tag.sentLabel());
    }

    @Test
    void standIdsAreNegativeAndGoWithThePlayer() {
        NameTags t = new NameTags();
        NameTags.Tag tag = t.spawned(42, "Alice", 0, 0, 64 * 32, 0);
        assertTrue(tag.standId < 0);
        assertEquals(NameTags.standId(42), tag.standId);
        assertEquals(tag, t.destroyed(42));
        assertNull(t.tag(42));
        t.spawned(43, "Bob", 0, 0, 0, 0);
        t.entitiesCleared();
        assertNull(t.tag(43));
    }

    @Test
    void tabLabelIsSentOnceAndNotOverServerDisplayNames() {
        NameTags t = new NameTags();
        t.tabAdded(ALICE, "Alice", "ANTICHEAT", false);
        assertEquals("Alice", t.tabLabelToSend(ALICE));
        assertNull(t.tabLabelToSend(ALICE));
        t.createTeam("red", "\u00a7c", "", NameTags.Visibility.ALWAYS, false, Collections.singletonList("Alice"));
        assertEquals("\u00a7cAlice", t.tabLabelToSend(ALICE));
        t.serverDisplayName(ALICE, true);
        assertNull(t.tabLabelToSend(ALICE));
        t.serverDisplayName(ALICE, false);
        assertEquals("\u00a7cAlice", t.tabLabelToSend(ALICE));
        t.tabRemoved(ALICE);
        assertNull(t.realName(ALICE));
        assertNull(t.tabLabelToSend(ALICE));
    }

    @Test
    void joinGameForgetsTeamsButKeepsTabNames() {
        NameTags t = new NameTags();
        t.tabAdded(ALICE, "Alice", "ANTICHEAT", false);
        t.createTeam("red", "R", "", NameTags.Visibility.ALWAYS, false, Collections.singletonList("Alice"));
        t.clear();
        assertEquals("Alice", t.label("Alice"));
        assertEquals("Alice", t.realName(ALICE));
    }

    /** As vanilla: near by, with the name, not while sneaking; and not on a vehicle. */
    @Test
    void theLineBelowTheNameIsDrawnWhereVanillaDrawsIt() {
        NameTags t = new NameTags();
        NameTags.Tag tag = t.spawned(7, "Alice", 0, 0, 0, 0);
        t.refresh(tag, "Viewer");
        assertTrue(tag.drawsLine(319, 0, 0));
        assertFalse(tag.drawsLine(320, 0, 0));
        tag.line = "20 HP";
        assertTrue(tag.drawsLine(335, 0, 0), "gone a little further off");
        assertFalse(tag.drawsLine(336, 0, 0));
        assertEquals(NameTags.LABEL_OFFSET + NameTags.LINE_HEIGHT, tag.standOffset());
        t.flags(tag, NameTags.FLAG_SNEAKING);
        t.refresh(tag, "Viewer");
        assertFalse(tag.drawsLine(0, 0, 0));
        t.flags(tag, NameTags.FLAG_INVISIBLE);
        t.refresh(tag, "Viewer");
        assertFalse(tag.drawsLine(0, 0, 0));
        t.flags(tag, 0);
        t.refresh(tag, "Viewer");
        assertTrue(tag.drawsLine(0, 0, 0));
        tag.riding = true;
        assertFalse(tag.drawsLine(0, 0, 0));
        assertTrue(tag.lineId() < 0 && tag.lineId() != tag.standId);
    }

    @Test
    void fakeNameMustBeAPlayerName() {
        assertEquals("ANTICHEAT", ShieldSettings.defaults().fakeName());
        assertEquals("Hidden_1", ShieldSettings.defaults().withFakeName("Hidden_1").fakeName());
        assertEquals("ANTICHEAT", ShieldSettings.defaults().withFakeName("way too long for a name").fakeName());
        assertEquals("ANTICHEAT", ShieldSettings.defaults().withFakeName("bad name").fakeName());
        assertEquals("ANTICHEAT", ShieldSettings.defaults().withFakeName(null).fakeName());
        assertTrue(ShieldSettings.defaults().names());
        assertFalse(ShieldSettings.defaults().equipment());
    }
}
