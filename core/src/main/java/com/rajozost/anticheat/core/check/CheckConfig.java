package com.rajozost.anticheat.core.check;

/** Immutable settings for every check. Replaced as a whole when the configuration changes. */
public final class CheckConfig {

    /**
     * Defaults, measured on the first real corpus (2026-10-20: 1,170 legit hits with zero failed attacks for every
     * check). See {@code docs/checks/}.
     */
    public static final CheckSettings DEFAULT_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);

    /**
     * Timer checks judge every client tick (20 per second) instead of every attack, so decay is per tick and margin is
     * in milliseconds. See {@code docs/checks/timer.md}.
     */
    /**
     * ReachA/B, HitboxA/B: the model is exact (every legitimate interpretation is tried, 0 legit failures on every
     * trace), so a single failure is already strong evidence. Two failed hits confirm (threshold 2.01) and a failure
     * is remembered for about 100 hits (decay 0.01), so small reach (3.03-3.1) that only now and then measures beyond
     * 3.0 is still confirmed. Same as ClaudeConfig.
     */
    public static final CheckSettings REACH_SETTINGS = new CheckSettings(true, true, 2.01D, 0.01D, 0.0D);
    public static final CheckSettings TIMER_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.002D, 50.0D);
    public static final CheckSettings TIMER_B_SETTINGS = new CheckSettings(true, true, 2.5D, 0.002D, 300.0D);
    public static final CheckSettings TIMER_C_SETTINGS = new CheckSettings(true, true, 2.5D, 0.002D, 20.0D);

    /**
     * Lag checks judge hold episodes, decay per client tick like the timer checks, and margin is extra milliseconds of
     * hold required. See {@code docs/checks/backtrack-fakelag.md}.
     */
    public static final CheckSettings LAG_SETTINGS = new CheckSettings(true, true, 2.5D, 0.002D, 0.0D);
    /**
     * Exact protocol facts that pass about 20 times a second (BadPacketsA every transaction answer, C, E, F and K every
     * tick, V every look). A failure is remembered: two within ~150 s confirm (0.05 forgot one after 1.5 s).
     */
    public static final CheckSettings EXACT_TICK_SETTINGS = new CheckSettings(true, true, 2.5D, 0.0005D, 0.0D);
    /**
     * BlinkA: log only (no alert). A 1 s+ stall of the uplink with every tick and answer in the burst is also what TCP
     * retransmission on a lossy connection gives; BlinkB (proven silence) and BlinkC (repeated length) catch the cheats.
     */
    /**
     * BacktrackE: decay per judged (held-back) hit, margin in blocks beyond reach on the positions within the ping
     * window. Log only (no alert) while new: every failed hit is already refused by hit validation, and a legit player
     * on a bad downlink who fights from the first second fails it during their holds (simulator; see backtrack-fakelag.md).
     */
    public static final CheckSettings BACKTRACK_E_SETTINGS = new CheckSettings(true, false, 2.5D, 0.05D, 0.0D);
    /**
     * LagScoreA: a failure adds 1 + how far the score is over 1 (at most 2), so the second confirms unless both are
     * barely over; margin: how far the lag checks' levels together must exceed 1 (one check at its threshold).
     */
    public static final CheckSettings LAGSCORE_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.0D, 0.0D);
    /**
     * ShiftA: a failure is 2+ groups shifted within a minute (weight 2), so the second confirms; decay per judged
     * shift of a single group; margin raises every group's CUSUM limit ({@code h}) above 5 standard deviations.
     */
    public static final CheckSettings SHIFT_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.1D, 0.0D);
    public static final CheckSettings BLINK_A_SETTINGS = new CheckSettings(true, false, 2.5D, 0.002D, 0.0D);

    /**
     * AutoClickerA judges once per second, so decay is per second, and margin is the click-rate cap in clicks per
     * second. See {@code docs/checks/autoclicker.md}.
     */
    public static final CheckSettings AUTOCLICKER_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 22.0D);

    /**
     * AutoClickerB judges every 20 click intervals, so decay is per judgement, and margin is the highest rate of a
     * 2-tick gap after a 2-tick gap, relative to the share of 2-tick gaps, that fails.
     */
    public static final CheckSettings AUTOCLICKER_B_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 0.10D);

    /**
     * AutoClickerC judges every tick, failing at most every 5 ticks: margin is the highest click rate over the last half
     * second that passes (34: 17 clicks; legit corpus at most 14, 16 with a light clicker), and decay is per passed tick.
     */
    public static final CheckSettings AUTOCLICKER_C_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 34.0D);

    /**
     * AutoClickerD judges every 10 click intervals, so decay is per judgement, and margin is the highest share of
     * exactly 1-tick intervals among the last 100 that passes (legit corpus at most 0.80).
     */
    public static final CheckSettings AUTOCLICKER_D_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 0.83D);

    /**
     * AutoClickerE judges every 10 click intervals (decay per judgement). Margin is the most click intervals of the last
     * 100 that may lie outside the two whole ticks around their mean while the step still counts as tight (0: none).
     */
    public static final CheckSettings AUTOCLICKER_E_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 0.0D);

    /**
     * AutoClickerF judges the long-term profile every 50 fast windows (decay per judgement). Margin is the highest share
     * of near-tight windows (at most 2 outliers of 100) that passes once 600 are known (true hands 0.02-0.03).
     */
    public static final CheckSettings AUTOCLICKER_F_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 0.12D);

    /**
     * AutoClickerG judges every 10 click intervals (decay per judgement). Margin is the highest variance (ticks²) of the
     * last 100 intervals above the whole-tick minimum that still counts as steady (legit corpus at least 0.34).
     */
    public static final CheckSettings AUTOCLICKER_G_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 0.15D);

    /**
     * AutoClickerH judges every block of 50 click intervals (decay per block). Margin is the number of blocks in a row
     * with the same bounds that fails (legit corpus at most 4).
     */
    /**
     * AutoClickerI: margin is the longest run of single clicks in consecutive ticks (1-tick intervals) that does not
     * count (legit corpus and archive: two runs of 9 within 20 s, never two of 10). A failure needs a second counted
     * run within 20 s and adds {@code AutoClickerChecks.RUN_FAIL_WEIGHT} (2.5), so it is confirmed at once; decay is per
     * counted run with no other one in the window.
     */
    public static final CheckSettings AUTOCLICKER_I_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 9.0D);

    /**
     * AutoClickerJ judges every 10 click intervals (decay per judgement). Margin is the number of shelf-and-cliff
     * judgements in a row from which each one fails (legit corpus and archive: 0; Vape Extra+ 7-21).
     */
    public static final CheckSettings AUTOCLICKER_J_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 4.0D);

    /** AutoToolA: every dig past the streak fails (weight 1), the third confirmed; margin = digs added to the streak. */
    public static final CheckSettings AUTOTOOL_A_SETTINGS = new CheckSettings(true, true, 2.5D, 1.0D, 0.0D);
    /** AutoToolB: {@code margin}: hits of the last 16 in a switch's tick from which each further one fails. */
    public static final CheckSettings AUTOTOOL_B_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 14.0D);

    /** FastLadderA: exact bound; a failure weighs up to 2, the second confirmed. margin = blocks per tick forgiven. */
    public static final CheckSettings FASTLADDER_A_SETTINGS = new CheckSettings(true, true, 3.5D, 0.1D, 0.0D);

    public static final CheckSettings AUTOCLICKER_H_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 3.0D);

    /**
     * PhaseA and PhaseB: the client's own movement can never enter a full cube it was not in, so a failure adds
     * {@code PhaseChecks.FAIL_WEIGHT} (2.5) and is confirmed at once (one tick inside a wall is enough to pass it).
     * margin (PhaseA) is blocks of depth that still pass. See {@code docs/checks/phase.md}.
     */
    public static final CheckSettings PHASE_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);

    /**
     * PredictionA: a failure adds 1 plus up to 1 more at an offset of 0.1 beyond the tolerance, a passed tick takes
     * 0.02 off; confirmed at 3 (two plain failures close together). margin: blocks beyond the tolerance that still
     * pass. See {@code docs/checks/prediction.md}.
     */
    public static final CheckSettings PREDICTION_SETTINGS = new CheckSettings(true, true, 3.0D, 0.02D, 0.0D);

    /**
     * JumpA: every jump within 3 ticks past 16 in a row adds 1, a jump that waited on the ground takes 1 off; jumps the
     * delay never touched leave the run alone; confirmed at 3. margin: more such jumps in a row that still pass. See {@code docs/checks/jump.md}.
     */
    public static final CheckSettings JUMP_SETTINGS = new CheckSettings(true, true, 3.0D, 1.0D, 0.0D);

    /**
     * SprintA: exact (a sprinting tick no forward input explains, or sprinting with food 6 or less): a failure adds 1,
     * a passed sprinting tick takes 0.02 off; confirmed at 3. margin: blocks beyond the tolerance the closest forward
     * input may end and still pass. See {@code docs/checks/sprint.md}.
     */
    public static final CheckSettings SPRINT_SETTINGS = new CheckSettings(true, true, 3.0D, 0.02D, 0.0D);

    /**
     * GroundSpoofA/B: exact (the position matched, the on-ground did not): a failure adds 2, a judged tick takes 0.002
     * off; confirmed at 2.5, so the second failure within about a minute of judged ticks. margin: blocks beyond the
     * tolerance a tick with the client's on-ground may end and still pass. See {@code docs/checks/groundspoof.md}.
     */
    public static final CheckSettings GROUNDSPOOF_SETTINGS = new CheckSettings(true, true, 2.5D, 0.002D, 0.0D);

    /**
     * InventoryWalkA judges walking ticks in an open window: margin is the walking ticks a window needs before it
     * fails, decay is per window closed without a failure. See {@code docs/checks/inventory.md}.
     */
    public static final CheckSettings INVENTORY_WALK_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 5.0D);

    /**
     * InventoryWalkB: each turn with a window open adds 2 (the second within a few windows is confirmed); margin is the
     * degrees a turn may have (0: exact, the client sends the same float); decay is per window closed.
     */
    /**
     * PingSpoofC: margin is the milliseconds the game's fastest round trip may exceed the kernel's (one client frame
     * and scheduling); decay is per sample under it. See {@code docs/checks/pingspoof.md}.
     */
    /** PingSpoofD: margin = ms a transaction may wait after the kernel ACK (a 10 fps frame plus uplink jitter). */
    public static final CheckSettings PINGSPOOF_D_SETTINGS = new CheckSettings(true, true, 2.5D, 0.1D, 100.0D);
    public static final CheckSettings PINGSPOOF_C_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 40.0D);
    /** PingSpoofE: margin = ms the fastest game answer may exceed the server-list ping before the join. */
    public static final CheckSettings PINGSPOOF_E_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 60.0D);
    /** PingSpoofF: margin = ms the fastest game answer may exceed the keep-alive answered before JoinGame. */
    public static final CheckSettings PINGSPOOF_F_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 60.0D);
    /**
     * PingSpoofG: margin = ms the fastest transaction answer of 30 s may exceed the fastest keep-alive answer of the
     * same 30 s (legit traces at most 3.7 ms). A passed judgement takes 1 off, so three failures in a row confirm.
     */
    public static final CheckSettings PINGSPOOF_G_SETTINGS = new CheckSettings(true, true, 2.5D, 1.0D, 20.0D);
    /** PingSpoofH: each knockback moved ahead of its answer adds 1.5 (two confirm); one moved in order takes decay off. */
    public static final CheckSettings PINGSPOOF_H_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);

    public static final CheckSettings INVENTORY_WALK_B_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 0.0D);
    /** InventoryWalkC: a failure weighs 1-2 (2 at 0.05 blocks); decay per judged tick; margin = blocks. */
    public static final CheckSettings INVENTORY_WALK_C_SETTINGS = new CheckSettings(true, true, 3.0D, 0.05D, 0.0D);

    /**
     * CriticalsC judges every combat jump once 10 are measured: margin is the share by which the median fall must run
     * slower than real time and than the ground, decay is per passed jump. See {@code docs/checks/criticals.md}.
     */
    public static final CheckSettings CRITICALS_C_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 0.04D);

    /**
     * KeepSprintA judges sprinting hits: decay is per passed hit, margin is the blocks of kept motion beyond the
     * vanilla slowdown that still pass. See {@code docs/checks/keepsprint.md}. KeepSprintB: margin 0 like A since
     * 2026-12-20 (was 0.02): vanilla slows by exactly 0.6, the only tolerance left is the position rounding.
     */
    public static final CheckSettings KEEPSPRINT_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 0.0D);
    public static final CheckSettings KEEPSPRINT_B_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 0.0D);

    /**
     * NoSlowA judges ticks with an item in use: decay is per passed tick, margin is the blocks of input beyond the
     * slowed vanilla input that still pass. 0: the model's float tolerance (0.002) is the only slack; legit traces
     * peak 0.0003 below it. See {@code docs/checks/noslow.md}.
     */
    public static final CheckSettings NOSLOW_A_SETTINGS = new CheckSettings(true, true, 6.0D, 0.25D, 0.0D);
    /** NoSlowB: margin 0 beyond the prediction's tolerance (strict ticks: rounding only). */
    public static final CheckSettings NOSLOW_B_SETTINGS = new CheckSettings(true, true, 6.0D, 0.25D, 0.0D);

    /**
     * KnockbackDelayA judges every knockback whose two neighbouring answers arrived: decay is per knockback that was
     * not held, margin is extra milliseconds of hold required. See {@code docs/checks/knockback-delay.md}.
     */
    public static final CheckSettings KNOCKBACK_DELAY_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 0.0D);

    /** KnockbackDelayB: as KnockbackDelayA, for holds of {@code 15 + margin} ms on 8 of 10 knockbacks. */
    public static final CheckSettings KNOCKBACK_DELAY_B_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 0.0D);

    /**
     * KnockbackDelayC fails a held knockback while that many held ones among the last 100 are less likely than
     * 10^-margin under the connection's own rate of holds; a held one that is not takes decay off.
     */
    public static final CheckSettings KNOCKBACK_DELAY_C_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 6.0D);

    /**
     * KnockbackDelayD fails a knockback whose ticks came late while that many late ones among the last 100 are less
     * likely than 10^-margin under the connection's own rate after its other answers; a late one that is not takes
     * decay off.
     */
    public static final CheckSettings KNOCKBACK_DELAY_D_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 6.0D);

    /**
     * KnockbackDelayE: as KnockbackDelayC, for holds with the client's ticks stopped (frozen holds) against the
     * connection's own rate of them on its other answer pairs.
     */
    public static final CheckSettings KNOCKBACK_DELAY_E_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 6.0D);

    /**
     * KnockbackDisplaceA judges every hit: decay is per passed hit, margin is the smallest flick in degrees that
     * fails. See {@code docs/checks/knockback-displace.md}.
     */
    public static final CheckSettings KNOCKBACK_DISPLACE_A_SETTINGS = new CheckSettings(false, false, 2.5D, 0.05D, 38.0D);

    /**
     * FastBreakA judges every timed break: decay is per break that passed, margin the share faster than vanilla that
     * still passes (0 = exactly vanilla; ticks are counted, not timed, so the model has no jitter to absorb). See
     * {@code docs/checks/fastbreak.md}.
     */
    public static final CheckSettings FASTBREAK_A_SETTINGS = new CheckSettings(true, true, 2.05D, 0.1D, 0.0D);

    /** KnockbackDisplaceB: as KnockbackDisplaceA, for a turned yaw held 2-10 ticks before the hit. */
    public static final CheckSettings KNOCKBACK_DISPLACE_B_SETTINGS = new CheckSettings(false, false, 2.5D, 0.05D, 38.0D);

    /**
     * KnockbackDisplaceC: a returned flick (held up to 10 ticks) whose turns are not whole mouse steps; margin is the
     * smallest flick in degrees. Off with A and B from 2026-11-17 until it was shown live-safe; on again since
     * 2026-12-19: a hand only turns by whole steps (0 failures on every trace). A and B stay off. See
     * {@code docs/checks/knockback-displace.md}.
     */
    public static final CheckSettings KNOCKBACK_DISPLACE_C_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 15.0D);

    /**
     * VelocityE judges every knockback on the ground (decay per knockback without a failure). Margin is the most early
     * jumps per exact jump reset among the last 50 that still fails: 0, since 0.05 flagged a simulated human who
     * jump-resets 60 % exactly once in 300 sessions (Drip Legit: 1 early jump in 46 resets). See
     * {@code docs/checks/velocity.md}.
     */
    public static final CheckSettings VELOCITY_E_SETTINGS = new CheckSettings(true, true, 2.5D, 0.1D, 0.0D);

    /**
     * VelocityF fails a cut knockback only while 5 of the last 20 judged were cut; each one taken exactly takes decay
     * off. Margin is the blocks of unexplained input still accepted per knockback: 0 (the 0.002 float slack is in the
     * check). See {@code docs/checks/velocity.md}.
     */
    public static final CheckSettings VELOCITY_F_SETTINGS = new CheckSettings(true, true, 2.5D, 0.1D, 0.0D);

    /**
     * VelocityH fails a knockback cut in the air ticks after it only while 5 of the last 20 judged were cut; each one
     * followed exactly takes decay off. Margin is the blocks off every key input still accepted: 0 (the 1e-4 float
     * slack is in the check). See {@code docs/checks/velocity.md}.
     */
    public static final CheckSettings VELOCITY_H_SETTINGS = new CheckSettings(true, true, 2.5D, 0.1D, 0.0D);

    /**
     * VelocityG fails a hit in the knockback tick while that many such hits among the last 40 knockbacks are less
     * likely than 10^-margin under the player's own hit rate in the ticks before them; each knockback tick without a
     * hit takes decay off. See {@code docs/checks/velocity.md}.
     */
    public static final CheckSettings VELOCITY_G_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 6.0D);

    /**
     * VelocityI fails a jump in the knockback tick while that many such jumps among the last 100 knockbacks are less
     * likely than 10^-margin under the jump rate in the tick before them (x4, the sharpest anticipation allowed); each
     * knockback tick standing without a jump takes decay off. See {@code docs/checks/velocity.md}.
     */
    public static final CheckSettings VELOCITY_I_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 6.0D);

    /**
     * VelocityJ fails every tick after a knockback whose height (or first air tick after the ground) does not follow
     * from the move before it, as VelocityC; each one that follows takes decay off. Margin is the blocks still accepted
     * beyond the check's own slack (1e-6 for the height, the strongest air input for the first air tick): 0. See
     * {@code docs/checks/velocity.md}.
     */
    public static final CheckSettings VELOCITY_J_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);

    /**
     * SpeedA and SpeedB judge every calm client tick: decay is per passed tick, margin is the blocks beyond the vanilla
     * input (A) or off the key directions (B) that still pass. See {@code docs/checks/speed.md}.
     */
    public static final CheckSettings SPEED_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);
    public static final CheckSettings SPEED_B_SETTINGS = new CheckSettings(true, true, 4.0D, 0.05D, 0.0D);

    /**
     * AutoFishA: a reel-in within a tick of the bite adds 1, a slower one removes {@code decay}; the third fast one in
     * a row is confirmed. See {@code docs/checks/autofish.md}.
     */
    public static final CheckSettings AUTOFISH_A_SETTINGS = new CheckSettings(true, true, 2.5D, 1.0D, 0.0D);
    /**
     * AutoFishB: +1 per bait taken, {@code decay} per bait left alone; three in a row is confirmed. On by default; it
     * writes a fake (silent) bite to the player.
     */
    public static final CheckSettings AUTOFISH_B_SETTINGS = new CheckSettings(true, true, 2.5D, 1.0D, 0.0D);

    /**
     * WTapA: a fast reset while 7 of the last 10 were fast adds 1, a slow reset removes {@code decay}. See
     * {@code docs/checks/wtap.md}.
     */
    public static final CheckSettings WTAP_A_SETTINGS = new CheckSettings(true, true, 2.5D, 1.0D, 0.0D);
    /** WTapB: exact, every repeated sprint action fails (weight 1, threshold 2.5, decay per alternating action). */
    public static final CheckSettings WTAP_B_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);
    /**
     * WTapC: exact, every stop with the forward key down and no 1.8.9 reason fails (weight 1, threshold 2.5: the third
     * is confirmed; decay per judged legit stop). margin 0: the forward key is proven at the strict tolerance.
     */
    public static final CheckSettings WTAP_C_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);
    /**
     * WTapD: margin = locked resets (stop in the hit tick, start no double tap or echo explains) among the last 20 from
     * which each further one fails (weight 1, threshold 2.5, decay 1 per other reset). Legit worst 7 of 20 on every
     * bundled trace. 18 (not lower): with overlapping windows over a long session, a hand locking 27 % of its resets
     * (the highest legit rate, 8 of 30) with lag-1 correlation 0.15 reaches it in 3E-4 of 1,000-reset sessions (about
     * 20 minutes of fighting); 13 would be reached in 42 %. {@code docs/checks/wtap.md}.
     */
    public static final CheckSettings WTAP_D_SETTINGS = new CheckSettings(true, true, 2.5D, 1.0D, 18.0D);
    /**
     * WTapE: margin = judged resets in a row at one delay (1+ ticks) from which each further one fails (weight 1,
     * threshold 2.5, decay 1 per other reset). Longest run on any bundled trace 5; a hand at one delay in 62 % of its
     * resets (the upper bound for the most regular legit hand, 19 of 41) with lag-1 correlation 0.15 runs 40 in 5E-5
     * of 1,000-reset sessions. A 20-reset window cannot do it: a hand at 46 % reaches 18 of 20 in 2-12 % of sessions.
     */
    public static final CheckSettings WTAP_E_SETTINGS = new CheckSettings(true, true, 2.5D, 1.0D, 40.0D);

    /**
     * HitSelectA: margin is the on-time samples (of 20, none early) from which a sample fails; legit maximum 16, so 17
     * (2026-12-20, was 18). A failure
     * adds 1 every 5th sample, a sample that does not hold removes {@code decay}. See {@code docs/checks/hitselect.md}.
     */
    public static final CheckSettings HITSELECT_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 17.0D);

    /** HitSelectB: a fast reaction while 3 of the last 4 were fast adds 1, a slow one removes {@code decay}. */
    public static final CheckSettings HITSELECT_B_SETTINGS = new CheckSettings(true, true, 2.5D, 1.0D, 0.0D);

    /** BlockHitA: one per episode, decay per tick (0.04 a second), the third within about 25 s confirmed. */
    /**
     * KillAuraF: a failure weighs 2, so a second snap within 10 judged turns is confirmed; margin narrows the 0.15 degree
     * landing window.
     */
    public static final CheckSettings KILLAURA_F_SETTINGS = new CheckSettings(true, true, 3.5D, 0.05D, 0.0D);
    /** AimA-E: a failure weighs 2, a pass takes 0.02, so a second failure within 25 passes is confirmed. */
    public static final CheckSettings AIM_SETTINGS = new CheckSettings(true, true, 3.5D, 0.02D, 0.0D);
    /**
     * AimH: a run weighs 2 up to 100 % sensitivity and less with a coarser mouse step, every other judged turn takes
     * 0.01, so three runs within about 200 judged turns are confirmed. A legit hand makes one in 5,000 at 100 %.
     */
    public static final CheckSettings AIM_H_SETTINGS = new CheckSettings(true, true, 4.0D, 0.01D, 0.0D);
    /**
     * AimK judges windows of 24 telling fight turns: a failure weighs 2, a passed window takes 0.01, so a second failed
     * window within 50 passed ones is confirmed (each of the six fixes fills its own windows). Margin is the share of
     * the window on a GCD fix's float that fails (21 of 24; a mouse reaches 13 of 24 in the corpus, and in simulated
     * fights at every slider position more only where its calm turns land there as often and raise the limit).
     */
    public static final CheckSettings AIM_K_SETTINGS = new CheckSettings(true, true, 3.5D, 0.01D, 0.875D);
    /**
     * AimL: margin is the run of fight turns on the one-frame float that fails (300; each turn off it takes 100 off the
     * run; legit at most 22 between attacks, 171-243 in simulated fights at a steady 22 FPS). A failure weighs 2, a turn
     * off the one-frame float takes 0.01: a second failed run within 50 such turns is confirmed.
     */
    public static final CheckSettings AIM_L_SETTINGS = new CheckSettings(true, true, 3.5D, 0.01D, 300.0D);
    /**
     * AimM judges windows of 300 fight ticks: margin is the share minus momentum that fails (0.15; legit at most -0.20).
     * A failure weighs 2, a passed window takes 0.02: a second failed window within 75 passed ones is confirmed.
     */
    public static final CheckSettings AIM_M_SETTINGS = new CheckSettings(true, true, 3.5D, 0.02D, 0.15D);
    /** AimN: entropy drop from the player’s calm acceleration profile, in nats. */
    public static final CheckSettings AIM_N_SETTINGS = new CheckSettings(true, true, 3.5D, 0.1D, 0.10D);
    /**
     * AimP judges windows of 400 fight ticks: margin is the score that fails (5; legit at most 3.9, standard deviation
     * 1.5). A failure weighs 2 at the limit and 3.5 (confirmed) from 1.75 times it, a passed window takes 0.05: a second
     * failure within 10 passed windows is confirmed. A frozen pitch that tracks for 12 ticks (80 per degree of mouse step
     * at high sensitivity) weighs 2 in the same buffer.
     */
    public static final CheckSettings AIM_P_SETTINGS = new CheckSettings(true, true, 3.5D, 0.05D, 5.0D);
    public static final CheckSettings BLOCKHIT_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.002D, 0.0D);

    /** NukerA: exact, a failure weighs 2 so the second Nuker tick within a few judged ticks is confirmed. */
    public static final CheckSettings NUKER_A_SETTINGS = new CheckSettings(true, true, 3.5D, 0.05D, 0.0D);
    /** PacketOrderA/B: exact, a failure weighs 2 so the second within a few judged ticks is confirmed. */
    public static final CheckSettings PACKETORDER_SETTINGS = new CheckSettings(true, true, 3.5D, 0.05D, 0.0D);
    /** AutoBlockA/B: exact, a failure weighs 2 so the second within a few judged clicks is confirmed. */
    public static final CheckSettings AUTOBLOCK_SETTINGS = new CheckSettings(true, true, 3.5D, 0.05D, 0.0D);
    /** ChestStealerA: as AutoFishA, the third fast first click in a row is confirmed. */
    public static final CheckSettings CHESTSTEALER_A_SETTINGS = new CheckSettings(true, true, 2.5D, 1.0D, 0.0D);
    /** ChestStealerB: margin adds slots to the 4 that fail; a failure weighs 2, the second is confirmed. */
    public static final CheckSettings CHESTSTEALER_B_SETTINGS = new CheckSettings(true, true, 3.5D, 0.1D, 0.0D);
    /**
     * ChestStealerC: margin adds clicks to the 15 per second; one failure per window weighs 2, the second is confirmed.
     * Log only (2026-12-21) until legit traces of the fastest looting exist: a 16+ cps clicker who sweeps the mouse
     * over a full chest can put every press on a new slot.
     */
    public static final CheckSettings CHESTSTEALER_C_SETTINGS = new CheckSettings(true, false, 3.5D, 0.5D, 0.0D);
    /** AutoPotA: a use and a slot change/drop in one tick is impossible for vanilla; a failure weighs 2, the second is confirmed. */
    public static final CheckSettings AUTOPOT_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);
    /** AutoPotB: margin = degrees allowed between the return and the old rotation; a failure weighs 2, the second is confirmed. A 1.17+ use's own rotation has no margin. */
    public static final CheckSettings AUTOPOT_B_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 2.0D);
    /** AutoPotC: margin = largest legit share of reflex heals (all sessions); a judged share at or under it removes 0.5. */
    public static final CheckSettings AUTOPOT_C_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 0.6D);

    /** FastBowB: margin = degrees allowed between the return and the old rotation; a failure weighs 2, the second is confirmed. */
    public static final CheckSettings FASTBOW_B_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 2.0D);
    /** RefillA: a click in the own inventory without opening it; a failure weighs 2, the second span is confirmed. */
    public static final CheckSettings REFILL_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);
    /** RefillB: as ChestStealerA, the third fast first click in a row is confirmed. */
    public static final CheckSettings REFILL_B_SETTINGS = new CheckSettings(true, true, 2.5D, 1.0D, 0.0D);

    /**
     * FastEatA, FastBowA, RegenA: a use or heal with TimerA-proven extra ticks weighs 2, a clean one removes
     * {@code decay}; the second within a few is confirmed. margin = extra ticks tolerated.
     */
    public static final CheckSettings TIMER_EXPLOIT_SETTINGS = new CheckSettings(true, true, 3.5D, 0.5D, 0.0D);
    /** AntiFireballA/B: exact, a failure weighs 2; A's margin is box growth in blocks (Reach's geometry, no slack). */
    public static final CheckSettings ANTIFIREBALL_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 0.0D);
    /** HorseJumpA: exact client counter; a failure weighs 2, the second is confirmed. */
    public static final CheckSettings HORSEJUMP_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 0.0D);
    /** VehicleA-B: exact physics; a failure weighs 2, the third within seconds is confirmed. margin = blocks per tick. */
    public static final CheckSettings VEHICLE_SETTINGS = new CheckSettings(true, true, 5.0D, 0.02D, 0.001D);
    /** VehicleC: exact packet rules; a failure weighs 2, the second is confirmed. */
    public static final CheckSettings VEHICLE_C_SETTINGS = new CheckSettings(true, true, 2.5D, 0.01D, 0.0D);
    /** AutoRespawnA: exact button delay; margin = ticks of slack below 20; the second early respawn is confirmed. */
    public static final CheckSettings AUTORESPAWN_A_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 0.0D);
    /** ScaffoldD: +1 per snapped click, decay per click with a calm look; margin = degrees added to the snap. */
    public static final CheckSettings SCAFFOLD_D_SETTINGS = new CheckSettings(true, true, 2.5D, 0.25D, 0.0D);
    /** ScaffoldE: +1 per click on the same cell from the second repeat in a row, decay per click that moved its aim to a
     *  new cell; confirmed at the fifth repeat as before; margin = blocks. */
    public static final CheckSettings SCAFFOLD_E_SETTINGS = new CheckSettings(true, true, 3.5D, 1.0D, 0.0D);
    /** ScaffoldF: exact, a failure weighs 2, decay per click on a block that was there; the second is confirmed. */
    public static final CheckSettings SCAFFOLD_F_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);
    /** ScaffoldG: a repeated turn weighs 1, a different one removes 0.5; margin = degrees added to the 2 degree turn. */
    public static final CheckSettings SCAFFOLD_G_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 0.0D);
    /** ScaffoldH: exact (the hit point lies on the named face of a full cube), a failure weighs 2; the second is
     *  confirmed. */
    public static final CheckSettings SCAFFOLD_H_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);
    /** ScaffoldI: an exact return weighs 1, a click no return covered removes 0.25; the fifth return in a row is
     *  confirmed. */
    public static final CheckSettings SCAFFOLD_I_SETTINGS = new CheckSettings(true, true, 4.5D, 0.25D, 0.0D);
    /** TowerA: exact tick count, a failure weighs 2; the second fast level is confirmed. margin = ticks forgiven. */
    public static final CheckSettings TOWER_A_SETTINGS = new CheckSettings(true, true, 3.5D, 0.25D, 0.0D);
    /**
     * TickBaseA, TickBaseB: a failure weighs 1.4-2 (a frame proven 100-250 ms after the last tick), so two or three
     * confirm; the decay is per tick (0.6 a minute, vanilla fails once in ~1,000 h of constant fighting with hitches).
     * margin = ms added to A's lead, and to every allowance of the proof (B).
     */
    public static final CheckSettings TICKBASE_A_SETTINGS = new CheckSettings(true, true, 3.0D, 0.0005D, 0.0D);
    public static final CheckSettings TICKBASE_B_SETTINGS = new CheckSettings(true, true, 3.0D, 0.0005D, 0.0D);
    public static final CheckSettings BACKTRACK_F_SETTINGS = new CheckSettings(true, true, 2.5D, 0.002D, 0.0D);

    /** KillAuraH: a failure is already 11 of 16 fitting key changes; the third in a row confirms. */
    public static final CheckSettings KILLAURA_H_SETTINGS = new CheckSettings(true, true, 2.5D, 0.1D, 0.0D);
    /**
     * KillAuraG: margin = degrees allowed between the return and the rotation before the jump (5 since 2026-12-20; the
     * closest legit return is 11.6); the second is confirmed.
     */
    public static final CheckSettings KILLAURA_G_SETTINGS = new CheckSettings(true, true, 2.5D, 0.5D, 5.0D);
    /** CrystalAuraA, AnchorAuraA, AutoTotemA: a failure (weight 2) is {@link Evidence} no hand has; two confirm. */
    public static final CheckSettings EVIDENCE_SETTINGS = new CheckSettings(true, true, 3.0D, 1.0D, 0.0D);
    /**
     * KillAuraI judges every click next to a player (fails at most every 10): margin is the fewest times the crosshair
     * left the player within the 50 clicks for a window without a miss to fail (legit at most 2).
     */
    public static final CheckSettings KILLAURA_I_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 3.0D);
    /**
     * KillAuraM: one failure per 10-tick window with 3 + margin different targets, decay per tick with attacks; the
     * second within a fight is confirmed.
     */
    public static final CheckSettings KILLAURA_M_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);
    /**
     * ReachC: exact distance of the right click's hit point; weight 1-2 like ReachA, decay per right click within
     * reach; the second is confirmed.
     */
    public static final CheckSettings REACH_C_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);
    /**
     * MisplaceA, HitboxD and ReachD: exact per right click (the hit point is the client's own, a float), margin in blocks;
     * the second failure within about 100 right clicks is confirmed.
     */
    public static final CheckSettings HIT_POINT_SETTINGS = new CheckSettings(true, true, 2.01D, 0.01D, 0.0D);
    /**
     * MisplaceB: each hit beyond reach under the player's own aim adds 1 (any magnitude above the margin), each other
     * hit takes 0.002: three within about 500 hits are confirmed. Exact per hit, so the long memory costs nothing.
     */
    public static final CheckSettings MISPLACE_B_SETTINGS = new CheckSettings(true, true, 2.01D, 0.002D, 0.0D);
    /** KillAuraJ: exact packet rules, no margin; the second failure is confirmed. */
    public static final CheckSettings KILLAURA_J_SETTINGS = new CheckSettings(true, true, 2.5D, 0.05D, 0.0D);
    /**
     * KillAuraK: +1 per bait hit from behind, decay per bait shown and not hit; the third hit is confirmed. No margin
     * (the angles are fixed). Off by default: it shows the player a fake player.
     */
    public static final CheckSettings KILLAURA_K_SETTINGS = new CheckSettings(false, true, 2.5D, 0.25D, 0.0D);
    /**
     * KillAuraL: a proven hit on the hidden clone adds 2, the second is confirmed; a clone not hit or a hit with an
     * open line removes decay. No margin (the proof is exact). Off by default: it shows players a copy of a guard.
     */
    public static final CheckSettings KILLAURA_L_SETTINGS = new CheckSettings(false, true, 2.5D, 0.05D, 0.0D);

    private static final CheckType[] TYPES = CheckType.values();

    /** Index = {@link CheckType#ordinal()}. Never changed after construction. */
    private final CheckSettings[] settings;

    private CheckConfig(CheckSettings[] settings) {
        this.settings = settings;
    }

    public static CheckConfig defaults() {
        CheckSettings[] all = new CheckSettings[TYPES.length];
        for (CheckType t : TYPES) {
            all[t.ordinal()] = defaultSettings(t);
        }
        return new CheckConfig(all);
    }

    /** The built-in settings of a check, used when {@code config.yml} does not override them. */
    public static CheckSettings defaultSettings(CheckType type) {
        switch (type) {
            case REACH_A:
            case REACH_B:
            case HITBOX_A:
            case HITBOX_B:
            case HITBOX_C:
                return REACH_SETTINGS;
            case REACH_C:
                return REACH_C_SETTINGS;
            case MISPLACE_A:
            case HITBOX_D:
            case REACH_D:
                return HIT_POINT_SETTINGS;
            case MISPLACE_B:
                return MISPLACE_B_SETTINGS;
            case BACKTRACK_E:
                return BACKTRACK_E_SETTINGS;
            case LAGSCORE_A:
                return LAGSCORE_A_SETTINGS;
            case SHIFT_A:
                return SHIFT_A_SETTINGS;
            case TIMER_A:
                return TIMER_A_SETTINGS;
            case TIMER_B:
                return TIMER_B_SETTINGS;
            case TIMER_C:
                return TIMER_C_SETTINGS;
            case BLINK_A:
                return BLINK_A_SETTINGS;
            case BACKTRACK_A:
            case BACKTRACK_B:
            case BACKTRACK_C:
            case BACKTRACK_G:
            case FAKELAG_A:
            case BLINK_B:
            case BLINK_C:
            case BLINK_D:
            case BLINK_E:
            case BLINK_F:
            case BLINK_G:
            case FAKELAG_B:
            case FAKELAG_C:
            case FAKELAG_D:
            case BADPACKETS_B:
                return LAG_SETTINGS;
            case BADPACKETS_A:
            case BADPACKETS_C:
            case BADPACKETS_E:
            case BADPACKETS_F:
            case BADPACKETS_K:
            case BADPACKETS_V:
                return EXACT_TICK_SETTINGS;
            case PHASE_A:
            case PHASE_B:
            case PHASE_C:
            case PHASE_D:
                return PHASE_SETTINGS;
            case PREDICTION_A:
                return PREDICTION_SETTINGS;
            case JUMP_A:
                return JUMP_SETTINGS;
            case SPRINT_A:
            case SPRINT_B:
            case SPRINT_C:
                return SPRINT_SETTINGS;
            case KILLAURA_H:
                return KILLAURA_H_SETTINGS;
            case GROUNDSPOOF_A:
            case GROUNDSPOOF_B:
                return GROUNDSPOOF_SETTINGS;
            case AUTOCLICKER_A:
                return AUTOCLICKER_A_SETTINGS;
            case AUTOCLICKER_B:
                return AUTOCLICKER_B_SETTINGS;
            case AUTOCLICKER_C:
                return AUTOCLICKER_C_SETTINGS;
            case AUTOCLICKER_D:
                return AUTOCLICKER_D_SETTINGS;
            case AUTOCLICKER_E:
                return AUTOCLICKER_E_SETTINGS;
            case AUTOCLICKER_F:
                return AUTOCLICKER_F_SETTINGS;
            case AUTOCLICKER_G:
                return AUTOCLICKER_G_SETTINGS;
            case AUTOCLICKER_H:
                return AUTOCLICKER_H_SETTINGS;
            case AUTOCLICKER_I:
                return AUTOCLICKER_I_SETTINGS;
            case AUTOCLICKER_J:
                return AUTOCLICKER_J_SETTINGS;
            case AUTOTOOL_A:
                return AUTOTOOL_A_SETTINGS;
            case AUTOTOOL_B:
                return AUTOTOOL_B_SETTINGS;
            case FASTLADDER_A:
                return FASTLADDER_A_SETTINGS;
            case INVENTORY_WALK_A:
                return INVENTORY_WALK_A_SETTINGS;
            case INVENTORY_WALK_B:
                return INVENTORY_WALK_B_SETTINGS;
            case INVENTORY_WALK_C:
                return INVENTORY_WALK_C_SETTINGS;
            case PINGSPOOF_C:
                return PINGSPOOF_C_SETTINGS;
            case PINGSPOOF_D:
                return PINGSPOOF_D_SETTINGS;
            case PINGSPOOF_E:
                return PINGSPOOF_E_SETTINGS;
            case PINGSPOOF_F:
                return PINGSPOOF_F_SETTINGS;
            case PINGSPOOF_G:
                return PINGSPOOF_G_SETTINGS;
            case PINGSPOOF_H:
                return PINGSPOOF_H_SETTINGS;
            case CRITICALS_C:
                return CRITICALS_C_SETTINGS;
            case KEEPSPRINT_A:
                return KEEPSPRINT_A_SETTINGS;
            case KEEPSPRINT_B:
                return KEEPSPRINT_B_SETTINGS;
            case NOSLOW_A:
                return NOSLOW_A_SETTINGS;
            case NOSLOW_B:
                return NOSLOW_B_SETTINGS;
            case KNOCKBACK_DELAY_A:
                return KNOCKBACK_DELAY_A_SETTINGS;
            case KNOCKBACK_DELAY_B:
                return KNOCKBACK_DELAY_B_SETTINGS;
            case KNOCKBACK_DELAY_C:
                return KNOCKBACK_DELAY_C_SETTINGS;
            case KNOCKBACK_DELAY_D:
                return KNOCKBACK_DELAY_D_SETTINGS;
            case KNOCKBACK_DELAY_E:
                return KNOCKBACK_DELAY_E_SETTINGS;
            case KNOCKBACK_DISPLACE_A:
                return KNOCKBACK_DISPLACE_A_SETTINGS;
            case KNOCKBACK_DISPLACE_B:
                return KNOCKBACK_DISPLACE_B_SETTINGS;
            case KNOCKBACK_DISPLACE_C:
                return KNOCKBACK_DISPLACE_C_SETTINGS;
            case VELOCITY_E:
                return VELOCITY_E_SETTINGS;
            case VELOCITY_F:
                return VELOCITY_F_SETTINGS;
            case VELOCITY_G:
                return VELOCITY_G_SETTINGS;
            case VELOCITY_H:
                return VELOCITY_H_SETTINGS;
            case VELOCITY_I:
                return VELOCITY_I_SETTINGS;
            case VELOCITY_J:
                return VELOCITY_J_SETTINGS;
            case FASTBREAK_A:
                return FASTBREAK_A_SETTINGS;
            case SPEED_A:
                return SPEED_A_SETTINGS;
            case SPEED_B:
                return SPEED_B_SETTINGS;
            case SPEED_C:
                return SPEED_A_SETTINGS;
            case AUTOFISH_A:
                return AUTOFISH_A_SETTINGS;
            case AUTOFISH_B:
                return AUTOFISH_B_SETTINGS;
            case WTAP_A:
                return WTAP_A_SETTINGS;
            case WTAP_B:
                return WTAP_B_SETTINGS;
            case WTAP_C:
                return WTAP_C_SETTINGS;
            case WTAP_D:
                return WTAP_D_SETTINGS;
            case WTAP_E:
                return WTAP_E_SETTINGS;
            case HITSELECT_A:
                return HITSELECT_A_SETTINGS;
            case HITSELECT_B:
                return HITSELECT_B_SETTINGS;
            case BLOCKHIT_A:
                return BLOCKHIT_A_SETTINGS;
            case KILLAURA_F:
                return KILLAURA_F_SETTINGS;
            case AIM_A:
            case AIM_B:
            case AIM_C:
            case AIM_D:
            case AIM_E:
            case AIM_F:
            case AIM_G:
            case AIM_I:
                return AIM_SETTINGS;
            case AIM_H:
                return AIM_H_SETTINGS;
            case AIM_K:
                return AIM_K_SETTINGS;
            case AIM_L:
                return AIM_L_SETTINGS;
            case AIM_M:
                return AIM_M_SETTINGS;
            case AIM_N:
                return AIM_N_SETTINGS;
            case AIM_P:
                return AIM_P_SETTINGS;
            case NUKER_A:
                return NUKER_A_SETTINGS;
            case PACKETORDER_A:
            case PACKETORDER_B:
            case PACKETORDER_C:
                return PACKETORDER_SETTINGS;
            case AUTOBLOCK_A:
            case AUTOBLOCK_B:
                return AUTOBLOCK_SETTINGS;
            case CHESTSTEALER_A:
                return CHESTSTEALER_A_SETTINGS;
            case CHESTSTEALER_B:
                return CHESTSTEALER_B_SETTINGS;
            case CHESTSTEALER_C:
                return CHESTSTEALER_C_SETTINGS;
            case AUTOPOT_A:
                return AUTOPOT_A_SETTINGS;
            case AUTOPOT_B:
                return AUTOPOT_B_SETTINGS;
            case AUTOPOT_C:
                return AUTOPOT_C_SETTINGS;
            case REFILL_A:
                return REFILL_A_SETTINGS;
            case REFILL_B:
                return REFILL_B_SETTINGS;
            case FASTEAT_A:
            case FASTBOW_A:
            case REGEN_A:
                return TIMER_EXPLOIT_SETTINGS;
            case FASTBOW_B:
                return FASTBOW_B_SETTINGS;
            case TOWER_A:
                return TOWER_A_SETTINGS;
            case SCAFFOLD_D:
                return SCAFFOLD_D_SETTINGS;
            case SCAFFOLD_E:
                return SCAFFOLD_E_SETTINGS;
            case SCAFFOLD_F:
                return SCAFFOLD_F_SETTINGS;
            case SCAFFOLD_G:
                return SCAFFOLD_G_SETTINGS;
            case SCAFFOLD_H:
                return SCAFFOLD_H_SETTINGS;
            case SCAFFOLD_I:
                return SCAFFOLD_I_SETTINGS;
            case ANTIFIREBALL_A:
            case ANTIFIREBALL_B:
                return ANTIFIREBALL_SETTINGS;
            case HORSEJUMP_A:
                return HORSEJUMP_A_SETTINGS;
            case VEHICLE_A:
            case VEHICLE_B:
                return VEHICLE_SETTINGS;
            case VEHICLE_C:
                return VEHICLE_C_SETTINGS;
            case AUTORESPAWN_A:
                return AUTORESPAWN_A_SETTINGS;
            case TICKBASE_A:
                return TICKBASE_A_SETTINGS;
            case TICKBASE_B:
                return TICKBASE_B_SETTINGS;
            case BACKTRACK_F:
                return BACKTRACK_F_SETTINGS;
            case KILLAURA_G:
                return KILLAURA_G_SETTINGS;
            case CRYSTALAURA_A:
            case ANCHORAURA_A:
            case AUTOTOTEM_A:
                return EVIDENCE_SETTINGS;
            case KILLAURA_I:
                return KILLAURA_I_SETTINGS;
            case KILLAURA_J:
                return KILLAURA_J_SETTINGS;
            case KILLAURA_M:
                return KILLAURA_M_SETTINGS;
            case KILLAURA_N:
                return AIM_SETTINGS;
            case KILLAURA_K:
                return KILLAURA_K_SETTINGS;
            case KILLAURA_L:
                return KILLAURA_L_SETTINGS;
            default:
                return DEFAULT_SETTINGS;
        }
    }

    public CheckSettings get(CheckType type) {
        return settings[type.ordinal()];
    }

    public CheckConfig with(CheckType type, CheckSettings value) {
        CheckSettings[] copy = settings.clone();
        copy[type.ordinal()] = value;
        return new CheckConfig(copy);
    }

    /**
     * A config whose check {@code t} has {@code variants[stepByType[t.ordinal()]][t.ordinal()]}: one player's adaptive
     * strictness ({@code com.rajozost.anticheat.core.strictness}). One array, the settings themselves are shared.
     */
    public static CheckConfig composed(CheckSettings[][] variants, byte[] stepByType) {
        CheckSettings[] all = new CheckSettings[TYPES.length];
        for (int i = 0; i < all.length; i++) {
            all[i] = variants[stepByType[i]][i];
        }
        return new CheckConfig(all);
    }
}
