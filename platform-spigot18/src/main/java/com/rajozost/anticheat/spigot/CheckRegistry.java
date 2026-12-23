package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.Exemptions;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.check.LateVersion;
import com.rajozost.anticheat.core.check.LateViaCombat;
import com.rajozost.anticheat.core.check.LateViaKillAura;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.anchoraura.AnchorAuraChecks;
import com.rajozost.anticheat.core.check.antifireball.AntiFireballChecks;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.check.autotool.AutoToolChecks;
import com.rajozost.anticheat.core.check.autototem.AutoTotemChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockHitChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.crystalaura.CrystalAuraChecks;
import com.rajozost.anticheat.core.check.fastbow.FastBowChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.horsejump.HorseJumpChecks;
import com.rajozost.anticheat.core.check.interact.ClickPointChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.check.jump.JumpChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.knockbackdisplace.KnockbackDisplaceChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackStepChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackWaitChecks;
import com.rajozost.anticheat.core.check.lag.FlushChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.pingspoof.KnockbackOrderChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.refill.ModernRefillChecks;
import com.rajozost.anticheat.core.check.refill.RefillChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.sprint.SprintChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.tower.TowerChecks;
import com.rajozost.anticheat.core.check.velocity.JumpResetChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import com.rajozost.anticheat.core.profile.CombatProfile;
import com.rajozost.anticheat.core.rating.CheatRating;
import com.rajozost.anticheat.core.strictness.AdaptiveStrictness;
import com.rajozost.anticheat.core.version.Protocols;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.UUID;
import java.util.function.Supplier;

/** Which checks judge a connection, by its client's release and by the server: registered once, when it logs in. */
final class CheckRegistry {

    private final JavaPlugin plugin;
    private final CheckService service;
    private final RuleSettings rules;
    private final ServerSettings settings;
    private final PlayerObstacles obstacles = new PlayerObstacles();
    /** What this server's ViaVersion does to 1.13+ clients' blocks ({@code ModernBlocks} flags; set once at enable). */
    private volatile int viaBlocks;

    CheckRegistry(JavaPlugin plugin, CheckService service) {
        this.plugin = plugin;
        this.service = service;
        this.rules = service.rules();
        this.settings = service.settings();
    }

    /** Players WallB may not count as cover right now; shared with {@link PlacementListener}, which keeps it current. */
    PlayerObstacles obstacles() {
        return obstacles;
    }

    void viaBlocks(int flags) {
        viaBlocks = flags;
    }

    void attach(Session session) {
        // Per session, so a violation reaches its session without a lookup (punish).
        ViolationSink sink = v -> service.onViolation(session, v);
        // Adaptive strictness (F9): this player's checks read the server's config tightened per family by the other
        // families' flags (a volatile read per lookup; a new config only when a step changes). Updated on each flag
        // (onViolation) and once a second here.
        AdaptiveStrictness adaptive = new AdaptiveStrictness(rules::config, settings.strictness());
        session.setStrictness(adaptive);
        Exemptions exemptions = new Exemptions(adaptive::config, System::nanoTime);
        session.exemptions = exemptions;
        Supplier<CheckConfig> cfg = exemptions::config;
        UUID ratedId = session.context().uuid();
        int[] strictTicks = new int[1];
        session.context().addTickListener((p, nanos) -> {
            if (++strictTicks[0] >= 20) {
                strictTicks[0] = 0;
                CheatRating r = ratedId == null ? null : service.cheatRating(ratedId);
                if (r != null) {
                    adaptive.update(r, nanos, settings.ratingHalfLifeNanos());
                }
            }
        });
        if (!session.engine().fullPlatform()) {
            attachModern(session, cfg, sink);
            return;
        }
        // Every client, Via-translated ones too: what they are told about others does not depend on the version.
        session.setSpoofNames(settings.shield().names());
        // Brand, Forge mod list and plugin channels: every client; a missing brand is judged for 1.8 clients only.
        session.register(new ClientChecks(cfg, settings::clientRules, sink, session.protocol(),
                session.versionName()));
        // Crasher: fed by InboundBridge before the server handles a packet, which it drops on a failure (mitigate).
        // Every client: Via translates 1.9+ packets to 1.8 ones before they reach the bridge, and floods are floods.
        session.register(new CrasherChecks(cfg, sink));
        if (!session.fullChecks()) {
            attachVia(session, cfg, sink);
            return;
        }
        session.register(new CombatChecks(cfg, sink));
        // Server-side hit validation: the verdict HitHold waits for at the end of the attack's tick.
        session.register(new HitValidator(cfg));
        // Long-term combat profile (staff information for /ac profile, never a check).
        session.register(new CombatProfile());
        // 1.9+ clients (through ViaVersion) do not send a flying packet every tick.
        TimerChecks timer = session.register(new TimerChecks(cfg, sink));
        // TickBase: a frame skipped a due tick (answers), then the skipped ticks were made up and a hit; O(1) per packet.
        session.register(new TickBaseChecks(cfg, sink));
        // BacktrackF: answer delays against the target's next move (smart Backtrack, any ping), and the answer after a
        // tick's entity moves against the one right before them; O(1) per packet.
        session.register(new BacktrackWaitChecks(cfg, sink));
        // BacktrackG: the fastest answer per second while fighting against the calm level, over several fights.
        session.register(new BacktrackStepChecks(cfg, sink));
        // FakeLagD: stalls that end with the player's only attack, or during which the target comes into reach, more often
        // than chance; attacks behind the first tick of a frame.
        session.register(new FlushChecks(cfg, sink));
        session.register(new KillAuraChecks(cfg, sink, session.camera()));
        session.register(new InventoryChecks(cfg, sink));
        // The 1.8.9 position-send rule (1.9+: the release's, above).
        session.register(new CriticalsChecks(cfg, sink));
        session.register(new LagChecks(cfg, sink));
        session.context().addTickListener(session.setback::trackTick);
        // Judged on the main thread by WallService, which may read blocks.
        session.register(new WallChecks(cfg, sink, session.camera()));
        // Judged at the attack; WallService tells it which players and entities the server knows more about.
        session.register(new EntityWallChecks(cfg, sink, session.camera(),
                obstacles.view(session)));
        session.register(new JumpResetChecks(cfg, sink));
        session.register(new KnockbackDelayChecks(cfg, sink));
        session.register(new KnockbackDisplaceChecks(cfg, sink));
        session.register(new AutoClickerChecks(cfg, sink));
        // The platform writes what each START and FINISH dug (InboundBridge, DigTargets).
        session.register(new FastBreakChecks(cfg, sink));
        // AutoToolA: slot change and fresh dig start in one tick, with the dug item from DigTargets; AutoToolB: slot
        // change and hit in one tick. O(1) per packet.
        session.register(new AutoToolChecks(cfg, sink));
        // The platform writes where each block click points (InboundBridge); O(1) per click and per tick.
        session.register(new FastPlaceChecks(cfg, sink));
        // Eye, look and reach of each block click, judged in the flying packet that ends its tick.
        session.register(new ScaffoldChecks(cfg, sink));
        // InteractB-D judged in the flying packet that ends the interaction's tick; InteractA on the main thread by
        // WallService, which may read blocks.
        session.register(new InteractChecks(cfg, sink, obstacles.view(session)));
        // Judged on the main thread by WallService, which reads the full cubes the client had settled on.
        PhaseChecks phase = new PhaseChecks(cfg, sink);
        session.register(phase);
        // Every tick predicted with the 1.8.9 movement code on the main thread by WallService, against the server's
        // blocks; the network thread only records the tick's facts.
        PredictionChecks prediction = new PredictionChecks(cfg, sink);
        // A move Phase fails (drained first by WallService) is Phase's alert; PredictionA buffers it quietly.
        prediction.setMoveOwner(phase);
        prediction.setFallDebt(fallDebt(session));
        session.register(prediction);
        // Order of keep-alive answers against transactions; O(1) per keep-alive answer.
        session.register(new PingSpoofChecks(cfg, sink));
        // PingSpoofH: a knockback moved in a tick that arrived before the answer written ahead of it; O(8) per tick.
        session.register(new KnockbackOrderChecks(cfg, sink));
        // Order and age of the answers to our own transactions; O(1) per answer and per tick.
        session.register(new BadPacketsChecks(cfg, sink));
        // Reaction from a heard bite on the own hook to the reel-in; O(1) per event.
        session.register(new AutoFishChecks(cfg, sink));
        // Distinct blocks dug per tick; O(1) per dig packet.
        session.register(new NukerChecks(cfg, sink));
        // One crosshair pick per tick, arm swing with every dig; O(1) per packet.
        session.register(new PacketOrderChecks(cfg, sink));
        // Block/unblock order (C08 while blocking, C07 + C08 in one tick); O(1) per packet.
        session.register(new AutoBlockChecks(cfg, sink));
        // First click after a container opened, shift-click bursts; O(1) per packet.
        session.register(new ChestStealerChecks(cfg, sink));
        session.registerAutoPot(new AutoPotChecks(cfg, sink));
        session.register(new RefillChecks(cfg, sink));
        // FastBow: a bow release from a yaw the camera never had; O(1) per tick.
        session.register(new FastBowChecks(cfg, sink));
        // Tower: ticks between blocks placed under the player, one level higher each; O(1) per packet.
        session.register(new TowerChecks(cfg, sink));
        // HorseJump: the riding jump power replayed from the C0C jump keys; O(1) per packet.
        session.register(new HorseJumpChecks(cfg, sink));
        session.register(new AntiFireballChecks(cfg, sink));
        // Sprint resets after hits: delay and length in client ticks; O(1) per packet.
        session.register(new WTapChecks(cfg, sink));
        // Blocking through hits during an own-packet hold, then release and attack in the burst; O(1) per packet.
        session.register(new BlockHitChecks(cfg, sink));
        // Silence through the hurt-resistance span after landed hits, then a click right when it ends; O(branches)
        // per tick while a sample is open.
        session.register(new HitSelectChecks(cfg, sink));
        // Hits in the very tick the knockback is applied (x/z x0.6) against the player's own hit rate around it.
        session.register(new VelocityHitChecks(cfg, sink));
    }

    /** A 1.9+ client (ViaVersion on this server): every check as a version branch of its release. */
    private void attachVia(Session session, Supplier<CheckConfig> cfg, ViolationSink sink) {
        // 1.9+ clients (ViaVersion) get Reach/Hitbox with their release's geometry (AttackGeometry.setVersion:
        // border, eye heights, look, omission). 1.9-1.21.1 skip idle ticks: the entity model follows the ticks
        // they may have run without a flying packet as optional ticks (PlayerContext.coverSkippedTicks), so every
        // attack is judged; 1.21.2+ end every tick with one when ViaVersion 5.13+ turns CLIENT_TICK_END into
        // one, as 1.8 does (PlayerContext.clientTickEnd).
        // Timer and Velocity judge every 1.9+ client as version branches of the same checks (their release's
        // motion cutoff, axis order and edge rule; ticks it may have skipped: TickGaps), only flags (punish).
        // So does PredictionA (also for knockback): the release's movement code tick by tick.
        // So do KillAura (A: the attack-then-swing order; B and I on spans proven one tick, I with the release's
        // pick; the aim checks D, F, G, M, N and Aim with the release's eye heights, hitbox and tick gaps),
        // AutoClicker (clicks of a span that may hold skipped ticks spread over them, no interval across it),
        // AutoBlock (the sword block ViaVersion gives the release, B on spans proven one tick), Scaffold, Tower,
        // FastPlace, Interact, FastBreak, AutoTool and Nuker (BlockPick: the release's eye heights, look and
        // inside hits; BreakSpeed: its tool rules; spans that may hold skipped ticks counted at their most and never
        // taken for one tick). BadPackets and PacketOrder too: each rule with the release's packet facts (Protocols,
        // TickSpans; docs/CLIENT-1.9.md). So do the inventory families (InventoryWalk A/B, ChestStealer, Refill,
        // AutoPot, FastBow): tick counts and same-tick rules on spans proven one tick, the C16 only
        // up to 1.11.2. So do KeepSprint (only hits the attack charge surely let slow the sprint) and Criticals (the
        // release's position send rule; D on ticks proven adjacent; E through PredictionA; C stays 1.8). So do WTap
        // (the release's double tap and sneak rules, charged hits), HitSelect and BlockHit. So does AntiFireball
        // (Fireballs: the release's flight and packet rules). MisplaceB and the hit-point checks with the
        // release's pick (CombatChecks, "1.9+ clients").
        // The lag families judge every 1.9+ client as version branches (docs/CLIENT-1.9.md, "Lag"): answers come
        // at the start of a frame as on 1.8.9; ticks the client skipped and ViaVersion's idle packets are not
        // taken for stalls, bursts or slowed ticks; 1.19.4+ keep-alive answers held behind a frozen window are not
        // taken for PingSpoof. In the same order as for a 1.8 client below. Only flags (punish).
        CombatChecks checks = session.keepModernCombat(session.keep(new CombatChecks(cfg, sink)));
        session.context().addTickListener(checks); // releases held reports (CombatChecks.hold)
        if (session.protocol() == Protocols.UNKNOWN) {
            // No release's rules to follow: the version branches below would take it for 1.8.
            session.context().addAttackListener(checks);
            return;
        }
        // Right clicks: ReachC, and HitboxD, ReachD, MisplaceA on the hit point against the release's pick box.
        session.context().addInteractListener(checks);
        session.register(new TimerChecks(cfg, sink));
        session.register(new TickBaseChecks(cfg, sink));
        session.register(new BacktrackWaitChecks(cfg, sink));
        session.register(new BacktrackStepChecks(cfg, sink));
        session.register(new FlushChecks(cfg, sink));
        session.register(new JumpResetChecks(cfg, sink));
        session.register(new VelocityHitChecks(cfg, sink));
        // Held knockbacks by the answers around the S12, as for 1.8; KnockbackDelayD only over ticks the client's
        // motion proves it sent (every tick with the 1.21.2+ tick end).
        session.register(new KnockbackDelayChecks(cfg, sink));
        // PredictionA with the release's movement code (PlayerPhysics version branches, the blocks it
        // models: ModernBlocks; idle ticks the client skipped are tried), drained by WallService, and with it
        // its input rules (InputRule), GroundSpoofA/B by the release's rules. Only flags (no NoFall debt).
        // The version is the login's here, so this server's ViaVersion translates: its block settings apply.
        // PhaseA-D with the release's lowest box, axis order, move threshold and shapes (no glitch guard), drained
        // first, so a move Phase fails is Phase's alert.
        PhaseChecks modernPhase = new PhaseChecks(cfg, sink);
        session.register(modernPhase);
        // Sword blocks as the release blocks through this server's ViaVersion: its shield in the off hand
        // (1.9-1.21.3, shield-blocking), or the sword itself (1.21.4+, ViaVersion 5.2.1+).
        int via = ViaSwordBlocking.features(plugin.getServer().getPluginManager().getPlugin("ViaVersion"));
        PredictionChecks modernPrediction = new PredictionChecks(cfg, sink, via);
        modernPrediction.setVia(viaBlocks);
        modernPrediction.setMoveOwner(modernPhase);
        session.register(modernPrediction);
        // CriticalsA, B, D: the release's move threshold, the ticks it may skip (CriticalsChecks).
        session.register(new CriticalsChecks(cfg, sink));
        // WTapA, B, D, E by the release's sprint rules (a stop without a reason is PredictionA's); BlockHitA: a hold is a
        // silence of every packet for a client that skips idle ticks; HitSelectA/B on exact ages.
        session.register(new WTapChecks(cfg, sink));
        session.register(new BlockHitChecks(cfg, sink));
        session.register(new HitSelectChecks(cfg, sink));
        session.context().addAttackListener(checks);
        // KillAuraE and J: an item use counts from the packet that proves it (SureUse), like PredictionA's.
        session.register(new KillAuraChecks(cfg, sink, session.camera(), via));
        session.register(new LagChecks(cfg, sink));
        // WallA to WallE with the release's eye, look and pick border (AttackResult), its outlines of the blocks that
        // are not full cubes (RayShapes, by WallService's view) and its boxes of sneaking players. Only flags.
        session.register(new WallChecks(cfg, sink, session.camera()));
        session.register(new EntityWallChecks(cfg, sink, session.camera(),
                obstacles.view(session)));
        // KnockbackDisplace: A and B where the release aims with the yaw the server knocks back with (up to 1.10),
        // C on every release's mouse; holds counted in the ticks they may span.
        session.register(new KnockbackDisplaceChecks(cfg, sink));
        session.register(new AutoClickerChecks(cfg, sink));
        session.register(new PingSpoofChecks(cfg, sink));
        session.register(new KnockbackOrderChecks(cfg, sink));
        session.register(new AutoBlockChecks(cfg, sink, via));
        // The release's break speeds (BreakSpeed: its tool and hardness rules) and dig order; spans that may hold
        // skipped ticks are counted at their most.
        session.register(new FastBreakChecks(cfg, sink));
        session.register(new AutoToolChecks(cfg, sink));
        session.register(new FastPlaceChecks(cfg, sink));
        // Its click targets are drained by WallService against the world, as a 1.8 client's are.
        session.register(new ScaffoldChecks(cfg, sink));
        // The release's pick (BlockPick, pick border); InteractA drained by WallService.
        session.register(new InteractChecks(cfg, sink, obstacles.view(session)));
        session.register(new TowerChecks(cfg, sink));
        session.register(new NukerChecks(cfg, sink));
        session.register(new BadPacketsChecks(cfg, sink));
        session.register(new PacketOrderChecks(cfg, sink));
        session.register(new InventoryChecks(cfg, sink));
        session.register(new ChestStealerChecks(cfg, sink));
        session.registerAutoPot(new AutoPotChecks(cfg, sink));
        if (Protocols.announcesInventory(session.protocol())) {
            session.register(new RefillChecks(cfg, sink));
        } else {
            // 1.12+ open their own inventory without a packet: the last world action (RefillB) and the keys of
            // 1.21.2+ clients (RefillA, Via on this server) take the C16's place.
            session.register(new ModernRefillChecks(cfg, sink));
        }
        session.register(new FastBowChecks(cfg, sink));
        // Reactions to a bite and the death screen's delay by time (idle and dead 1.9+ clients send no flying
        // packets), the riding jump by the keys ViaVersion repeats.
        session.register(new AutoFishChecks(cfg, sink));
        session.register(new HorseJumpChecks(cfg, sink));
        // The release's fireball flight and pick (Fireballs.setVersion).
        session.register(new AntiFireballChecks(cfg, sink));
        if (Protocols.playerInputPacketId(session.protocol()) >= 0) {
            // 1.21.2+ keys (ViaInputTap, Via on this server; nothing to judge without them): JumpA (NoJumpDelay
            // from the jump key), InventoryWalkC (keys behind a screen) and SprintA (sprint without the forward
            // impulse out of water, drained by WallService, or hungry) as exact version branches.
            session.register(new JumpChecks(cfg, sink));
            session.register(new InventoryWalkChecks(cfg, sink));
            session.register(new SprintChecks(cfg, sink));
        }
    }

    /**
     * NoFall: a fall with a GroundSpoofA failure owes the damage 1.8.9 deals for the real fall, at the predicted landing
     * (main thread, from WallService's drain). Given as fall distance, so the server deals it itself on the next
     * on-ground packet with every vanilla rule (Feather Falling, Jump Boost, slime, the FALL damage event).
     */
    private PredictionChecks.FallDebt fallDebt(Session session) {
        UUID owner = session.context().uuid();
        return (damage, fallen, jumpBoost) -> {
            if (session.versionPending() || !session.fullChecks()
                    || !rules.punishments().mitigate(CheckType.GROUNDSPOOF_A)) {
                return; // a 1.9+ client the proxy named after the join: only flags
            }
            Player player = Bukkit.getPlayer(owner);
            if (player == null || !player.isOnline()) {
                return;
            }
            float distance = damage + 3.0F + jumpBoost;
            if (player.getFallDistance() < distance) {
                player.setFallDistance(distance);
            }
        };
    }

    /** What {@link #attachModern} registers, for the server log. */
    static final String MODERN_CHECKS = "ReachA/B, HitboxA/B, BacktrackE, KillAuraA, F, G, I and M, Aim,"
            + " AutoClicker, PacketOrderA-C, TimerA-C, PhaseA-D, BadPacketsA, B and M, CrystalAuraA, AnchorAuraA,"
            + " AutoTotemA, InteractF, RefillA/B and InventoryWalkC";

    /**
     * A modern server ({@code docs/design/multi-server-version.md}): the checks whose rules and facts its bridges have so
     * far. They only flag ({@link Punisher#viaFlagOnly}).
     */
    static void attachModern(Session session, Supplier<CheckConfig> cfg, ViolationSink sink) {
        // Every tick of a 1.21.2+ client is seen (CLIENT_TICK_END), and as long as the server's /tick makes it.
        session.register(new TimerChecks(cfg, sink));
        // A, B and M: pings and teleports answered as every vanilla client answers them.
        session.keep(new BadPacketsChecks(cfg, sink)).addAnswerListeners(session.context());
        if (ModernOutboundBridge.tracksEntities(session.engine().protocol())
                && session.protocol() >= Protocols.V1_20_5 && !session.startedLate()) {
            // Reach and Hitbox with the release's geometry, the server's own reach attribute and every player's pose and
            // scale, on positions as exact as the server sends them. Clients before 1.20.5 (ViaBackwards) know neither
            // attribute: not judged yet, and neither are hits on mobs. A session that began after its player joined
            // (/reload) never saw the reach and scale the server had told the client: not until the next join.
            CombatChecks combat = session.keep(new CombatChecks(cfg, sink));
            session.context().addAttackListener(combat);
            session.context().addTickListener(combat); // releases held reports (CombatChecks.hold)
            // The 1.9+ branches of KillAura and Aim, on the server's own poses, scales, reach and rotations.
            session.register(new KillAuraChecks(cfg, sink, session.camera()));
        }
        if (session.blocks() != null && !session.startedLate()) {
            // Judged by BlockService against the blocks the client sees.
            session.register(new PhaseChecks(cfg, sink));
        }
        // Clicks need no position: right clicks, digs and drops that swing are told apart by their packets.
        session.register(new AutoClickerChecks(cfg, sink));
        // One crosshair pick per tick, the swing of every dig, the slot changes of a tick (D and E are 1.8's).
        session.register(new PacketOrderChecks(cfg, sink));
        // End crystals, respawn anchors and totems by a module's timing: never on 1.8.8, which has none of them.
        if (Protocols.newerThan18(session.protocol())) {
            session.register(new CrystalAuraChecks(cfg, sink));
        }
        if (Math.min(session.engine().protocol(), session.protocol()) >= Protocols.V1_11) {
            session.register(new AutoTotemChecks(cfg, sink));
        }
        if (Math.min(session.engine().protocol(), session.protocol()) >= Protocols.V1_16) {
            session.register(new AnchorAuraChecks(cfg, sink));
        }
        // Clicks on blocks by their exact point, hand and prediction number; O(1) per click.
        if (session.protocol() >= Protocols.V1_11) {
            session.register(new ClickPointChecks(cfg, sink, session.blocks() == null ? null : session.blocks().client()));
        }
        // The own inventory clicked without its screen (AutoTotem, AutoArmor, Refill), however long the module waits: by
        // the keys only a 1.21.2+ client on a server of its age sends, and by its last world action.
        if (Protocols.sendsTickEnd(Math.min(session.engine().protocol(), session.protocol()))) {
            session.register(new ModernRefillChecks(cfg, sink));
            session.register(new InventoryWalkChecks(cfg, sink));
        }
    }

    /**
     * ViaVersion on the proxy: this session was attached as 1.8 and waits for the proxy to name its version
     * ({@link ClientVersions}). If it is 1.9+, the full set stays registered but admits only the checks that follow the
     * release by themselves ({@link LateVersion}, by {@link VersionHold}); these instances then judge Reach, Hitbox,
     * Misplace and BacktrackE with the release's pick, and KillAura and AutoClicker with their 1.9+ branches, as for a
     * client the server's own ViaVersion translates.
     * Network thread, before the first packet.
     */
    void attachLateVia(Session session) {
        AdaptiveStrictness adaptive = session.strictness();
        Supplier<CheckConfig> cfg = adaptive != null ? adaptive::config : rules::config;
        CombatChecks via = session.keepModernCombat(new CombatChecks(cfg, v -> service.judgeHeld(session, v)));
        LateViaCombat route = new LateViaCombat(session::versionMisjudged, via);
        session.context().addAttackListener(route);
        session.context().addTickListener(route);
        session.context().addInteractListener(route);
        // KillAura and AutoClicker as for a client the server's ViaVersion translates (their 1.9+ branches), made
        // only once the client is named 1.9+.
        session.context().addListeners(new LateViaKillAura(session::versionMisjudged,
                () -> new KillAuraChecks(cfg, v -> service.judgeHeld(session, v), session.camera())));
        session.context().addTickListener(LateViaCombat.lazyTicks(session::versionMisjudged,
                () -> new AutoClickerChecks(cfg, v -> service.judgeHeld(session, v))));
        // Refill of a 1.12+ client, whose own inventory opens without a packet; idle for every other.
        session.register(new ModernRefillChecks(cfg, v -> service.onViolation(session, v)));
    }
}
