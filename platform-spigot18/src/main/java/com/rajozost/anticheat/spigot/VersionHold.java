package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One session's violations while its version is not known yet ({@link ClientVersions}): behind a proxy with ViaVersion
 * on it, the server first sees a 1.8 connection, and a 1.21 client judged by 1.8 rules for that moment would raise
 * flags it never earned. Violations come from the network thread and the drains, so the held list is locked; the
 * state is one volatile read when settled.
 */
final class VersionHold {

    /** Judged as they come. */
    static final int SETTLED = 0;
    /** Held until the version is known. */
    static final int PENDING = 1;
    /**
     * A 1.9+ client whose checks were set up for 1.8: only the Client checks count (Reach/Hitbox: LateViaCombat), and
     * those that follow the client's release by themselves ({@code PlayerContext.protocol}, {@link #versionFree}).
     */
    static final int MISJUDGED = 2;
    static final int MAX_HELD = 64;

    private volatile int state = SETTLED;
    private List<Violation> held;

    void hold() {
        state = PENDING;
    }

    boolean pending() {
        return state == PENDING;
    }

    boolean misjudged() {
        return state == MISJUDGED;
    }

    /** False if {@code v} must not be judged now: kept while pending (at most {@link #MAX_HELD}), dropped if misjudged. */
    boolean admit(Violation v) {
        if (state == SETTLED) {
            return true;
        }
        synchronized (this) {
            int s = state;
            if (s == PENDING) {
                if (held == null) {
                    held = new ArrayList<>();
                }
                if (held.size() < MAX_HELD) {
                    held.add(v);
                }
                return false;
            }
            return s == SETTLED || versionFree(v.check);
        }
    }

    /**
     * Checks judged right for a 1.9+ client although they were attached as for 1.8: Client (brand, mods, channels), and
     * Timer, Velocity, Prediction (PredictionA; the rest of PredictionChecks does not judge 1.9+), Wall, Scaffold, Tower,
     * FastPlace, Interact, FastBreak, AutoTool, Nuker, BadPackets, PacketOrder, WTap, HitSelect, Shift, AutoFish,
     * HorseJump, AutoRespawn, KillAuraK and L (bait and guard clone), the inventory families
     * ({@link CheckService#inventoryFamily}) and the lag families with KnockbackDisplace ({@link #lagFamily}), whose
     * version branches read the release from the context on every tick, attack, click, dig or packet. Only what they
     * report after the version is known counts (held reports were judged as
     * 1.8 and are dropped by {@link #settle}).
     */
    static boolean versionFree(CheckType check) {
        String family = check.family();
        return "Client".equals(family) || "Timer".equals(family) || "Velocity".equals(family)
                || "Prediction".equals(family) || "Wall".equals(family) || "Scaffold".equals(family) || "Tower".equals(family)
                || "FastPlace".equals(family) || "Interact".equals(family) || "FastBreak".equals(family)
                || "AutoTool".equals(family) || "Nuker".equals(family) || "BadPackets".equals(family)
                || "PacketOrder".equals(family) || "WTap".equals(family) || "HitSelect".equals(family)
                || "Shift".equals(family) || "AutoFish".equals(family) || "HorseJump".equals(family)
                || "AutoRespawn".equals(family) || CheckService.inventoryFamily(family)
                || check == CheckType.KILLAURA_K || check == CheckType.KILLAURA_L || lagFamily(check);
    }

    /**
     * The lag families' checks and KnockbackDisplace (the release's aim yaw and mouse), which judge every client as
     * version branches of the same engine (see above).
     */
    static boolean lagFamily(CheckType check) {
        String family = check.family();
        return "Backtrack".equals(family) && check != CheckType.BACKTRACK_E || "FakeLag".equals(family)
                || "Blink".equals(family) || "TickBase".equals(family) || "PingSpoof".equals(family)
                || "KnockbackDelay".equals(family) || "LagScore".equals(family) || "KnockbackDisplace".equals(family);
    }

    /**
     * The version is known: leaves the pending state and returns the held violations to judge now, in order (never
     * null). For a client that cannot be judged ({@code judged} false) only the facts that do not depend on the
     * version survive: a forbidden brand, mod or channel (ClientA-C).
     */
    List<Violation> settle(boolean judged) {
        List<Violation> out;
        synchronized (this) {
            out = held == null ? Collections.<Violation>emptyList() : held;
            held = null;
            state = judged ? SETTLED : MISJUDGED;
        }
        if (judged || out.isEmpty()) {
            return out;
        }
        List<Violation> kept = new ArrayList<>();
        for (Violation v : out) {
            if (v.check == CheckType.CLIENT_A || v.check == CheckType.CLIENT_B || v.check == CheckType.CLIENT_C) {
                kept.add(v);
            }
        }
        return kept;
    }
}
