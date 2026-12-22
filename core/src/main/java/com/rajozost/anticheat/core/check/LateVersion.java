package com.rajozost.anticheat.core.check;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * The checks that judge a 1.9+ client by its own release although they were attached as for 1.8. Behind a proxy with
 * ViaVersion on it the server sees a 1.8 connection until the proxy names the version, up to 2 s after the join. These
 * read the release from the context ({@code PlayerContext.protocol}, {@code skipsTicks}) with every tick, attack, click,
 * dig or packet, never once when they are made, so what they report after that moment counts.
 *
 * <p>Not here: Reach, Hitbox, Misplace, BacktrackE, KillAura A to J, M and N, Aim and AutoClicker, which such a session
 * gets as new instances once its version is known; KeepSprint, which needs the attack speed ViaVersion writes on the
 * proxy; NoSlowA, which a 1.9+ client gets nowhere.
 */
public final class LateVersion {

    private static final Set<String> FAMILIES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "Client", "Crasher", "Timer", "Velocity",
            "Prediction", "GroundSpoof", "Jump", "Sprint", "FastLadder", "Phase", "Speed", "Fly", "Step",
            "Wall", "Criticals", "AutoBlock", "BlockHit", "WTap", "HitSelect", "Shift",
            "Scaffold", "Tower", "FastPlace", "FastBreak", "AutoTool", "Interact", "Nuker",
            "BadPackets", "PacketOrder",
            "InventoryWalk", "ChestStealer", "Refill", "AutoPot", "FastEat", "FastBow", "Regen",
            "Backtrack", "FakeLag", "Blink", "TickBase", "PingSpoof", "KnockbackDelay", "LagScore", "KnockbackDisplace",
            "AutoFish", "HorseJump", "AutoRespawn")));

    private LateVersion() {
    }

    /** Whether {@code check}'s reports count for a 1.9+ client whose version was named after the join. */
    public static boolean judged(CheckType check) {
        // KillAuraK and L (bait, guard clone) are classes of their own; BacktrackE is judged with the hits.
        return check != CheckType.BACKTRACK_E && FAMILIES.contains(check.family())
                || check == CheckType.KILLAURA_K || check == CheckType.KILLAURA_L;
    }
}
