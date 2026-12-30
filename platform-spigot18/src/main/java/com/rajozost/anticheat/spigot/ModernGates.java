package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckSet;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.anchoraura.AnchorAuraChecks;
import com.rajozost.anticheat.core.check.antifireball.AntiFireballChecks;
import com.rajozost.anticheat.core.check.autotool.WeaponSwapChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.automine.AutoMineChecks;
import com.rajozost.anticheat.core.check.autototem.AutoTotemChecks;
import com.rajozost.anticheat.core.check.autototem.TotemBaitChecks;
import com.rajozost.anticheat.core.check.crystalaura.CrystalAuraChecks;
import com.rajozost.anticheat.core.check.crystalaura.CrystalBaitChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.interact.BlockClickChecks;
import com.rajozost.anticheat.core.check.interact.ClickPointChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackWaitChecks;
import com.rajozost.anticheat.core.check.lag.FlushChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.lag.lift.FightLiftChecks;
import com.rajozost.anticheat.core.check.jump.JumpChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.refill.ModernRefillChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.Translation;

/**
 * Which checks of {@link CheckRegistry#attachModern} judge a client: by its release, the server's, and what this plugin
 * is told of it. {@link ClientVersions} asks again once a proxy has named the release.
 */
final class ModernGates {

    private final int client;
    private final int server;
    /** Its blocks are followed from the start. */
    private final boolean blocks;
    /** So are the players and mobs it sees. */
    private final boolean entities;
    /** ViaVersion runs on the proxy, and what {@link ViaTaps} reads of its work here is not told. */
    private final boolean proxied;

    ModernGates(Session session, boolean proxied) {
        this.client = session.protocol();
        this.server = session.engine().protocol();
        this.blocks = session.blocks() != null && !session.startedLate();
        // A session that began after its player joined (/reload) never saw the reach and scale the server had told it.
        this.entities = !session.startedLate();
        this.proxied = proxied;
    }

    /** Clicks on an entity not sent to the client yet, or gone from its world: any age of client. */
    boolean tracksEntities() {
        return entities;
    }

    /** Whether the check judges it; a check not named here judges everybody. */
    boolean judges(Class<?> check) {
        if (check == CombatChecks.class || check == KillAuraChecks.class || fightsOnTheLine(check)) {
            return entities && client >= Protocols.V1_20;
        }
        if (check == PhaseChecks.class) {
            return blocks;
        }
        if (check == WallChecks.class || check == EntityWallChecks.class) {
            return blocks && entities && client >= Protocols.V1_20;
        }
        if (check == BlockClickChecks.class) {
            return blocks && client >= Protocols.V1_20;
        }
        if (check == NukerChecks.class || check == AutoMineChecks.class || check == AutoFishChecks.class
                || check == AntiFireballChecks.class) {
            return client >= Protocols.V1_20;
        }
        if (check == PredictionChecks.class) {
            return blocks && entities && Translation.follows(client, server)
                    && !(proxied && (ViaAttributeTap.wanted(client, server) || Protocols.answersApart(client, server)));
        }
        if (check == FastBreakChecks.class) {
            return blocks && entities && client >= Protocols.V1_20
                    && !(proxied && ViaAttributeTap.wanted(client, server));
        }
        return judgesItems(check);
    }

    /** What a client holds back in a fight ({@link CheckSet#modernFights}). */
    private static boolean fightsOnTheLine(Class<?> check) {
        return check == LagChecks.class || check == TickBaseChecks.class || check == BacktrackWaitChecks.class
                || check == FightLiftChecks.class || check == FlushChecks.class;
    }

    private boolean judgesItems(Class<?> check) {
        int older = Math.min(client, server);
        if (check == CrystalAuraChecks.class || check == WeaponSwapChecks.class) {
            return Protocols.newerThan18(client); // 1.8 has neither crystals nor an attack charge
        }
        if (check == AutoTotemChecks.class) {
            return older >= Protocols.V1_11;
        }
        if (check == TotemBaitChecks.class || check == TotemBait.class || check == CrystalBaitChecks.class
                || check == CrystalBait.class) {
            return Lookalikes.fit(client, server);
        }
        if (check == AnchorAuraChecks.class) {
            return older >= Protocols.V1_16;
        }
        if (check == ClickPointChecks.class) {
            // It has the blocks it was made with.
            return client >= Protocols.V1_11 && (blocks || !proxied);
        }
        if (check == ModernRefillChecks.class || check == InventoryWalkChecks.class) {
            return Protocols.sendsTickEnd(older);
        }
        if (check == JumpChecks.class) {
            return Protocols.sendsTickEnd(client); // its keys: from the server's own packets or ViaInputTap
        }
        return true;
    }
}
