package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.check.anchoraura.AnchorAuraChecks;
import com.rajozost.anticheat.core.check.anchoraura.AnchorBaitChecks;
import com.rajozost.anticheat.core.check.antifireball.AntiFireballChecks;
import com.rajozost.anticheat.core.check.autotool.WeaponSwapChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.automine.AutoMineChecks;
import com.rajozost.anticheat.core.check.autototem.AutoTotemChecks;
import com.rajozost.anticheat.core.check.autototem.SpareTotemChecks;
import com.rajozost.anticheat.core.check.autototem.TotemBaitChecks;
import com.rajozost.anticheat.core.check.crystalaura.CrystalAuraChecks;
import com.rajozost.anticheat.core.check.crystalaura.CrystalBaitChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.horsejump.HorseJumpChecks;
import com.rajozost.anticheat.core.check.interact.BlockClickChecks;
import com.rajozost.anticheat.core.check.interact.ClickCoverChecks;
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
import com.rajozost.anticheat.core.check.vehicle.VehicleChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.check.xray.XrayChecks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.Translation;

/**
 * Which checks of {@link ModernCheckSet} judge a client: by its release, the server's, and what is told of it. Asked
 * again once a proxy has named the release.
 */
public final class ModernGates {

    private final int client;
    private final int server;
    private final boolean blocks;
    private final boolean entities;
    private final boolean proxied;
    /** Its answers are its own. */
    private final boolean answers;
    private final boolean followed;

    /**
     * @param blocks its blocks are followed from the start
     * @param entities so are the players and mobs it sees
     * @param proxied ViaVersion runs on the proxy, and what it makes up there for the client is not told
     */
    public ModernGates(int client, int server, boolean blocks, boolean entities, boolean proxied) {
        this.client = client;
        this.server = server;
        this.blocks = blocks;
        this.entities = entities;
        this.proxied = proxied;
        answers = !(proxied && Protocols.viaMayAnswer(client));
        followed = answers && Protocols.followedOnModern(client);
    }

    /** False if the ViaVersion on the proxy answers the transactions for it: then nobody knows what it has. */
    public boolean answers() {
        return answers;
    }

    /** Clicks on an entity not sent to the client yet, or gone from its world: any age of client. */
    boolean tracksEntities() {
        return entities;
    }

    /** Whether the check judges it; a check not named here judges everybody. */
    public boolean judges(Class<?> check) {
        if (check == CombatChecks.class || check == KillAuraChecks.class || fightsOnTheLine(check)) {
            return entities && followed;
        }
        if (check == PhaseChecks.class) {
            return blocks;
        }
        if (check == WallChecks.class || check == EntityWallChecks.class || check == ClickCoverChecks.class) {
            return blocks && entities && followed;
        }
        if (check == BlockClickChecks.class || check == XrayChecks.class) {
            return blocks && followed;
        }
        if (check == NukerChecks.class || check == AutoMineChecks.class || check == AutoFishChecks.class
                || check == AntiFireballChecks.class) {
            return followed;
        }
        if (check == PredictionChecks.class || check == VehicleChecks.class) {
            return blocks && entities && followed && Translation.follows(client, server)
                    && !(proxied && (Translation.makesAttributes(client, server) || Protocols.answersApart(client, server)));
        }
        if (check == FastBreakChecks.class) {
            return blocks && entities && followed
                    && !(proxied && Translation.makesAttributes(client, server));
        }
        return judgesItems(check);
    }

    /** What a client holds back in a fight ({@link ModernCheckSet}). */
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
        if (check == TotemBaitChecks.class || check == SpareTotemChecks.class || check == CrystalBaitChecks.class
                || check == AnchorBaitChecks.class) {
            return showsLookalikes(client, server);
        }
        if (check == AnchorAuraChecks.class) {
            return older >= Protocols.V1_16;
        }
        if (check == ClickPointChecks.class) {
            // It has the blocks it was made with.
            return client >= Protocols.V1_11 && (blocks || !proxied);
        }
        if (check == HorseJumpChecks.class) {
            return Protocols.sendsTickEnd(client) || server < Protocols.V1_21_2; // else its keys come at any time
        }
        if (check == ModernRefillChecks.class || check == InventoryWalkChecks.class || check == JumpChecks.class) {
            return Protocols.sendsTickEnd(client); // its keys: from the server's own packets or ViaInputTap
        }
        return true;
    }

    /** Items carry their picture's name from 1.21.2 on; the newest server whose clients were asked what they see is 26.4. */
    public static boolean showsLookalikes(int client, int server) {
        return Math.min(client, server) >= Protocols.V1_21_2 && server <= Protocols.V26_4;
    }
}
