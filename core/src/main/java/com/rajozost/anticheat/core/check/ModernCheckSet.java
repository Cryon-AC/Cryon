package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.check.anchoraura.AnchorAuraChecks;
import com.rajozost.anticheat.core.check.anchoraura.AnchorBaitChecks;
import com.rajozost.anticheat.core.check.antifireball.AntiFireballChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.automine.AutoMineChecks;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.check.autotool.AutoToolChecks;
import com.rajozost.anticheat.core.check.autotool.WeaponSwapChecks;
import com.rajozost.anticheat.core.check.autototem.AutoTotemChecks;
import com.rajozost.anticheat.core.check.autototem.SpareTotemChecks;
import com.rajozost.anticheat.core.check.autototem.TotemBaitChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestPatternChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.cheststealer.ClosedWindowChecks;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.client.ClientRules;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.crystalaura.CrystalAuraChecks;
import com.rajozost.anticheat.core.check.crystalaura.CrystalBaitChecks;
import com.rajozost.anticheat.core.check.fastbow.FastBowChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.interact.BlockClickChecks;
import com.rajozost.anticheat.core.check.interact.ClickCoverChecks;
import com.rajozost.anticheat.core.check.interact.ClickPointChecks;
import com.rajozost.anticheat.core.check.horsejump.HorseJumpChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryTurnChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.check.jump.JumpChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.killaura.SpearChecks;
import com.rajozost.anticheat.core.check.killaura.TriggerTrapChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.knockbackdisplace.KnockbackDisplaceChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackWaitChecks;
import com.rajozost.anticheat.core.check.lag.FlushChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.lag.lift.FightLiftChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.pingspoof.KnockbackOrderChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.refill.ArmourClickChecks;
import com.rajozost.anticheat.core.check.refill.ModernRefillChecks;
import com.rajozost.anticheat.core.check.refill.RefillFillChecks;
import com.rajozost.anticheat.core.check.refill.RefillPaceChecks;
import com.rajozost.anticheat.core.check.scaffold.SilentClickChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.vehicle.VehicleChecks;
import com.rajozost.anticheat.core.check.velocity.JumpResetChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import com.rajozost.anticheat.core.check.xray.XrayChecks;
import com.rajozost.anticheat.core.sight.Occluders;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import java.util.function.Supplier;

/**
 * The checks of a client on a modern server ({@code docs/design/multi-server-version.md}), in the order in which they
 * hear of its packets: those whose rules and facts the server's bridges have so far, as {@link ModernGates} lets them.
 * The plugin, the replays and the fuzzer register from here, so they judge the same.
 */
public final class ModernCheckSet {

    /** The connection the checks are made for: what they need of the platform, and where they go. */
    public interface Host {
        /** Keeps the check and registers it on every listener list it implements. */
        void add(Object check);

        CameraWatch camera();

        Occluders occluders();

        /** Null if what the client says of itself does not come here. */
        Supplier<ClientRules> clientRules();

        /** What the client has of the world, or null if that is not followed. */
        ClientBlocks blocks();

        /** Whoever deals the items these judge adds them; nothing to judge without. */
        default void addBaits(TotemBaitChecks totems, SpareTotemChecks spares, CrystalBaitChecks crystals,
                              AnchorBaitChecks anchors) {
        }
    }

    private final Host host;
    private final ModernGates gates;
    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    public ModernCheckSet(Host host, ModernGates gates, Supplier<CheckConfig> config, ViolationSink sink) {
        this.host = host;
        this.gates = gates;
        this.config = config;
        this.sink = sink;
    }

    /** All of them, for a client of this {@code protocol}. */
    public void add(int protocol) {
        if (host.clientRules() != null) {
            // Its brand, its channels and its settings.
            host.add(ClientChecks.onModernServer(config, host.clientRules(), sink, protocol, gates.tracksEntities()));
        }
        // Every tick of a 1.21.2+ client is seen (CLIENT_TICK_END), and as long as the server's /tick makes it.
        host.add(new TimerChecks(config, sink));
        // What no vanilla client sends, and what it leaves unanswered.
        BadPacketsChecks packets = new BadPacketsChecks(config, sink);
        host.add(packets);
        if (!gates.tracksEntities()) {
            packets.entitiesUnknown();
        }
        fights();
        timing();
        movement();
        // Clicks need no position: right clicks, digs and drops that swing are told apart by their packets.
        host.add(new AutoClickerChecks(config, sink));
        // One crosshair pick per tick, the swing of every dig, the slot changes of a tick (D and E are 1.8's).
        host.add(new PacketOrderChecks(config, sink));
        items();
        inventory();
    }

    /** Hits by their geometry, their aim and what is between. */
    private void fights() {
        if (gates.judges(CombatChecks.class)) {
            // Reach, Hitbox and Misplace with the release's geometry, the server's own reach attribute and every player's
            // pose and scale, on positions as exact as the server sends them. Clients before 1.14 are not judged yet, and neither
            // are hits on mobs.
            host.add(new CombatChecks(config, sink));
            // The verdict on each hit, which a 1.21.2+ client's wait for at the end of their tick (HitHold).
            host.add(new HitValidator(config));
        }
        if (gates.judges(KillAuraChecks.class)) {
            // The 1.9+ branches of KillAura and Aim, on the server's own poses, scales, reach and rotations.
            KillAuraChecks aura = new KillAuraChecks(config, sink, host.camera());
            host.add(aura);
            host.add(new TriggerTrapChecks(config, sink, aura));
            host.add(new SpearChecks(config, sink));
        }
    }

    /**
     * How the client times its hits and its sprint, what it holds back and what its answers say of its line, by the same
     * version branches as {@link CheckSet#via}. The server's own packets arrive as they do from 1.8.8, one ping a tick
     * among them.
     */
    private void timing() {
        if (gates.judges(LagChecks.class)) {
            host.add(new TickBaseChecks(config, sink));
            host.add(new BacktrackWaitChecks(config, sink));
            host.add(new FightLiftChecks(config, sink));
            host.add(new FlushChecks(config, sink));
            host.add(new LagChecks(config, sink));
            host.add(new CriticalsChecks(config, sink));
            host.add(new WTapChecks(config, sink));
            host.add(new HitSelectChecks(config, sink));
            host.add(new KnockbackDisplaceChecks(config, sink));
            // The jumps and hits timed by the own knockback, and knockbacks held back: the server's own push comes between
            // two pings, as from 1.8.8. How much of it was taken is PredictionA's.
            host.add(new JumpResetChecks(config, sink));
            host.add(new VelocityHitChecks(config, sink));
            host.add(new KnockbackDelayChecks(config, sink));
        }
        host.add(new PingSpoofChecks(config, sink));
        host.add(new KnockbackOrderChecks(config, sink));
    }

    /** Its moves, and its clicks and digs among the blocks it had. */
    private void movement() {
        if (gates.judges(WallChecks.class)) {
            host.add(new WallChecks(config, sink, host.camera()));
        }
        if (gates.judges(EntityWallChecks.class)) {
            host.add(new EntityWallChecks(config, sink, host.camera(), host.occluders())); // hits through players
        }
        PhaseChecks phase = gates.judges(PhaseChecks.class) ? new PhaseChecks(config, sink) : null;
        if (phase != null) {
            host.add(phase);
        }
        if (gates.judges(BlockClickChecks.class)) {
            // Every click and dig picked again among the blocks the client had, with the release's own pick.
            host.add(new BlockClickChecks(config, sink));
        }
        if (gates.judges(ClickCoverChecks.class)) {
            host.add(new ClickCoverChecks(config, sink, host.occluders())); // the same among the players
        }
        FastBreakChecks digs = gates.judges(FastBreakChecks.class) ? new FastBreakChecks(config, sink) : null;
        if (gates.judges(PredictionChecks.class)) {
            // Every move by the release's own movement code, from what the server told the client: its blocks, motion,
            // effects and attributes, what it wears, and who may push it.
            PredictionChecks prediction = new PredictionChecks(config, sink);
            prediction.setMoveOwner(phase); // which judges first, as on 1.8.8
            if (digs != null) {
                digs.setEyes(prediction.eyes(), prediction::ticksReceived);
            }
            host.add(prediction);
        }
        if (gates.judges(VehicleChecks.class)) {
            host.add(new VehicleChecks(config, sink)); // the boats and mounts these clients move themselves
        }
        if (gates.judges(HorseJumpChecks.class)) {
            host.add(new HorseJumpChecks(config, sink)); // how long they held the key for a mount's jump
        }
        if (digs != null) {
            // Every dig timed by the server's own items and blocks, and the attributes and effects the client had.
            host.add(digs);
        }
        // One block per tick, and the block of the dig that was started; digs at air are BlockClickChecks'.
        if (gates.judges(NukerChecks.class)) {
            host.add(new NukerChecks(config, sink));
        }
        // Block after block by software: its look, its turns, and MineBaitService's bait.
        if (gates.judges(AutoMineChecks.class)) {
            host.add(new AutoMineChecks(config, sink));
        }
        if (gates.judges(XrayChecks.class)) {
            host.add(new XrayChecks(config, sink)); // the places OreBaitService hides in the rock
        }
        if (gates.judges(JumpChecks.class)) {
            host.add(new JumpChecks(config, sink)); // by the jump key only these clients send
        }
    }

    /** What it does with the items in its hands. */
    private void items() {
        // End crystals, respawn anchors and totems by timing, aim and slots: never on 1.8.8, which has none of them.
        if (gates.judges(CrystalAuraChecks.class)) {
            host.add(new CrystalAuraChecks(config, sink));
        }
        if (gates.judges(WeaponSwapChecks.class)) {
            // Mace and attribute swap macros.
            host.add(new WeaponSwapChecks(config, sink));
        }
        if (gates.judges(AutoTotemChecks.class)) {
            host.add(new AutoTotemChecks(config, sink));
        }
        if (gates.judges(TotemBaitChecks.class)) {
            TotemBaitChecks offhand = new TotemBaitChecks(config, sink);
            host.addBaits(offhand, new SpareTotemChecks(config, sink, offhand), new CrystalBaitChecks(config, sink),
                    new AnchorBaitChecks(config, sink));
        }
        if (gates.judges(AnchorAuraChecks.class)) {
            host.add(new AnchorAuraChecks(config, sink));
        }
        // Clicks on blocks by their exact point, hand and prediction number; O(1) per click.
        if (gates.judges(ClickPointChecks.class)) {
            host.add(new ClickPointChecks(config, sink, host.blocks()));
        }
        // Right clicks faster than a button gives them; the switch to the tool in the tick a dig starts, dig after dig.
        host.add(new FastPlaceChecks(config, sink));
        host.add(new AutoToolChecks(config, sink));
        // The rod reeled in on the bite's own packet, or on FishBaitService's.
        if (gates.judges(AutoFishChecks.class)) {
            host.add(new AutoFishChecks(config, sink));
        }
        // Fireballs hit in the tick they come into reach, or without being looked at.
        if (gates.judges(AntiFireballChecks.class)) {
            host.add(new AntiFireballChecks(config, sink));
        }
        // Turned to the clicked block for the click only: anchors, the blocks under crystals and every other.
        host.add(new SilentClickChecks(config, sink));
    }

    private void inventory() {
        // The own inventory clicked without its screen (AutoTotem, AutoArmor, Refill), however long the module waits: by
        // the keys only a 1.21.2+ client on a server of its age sends, and by its last world action.
        if (gates.judges(ModernRefillChecks.class)) {
            host.add(new ModernRefillChecks(config, sink));
        }
        if (gates.judges(InventoryWalkChecks.class)) {
            host.add(new InventoryWalkChecks(config, sink));
        }
        // Walking behind a window is PredictionA's, which knows every surface, wing and current. Turning is not.
        host.add(new InventoryTurnChecks(config, sink));
        host.add(new ChestStealerChecks(config, sink));
        host.add(new ChestPatternChecks(config, sink));
        host.add(new ClosedWindowChecks(config, sink));
        host.add(new RefillPaceChecks(config, sink));
        host.add(new RefillFillChecks(config, sink));
        host.add(new ArmourClickChecks(config, sink));
        // The rotation of a throw and a shot against the camera's, and heals timed to the damage.
        host.add(new FastBowChecks(config, sink));
        host.add(new AutoPotChecks(config, sink));
    }
}
