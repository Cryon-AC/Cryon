package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSet;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.Exemptions;
import com.rajozost.anticheat.core.check.LateVersion;
import com.rajozost.anticheat.core.check.LateViaCombat;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.anchoraura.AnchorAuraChecks;
import com.rajozost.anticheat.core.check.antifireball.AntiFireballChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.automine.AutoMineChecks;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.check.autotool.AutoToolChecks;
import com.rajozost.anticheat.core.check.autotool.WeaponSwapChecks;
import com.rajozost.anticheat.core.check.autototem.AutoTotemChecks;
import com.rajozost.anticheat.core.check.autototem.TotemBaitChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.crystalaura.CrystalBaitChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.client.ClientRules;
import com.rajozost.anticheat.core.check.crystalaura.CrystalAuraChecks;
import com.rajozost.anticheat.core.check.fastbow.FastBowChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.interact.BlockClickChecks;
import com.rajozost.anticheat.core.check.interact.ClickPointChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryTurnChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.killaura.LateViaKillAura;
import com.rajozost.anticheat.core.check.killaura.TriggerTrapChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.jump.JumpChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.refill.ModernRefillChecks;
import com.rajozost.anticheat.core.check.refill.RefillPaceChecks;
import com.rajozost.anticheat.core.check.scaffold.SilentClickChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.rating.CheatRating;
import com.rajozost.anticheat.core.sight.Occluders;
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

    /** Players WallB may not count as cover right now; shared with {@link WallService} or {@link BlockService}, which keep it current. */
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
            attachModern(session, cfg, sink, settings::clientRules, service.watch(), obstacles.view(session));
            session.context().addTickListener(session.setback::trackTick); // where a Blink began
            PredictionChecks prediction = session.check(PredictionChecks.class);
            if (prediction != null) {
                prediction.setFallDebt(fallDebt(session));
            }
            return;
        }
        // Every client, Via-translated ones too: what they are told about others does not depend on the version.
        session.setSpoofNames(settings.shieldInUse().names());
        CheckSet checks = new CheckSet(host(session), cfg, sink);
        checks.everyClient(session.protocol(), session.versionName());
        if (session.fullChecks()) {
            // No check: every sword block ends with the client's own release, so a missing one shows (NoItemRelease).
            session.register(new WornSword(session.user(), settings::swordWearWaits));
            checks.native18();
        } else if (session.protocol() == Protocols.UNKNOWN) {
            // No release's rules to follow: the version branches would take it for 1.8.
            CombatChecks combat = session.keepModernCombat(session.keep(new CombatChecks(cfg, sink)));
            session.context().addTickListener(combat); // releases held reports (CombatReports)
            session.context().addAttackListener(combat);
        } else {
            // The version is the login's here, so this server's ViaVersion translates: its block settings apply.
            checks.via(session.protocol(), viaBlocks,
                    ViaSwordBlocking.features(plugin.getServer().getPluginManager().getPlugin("ViaVersion")));
            session.keepModernCombat(session.check(CombatChecks.class));
        }
    }

    /** What {@link CheckSet} needs of a session. */
    private CheckSet.Host host(Session session) {
        return new CheckSet.Host() {
            @Override
            public void add(Object check) {
                session.register(check);
            }

            @Override
            public CameraWatch camera() {
                return session.camera();
            }

            @Override
            public Occluders occluders() {
                return obstacles.view(session);
            }

            @Override
            public PredictionChecks.FallDebt fallDebt() {
                return CheckRegistry.this.fallDebt(session);
            }

            @Override
            public Supplier<ClientRules> clientRules() {
                return settings::clientRules;
            }

            @Override
            public void lagChecksAdded() {
                session.context().addTickListener(session.setback::trackTick);
            }
        };
    }

    /**
     * NoFall: a fall with a GroundSpoofA failure owes the damage 1.8.9 deals for the real fall, at the predicted landing
     * (main thread, from WallService's drain). Given as fall distance, so the server deals it itself on the next
     * on-ground packet with every vanilla rule (Feather Falling, Jump Boost, slime, the FALL damage event).
     */
    private PredictionChecks.FallDebt fallDebt(Session session) {
        UUID owner = session.context().uuid();
        return (damage, fallen, jumpBoost) -> {
            if (!service.punisher().stops(session) || !rules.punishments().mitigate(CheckType.GROUNDSPOOF_A)) {
                return;
            }
            Player player = Bukkit.getPlayer(owner);
            if (player == null || !player.isOnline()) {
                return;
            }
            float distance = damage + 3.0F + jumpBoost;
            if (player.getFallDistance() < distance && service.watch().allows(WatchOnly.Act.FALL, session)) {
                player.setFallDistance(distance);
            }
        };
    }

    /** What {@link #attachModern} registers, for the server log. */
    static final String MODERN_CHECKS = "ReachA/B, HitboxA/B, BacktrackE, WallA-E,"
            + " KillAuraA, E, F, G, I, J, M, O and P, Aim, AutoClicker,"
            + " PacketOrderA-C, F and G, TimerA-C, TickBase, Backtrack, FakeLag, Blink, PingSpoof,"
            + " Criticals, WTap, HitSelect, KnockbackDisplaceC,"
            + " PhaseA-D, BadPackets, JumpA and B, ClientA, C, D, G and I,"
            + " CrystalAuraA and B, AnchorAuraA, AutoTotemA and B, AutoToolA and C, FastPlaceA-C,"
            + " InteractA and D-F, ScaffoldD, F, H and I, NukerA-C, FastBreakA, RefillA-C, ChestStealer, InventoryWalkB/C,"
            + " FastBowB, AutoPot, AutoMine, AutoFish, AntiFireball,"
            + " PredictionA, GroundSpoofA/B, KillAuraH and the rules of the keys (docs/checks/input-rules.md)";

    /**
     * A modern server ({@code docs/design/multi-server-version.md}): the checks whose rules and facts its bridges have so
     * far.
     */
    static void attachModern(Session session, Supplier<CheckConfig> cfg, ViolationSink sink, Supplier<ClientRules> clients,
                             WatchOnly watch, Occluders occluders) {
        ModernGates gates = new ModernGates(session, false);
        // What the client says of itself: its brand, its channels and its settings.
        session.register(ClientChecks.onModernServer(cfg, clients, sink, session.protocol(), !session.startedLate()));
        // Every tick of a 1.21.2+ client is seen (CLIENT_TICK_END), and as long as the server's /tick makes it.
        session.register(new TimerChecks(cfg, sink));
        // What no vanilla client sends, and what it leaves unanswered.
        BadPacketsChecks packets = session.register(new BadPacketsChecks(cfg, sink));
        if (!gates.tracksEntities()) {
            packets.entitiesUnknown();
        }
        // BlockService reads the blocks as the client saw them.
        if (session.blocks() != null && !session.startedLate()) {
            session.context().readsBlocks(session.blocks().client());
        }
        attachModernFights(session, gates, cfg, sink);
        if (gates.judges(WallChecks.class)) {
            session.register(new WallChecks(cfg, sink, session.camera()));
            session.register(new EntityWallChecks(cfg, sink, session.camera(), occluders)); // hits through players
        }
        if (gates.judges(PhaseChecks.class)) {
            session.register(new PhaseChecks(cfg, sink));
        }
        if (gates.judges(BlockClickChecks.class)) {
            // Every click and dig picked again among the blocks the client had, with the release's own pick.
            session.register(new BlockClickChecks(cfg, sink));
        }
        FastBreakChecks digs = gates.judges(FastBreakChecks.class) ? new FastBreakChecks(cfg, sink) : null;
        if (gates.judges(PredictionChecks.class)) {
            // Every move by the release's own movement code, from what the server told the client: its blocks, motion,
            // effects and attributes, what it wears, and who may push it.
            PredictionChecks prediction = new PredictionChecks(cfg, sink);
            prediction.setMoveOwner(session.check(PhaseChecks.class)); // which judges first, as on 1.8.8
            if (digs != null) {
                digs.setEyes(prediction.eyes(), prediction::ticksReceived);
            }
            session.register(prediction);
        }
        if (digs != null) {
            // Every dig timed by the server's own items and blocks, and the attributes and effects the client had.
            session.register(digs);
        }
        // One block per tick, and the block of the dig that was started; digs at air are BlockClickChecks'.
        if (gates.judges(NukerChecks.class)) {
            session.register(new NukerChecks(cfg, sink));
        }
        // Block after block by software: its look, its turns, and MineBaitService's bait.
        if (gates.judges(AutoMineChecks.class)) {
            session.register(new AutoMineChecks(cfg, sink));
        }
        if (gates.judges(JumpChecks.class)) {
            session.register(new JumpChecks(cfg, sink)); // by the jump key only these clients send
        }
        // Clicks need no position: right clicks, digs and drops that swing are told apart by their packets.
        session.register(new AutoClickerChecks(cfg, sink));
        // One crosshair pick per tick, the swing of every dig, the slot changes of a tick (D and E are 1.8's).
        session.register(new PacketOrderChecks(cfg, sink));
        attachModernItems(session, gates, cfg, sink, watch);
    }

    /** On a modern server: hits by their geometry, their aim and what the client held back for them. */
    private static void attachModernFights(Session session, ModernGates gates, Supplier<CheckConfig> cfg,
                                           ViolationSink sink) {
        if (gates.judges(CombatChecks.class)) {
            // Reach and Hitbox with the release's geometry, the server's own reach attribute and every player's pose and
            // scale, on positions as exact as the server sends them. Clients before 1.20 are not judged yet, and neither
            // are hits on mobs.
            CombatChecks combat = session.keepModernCombat(session.keep(new CombatChecks(cfg, sink)));
            session.context().addAttackListener(combat);
            session.context().addTickListener(combat); // releases held reports (CombatReports)
        }
        if (gates.judges(KillAuraChecks.class)) {
            // The 1.9+ branches of KillAura and Aim, on the server's own poses, scales, reach and rotations.
            KillAuraChecks aura = session.register(new KillAuraChecks(cfg, sink, session.camera()));
            session.register(new TriggerTrapChecks(cfg, sink, aura::triggerEvidence));
        }
        CheckSet.modernFights(session::register, cfg, sink, gates.judges(LagChecks.class));
    }

    /** On a modern server: the player's items, its clicks on blocks and its own inventory. */
    private static void attachModernItems(Session session, ModernGates gates, Supplier<CheckConfig> cfg,
                                          ViolationSink sink, WatchOnly watch) {
        // End crystals, respawn anchors and totems by timing, aim and slots: never on 1.8.8, which has none of them.
        if (gates.judges(CrystalAuraChecks.class)) {
            session.register(new CrystalAuraChecks(cfg, sink));
        }
        if (gates.judges(WeaponSwapChecks.class)) {
            // Mace and attribute swap macros.
            session.register(new WeaponSwapChecks(cfg, sink));
        }
        if (gates.judges(AutoTotemChecks.class)) {
            session.register(new AutoTotemChecks(cfg, sink));
        }
        if (gates.judges(TotemBaitChecks.class)) {
            TotemBaitChecks totems = session.register(new TotemBaitChecks(cfg, sink));
            totems.setTable(session.register(new TotemBait(session, cfg, watch)));
            CrystalBaitChecks crystals = session.register(new CrystalBaitChecks(cfg, sink));
            crystals.setTable(session.register(new CrystalBait(session, cfg, watch)));
        }
        if (gates.judges(AnchorAuraChecks.class)) {
            session.register(new AnchorAuraChecks(cfg, sink));
        }
        // Clicks on blocks by their exact point, hand and prediction number; O(1) per click.
        if (gates.judges(ClickPointChecks.class)) {
            session.register(new ClickPointChecks(cfg, sink, session.blocks() == null ? null : session.blocks().client()));
        }
        // Right clicks faster than a button gives them; the switch to the tool in the tick a dig starts, dig after dig.
        session.register(new FastPlaceChecks(cfg, sink));
        session.register(new AutoToolChecks(cfg, sink));
        // The rod reeled in on the bite's own packet, or on FishBaitService's.
        if (gates.judges(AutoFishChecks.class)) {
            session.register(new AutoFishChecks(cfg, sink));
        }
        // Fireballs hit in the tick they come into reach, or without being looked at.
        if (gates.judges(AntiFireballChecks.class)) {
            session.register(new AntiFireballChecks(cfg, sink));
        }
        // Turned to the clicked block for the click only: anchors, the blocks under crystals and every other.
        session.register(new SilentClickChecks(cfg, sink));
        // The own inventory clicked without its screen (AutoTotem, AutoArmor, Refill), however long the module waits: by
        // the keys only a 1.21.2+ client on a server of its age sends, and by its last world action.
        if (gates.judges(ModernRefillChecks.class)) {
            session.register(new ModernRefillChecks(cfg, sink));
        }
        if (gates.judges(InventoryWalkChecks.class)) {
            session.register(new InventoryWalkChecks(cfg, sink));
        }
        // Walking behind a window is PredictionA's, which knows every surface, wing and current. Turning is not.
        session.register(new InventoryTurnChecks(cfg, sink));
        session.register(new ChestStealerChecks(cfg, sink));
        session.register(new RefillPaceChecks(cfg, sink));
        // The rotation of a throw and a shot against the camera's, and heals timed to the damage.
        session.register(new FastBowChecks(cfg, sink));
        session.register(new AutoPotChecks(cfg, sink));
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
        session.context().addListeners(route);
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
