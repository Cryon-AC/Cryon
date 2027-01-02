package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSet;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.Exemptions;
import com.rajozost.anticheat.core.check.LateVersion;
import com.rajozost.anticheat.core.check.LateViaCombat;
import com.rajozost.anticheat.core.check.ModernCheckSet;
import com.rajozost.anticheat.core.check.ModernGates;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.anchoraura.AnchorBaitChecks;
import com.rajozost.anticheat.core.check.autototem.SpareTotemChecks;
import com.rajozost.anticheat.core.check.autototem.TotemBaitChecks;
import com.rajozost.anticheat.core.check.autototem.TotemPopTrial;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.crystalaura.CrystalBaitChecks;
import com.rajozost.anticheat.core.check.client.ClientRules;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.killaura.LateViaKillAura;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.refill.ModernRefillChecks;
import com.rajozost.anticheat.core.rating.CheatRating;
import com.rajozost.anticheat.core.sight.Occluders;
import com.rajozost.anticheat.core.strictness.AdaptiveStrictness;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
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
        session.context().addListeners(session.arrowPath);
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
    static final String MODERN_CHECKS = "ReachA-D, HitboxA, B and D, MisplaceA/B, BacktrackE, WallA-E,"
            + " KillAuraA, E, F, G, I, J, M, O and P, Aim, AutoClicker,"
            + " PacketOrderA-C, F and G, TimerA-C, TickBase, Backtrack, FakeLag, Blink, PingSpoof,"
            + " Criticals, WTap, HitSelect, KnockbackDisplaceC, KnockbackDelayB-E, VelocityE, G and I,"
            + " PhaseA-D, BadPackets, JumpA and B, ClientA-D, G, I and J,"
            + " CrystalAuraA and B, AnchorAuraA, AutoTotemA and B, AutoToolA and C, FastPlaceA-C,"
            + " InteractA, B and D-F, ScaffoldD-F, H and I, NukerA-C, FastBreakA, RefillA-C and F, ChestStealer, InventoryWalkB/C,"
            + " FastBowB, AutoPot, AutoMine, XRayA, AutoFish, AntiFireball,"
            + " VehicleA-C, PredictionA, GroundSpoofA/B, KillAuraH and the rules of the keys (docs/checks/input-rules.md)";

    /** A modern server: the checks of {@link ModernCheckSet}. */
    static void attachModern(Session session, Supplier<CheckConfig> cfg, ViolationSink sink, Supplier<ClientRules> clients,
                             WatchOnly watch, Occluders occluders) {
        // BlockService reads the blocks as the client saw them.
        if (session.blocks() != null && !session.startedLate()) {
            session.context().readsBlocks(session.blocks().client());
        }
        new ModernCheckSet(new ModernCheckSet.Host() {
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
                return occluders;
            }

            @Override
            public Supplier<ClientRules> clientRules() {
                return clients;
            }

            @Override
            public ClientBlocks blocks() {
                return session.blocks() == null ? null : session.blocks().client();
            }

            @Override
            public void addBaits(TotemBaitChecks totems, SpareTotemChecks spares, CrystalBaitChecks crystals,
                                 AnchorBaitChecks anchors) {
                session.register(totems).setTable(session.register(new TotemBait(session, cfg, watch)));
                session.register(spares).setTable(session.register(new SpareTotems(session, cfg, watch)));
                session.register(crystals).setTable(session.register(new CrystalBait(session, cfg, watch)));
                session.register(anchors).setTable(session.register(new AnchorBait(session, cfg, watch)));
            }
        }, gates(session, false), cfg, sink).add(session.protocol());
        session.register(new TotemPopTrial()).setTable(session.keep(new FakePops(session, watch)));
        session.keepModernCombat(session.check(CombatChecks.class));
    }

    /**
     * Which of them judge the session's client. One that began after its player joined ({@code /reload}) never saw the
     * blocks, nor the reach and scale the server had told it.
     */
    private static ModernGates gates(Session session, boolean proxied) {
        boolean whole = !session.startedLate();
        return new ModernGates(session.protocol(), session.engine().protocol(), session.blocks() != null && whole, whole,
                proxied);
    }

    /** A proxy has named the release of a modern server's client: takes out the checks that do not judge it. */
    static void dropModern(Session session) {
        ModernGates gates = gates(session, true);
        session.dropChecks(type -> gates.judges(type == TotemBait.class ? TotemBaitChecks.class
                : type == SpareTotems.class ? SpareTotemChecks.class
                : type == CrystalBait.class ? CrystalBaitChecks.class
                : type == AnchorBait.class ? AnchorBaitChecks.class : type));
        BadPacketsChecks packets = session.check(BadPacketsChecks.class);
        if (packets != null && !gates.answers()) {
            packets.answeredFor();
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
