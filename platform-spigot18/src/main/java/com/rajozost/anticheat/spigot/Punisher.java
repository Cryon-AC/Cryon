package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.punish.BanRules;
import com.rajozost.anticheat.core.punish.BanTracker;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** What a violation costs the player: a setback, cancelled hits, a ban. */
public final class Punisher {

    private final RuleSettings rules;
    private final ServerSettings settings;
    private final BanService bans;
    /** Auto-ban state per player (network threads). */
    private final ConcurrentHashMap<UUID, BanTracker> banTrackers = new ConcurrentHashMap<>();

    Punisher(RuleSettings rules, ServerSettings settings, BanService bans) {
        this.rules = rules;
        this.settings = settings;
        this.bans = bans;
    }

    /**
     * Any thread, for every failed check: a failed movement check that may set back stops the safe position from
     * moving on; a confirmed one requests a setback ({@link Punishments.Kind#SETBACK}), a confirmed combat check
     * drops the player's attacks for {@code mitigation.cancel-hits-ms} ({@link Punishments.Kind#HITS}). With auto-ban on, the flag goes to the
     * player's {@link BanTracker} (simple: ban-vl per check; advanced: weighted, decaying, combined score), which
     * decides the ban. O(1) without auto-ban, O(checks) with it; no allocation until a ban (and one tracker per player).
     */
    void punish(Session session, Violation v) {
        Punishments.Kind kind = Punishments.kind(v.check);
        boolean flagOnly = viaFlagOnly(session, v.check);
        if (flagOnly && !settings.setbackRules().setsBackNewer(kind, session.engine().fullPlatform())) {
            return;
        }
        long now = System.nanoTime();
        Punishments p = rules.punishments();
        if (kind == Punishments.Kind.SETBACK && v.setsBack && p.mitigate(v.check)
                || kind == Punishments.Kind.FALL_DAMAGE) {
            session.setback.markMoveFail(now);
        }
        // Blink: every failure (each one already passed BlinkB's proof or BlinkD's repeated length) sends the player
        // back to where the held stall began, so the blink gains nothing, unless the owner gave the check a
        // setback-vl of its own (then from that confirmed violation). The usual setback would only reach the last
        // safe position, which the burst of held ticks has already moved on to.
        // BlinkG (Blink In) holds the server's packets, not the player's movement: nothing to set back; its confirmed
        // violations cancel hits instead.
        boolean blink = settings.blinkSetback() && v.check.family().equals("Blink") && v.check != CheckType.BLINK_G;
        boolean blinkBack = blink && p.blinkSetsBack(v.check, v.confirmed, session.penalties.confirmed(v.check));
        if (blinkBack) {
            session.setback.requestBlink();
        }
        // PredictionA is exact (a legit tick lands within 1E-5; unsure ticks are not judged), so with
        // setback-first-fail every failure sets back, before the cheat gains a second tick, unless the owner gave it
        // a setback-vl of its own. Otherwise from the check's setback-vl-th confirmed violation this session (1 =
        // every one; this one is counted below). A Blink check below its setback-vl sets back neither way.
        if (kind == Punishments.Kind.SETBACK && settings.setback() && !blink && v.setsBack
                && p.setsBack(v.check, v.confirmed, session.penalties.confirmed(v.check), settings.setbackFirstFail())) {
            session.setback.request(SetbackRules.judgesPlace(v.check));
        }
        if (v.confirmed) {
            if (p.mitigate(v.check) && kind == Punishments.Kind.HITS && settings.cancelHits()) {
                session.penalties.cancelHitsUntil(now + settings.cancelHitsNanos());
            }
            session.penalties.addConfirmed(v.check);
        }
        if (!settings.autoBan() || flagOnly) {
            return;
        }
        BanRules ban = rules.banRules();
        if (!v.confirmed && !(ban.mode == BanRules.Mode.SIMPLE ? ban.countFlags : ban.flagFactor > 0.0D)) {
            return;
        }
        BanTracker tracker = banTrackers.get(v.player);
        if (tracker == null) {
            tracker = banTrackers.computeIfAbsent(v.player, k -> new BanTracker());
        }
        BanTracker.Verdict verdict = tracker.record(v.check, v.confirmed, now, ban);
        if (verdict != null) {
            bans.ban(v, verdict, tracker.bans());
        }
    }

    /** Families that judge 1.9+ clients through version branches ({@link #viaFlagOnly(Session, CheckType)}); Reach and Hitbox are not new. */
    private static final Set<String> VIA_FLAG_ONLY = new java.util.HashSet<>(java.util.Arrays.asList(
            "Timer", "Velocity", "Prediction", "Wall",
            "Backtrack", "FakeLag", "Blink", "TickBase", "PingSpoof", "KnockbackDelay", "KnockbackDisplace",
            "GroundSpoof", "Jump", "Sprint", "Phase",
            "KillAura", "Aim", "AutoClicker", "AutoBlock", "Criticals",
            "WTap", "BlockHit", "HitSelect",
            "Scaffold", "Tower", "FastPlace", "FastBreak", "AutoTool", "Interact", "Nuker",
            "BadPackets", "PacketOrder",
            "AutoFish", "HorseJump", "AntiFireball",
            "InventoryWalk", "ChestStealer", "Refill", "AutoPot", "FastBow",
            "CrystalAura", "AnchorAura", "AutoTotem"));

    /**
     * The families in {@link #VIA_FLAG_ONLY} on a 1.9+ client (ViaVersion, on this server or the proxy) only alert and
     * log: their version branches are new (CLAUDE.md: a new check is flag/log only), so no setback, hit cancel or ban
     * comes from them. {@code mitigation.setback-newer-clients} (off by default) lets the movement checks set back.
     * Nor from any check on a modern server, whatever that switch says.
     */
    static boolean viaFlagOnly(Session session, CheckType check) {
        if (!session.engine().fullPlatform()) {
            return true;
        }
        if (!Protocols.newerThan18(session.protocol())) {
            return false;
        }
        // BacktrackE is judged with the hits (CombatChecks), like Reach and Hitbox.
        return check != CheckType.BACKTRACK_E && viaFlagOnly(check.family());
    }

    /** Whether {@code family} judges 1.9+ clients through version branches, only as flags. */
    public static boolean viaFlagOnly(String family) {
        return VIA_FLAG_ONLY.contains(family);
    }

    /** The auto-ban state of an online or recently flagged player, or null. */
    public BanTracker banTracker(UUID player) {
        return banTrackers.get(player);
    }

    /** The rules changed: every count starts again. */
    void clear() {
        banTrackers.clear();
    }

    /** Drops the trackers of players who stopped flagging; O(recently flagged). */
    void dropIdle(long now) {
        BanRules current = rules.banRules();
        banTrackers.entrySet().removeIf(e -> e.getValue().idle(now, current));
    }
}
