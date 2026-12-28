package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Mitigation;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.punish.BanRules;
import com.rajozost.anticheat.core.punish.BanTracker;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** What a violation costs the player: a setback, cancelled hits, weaker hits, a ban. */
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
     * moving on; a confirmed one requests a setback ({@link Mitigation#SETBACK}), a confirmed combat check drops the
     * player's attacks for {@code mitigation.cancel-hits-ms} ({@link Mitigation#HITS}). With auto-ban on, the flag goes
     * to the player's {@link BanTracker} (simple: ban-vl per check; advanced: weighted, decaying, combined score),
     * which decides the ban. O(1) without auto-ban, O(checks) with it; no allocation until a ban (and one tracker per
     * player).
     */
    void punish(Session session, Violation v) {
        if (!stops(session)) {
            return;
        }
        Mitigation kind = v.check.rule().mitigation;
        long now = System.nanoTime();
        Punishments p = rules.punishments();
        if (kind == Mitigation.SETBACK && v.setsBack && p.mitigate(v.check)
                || kind == Mitigation.FALL_DAMAGE) {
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
            session.setback.requestBlink(v.check);
        }
        // PredictionA is exact (a legit tick lands within 1E-5; unsure ticks are not judged), so with
        // setback-first-fail every failure sets back, before the cheat gains a second tick, unless the owner gave it
        // a setback-vl of its own. Otherwise from the check's setback-vl-th confirmed violation this session (1 =
        // every one; this one is counted below). A Blink check below its setback-vl sets back neither way.
        if (kind == Mitigation.SETBACK && settings.setback() && !blink && v.setsBack
                && p.setsBack(v.check, v.confirmed, session.penalties.confirmed(v.check), settings.setbackFirstFail())) {
            session.setback.request(v.check);
        }
        if (v.confirmed) {
            if (p.mitigate(v.check) && kind == Mitigation.HITS && settings.cancelHits()) {
                session.penalties.cancelHitsUntil(now + settings.cancelHitsNanos());
            }
            session.penalties.addConfirmed(v.check);
            session.penalties.suspicion.confirmed(v.check, now);
        }
        if (!settings.autoBan() || !mayBan(session.protocol(), v.check) || session.missed.holdsBans(now)) {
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

    /** Families whose flags of a 1.9+ client count towards an auto-ban; the others' version branches are too new. */
    private static final Set<String> NEWER_BANS = new HashSet<>(Arrays.asList(
            "Reach", "Hitbox", "Misplace", "Client", "Crasher"));

    /**
     * Any thread: whether cheating costs this client anything (a setback, cancelled hits, dropped packets) besides the
     * flag. Not on a modern server, not before a proxy has named the version ({@link ClientVersions}), and not for a 1.9+
     * client with {@code mitigation.newer-clients} off.
     */
    boolean stops(Session session) {
        return session.engine().fullPlatform() && !session.versionPending()
                && stops(session.protocol(), settings.stopNewer());
    }

    /**
     * Any thread: whether independent checks confirmed this player lately, so its fights cost it a little
     * ({@link SuspectHits}). Not while Cryon may be wrong about the client for a packet it failed to read.
     */
    boolean suspect(Session session, SuspectRules rules, long now) {
        return rules.enabled && stops(session) && !session.missed.holdsBans(now)
                && session.penalties.suspicion.suspect(now, rules.windowNanos, rules.checks);
    }

    static boolean stops(int protocol, boolean stopNewer) {
        return stopNewer || !Protocols.newerThan18(protocol);
    }

    /** Whether {@code check}'s flags of a client of {@code protocol} count towards an auto-ban. */
    static boolean mayBan(int protocol, CheckType check) {
        return !Protocols.newerThan18(protocol) || NEWER_BANS.contains(check.family());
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
