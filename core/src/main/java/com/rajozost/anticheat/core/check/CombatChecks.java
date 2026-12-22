package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * ReachA-D, HitboxA-D, MisplaceA/B and BacktrackE for one player. Runs on the player's network thread as an
 * {@link AttackListener}. One cheat is reported in one family ({@link CombatAttribution}): the others buffer quietly.
 *
 * <p>All four use {@link AttackResult}, which already holds the most favourable legitimate interpretation of the
 * attack, so a legitimate client fails none of them; any legitimate failure is a model bug, not a threshold to raise.
 * Attacks that could not be evaluated (status other than OK) and attacks while the client may be in spectator mode
 * are skipped without changing buffers; a degraded target (lost updates) only fails ReachB, when even the box of every
 * position the client can show is beyond reach (since 2026-12-20).
 *
 * <h2>Reach or hitbox</h2>
 * A hit whose look ray enters the vanilla box only beyond reach, while the box's nearest point is within reach, is
 * explained equally well by longer reach and by a grown box (Hitboxes): the client ray-traces the grown box against the
 * unchanged 3.0. Only two kinds of hit tell them apart: a nearest point beyond reach needs longer reach (a box grown
 * around the target is never nearer than reach when it is hit within reach), and a ray that misses the box needs a
 * grown box. Such an ambiguous hit therefore goes to ReachA only if the player made a hit that only reach explains
 * within the last {@link #REACH_EVIDENCE_ATTACKS} evaluated attacks, and to HitboxB otherwise. The check it does not
 * go to leaves its buffer unchanged.
 *
 * <h2>Edge hits (HitboxC)</h2>
 * HitboxA/B judge each hit on the union of every legitimate interpretation and forgive growth up to their margin. A
 * Hitboxes cheat with a small value lands most of its outside hits in exactly that slack. HitboxC counts, over time, two
 * kinds of edge hit: growth above its own margin but within the HitboxA/B margin, and a hit within reach only through a
 * look interpretation (yaw source x trig implementation, {@link AttackResult#reachInterpretations}) that the player's
 * own hits in this and the previous {@link #INTERPRETATION_BLOCK} hits have ruled out. A client aims with one fixed
 * interpretation, so a legitimate player's hits always share one; the block lets a client that switches (OptiFine fast
 * math toggled) settle again. All legit traces: 0 edge hits of either kind.
 *
 * <h2>1.9+ clients (ViaVersion)</h2>
 * Every check here judges them on their release's pick ({@link AttackGeometry#setVersion}: border, eye heights, look
 * formula, pick yaw), the hit-point checks on its box and its hit point from inside the box. A client that skips idle
 * ticks is judged with the exact eye and look of 1.8 in a span proven one tick ({@link AttackGeometry#setTickProven}),
 * and with every eye and look such a tick allows otherwise. HitboxC's interpretations are the release's: the yaw source
 * and the trig implementation up to 1.10, the trig implementation alone from 1.11 (it picks with the current yaw).
 *
 * <h2>Modern servers</h2>
 * A hit that the player's keys and last position do not explain waits for the blocks around it ({@link PoseHits}).
 */
public final class CombatChecks implements AttackListener, PlayerContext.InteractListener, PlayerContext.TickListener {

    /** Magnitude at which a failed attack gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT = 0.25D;
    /**
     * How many evaluated attacks a hit that only longer reach explains keeps ambiguous hits attributed to ReachA. Reach
     * cheats in the corpus make such hits about as often as ambiguous ones; a Hitboxes cheat never makes them.
     */
    static final int REACH_EVIDENCE_ATTACKS = 20;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private static final CheckType[] TYPES = {CheckType.REACH_A, CheckType.REACH_B, CheckType.HITBOX_A,
            CheckType.HITBOX_B, CheckType.HITBOX_C, CheckType.BACKTRACK_E, CheckType.REACH_C, CheckType.MISPLACE_A,
            CheckType.MISPLACE_B, CheckType.HITBOX_D, CheckType.REACH_D};
    /** Index into {@link #checks} by {@link CheckType#ordinal()}; -1 for a check this class does not judge. */
    private static final int[] INDEX = new int[CheckType.values().length];

    static {
        Arrays.fill(INDEX, -1);
        for (int i = 0; i < TYPES.length; i++) {
            INDEX[TYPES[i].ordinal()] = i;
        }
    }

    private final SubCheck[] checks = SubCheck.of(TYPES);
    /** Which cheat explains this player's hits, so it alerts in one family ({@link CombatAttribution}). */
    private final CombatAttribution attribution = new CombatAttribution();
    /**
     * True during an attack that neither a block-hit point nor reach or miss evidence names: Hitbox owns it by default,
     * but a reach cheat's first ambiguous hits look the same, so their Hitbox and Misplace reports wait ({@link #hold})
     * and are released to the owner the player's hits have by then (a catching Reach keeps them quiet).
     */
    private boolean undecided;
    private static final int MAX_HELD_REPORTS = 32;
    private final Violation[] heldReports = new Violation[MAX_HELD_REPORTS];
    private final SubCheck[] heldChecks = new SubCheck[MAX_HELD_REPORTS];
    private final long[] heldAt = new long[MAX_HELD_REPORTS];
    private final long[] heldNanos = new long[MAX_HELD_REPORTS];
    /** Longest a report is held, also when no attack follows (a fight's last hits). */
    static final long HOLD_NANOS = 5_000_000_000L;
    /**
     * {@link #evaluatedAttacks} at each family's latest reported failure ({@link CombatAttribution} family index). A
     * report held for an owner that has reported a failure since is held up to twice {@link #HOLD_NANOS}: the owner
     * names the cheat and may be one failure from confirming it.
     */
    private final long[] lastReportAttack = {Long.MIN_VALUE / 2, Long.MIN_VALUE / 2, Long.MIN_VALUE / 2};
    /** Time of the latest client tick; 0 before the first. */
    private long tickNanos;
    private int heldFirst;
    private int heldCount;
    private long evaluatedAttacks;
    /** {@link #evaluatedAttacks} at the latest hit whose nearest point was beyond reach; far in the past if none. */
    private long lastReachOnlyAttack = Long.MIN_VALUE / 2;
    /** {@link #evaluatedAttacks} at the latest miss whose nearest point was within reach; far in the past if none. */
    private long lastMissAttack = Long.MIN_VALUE / 2;
    /** The acknowledged sequence at BacktrackE's last failure ({@link #heldViewShare}). */
    private long heldViewAcked = Long.MIN_VALUE;
    /** {@link AttackResult#heldSerial} at BacktrackE's last failure. */
    private long heldViewSerial = -1L;
    private long heldViewNanos;
    /**
     * One hold is judged again only this long after its last failure, and only while it lasts: a stalled line that
     * trickles gives one failure, a view held through a fight one after the other.
     */
    private static final long HELD_REPEAT_NANOS = 400_000_000L;
    /**
     * The first failure of a hold has this share of its weight: a lost segment now and then is
     * a line's, whatever its length (measured: docs/checks/backtrack-fakelag.md). It gets the rest back when the player
     * turns out to hold answers more often than a line loses segments ({@link AttackResult#heldOften}) within
     * {@link #WITHHELD_NANOS}.
     */
    private static final double STALL_WEIGHT = 0.2D;
    private static final long WITHHELD_NANOS = 60_000_000_000L;
    /** Weight kept back from failures since {@link #withheldNanos} was last more than {@link #WITHHELD_NANOS} ago. */
    private double withheld;
    private long withheldNanos;

    /** Hits within reach per interpretation block of HitboxC (see class comment). */
    static final int INTERPRETATION_BLOCK = 64;
    private static final int ALL_INTERPRETATIONS = (1 << AttackGeometry.INTERPRETATIONS) - 1;
    /** Interpretations every hit within reach of the previous / current block allowed. */
    private int previousInterpretations = ALL_INTERPRETATIONS;
    private int currentInterpretations = ALL_INTERPRETATIONS;
    private int blockHits;

    public CombatChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    /** ReachA/B and HitboxA/B judge hits on mobs too (their 1.8.9 box, {@code MobSizes}); HitboxC only players. */
    @Override
    public boolean acceptsMobs() {
        return true;
    }

    /** 1.13+ hits that wait for the main thread to look for water; made with the first one (network thread). */
    private volatile SwimHits swimHits;

    /** Whether hits wait for {@link #drain}. Any thread. */
    public boolean hasQueued() {
        SwimHits hits = swimHits;
        return hits != null && hits.waiting();
    }

    /**
     * Main thread: whether the attackers of the hits that only a swimming client's eye explains can have been swimming.
     * They are judged on the player's next tick or attack, on its network thread.
     */
    public void drain(MotionView world) {
        SwimHits hits = swimHits;
        if (hits != null) {
            hits.answer(world);
        }
    }

    /** Modern servers: whether {@link #drainBlocks} answers. */
    private boolean asksBlocks;
    /** Hits that wait for the blocks around their player; made with the first one (network thread). */
    private volatile PoseHits poseHits;
    // The client's last tick (network thread).
    private long ackedAtLastTick;

    /** The platform calls {@link #drainBlocks} with this player's blocks. Before the first attack. */
    public void asksBlocks() {
        asksBlocks = true;
    }

    /** Whether hits wait for {@link #drainBlocks}. Any thread. */
    public boolean hasQueuedForBlocks() {
        PoseHits hits = poseHits;
        return hits != null && hits.waiting();
    }

    /** Main thread: what the client's blocks tell of where its eye was in the hits that depend on it ({@link PoseHits}). */
    public void drainBlocks(BlockView blocks) {
        PoseHits hits = poseHits;
        if (hits != null) {
            hits.answer(blocks);
        }
    }

    /** Whether the hit waits for the blocks. */
    private boolean asks(PlayerContext player, AttackResult a) {
        if (!asksBlocks || !PoseHits.doubtful(player, a)) {
            return false;
        }
        TrackedPlayer target = a.mob ? null : player.entities().get(a.targetId);
        if (target == null) {
            return false;
        }
        PoseHits hits = poseHits;
        if (hits == null) {
            poseHits = hits = new PoseHits(player);
        }
        return hits.add(player, a, target, ackedAtLastTick, tickNanos);
    }

    /** Judges the hits {@link #drainBlocks} has answered, in order. */
    private void judgeMeasured(PlayerContext player) {
        PoseHits hits = poseHits;
        if (hits != null) {
            for (AttackResult a = hits.take(); a != null; a = hits.take()) {
                judgeAttack(player, a);
            }
        }
    }

    /** Judges the hits {@link #drain} has answered, in order. */
    private void judgeAnswered(PlayerContext player) {
        SwimHits hits = swimHits;
        if (hits != null) {
            for (AttackResult a = hits.take(); a != null; a = hits.take()) {
                judgeAttack(player, a);
            }
        }
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        judgeAnswered(player);
        if (asks(player, a)) {
            return;
        }
        if (a.swimEye && !a.spectatorPossible && player.modernSelf() == null) {
            SwimHits hits = swimHits;
            if (hits == null) {
                swimHits = hits = new SwimHits();
            }
            if (hits.add(a)) {
                return;
            }
        }
        judgeAttack(player, a);
    }

    private void judgeAttack(PlayerContext player, AttackResult a) {
        if (a.status == AttackResult.Status.HELD && !a.spectatorPossible) {
            // Acknowledgements held back beyond the window (a spawn or a teleport): only the fresh view says what the
            // client can have shown, so only BacktrackE judges.
            CheckConfig cfg = config.get();
            double held = HitValidator.backtrackExcess(a);
            if (held == held) {
                judgeHeldView(player, cfg, held, a);
            }
            return;
        }
        boolean unaimed = a.status == AttackResult.Status.UNAIMED;
        boolean vehicle = a.status == AttackResult.Status.VEHICLE;
        if ((a.status == AttackResult.Status.DEGRADED || unaimed || vehicle) && !a.spectatorPossible) {
            // Lost updates, an attack beyond what a 1.9+ span holds (judged before its tick's rotation is known), or a
            // rider (placed by its vehicle): only ReachB, on the box of every position the client can show. A coarse
            // bound, so a hit within it says nothing and leaves the buffer as it is. NaN: not judged.
            double excess = a.minPointDistance - a.reachLimit;
            CheckConfig cfg = config.get();
            if (excess > cfg.get(CheckType.REACH_B).margin) {
                // Beyond reach on every position: only longer reach explains it, unless a hit point named the cheat.
                judge(player, cfg, CheckType.REACH_B, excess, a, attribution.attackOwner(true), String.format(
                        vehicle ? "nearest point %.3f > %.1f wherever the vehicles put the riders%s"
                                : "nearest point %.3f > %.1f on every position the client can show (%s)",
                        a.minPointDistance, a.reachLimit, vehicle ? "" : unaimed
                                ? "an attack beyond the 16 its span holds, in any direction" : "its view lost updates"));
            }
            return;
        }
        if (a.status != AttackResult.Status.OK || a.spectatorPossible) {
            return;
        }
        evaluatedAttacks++;
        attribution.event();
        CheckConfig cfg = config.get();

        double pointExcess = a.minPointDistance - a.reachLimit;
        if (pointExcess > 0) {
            lastReachOnlyAttack = evaluatedAttacks;
        }
        boolean rayHits = a.minRayDistance != Double.POSITIVE_INFINITY;
        // Ray hits only beyond reach, nearest point within: longer reach or a grown box (see class comment). A recent
        // block-hit point says which; without one, a recent hit only longer reach explains.
        boolean ambiguous = rayHits && a.minRayDistance > a.reachLimit && pointExcess <= 0;
        if (pointExcess > 0) {
            reachOnlyShare += (1.0D - reachOnlyShare) * SHARE_RATE;
        } else if (ambiguous) {
            reachOnlyShare -= reachOnlyShare * SHARE_RATE;
        }
        // A miss with the nearest point within reach: no longer ray explains it.
        if (a.requiredExpansion > cfg.get(CheckType.HITBOX_A).margin && pointExcess <= 0) {
            lastMissAttack = evaluatedAttacks;
        }
        boolean missShown = missShown();
        boolean reachShown = reachShown();
        int exact = attribution.hitPointOwner();
        boolean toReach = exact == CombatAttribution.REACH || exact == CombatAttribution.NONE && reachShown;
        int owner = attribution.attackOwner(reachShown);
        undecided = exact == CombatAttribution.NONE && !reachShown && !missShown;
        releaseHeld(evaluatedAttacks - REACH_EVIDENCE_ATTACKS, tickNanos - HOLD_NANOS, owner, !undecided);
        boolean interpretations = !a.mob;

        // ReachA: only defined when some legitimate ray hits the box; a miss is HitboxA's evidence.
        if (rayHits && !(ambiguous && !toReach)) {
            double excess = a.minRayDistance - a.reachLimit;
            judge(player, cfg, CheckType.REACH_A, excess, a, owner, excess > 0 ? String.format(
                    "ray %.3f > %.1f (vanilla rotation %.3f)", a.minRayDistance, a.reachLimit,
                    a.vanillaRayDistance) : null);
        }

        // HitboxB: judged on hits a ray reaches, unless they are ReachA's; a miss is HitboxA's.
        if (rayHits && !(ambiguous && toReach)) {
            double grow = ambiguous ? a.reachExpansion : 0.0D;
            judge(player, cfg, CheckType.HITBOX_B, grow, a, owner, grow > 0 ? String.format(
                    "hitbox must grow %.3f to be hit within %.1f (ray %.3f, nearest point %.3f)", grow,
                    a.reachLimit, a.minRayDistance, a.minPointDistance) : null);
        }

        judge(player, cfg, CheckType.REACH_B, pointExcess, a, owner, pointExcess > 0 ? String.format(
                "nearest point %.3f > %.1f", a.minPointDistance, a.reachLimit) : null);

        judge(player, cfg, CheckType.HITBOX_A, a.requiredExpansion, a, owner, a.requiredExpansion > 0 ? String.format(
                "hitbox must grow %.3f to be hit (ray %s)", a.requiredExpansion,
                a.minRayDistance == Double.POSITIVE_INFINITY ? "misses" : String.format("%.3f", a.minRayDistance))
                : null);

        // MisplaceB: beyond reach under the player's own aim interpretation (HitboxC's), before this hit narrows it.
        double ownRay = interpretations ? a.rayDistanceWithin(previousInterpretations & currentInterpretations)
                : a.minRayDistance;
        double beyond = rayHits ? Math.max(pointExcess, ownRay - a.reachLimit) : pointExcess;
        judgeMisplace(player, cfg, a, beyond, ownRay, rayHits, owner);

        if (interpretations) {
            judgeEdge(player, cfg, a, rayHits, ambiguous, toReach, owner);
        }

        undecided = false;

        // BacktrackE: a hit that connects only on the client's held-back view of the target.
        if (a.minRayDistance <= a.reachLimit && a.floorNanos >= 0L) {
            double held = HitValidator.backtrackExcess(a);
            // A view that is not held back passes: the stalls of a line must not add up over a whole session (#132).
            judgeHeldView(player, cfg, held == held ? held : 0.0D, a);
        }
    }

    /**
     * One held view alone is what a TCP stall shows (#132): a failure reports nothing until several together reach the
     * threshold. {@code held}: blocks beyond reach on the positions within the window, 0 when the view was not held back.
     */
    private void judgeHeldView(PlayerContext player, CheckConfig cfg, double held, AttackResult a) {
        CheckSettings s = cfg.get(CheckType.BACKTRACK_E);
        SubCheck c = checks[INDEX[CheckType.BACKTRACK_E.ordinal()]];
        if (!fails(cfg, CheckType.BACKTRACK_E, held)) {
            // A client that holds answers more often than a line does shows nothing by the hits in between.
            if (!a.heldOften) {
                c.pass(s);
            }
            return;
        }
        double share = heldViewShare(a);
        if (share == 0.0D) {
            return;
        }
        double full = weight(held);
        double w = share * full;
        if (withheld > 0.0D && a.arrivalNanos - withheldNanos > WITHHELD_NANOS) {
            withheld = 0.0D;
        }
        if (a.heldOften) {
            w += withheld;
            withheld = 0.0D;
        } else if (w < full) {
            withheld += full - w;
            withheldNanos = a.arrivalNanos;
        }
        if (c.buffer() + w < s.threshold) {
            c.failQuietly(s, w);
            return;
        }
        judge(player, cfg, CheckType.BACKTRACK_E, held, a, CombatAttribution.NONE, w / full, heldViewDetail(a));
    }

    /**
     * Share of a failure's weight, 0 for one that tells nothing new: the client has answered nothing since the last
     * failure, or the same stall or hold was judged less than {@link #HELD_REPEAT_NANOS} ago. One downlink TCP stall
     * gives a hit per click on a view exactly as late as a hold's; lost segments come one at a time
     * ({@link #STALL_WEIGHT}), a Backtrack holds in hit after hit or again and again ({@link AttackResult#heldOften}).
     * The hit itself is still refused ({@link HitValidator}).
     */
    private double heldViewShare(AttackResult a) {
        boolean sameHold = a.heldSerial == heldViewSerial;
        long since = a.arrivalNanos - heldViewNanos;
        if (a.ackedSequenceAtArrival == heldViewAcked
                || sameHold && (!a.answersHeld || since < HELD_REPEAT_NANOS)) {
            return 0.0D;
        }
        heldViewAcked = a.ackedSequenceAtArrival;
        heldViewSerial = a.heldSerial;
        heldViewNanos = a.arrivalNanos;
        return sameHold || a.heldOften ? 1.0D : STALL_WEIGHT;
    }

    private static String heldViewDetail(AttackResult a) {
        String on = a.freshRayDistance == Double.POSITIVE_INFINITY ? "misses"
                : String.format("ray %.3f", a.freshRayDistance);
        double window = a.windowNanos / 1e6;
        double floor = a.floorNanos / 1e6;
        if (a.status == AttackResult.Status.HELD) {
            return String.format("hit with its answers held %.0fms over the %.0fms floor (window +%.0fms, %s not "
                            + "answered): %s on the target's positions within the window",
                    a.heldNanos / 1e6, floor, window, a.mob ? "a mob's spawn or a teleport" : "a spawn or a teleport", on);
        }
        return a.answersHeld ? String.format("hit where the target was %.0fms+ ago: view held %.0fms over the %.0fms "
                        + "floor (window +%.0fms), ray %.3f on the held view, %s on its positions within the window",
                window + floor, a.heldNanos / 1e6, floor, window, a.minRayDistance, on)
                : String.format("hit on a view held beyond the window (+%.0fms over the %.0fms floor), answered just "
                        + "before it: ray %.3f on that view, %s on the target's positions within the window",
                window, floor, a.minRayDistance, on);
    }

    /** A recent miss whose nearest point was within reach: no longer ray explains it. */
    private boolean missShown() {
        return evaluatedAttacks - lastMissAttack <= REACH_EVIDENCE_ATTACKS;
    }

    /**
     * Reach keeps the ambiguous hits while a hit only it explains is recent, or while it is catching the cheat, makes
     * such hits often ({@link #REACH_ONLY_SHARE} of its long ones) and no miss says otherwise. A reach cheat's
     * reach-only hits come in bursts at the edge of its range (Vape 3.25: more than its ambiguous ones); a grown box
     * makes them only on its corners, a few of its long hits.
     */
    private boolean reachShown() {
        return evaluatedAttacks - lastReachOnlyAttack <= REACH_EVIDENCE_ATTACKS
                || attribution.catching(CombatAttribution.REACH) && reachOnlyShare >= REACH_ONLY_SHARE && !missShown();
    }

    /** Smoothing of {@link #reachOnlyShare}: about the last 16 long hits. */
    private static final double SHARE_RATE = 1.0D / 16.0D;
    /** Share of reach-only hits among the long ones from which Reach keeps the ambiguous ones while catching. */
    static final double REACH_ONLY_SHARE = 0.15D;
    /** Moving share of hits only longer reach explains among those beyond reach (reach-only or ambiguous). */
    private double reachOnlyShare;

    /**
     * Judges hits the main thread has answered and releases reports held for {@link #HOLD_NANOS}, so a fight's last hits
     * are reported when no attack follows.
     */
    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        tickNanos = nanos;
        ackedAtLastTick = player.latency().ackedSequence();
        judgeAnswered(player);
        judgeMeasured(player);
        if (heldCount > 0 && nanos - heldNanos[heldFirst] >= HOLD_NANOS) {
            releaseHeld(Long.MIN_VALUE, nanos - HOLD_NANOS, attribution.attackOwner(reachShown()), false);
        }
    }

    /**
     * HitboxC: one edge hit adds 1 to the buffer, any other hit takes {@code decay} off. The buffer, not a fixed
     * window, keeps rare edge hits from adding up over a long session.
     */
    private void judgeEdge(PlayerContext player, CheckConfig cfg, AttackResult a, boolean rayHits, boolean ambiguous,
                           boolean reachShown, int hitOwner) {
        String detail = null;
        double magnitude = 0.0D;
        int mask = a.reachInterpretations;
        if (mask != 0) {
            int allowed = previousInterpretations & currentInterpretations;
            if ((mask & allowed) == 0) {
                detail = String.format("hit within reach only by an aim interpretation the player's hits ruled out "
                        + "(hit %s, player %s)", Integer.toHexString(mask), Integer.toHexString(allowed));
            }
            if ((mask & currentInterpretations) != 0) {
                currentInterpretations &= mask;
            }
            if (++blockHits >= INTERPRETATION_BLOCK) {
                previousInterpretations = currentInterpretations;
                currentInterpretations = ALL_INTERPRETATIONS;
                blockHits = 0;
            }
        } else {
            // Growth HitboxA/B forgive: the miss (HitboxA) or the ambiguous long ray they give to HitboxB.
            CheckType owner = !rayHits ? CheckType.HITBOX_A : ambiguous && !reachShown ? CheckType.HITBOX_B : null;
            double grow = owner == CheckType.HITBOX_A ? a.requiredExpansion
                    : owner == CheckType.HITBOX_B ? a.reachExpansion : 0.0D;
            CheckSettings edge = cfg.get(CheckType.HITBOX_C);
            if (owner != null && grow > edge.margin && !(grow > cfg.get(owner).margin)) {
                magnitude = grow;
                detail = String.format("hitbox must grow %.4f to be hit%s, within the %s margin", grow,
                        owner == CheckType.HITBOX_B ? String.format(" within %.1f", a.reachLimit) : "",
                        owner.id());
            }
        }
        CheckSettings s = cfg.get(CheckType.HITBOX_C);
        if (!s.enabled) {
            return;
        }
        SubCheck c = checks[INDEX[CheckType.HITBOX_C.ordinal()]];
        if (detail == null) {
            c.pass(s);
            return;
        }
        fail(player, s, c, hitOwner, 1.0D, magnitude, detail);
    }

    /**
     * MisplaceB: every hit beyond reach under the player's own aim interpretation adds 1, any other hit takes
     * {@code decay} (0.002: three within about 500 hits are confirmed). ReachA, HitboxB and HitboxC each see only their
     * share of these hits and forget them within about 100; a Misplace of a few hundredths of a block makes one only
     * now and then, when the target was really between 3.0 and 3.0 + its shift away.
     */
    private void judgeMisplace(PlayerContext player, CheckConfig cfg, AttackResult a, double beyond, double ownRay,
                               boolean rayHits, int owner) {
        CheckSettings s = cfg.get(CheckType.MISPLACE_B);
        if (!s.enabled) {
            return;
        }
        SubCheck c = checks[INDEX[CheckType.MISPLACE_B.ordinal()]];
        if (!(beyond > s.margin)) {
            c.pass(s);
            return;
        }
        String detail = String.format("%.3f beyond %.1f%s (ray %s under the player's own aim, nearest point %.3f)",
                beyond, a.reachLimit, a.mob ? " on a mob" : "",
                rayHits ? String.format("%.3f", ownRay) : "misses", a.minPointDistance);
        fail(player, s, c, owner, 1.0D, beyond, detail);
    }

    /**
     * MisplaceA, HitboxD, ReachD and ReachC on a right click's hit point: the client's own ray-trace result, relative to
     * where it showed the target. A vanilla client's lies on the vanilla box (grown by the border) around that position
     * and on the click's look ray, both exactly (float precision), within reach. Each cheat breaks exactly one of these,
     * so each point is reported under one name (and names the owner of the player's attacks, {@link CombatAttribution}):
     * <ul>
     *   <li>made up (inside the box off its surface, far off it): KillAuraJ's, none of these;</li>
     *   <li>off every legitimate ray from every legitimate view of the target: the client showed the target elsewhere
     *   (MisplaceA); its distance is the move's, so ReachC leaves it;</li>
     *   <li>outside the vanilla box on a ray: a box moved towards the attacker (ReachD, box-moving reach) or a grown one
     *   (HitboxD). Only a grown box puts a point beside, above or below the box where no move towards the attacker
     *   reaches; one such point keeps the player's next {@link CombatAttribution#GROWTH_EVIDENCE_HIT_POINTS} outside
     *   points with HitboxD;</li>
     *   <li>on the box and a ray but beyond reach: a longer ray (ReachC).</li>
     * </ul>
     * 1.8 and 1.9+ clients, each on its release's pick box ({@link com.rajozost.anticheat.core.combat.HitPointResult#border},
     * {@code height}); the 1.7 protocol has no hit point. A 1.13+ client whose eye was inside the box sends the eye
     * ({@code Protocols.hitPointAtEyeInside}), a point inside the box off its surface: not judged, as a made-up one. A
     * click that could not be judged geometrically is judged by ReachC alone, on its distance at arrival.
     */
    @Override
    public void onHitPoint(PlayerContext player, com.rajozost.anticheat.core.combat.HitPointResult r) {
        if (r.status != AttackResult.Status.OK || r.spectatorPossible) {
            judgeReachC(player, r.arrivalReachExcess, true, r.targetId);
            return;
        }
        if (AttackGeometry.hitPointMadeUp(r.hitX, r.hitY, r.hitZ, r.border, r.height)) {
            return; // KillAuraJ
        }
        judgedHitPoints++;
        attribution.event();
        CheckConfig cfg = config.get();
        boolean offRay = r.rayResidual > cfg.get(CheckType.MISPLACE_A).margin;
        boolean outside = r.outsideBox > 0.0D;
        // Outside the box: grown or moved (CombatAttribution.outsidePoint). Off every ray the line to the hit point is
        // not the client's, so no move explains it.
        int box = outside ? attribution.outsidePoint(r.outsideBox, AttackGeometry.outsideAxis(r.hitX, r.hitY, r.hitZ,
                r.border, r.height), !offRay && r.movedBox != Double.POSITIVE_INFINITY)
                : CombatAttribution.NONE;
        judgeHitPoint(player, cfg, CheckType.HITBOX_D, box != CombatAttribution.REACH ? r.outsideBox : 0.0D,
                box == CombatAttribution.NONE, r, String.format(
                "block-hit point %.4f outside the vanilla hitbox (%.4f, %.4f, %.4f)%s", r.outsideBox, r.hitX, r.hitY,
                r.hitZ, r.movedBox == Double.POSITIVE_INFINITY ? ", where only a bigger box reaches"
                        : ", the player's hit points showed a bigger box"));
        judgeHitPoint(player, cfg, CheckType.REACH_D, box != CombatAttribution.HITBOX ? r.outsideBox : 0.0D,
                box == CombatAttribution.NONE, r, String.format(
                "block-hit point %.4f outside the vanilla hitbox (%.4f, %.4f, %.4f), on the box moved %.3f towards the"
                        + " player", r.outsideBox, r.hitX, r.hitY, r.hitZ, r.movedBox));
        judgeHitPoint(player, cfg, CheckType.MISPLACE_A, r.rayResidual, false, r, String.format(
                "block-hit point %.4f off every look ray to the target%s", r.rayResidual,
                r.attackerPositionApproximate ? " (eye within 0.03)" : ""));
        if (!offRay) {
            judgeReachC(player, r.arrivalReachExcess, true, r.targetId);
        }
        // The owner: a moved target, a grown box, else reach (a box moved closer, a longer ray, or a clean click whose
        // box and position were vanilla). An outside point not yet told grown or moved names none.
        int family = offRay ? CombatAttribution.MISPLACE : outside ? box : CombatAttribution.REACH;
        if (family == CombatAttribution.NONE) {
            return;
        }
        attribution.hitPoint(family, outside);
        releaseHeld(evaluatedAttacks - REACH_EVIDENCE_ATTACKS, tickNanos - HOLD_NANOS, family, true);
    }

    /** One of MisplaceA, HitboxD, ReachD on a hit point; {@code quiet}: a failure is buffered, not reported. */
    private void judgeHitPoint(PlayerContext player, CheckConfig cfg, CheckType type, double magnitude, boolean quiet,
                               com.rajozost.anticheat.core.combat.HitPointResult r, String detail) {
        CheckSettings s = cfg.get(type);
        if (!s.enabled) {
            return;
        }
        SubCheck c = checks[INDEX[type.ordinal()]];
        if (!(magnitude > s.margin)) {
            c.pass(s);
            return;
        }
        double weight = 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT);
        if (quiet) {
            c.failQuietly(s, weight);
            return;
        }
        c.failWeighted(player, s, sink, weight, magnitude, detail);
        reported(CombatAttribution.family(type));
        if (c.buffer() >= s.threshold) {
            attribution.confirmed(CombatAttribution.family(type));
        }
    }

    private long judgedHitPoints;

    /** Right clicks on players with a hit point that MisplaceA, HitboxD and ReachD judged. */
    public long judgedHitPoints() {
        return judgedHitPoints;
    }

    /** Entity of the latest INTERACT_AT and its packet number, so the INTERACT of the same click is not judged twice. */
    private int lastAtEntity = -1;
    private long judgedRightClicks;
    private long lastAtPacket = Long.MIN_VALUE;

    /**
     * ReachC: a right click on an entity (aura AutoBlock "interact") beyond the entity reach. The client's mouse-over
     * finds the entity only within 3.0 (6.0 in creative) of the eye, and INTERACT_AT carries the hit point on its ray,
     * so the distance is exact; the server itself accepts right clicks up to 6 blocks. A hit point on a player that is
     * queued for its geometry is judged with it ({@link #onHitPoint}), on its distance at arrival.
     */
    @Override
    public void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z) {
        long packet = player.clientPackets();
        boolean pairedInteract = !at && entityId == lastAtEntity && packet == lastAtPacket + 1;
        lastAtEntity = at ? entityId : -1;
        lastAtPacket = packet;
        if (pairedInteract || player.lastInteractQueued()) {
            return; // the second packet of a judged click, or judged with its hit point
        }
        judgeReachC(player, player.lastInteractExcess(), at, entityId);
    }

    private void judgeReachC(PlayerContext player, double excess, boolean at, int entityId) {
        if (excess != excess) {
            return; // not judgeable
        }
        CheckSettings s = config.get().get(CheckType.REACH_C);
        if (!s.enabled) {
            return;
        }
        SubCheck c = checks[INDEX[CheckType.REACH_C.ordinal()]];
        judgedRightClicks++;
        if (!(excess > s.margin)) {
            c.pass(s);
            return;
        }
        com.rajozost.anticheat.core.tracking.TrackedPlayer mob = player.mobs().get(entityId);
        String detail = String.format("right click %.3f beyond reach (%s)%s", excess,
                at ? "hit point" : "INTERACT without hit point",
                mob == null ? "" : " on a " + MobSizes.name(mob.mobType()));
        c.failWeighted(player, s, sink, weight(excess), excess, detail);
        reported(CombatAttribution.REACH);
        if (c.buffer() >= s.threshold) {
            attribution.confirmed(CombatAttribution.REACH);
        }
    }

    /** A Reach or Hitbox alert names Backtrack too when the client's view was held back at least this long. */
    static final long HELD_NOTE_NANOS = 50_000_000L;

    /** True if {@link #judge} fails this magnitude: its detail is built only then (a held stall clicks often). */
    private static boolean fails(CheckConfig cfg, CheckType type, double magnitude) {
        CheckSettings s = cfg.get(type);
        return s.enabled && magnitude > s.margin;
    }

    /** A failure's buffer weight: 1 at the margin, 2 from {@link #FULL_WEIGHT_AT} beyond it. */
    private static double weight(double magnitude) {
        return 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT);
    }

    private void judge(PlayerContext player, CheckConfig cfg, CheckType type, double magnitude, AttackResult a,
                       int owner, String detail) {
        judge(player, cfg, type, magnitude, a, owner, 1.0D, detail);
    }

    /** {@code share}: of the full weight ({@link #STALL_WEIGHT}). */
    private void judge(PlayerContext player, CheckConfig cfg, CheckType type, double magnitude, AttackResult a,
                       int owner, double share, String detail) {
        CheckSettings s = cfg.get(type);
        if (!s.enabled) {
            return;
        }
        SubCheck c = checks[INDEX[type.ordinal()]];
        if (!(magnitude > s.margin)) {
            c.pass(s);
            return;
        }
        if (detail != null && type != CheckType.BACKTRACK_E && a.heldNanos >= HELD_NOTE_NANOS) {
            // Reach with Backtrack: the client's view of the target was held back when it hit (the owner 2026-11-18).
            detail += a.freshRayDistance == a.freshRayDistance
                    ? String.format(" + Backtrack: view held %.0fms, ray %s on the target's fresh position",
                    a.heldNanos / 1e6, a.freshRayDistance == Double.POSITIVE_INFINITY ? "misses"
                            : String.format("%.3f", a.freshRayDistance))
                    : String.format(" + Backtrack: view held %.0fms", a.heldNanos / 1e6);
        }
        if (detail != null && a.mob) {
            com.rajozost.anticheat.core.tracking.TrackedPlayer mob = player.mobs().get(a.targetId);
            detail += " on a " + MobSizes.name(mob == null ? -1 : mob.mobType());
        }
        double weight = share * weight(magnitude);
        // Every failed attack is reported (owner requirement: each reach hit is shown) under the name of the cheat that
        // explains it; only confirmed ones count as violations for punishment.
        fail(player, s, c, owner, weight, magnitude, detail);
    }

    /**
     * Reports a failure, buffers it quietly while the family that owns the hit ({@link CombatAttribution}) is catching
     * the cheat under its own name, or holds its report ({@link #hold}).
     */
    private void fail(PlayerContext player, CheckSettings s, SubCheck c, int owner, double weight, double magnitude,
                      String detail) {
        int verdict = attribution.verdict(c.type, owner);
        if (verdict == CombatAttribution.QUIET) {
            c.failQuietly(s, weight);
            return;
        }
        int family = CombatAttribution.family(c.type);
        if (verdict == CombatAttribution.HOLD || undecided && c.type != CheckType.HITBOX_A
                && (family == CombatAttribution.HITBOX || family == CombatAttribution.MISPLACE)) {
            hold(c, c.failDeferred(player, s, weight, magnitude, detail), owner);
            return;
        }
        c.failWeighted(player, s, sink, weight, magnitude, detail);
        reported(family);
        if (c.buffer() >= s.threshold) {
            attribution.confirmed(family);
        }
    }

    private void reported(int family) {
        if (family != CombatAttribution.NONE) {
            lastReportAttack[family] = evaluatedAttacks;
        }
    }

    /**
     * Holds a failure's report (buffer already updated) for up to {@link #REACH_EVIDENCE_ATTACKS} evaluated attacks or
     * {@link #HOLD_NANOS}: the owner of the player's hits may still be told ({@link #undecided}) or start catching the
     * cheat itself.
     */
    private void hold(SubCheck c, Violation v, int owner) {
        if (heldCount == MAX_HELD_REPORTS) {
            releaseHeld(heldAt[heldFirst], Long.MIN_VALUE, owner, false); // full: the oldest goes out now
        }
        int i = (heldFirst + heldCount++) % MAX_HELD_REPORTS;
        heldChecks[i] = c;
        heldReports[i] = v;
        heldAt[i] = evaluatedAttacks;
        heldNanos[i] = tickNanos;
    }

    /**
     * Releases held failures, oldest first: those of attacks up to {@code throughAttack} or held up to
     * {@code throughNanos}, and before them, when the owner is {@code decided}, those it leaves to their own name. A
     * released failure the owner now catches stays buffered only; any other is reported. One due by time alone stays
     * held while the owner, which has reported a failure since, is not yet catching (up to twice
     * {@link #HOLD_NANOS}): the owner's next confirmation keeps it quiet, so one cheat still alerts in one family.
     */
    private void releaseHeld(long throughAttack, long throughNanos, int owner, boolean decided) {
        int n = heldCount;
        int kept = 0;
        int k = 0;
        for (; k < n; k++) {
            int i = (heldFirst + k) % MAX_HELD_REPORTS;
            Violation v = heldReports[i];
            int verdict = attribution.verdict(v.check, owner);
            boolean dueByAttacks = heldAt[i] <= throughAttack;
            boolean released = decided && verdict == CombatAttribution.REPORT;
            if (!dueByAttacks && heldNanos[i] > throughNanos && !released) {
                break; // this one and the later ones wait
            }
            if (!dueByAttacks && !released && verdict == CombatAttribution.HOLD
                    && lastReportAttack[owner] >= heldAt[i] && heldNanos[i] > throughNanos - HOLD_NANOS) {
                moveHeld(i, (heldFirst + kept++) % MAX_HELD_REPORTS); // the owner is naming this cheat (see above)
                continue;
            }
            if (verdict == CombatAttribution.QUIET) {
                heldChecks[i].drop(v);
            } else {
                heldChecks[i].report(sink, v);
                reported(CombatAttribution.family(v.check));
                if (v.confirmed) {
                    attribution.confirmed(CombatAttribution.family(v.check));
                }
            }
            heldReports[i] = null;
            heldChecks[i] = null;
        }
        // The ones not looked at close up behind those kept, in order.
        for (; k < n; k++) {
            moveHeld((heldFirst + k) % MAX_HELD_REPORTS, (heldFirst + kept++) % MAX_HELD_REPORTS);
        }
        heldCount = kept;
    }

    /** Moves a held report from slot {@code from} to the free or equal slot {@code to}. */
    private void moveHeld(int from, int to) {
        if (from == to) {
            return;
        }
        heldReports[to] = heldReports[from];
        heldChecks[to] = heldChecks[from];
        heldAt[to] = heldAt[from];
        heldNanos[to] = heldNanos[from];
        heldReports[from] = null;
        heldChecks[from] = null;
    }

    public double buffer(CheckType type) {
        int i = INDEX[type.ordinal()];
        return i < 0 ? 0.0D : checks[i].buffer();
    }

    /** Failed attacks that left the buffer at or above the threshold (confirmed violations). */
    public int violations(CheckType type) {
        int i = INDEX[type.ordinal()];
        return i < 0 ? 0 : checks[i].violations();
    }

    /** Confirmed failures not reported because another family named the cheat ({@link CombatAttribution}). */
    public int quietConfirmations(CheckType type) {
        int i = INDEX[type.ordinal()];
        return i < 0 ? 0 : checks[i].quietConfirmations();
    }

    /** Failures whose report waits for the owner of the player's hits ({@link #hold}). */
    public int heldReports() {
        return heldCount;
    }

    /** Attacks that failed this check, whether or not they raised a violation. */
    public long failedAttacks(CheckType type) {
        int i = INDEX[type.ordinal()];
        return i < 0 ? 0L : checks[i].failures();
    }

    /** Right clicks on entities ReachC judged. */
    public long judgedRightClicks() {
        return judgedRightClicks;
    }

    public long evaluatedAttacks() {
        return evaluatedAttacks;
    }
}
