package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.check.antifireball.AntiFireballChecks;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.automine.AutoMineChecks;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.check.autotool.AutoToolChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockHitChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockTimingChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestPatternChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.cheststealer.ClosedWindowChecks;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.client.ClientRules;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.fastbow.FastBowChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.horsejump.HorseJumpChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.check.jump.JumpChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.killaura.LastHitChecks;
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
import com.rajozost.anticheat.core.check.refill.RefillChecks;
import com.rajozost.anticheat.core.check.refill.RefillFillChecks;
import com.rajozost.anticheat.core.check.refill.RefillPaceChecks;
import com.rajozost.anticheat.core.check.refill.RefillPatternChecks;
import com.rajozost.anticheat.core.check.scaffold.EdgeSneakChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.velocity.JumpResetChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import com.rajozost.anticheat.core.profile.CombatProfile;
import com.rajozost.anticheat.core.sight.Occluders;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.function.Supplier;

/**
 * Every check a connection to a 1.8.8 server gets, in the order the packets reach them: the plugin's sessions
 * ({@code CheckRegistry}) and the load test ({@code ServerLoadTest}) register from here, so the test measures what
 * the plugin runs. A new check is added here. The orders of 1.8 and 1.9+ clients differ; keep both.
 */
public final class CheckSet {

    /** The connection the checks are made for: what they need of the platform, and where they go. */
    public interface Host {
        /** Keeps the check and registers it on every listener list it implements. */
        void add(Object check);

        CameraWatch camera();

        Occluders occluders();

        PredictionChecks.FallDebt fallDebt();

        Supplier<ClientRules> clientRules();

        /** Called once {@link LagChecks} is registered: what the platform adds behind it. */
        default void lagChecksAdded() {
        }
    }

    private final Host host;
    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    public CheckSet(Host host, Supplier<CheckConfig> config, ViolationSink sink) {
        this.host = host;
        this.config = config;
        this.sink = sink;
    }

    /** Every client, before {@link #native18} or {@link #via}. */
    public void everyClient(int protocol, String versionName) {
        // Brand, Forge mod list and plugin channels: every client; a missing brand is judged for 1.8 clients only.
        host.add(new ClientChecks(config, host.clientRules(), sink, protocol, versionName));
        // Crasher: fed by InboundBridge before the server handles a packet, which it drops on a failure (mitigate).
        // Every client: Via translates 1.9+ packets to 1.8 ones before they reach the bridge, and floods are floods.
        host.add(new CrasherChecks(config, sink));
    }

    /** A 1.8 client, or a 1.7 one (ViaRewind). */
    public void native18() {
        nativeFights();
        nativeMovement();
        nativePackets();
    }

    private void nativeFights() {
        host.add(new CombatChecks(config, sink));
        // Server-side hit validation: the verdict HitHold waits for at the end of the attack's tick.
        host.add(new HitValidator(config));
        // Long-term combat profile (staff information for /ac profile, never a check).
        host.add(new CombatProfile());
        // 1.9+ clients (through ViaVersion) do not send a flying packet every tick.
        host.add(new TimerChecks(config, sink));
        // TickBase: a frame skipped a due tick (answers), then the skipped ticks were made up and a hit; O(1) per
        // packet.
        host.add(new TickBaseChecks(config, sink));
        // BacktrackF: answer delays against the target's next move (smart Backtrack, any ping), and the answer after a
        // tick's entity moves against the one right before them; O(1) per packet.
        host.add(new BacktrackWaitChecks(config, sink));
        // BacktrackI, FakeLagE: answers later in the fights and around own hits than in between, however little, over
        // many fights.
        host.add(new FightLiftChecks(config, sink));
        // FakeLagD: stalls that end with the player's only attack, or during which the target comes into reach, more
        // often than chance; attacks behind the first tick of a frame.
        host.add(new FlushChecks(config, sink));
        addKillAura(new KillAuraChecks(config, sink, host.camera()));
        host.add(new InventoryChecks(config, sink));
        // The 1.8.9 position-send rule (1.9+: the release's, below).
        host.add(new CriticalsChecks(config, sink));
        host.add(new LagChecks(config, sink));
        host.lagChecksAdded();
        // Judged on the main thread by WallService, which may read blocks.
        host.add(new WallChecks(config, sink, host.camera()));
        // Judged at the attack; WallService tells it which players and entities the server knows more about.
        host.add(new EntityWallChecks(config, sink, host.camera(), host.occluders()));
        // KillAuraL: judges only while the last-hit trap shows this client a copy (LastHitService).
        host.add(new LastHitChecks(config, sink, host.occluders()));
    }

    private void addKillAura(KillAuraChecks checks) {
        host.add(checks);
        // TriggerBotC: judges the clicks around the trap the platform shows (TriggerBait); O(players around) per tick.
        host.add(new TriggerTrapChecks(config, sink, checks));
    }

    private void nativeMovement() {
        host.add(new JumpResetChecks(config, sink));
        host.add(new KnockbackDelayChecks(config, sink));
        host.add(new KnockbackDisplaceChecks(config, sink));
        host.add(new AutoClickerChecks(config, sink));
        // The platform writes what each START and FINISH dug (InboundBridge, DigTargets).
        host.add(new FastBreakChecks(config, sink));
        // AutoToolA: slot change and fresh dig start in one tick, with the dug item from DigTargets; AutoToolB: slot
        // change and hit in one tick. O(1) per packet.
        host.add(new AutoToolChecks(config, sink));
        // The platform writes where each block click points (InboundBridge); O(1) per click and per tick.
        host.add(new FastPlaceChecks(config, sink));
        // Eye, look and reach of each block click, judged in the flying packet that ends its tick.
        host.add(new ScaffoldChecks(config, sink));
        // ScaffoldJ: when the sneak around each bridge block began and ended; a ring of 32 ticks.
        host.add(new EdgeSneakChecks(config, sink));
        // InteractB-D judged in the flying packet that ends the interaction's tick; InteractA on the main thread by
        // WallService, which may read blocks.
        host.add(new InteractChecks(config, sink, host.occluders()));
        // Judged on the main thread by WallService, which reads the full cubes the client had settled on.
        PhaseChecks phase = new PhaseChecks(config, sink);
        host.add(phase);
        // Every tick predicted with the 1.8.9 movement code on the main thread by WallService, against the server's
        // blocks; the network thread only records the tick's facts.
        PredictionChecks prediction = new PredictionChecks(config, sink);
        // A move Phase fails (drained first by WallService) is Phase's alert; PredictionA buffers it quietly.
        prediction.setMoveOwner(phase);
        prediction.setFallDebt(host.fallDebt());
        host.add(prediction);
        // Order of keep-alive answers against transactions; O(1) per keep-alive answer.
        host.add(new PingSpoofChecks(config, sink));
        // PingSpoofH: a knockback moved in a tick that arrived before the answer written ahead of it; O(8) per tick.
        host.add(new KnockbackOrderChecks(config, sink));
    }

    private void nativePackets() {
        // Order and age of the answers to our own transactions; O(1) per answer and per tick.
        host.add(new BadPacketsChecks(config, sink));
        // Reaction from a heard bite on the own hook to the reel-in; O(1) per event.
        host.add(new AutoFishChecks(config, sink));
        // Distinct blocks dug per tick; O(1) per dig packet.
        host.add(new NukerChecks(config, sink));
        // Baits, aim and turns of a mining player; O(1) per tick, 21 angles per newly dug block.
        host.add(new AutoMineChecks(config, sink));
        // One crosshair pick per tick, arm swing with every dig; O(1) per packet.
        host.add(new PacketOrderChecks(config, sink));
        // Block/unblock order (C08 while blocking, C07 + C08 in one tick); O(1) per packet.
        host.add(new AutoBlockChecks(config, sink));
        // First click after a container opened, shift-click bursts; O(1) per packet.
        host.add(new ChestStealerChecks(config, sink));
        host.add(new ChestPatternChecks(config, sink));
        host.add(new ClosedWindowChecks(config, sink));
        host.add(new AutoPotChecks(config, sink));
        host.add(new RefillChecks(config, sink));
        host.add(new RefillPaceChecks(config, sink));
        host.add(new RefillPatternChecks(config, sink));
        host.add(new RefillFillChecks(config, sink));
        host.add(new ArmourClickChecks(config, sink));
        // FastBow: a bow release from a yaw the camera never had; O(1) per tick.
        host.add(new FastBowChecks(config, sink));
        // HorseJump: the riding jump power replayed from the C0C jump keys; O(1) per packet.
        host.add(new HorseJumpChecks(config, sink));
        host.add(new AntiFireballChecks(config, sink));
        // Sprint resets after hits: delay and length in client ticks; O(1) per packet.
        host.add(new WTapChecks(config, sink));
        // Blocking through hits during an own-packet hold, then release and attack in the burst; O(1) per packet.
        host.add(new BlockHitChecks(config, sink));
        // Sword blocks counted from the hit the player took; O(1) per packet.
        host.add(new BlockTimingChecks(config, sink));
        // Silence through the hurt-resistance span after landed hits, then a click right when it ends; O(branches)
        // per tick while a sample is open.
        host.add(new HitSelectChecks(config, sink));
        // Hits in the very tick the knockback is applied (x/z x0.6) against the player's own hit rate around it.
        host.add(new VelocityHitChecks(config, sink));
    }

    /**
     * A 1.9+ client (ViaVersion on this server): every check as a version branch of its release.
     *
     * <p>1.9+ clients (ViaVersion) get Reach/Hitbox with their release's geometry (AttackGeometry.setVersion:
     * border, eye heights, look, omission). 1.9-1.21.1 skip idle ticks: the entity model follows the ticks
     * they may have run without a flying packet as optional ticks (PlayerContext.coverSkippedTicks), so every
     * attack is judged; 1.21.2+ end every tick with one when ViaVersion 5.13+ turns CLIENT_TICK_END into
     * one, as 1.8 does (PlayerContext.clientTickEnd).
     * Timer and Velocity judge every 1.9+ client as version branches of the same checks (their release's
     * motion cutoff, axis order and edge rule; ticks it may have skipped: TickGaps).
     * So does PredictionA (also for knockback): the release's movement code tick by tick.
     * So do KillAura (A: the attack-then-swing order; B and I on spans proven one tick, I with the release's
     * pick; the aim checks D, G, M and Aim with the release's eye heights, hitbox and tick gaps),
     * AutoClicker (clicks of a span that may hold skipped ticks spread over them, no interval across it),
     * AutoBlock (the sword block ViaVersion gives the release, B on spans proven one tick), Scaffold,
     * FastPlace, Interact, FastBreak, AutoTool and Nuker (BlockPick: the release's eye heights, look and
     * inside hits; BreakSpeed: its tool rules; spans that may hold skipped ticks counted at their most and never
     * taken for one tick). BadPackets and PacketOrder too: each rule with the release's packet facts (Protocols,
     * TickSpans; docs/CLIENT-1.9.md). So do the inventory families (InventoryWalk A/B, ChestStealer, Refill,
     * AutoPot, FastBow): tick counts and same-tick rules on spans proven one tick, the C16 only
     * up to 1.11.2. So do KeepSprint (only hits the attack charge surely let slow the sprint) and Criticals (the
     * D on ticks proven adjacent; C stays 1.8). So do WTap
     * (the release's double tap and sneak rules, charged hits), HitSelect and BlockHit. So does AntiFireball
     * (Fireballs: the release's flight and packet rules). MisplaceB and the hit-point checks with the
     * release's pick (CombatChecks, "1.9+ clients").
     * The lag families judge every 1.9+ client as version branches (docs/CLIENT-1.9.md, "Lag"): answers come
     * at the start of a frame as on 1.8.9; ticks the client skipped and ViaVersion's idle packets are not
     * taken for stalls, bursts or slowed ticks; 1.19.4+ keep-alive answers held behind a frozen window are not
     * taken for PingSpoof. In the same order as for a 1.8 client.
     * They stop it as they stop a 1.8 client (Punisher.stops).
     *
     * @param blocks what the server's ViaVersion does to 1.13+ clients' blocks ({@code ModernBlocks} flags)
     * @param swordBlocks how it lets the release block with a sword ({@code ViaSwordBlocking})
     */
    public void via(int protocol, int blocks, int swordBlocks) {
        viaMovement(blocks, swordBlocks);
        viaFights(swordBlocks);
        viaBlocksAndPackets(swordBlocks);
        viaInventory(protocol);
    }

    private void viaMovement(int blocks, int swordBlocks) {
        // Right clicks: ReachC, and HitboxD, ReachD, MisplaceA on the hit point against the release's pick box.
        host.add(new CombatChecks(config, sink));
        host.add(new TimerChecks(config, sink));
        host.add(new TickBaseChecks(config, sink));
        host.add(new BacktrackWaitChecks(config, sink));
        host.add(new FightLiftChecks(config, sink));
        host.add(new FlushChecks(config, sink));
        host.add(new JumpResetChecks(config, sink));
        host.add(new VelocityHitChecks(config, sink));
        // Held knockbacks by the answers around the S12, as for 1.8; KnockbackDelayD only over ticks the client's
        // motion proves it sent (every tick with the 1.21.2+ tick end).
        host.add(new KnockbackDelayChecks(config, sink));
        // PredictionA with the release's movement code (PlayerPhysics version branches, the blocks it
        // models: ModernBlocks; idle ticks the client skipped are tried), drained by WallService, and with it
        // its input rules (InputRule), GroundSpoofA/B by the release's rules, and the NoFall debt: the server's own.
        // PhaseA-D with the release's lowest box, axis order, move threshold and shapes (no glitch guard), drained
        // first, so a move Phase fails is Phase's alert.
        PhaseChecks phase = new PhaseChecks(config, sink);
        host.add(phase);
        // Sword blocks as the release blocks through this server's ViaVersion: its shield in the off hand
        // (1.9-1.21.3, shield-blocking), or the sword itself (1.21.4+, ViaVersion 5.2.1+).
        PredictionChecks prediction = new PredictionChecks(config, sink, swordBlocks);
        prediction.setVia(blocks);
        prediction.setMoveOwner(phase);
        prediction.setFallDebt(host.fallDebt());
        host.add(prediction);
    }

    private void viaFights(int swordBlocks) {
        // CriticalsD: the ticks the release may skip (CriticalsChecks).
        host.add(new CriticalsChecks(config, sink));
        // WTapA, B, D, E by the release's sprint rules (a stop without a reason is PredictionA's); BlockHitA: a hold is
        // a silence of every packet for a client that skips idle ticks; HitSelectA/B on exact ages.
        host.add(new WTapChecks(config, sink));
        host.add(new BlockHitChecks(config, sink));
        host.add(new BlockTimingChecks(config, sink));
        host.add(new HitSelectChecks(config, sink));
        // AutoBlockC and J: an item use counts from the packet that proves it (SureUse), like PredictionA's.
        addKillAura(new KillAuraChecks(config, sink, host.camera(), swordBlocks));
        host.add(new LagChecks(config, sink));
        host.lagChecksAdded();
        // WallA to WallE with the release's eye, look and pick border (AttackResult), its outlines of the blocks that
        // are not full cubes (RayShapes, by WallService's view) and its boxes of sneaking players.
        host.add(new WallChecks(config, sink, host.camera()));
        host.add(new EntityWallChecks(config, sink, host.camera(), host.occluders()));
        host.add(new LastHitChecks(config, sink, host.occluders()));
        // KnockbackDisplace: C on every release's mouse; holds counted in the ticks they may span.
        host.add(new KnockbackDisplaceChecks(config, sink));
    }

    private void viaBlocksAndPackets(int swordBlocks) {
        host.add(new AutoClickerChecks(config, sink));
        host.add(new PingSpoofChecks(config, sink));
        host.add(new KnockbackOrderChecks(config, sink));
        host.add(new AutoBlockChecks(config, sink, swordBlocks));
        // The release's break speeds (BreakSpeed: its tool and hardness rules) and dig order; spans that may hold
        // skipped ticks are counted at their most.
        host.add(new FastBreakChecks(config, sink));
        host.add(new AutoToolChecks(config, sink));
        host.add(new FastPlaceChecks(config, sink));
        // Its click targets are drained by WallService against the world, as a 1.8 client's are.
        host.add(new ScaffoldChecks(config, sink));
        // The release's pick (BlockPick, pick border); InteractA drained by WallService.
        host.add(new InteractChecks(config, sink, host.occluders()));
        host.add(new NukerChecks(config, sink));
        // Baits, aim and turns of a mining player; O(1) per tick, 21 angles per newly dug block.
        host.add(new AutoMineChecks(config, sink));
        host.add(new BadPacketsChecks(config, sink));
        host.add(new PacketOrderChecks(config, sink, swordBlocks));
    }

    private void viaInventory(int protocol) {
        host.add(new InventoryChecks(config, sink));
        host.add(new ChestStealerChecks(config, sink));
        host.add(new ChestPatternChecks(config, sink));
        host.add(new ClosedWindowChecks(config, sink));
        host.add(new AutoPotChecks(config, sink));
        if (Protocols.announcesInventory(protocol)) {
            host.add(new RefillChecks(config, sink));
            host.add(new RefillPatternChecks(config, sink));
        } else {
            // 1.12+ open their own inventory without a packet: the last world action (RefillB) and the keys of
            // 1.21.2+ clients (RefillA, Via on this server) take the C16's place.
            host.add(new ModernRefillChecks(config, sink));
        }
        host.add(new RefillPaceChecks(config, sink));
        host.add(new RefillFillChecks(config, sink));
        host.add(new ArmourClickChecks(config, sink));
        host.add(new FastBowChecks(config, sink));
        // Reactions to a bite and the death screen's delay by time (idle and dead 1.9+ clients send no flying
        // packets), the riding jump by the keys ViaVersion repeats.
        host.add(new AutoFishChecks(config, sink));
        host.add(new HorseJumpChecks(config, sink));
        // The release's fireball flight and pick (Fireballs.setVersion).
        host.add(new AntiFireballChecks(config, sink));
        if (Protocols.playerInputPacketId(protocol) >= 0) {
            // 1.21.2+ keys (ViaInputTap, Via on this server; nothing to judge without them): JumpA (NoJumpDelay
            // from the jump key), JumpB (a jump without the key) and InventoryWalkC (keys behind a screen) as
            // exact version branches.
            host.add(new JumpChecks(config, sink));
            host.add(new InventoryWalkChecks(config, sink));
        }
    }
}
