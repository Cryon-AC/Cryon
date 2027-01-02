package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.rating.CheckProfile.Tier;

/**
 * What is fixed about one {@link CheckType} besides its texts: the settings it has unless {@code config.yml} says
 * otherwise, what a confirmed violation may do, and what a flag is worth as evidence. A rule only alerts and logs until
 * its entry says more, which it does once legit and cheat play have measured it ({@code docs/checks}).
 */
public final class Rule {

    /** {@link #banWeight}: a confirmed violation is close to proof, four make a ban at the default score. */
    private static final double EXACT = 25.0D;
    /** {@link #banWeight}: statistical or environment-dependent, seven confirmed violations make a ban. */
    private static final double STATISTICAL = 15.0D;

    // ---- settings several rules share; the others have theirs in their entry -----------------------------------

    /**
     * ReachA/B, HitboxA/B: the model is exact (every legitimate interpretation is tried, 0 legit failures on every
     * trace), so a single failure is already strong evidence. Two failed hits confirm (threshold 2.01) and a failure
     * is remembered for about 100 hits (decay 0.01), so small reach (3.03-3.1) that only now and then measures beyond
     * 3.0 is still confirmed. Same as ClaudeConfig.
     */
    static final CheckSettings REACH = new CheckSettings(true, true, 2.01D, 0.01D, 0.0D);

    /**
     * Lag checks judge hold episodes, decay per client tick like the timer checks, and margin is extra milliseconds of
     * hold required. See {@code docs/checks/backtrack-fakelag.md}.
     */
    static final CheckSettings LAG = new CheckSettings(true, true, 2.5D, 0.002D, 0.0D);

    /**
     * Exact protocol facts that pass about 20 times a second (BadPacketsA every transaction answer, C, E, F and K
     * every tick, V every look). A failure is remembered: two within ~150 s confirm (0.05 forgot one after 1.5 s).
     */
    static final CheckSettings EXACT_TICK = new CheckSettings(true, true, 2.5D, 0.0005D, 0.0D);

    /**
     * PhaseA and PhaseB: the client's own movement can never enter a full cube it was not in, so a failure adds {@code
     * PhaseChecks.FAIL_WEIGHT} (2.5) and is confirmed at once (one tick inside a wall is enough to pass it). margin
     * (PhaseA) is blocks of depth that still pass. See {@code docs/checks/phase.md}.
     */
    static final CheckSettings PHASE = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);

    /**
     * GroundSpoofA/B: exact (the position matched, the on-ground did not): a failure adds 2, a judged tick takes 0.002
     * off; confirmed at 2.5, so the second failure within about a minute of judged ticks. margin: blocks beyond the
     * tolerance a tick with the client's on-ground may end and still pass. See {@code docs/checks/groundspoof.md}.
     */
    static final CheckSettings GROUNDSPOOF = new CheckSettings(true, true, 2.5D, 0.002D, 0.0D);

    /**
     * AntiFireballA/B: exact, a failure weighs 2; A's margin is box growth in blocks (Reach's geometry, no slack).
     */
    static final CheckSettings ANTIFIREBALL = new CheckSettings(true, true, 2.5D, 0.25D, 0.0D);

    /**
     * PacketOrderA/B: exact, a failure weighs 2 so the second within a few judged ticks is confirmed.
     */
    static final CheckSettings PACKETORDER = new CheckSettings(true, true, 3.5D, 0.05D, 0.0D);

    /**
     * AutoBlockC: exact (0 failures on every legit trace), a failure weighs 2. In a crit fight most blocks end with the
     * server's own slot packet and prove nothing, so a failure is remembered: two within 300 attacks are confirmed.
     */
    static final CheckSettings USE_ATTACK = new CheckSettings(true, true, 2.5D, 0.005D, 0.0D);

    /**
     * AutoBlockA/B: exact, a failure weighs 2, remembered as AutoBlockC's: two within 100 judged clicks are confirmed.
     */
    static final CheckSettings AUTOBLOCK = new CheckSettings(true, true, 3.5D, 0.005D, 0.0D);

    /**
     * MisplaceA, HitboxD and ReachD: exact per right click (the hit point is the client's own, a float), margin in
     * blocks; the second failure within about 100 right clicks is confirmed.
     */
    static final CheckSettings HIT_POINT = new CheckSettings(true, true, 2.01D, 0.01D, 0.0D);

    /**
     * VehicleA-B: exact physics; a failure weighs 2, the third within half a minute is confirmed. margin = blocks per
     * tick.
     */
    static final CheckSettings VEHICLE = new CheckSettings(true, true, 5.0D, 0.005D, 0.001D);

    /**
     * AimQ, AimR, CrystalAuraA, AnchorAuraA, AutoTotemA, AutoToolC, AutoToolD, ChestStealerD, RefillC-E, AutoPotD: a
     * failure (weight 2) is {@link Evidence} no hand has; two confirm.
     */
    static final CheckSettings EVIDENCE = new CheckSettings(true, true, 3.0D, 1.0D, 0.0D);

    public final CheckSettings settings;
    /** How far the rule is proven on real traces; {@link Tier#TEST} for a new one. */
    public final Tier tier;
    /**
     * The magnitude at which the rule's own buffer gives a failure full weight (its {@code FULL_WEIGHT_AT}); 0 for
     * pattern and protocol rules, where the magnitude is not a distance beyond a limit.
     */
    public final double clearAt;
    /** Lag or packet loss alone can make it fail. */
    public final boolean lagSensitive;
    /** Sets back, cancels hits or drops the packet. */
    public final boolean mitigates;
    /** What {@link #mitigates} does; {@link Mitigation#HITS} unless the rule says another. */
    public final Mitigation mitigation;
    /** Counts towards an auto-ban. */
    public final boolean bans;
    /** Points per confirmed violation in the advanced ban mode; 0 also leaves it out of the simple mode. */
    public final double banWeight;

    private Rule(CheckSettings settings, Tier tier, double clearAt, boolean lagSensitive, boolean mitigates,
                 Mitigation mitigation, boolean bans, double banWeight) {
        this.settings = settings;
        this.tier = tier;
        this.clearAt = clearAt;
        this.lagSensitive = lagSensitive;
        this.mitigates = mitigates;
        this.mitigation = mitigation;
        this.bans = bans;
        this.banWeight = banWeight;
    }

    static Rule of(CheckSettings settings) {
        return new Rule(settings, Tier.TEST, 0.0D, false, false, Mitigation.HITS, false, 0.0D);
    }

    /** See {@link CheckSettings} for the three values. */
    static Rule of(double threshold, double decay, double margin) {
        return of(new CheckSettings(true, true, threshold, decay, margin));
    }

    /** {@link CheckSettings#DEFAULT}. */
    static Rule standard() {
        return of(CheckSettings.DEFAULT);
    }

    /** Writes to {@code violations.log}, without an alert. */
    Rule logOnly() {
        return with(settings.withAlerts(false));
    }

    Rule off() {
        return with(settings.withEnabled(false).withAlerts(false));
    }

    private Rule with(CheckSettings value) {
        return new Rule(value, tier, clearAt, lagSensitive, mitigates, mitigation, bans, banWeight);
    }

    /** {@link Tier#PROOF}. */
    Rule proof() {
        return new Rule(settings, Tier.PROOF, clearAt, lagSensitive, mitigates, mitigation, bans, banWeight);
    }

    /** {@link Tier#VALIDATED}. */
    Rule validated() {
        return new Rule(settings, Tier.VALIDATED, clearAt, lagSensitive, mitigates, mitigation, bans, banWeight);
    }

    Rule clearAt(double magnitude) {
        return new Rule(settings, tier, magnitude, lagSensitive, mitigates, mitigation, bans, banWeight);
    }

    /**
     * For a rule a connection that stalls or bursts can make fail without a cheat. The others either do not depend on
     * timing or prove the connection worked while the packets were held (BlinkB/D, FakeLagC).
     */
    Rule lagSensitive() {
        return new Rule(settings, tier, clearAt, true, mitigates, mitigation, bans, banWeight);
    }

    Rule mitigates() {
        return new Rule(settings, tier, clearAt, lagSensitive, true, mitigation, bans, banWeight);
    }

    /** {@link Mitigation#SETBACK}. */
    Rule setsBack() {
        return with(Mitigation.SETBACK);
    }

    /** {@link Mitigation#FALL_DAMAGE}. */
    Rule dealsFallDamage() {
        return with(Mitigation.FALL_DAMAGE);
    }

    /** {@link Mitigation#NONE}. */
    Rule noMitigation() {
        return with(Mitigation.NONE);
    }

    /** Drops the packet or takes the advantage away as it happens, so a violation has nothing more to do. */
    Rule cancelsItself() {
        return mitigates().noMitigation();
    }

    private Rule with(Mitigation value) {
        return new Rule(settings, tier, clearAt, lagSensitive, mitigates, value, bans, banWeight);
    }

    Rule bans() {
        return new Rule(settings, tier, clearAt, lagSensitive, mitigates, mitigation, true, banWeight);
    }

    /** A {@link #banWeight} of {@link #EXACT}. */
    Rule exact() {
        return new Rule(settings, tier, clearAt, lagSensitive, mitigates, mitigation, bans, EXACT);
    }

    /** A {@link #banWeight} of {@link #STATISTICAL}. */
    Rule statistical() {
        return new Rule(settings, tier, clearAt, lagSensitive, mitigates, mitigation, bans, STATISTICAL);
    }
}
