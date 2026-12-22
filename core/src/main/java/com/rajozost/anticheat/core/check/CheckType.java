package com.rajozost.anticheat.core.check;

/**
 * Every released sub-check. IDs never change meaning once released; a replaced algorithm gets a new letter, so logs
 * stay interpretable (design §5.J).
 */
public enum CheckType {

    /** The attack's target was beyond reach along every legitimate look ray. */
    REACH_A("Reach", "A", "ray distance beyond reach"),
    /** The attack's target was beyond reach from the eye in any direction (rotation-free lower bound). */
    REACH_B("Reach", "B", "nearest-point distance beyond reach"),
    /** A right click on an entity (C02 INTERACT_AT hit point) beyond reach: the mouse-over finds no entity there. */
    REACH_C("Reach", "C", "right-clicked an entity beyond reach (aura AutoBlock range)"),
    /** No legitimate look ray hits the target's vanilla hitbox. */
    HITBOX_A("Hitbox", "A", "look ray misses the hitbox"),
    /**
     * The look ray reaches the vanilla hitbox only beyond reach, a slightly grown box would be hit within reach, and
     * the player shows no reach that only longer reach explains (Hitboxes with a small value).
     */
    HITBOX_B("Hitbox", "B", "look ray reaches the hitbox within reach only if it is grown"),
    /**
     * Edge hits over time: hits that connect only with a box grown by no more than HitboxA/B forgive, or only through a
     * look interpretation (yaw source, trig) the player's own hits have ruled out.
     */
    HITBOX_C("Hitbox", "C", "repeated hits on the edge of a slightly grown hitbox"),
    /** Attack packets in an order the 1.8.9 client never sends: no arm swing, after sprint/sneak, or after the tick. */
    KILLAURA_A("KillAura", "A", "attack packet order a vanilla client never sends"),
    /** Two different players attacked in one client tick. */
    KILLAURA_B("KillAura", "B", "two targets attacked in one tick"),
    /** Rotations in combat that are not whole mouse steps, while the player's other rotations are. */
    KILLAURA_D("KillAura", "D", "combat rotation not made by a mouse"),
    /**
     * An attack in a tick that began with an item in use (sword block, bow), or in the tick of a release or after an
     * item use: {@code Minecraft.runTick} drops every attack click while an item is in use (AutoBlock).
     */
    KILLAURA_E("KillAura", "E", "attacked while blocking or using an item"),
    /**
     * A turn of 15+ degrees in one tick that ends within 0.15 degrees of a player's centre and stops dead in the next
     * tick, with an attack in one of the two: an aura snapping onto its target.
     */
    KILLAURA_F("KillAura", "F", "snapped onto a player in one tick"),
    /** Every part of the target box is hidden behind a layer of full blocks from every possible eye point. */
    WALL_A("Wall", "A", "attack through a solid wall"),
    /** Every line of sight from every possible eye point to the target enters another player's box first. */
    WALL_B("Wall", "B", "attack through another player"),
    /** Every look ray the client may have aimed along that reaches the target hits full blocks first. */
    WALL_C("Wall", "C", "attack aimed through a solid wall"),
    /** The client ran more ticks than 20 per second of its own clock allow. */
    TIMER_A("Timer", "A", "client ticks faster than 20 per second"),
    /** The client ran fewer ticks than 20 per second while it kept processing packets. */
    TIMER_B("Timer", "B", "client ticks slower than 20 per second"),
    /**
     * Over many seconds the client's ticks arrive ever earlier against their schedule (lowest arrival offset falls),
     * while the round trip does not: a slow timer (1-5%) that TimerA's per-tick lead does not reach yet.
     */
    TIMER_C("Timer", "C", "client ticks slightly faster over a long time"),
    /** Inbound packets (transactions too) held back again and again while attacking, with the client's ticks smooth. */
    BACKTRACK_A("Backtrack", "A", "incoming packets held back while fighting"),
    /** Inbound packets held back for a large share of 10 s, with the client's ticks smooth; fighting or not. */
    BACKTRACK_B("Backtrack", "B", "incoming packets held back much of the time"),
    /** Short inbound holds that begin right after an attack and are released right after the next attack tick. */
    BACKTRACK_C("Backtrack", "C", "incoming packets held from one hit to the next"),
    // BacktrackD ("ping rises while fighting") was retired 2026-12-20: BacktrackE and BacktrackG caught every trace
    // and red team attack it caught. The ID is never reused.
    /**
     * The hit connects only on positions the target had already left longer ago than the attacker's own connection
     * explains (floor round trip, its calm jitter, interpolation).
     */
    BACKTRACK_E("Backtrack", "E", "hit on a position the target left beyond the ping window"),
    /**
     * Answers to own transactions wait for the target's next move: held while it moves away (smart Backtrack); or the
     * answer after a tick's entity moves is late against the one right before them, tick after tick.
     */
    BACKTRACK_F("Backtrack", "F", "answers waited for the target's moves (smart Backtrack)"),
    /** The fastest answer rises by the same amount in fight after fight (a constant Backtrack while fighting). */
    BACKTRACK_G("Backtrack", "G", "fastest answer slower in fight after fight"),
    /** Outbound packets held back and released in bursts again and again while attacking. */
    FAKELAG_A("FakeLag", "A", "own packets held back while fighting"),
    /** Own packets held back again and again for seconds, flushed every few ticks (LagRange, short FakeLag). */
    FAKELAG_B("FakeLag", "B", "own packets held back in short bursts for seconds"),
    /** A keep-alive answered ahead of an own transaction written before it, while held ticks kept coming. */
    FAKELAG_C("FakeLag", "C", "keep-alive answered ahead of own packets held back"),
    /** Own packets held until an own attack and flushed with it, stall after stall (FakeLag flush on attack). */
    FAKELAG_D("FakeLag", "D", "own packets held until an own attack, then sent with it"),
    /** Own packets held back for a second or more while the client kept ticking and receiving (Blink). */
    BLINK_A("Blink", "A", "own packets held back while the game kept running"),
    BLINK_B("Blink", "B", "own packets held back while the connection was proven to work"),
    BLINK_C("Blink", "C", "own packets held back for the same fixed time again and again"),
    /** Own packets held back for the same fraction of a second again and again, back to back (short fixed Blink). */
    BLINK_D("Blink", "D", "own packets held back for the same short time many times in a row"),
    /** Own packets held back for 2 s or more while the client handled the server's packets on time (long Blink). */
    BLINK_E("Blink", "E", "own packets held back for a long time while the game kept running"),
    /** Two full-burst stalls of 0.6 s or more within 30 s at a low ping, any length, any direction (repeated Blink). */
    BLINK_F("Blink", "F", "own packets held back for over half a second twice within 30 s"),
    /** The server's packets held unhandled after the client's machine received them, while it kept ticking (Blink In). */
    BLINK_G("Blink", "G", "server packets held back after they reached the client (Blink In)"),
    /** The client moved up less than the vertical velocity the server set, in open air. */
    VELOCITY_A("Velocity", "A", "took less vertical knockback than sent"),
    /** No vanilla input explains the client's horizontal move after the server set its velocity, in open air. */
    VELOCITY_B("Velocity", "B", "took less horizontal knockback than sent"),
    /** In the air after knockback, the horizontal motion did not follow from the tick before (a delayed cut). */
    VELOCITY_C("Velocity", "C", "knockback cut short in the air"),
    /**
     * A tick no 1.8.9 input explains (PredictionA, fully known state) that the same inputs explain with only a share of
     * the knockback: at walls, in water, on the ground, or cut up to 10 ticks after it.
     */
    VELOCITY_D("Velocity", "D", "took only part of the knockback (movement engine)"),
    /**
     * Jump resets in the exact knockback tick, again and again, without the early jumps a human's anticipation gives
     * (a jump-reset module answering the packet).
     */
    VELOCITY_E("Velocity", "E", "jump reset exactly on every knockback (jump-reset module)"),
    /**
     * Knockbacks cut by less than an input could add, hidden behind an input length no key gives ("half a W"), again
     * and again: closet anti-knockback that VelocityB's bound lets pass, also inside a jump reset.
     */
    VELOCITY_F("Velocity", "F", "took a little less knockback again and again (input no key gives)"),
    /**
     * A hit on a player in the very tick the client applies its knockback (x/z x0.6) far more often than the player's
     * own hit rate in the ticks before allows: attack-reduce velocity modules.
     */
    VELOCITY_G("Velocity", "G", "hit exactly in the knockback tick again and again (attack-reduce velocity)"),
    /**
     * In the air ticks after a knockback, a move that no key input of a 1.8.9 length explains (friction, attack
     * slowdowns and one key exact), again and again: anti-knockback that shaves the motion a little every tick.
     */
    VELOCITY_H("Velocity", "H", "shaved its knockback a little in the air again and again (input no key gives)"),
    /**
     * Jumps from the ground in the very tick the client applies its knockback far more often than in the tick before
     * it: a jump-reset module, also one that jumps at random in fights so that VelocityE sees early jumps.
     */
    VELOCITY_I("Velocity", "I", "jumped exactly in the knockback tick far more often than a tick early (jump-reset module)"),
    /**
     * A tick after a knockback that VelocityC does not follow: its height off the client's own gravity in the air, or
     * the first air tick after a move from the ground off the floor's friction (delayed and vertical cuts).
     */
    VELOCITY_J("Velocity", "J", "knockback cut a tick later where VelocityC does not look (height, or the tick after a ground hit)"),
    /** Left clicks averaged over 5 s of client ticks above the configured rate. */
    AUTOCLICKER_A("AutoClicker", "A", "clicks faster than the allowed rate"),
    AUTOCLICKER_B("AutoClicker", "B", "clicks spaced by a program: slow gaps never come in pairs"),
    AUTOCLICKER_C("AutoClicker", "C", "clicks far faster than a human for half a second"),
    AUTOCLICKER_D("AutoClicker", "D", "clicks in every tick, too evenly for a hand"),
    /**
     * 12.5+ clicks per second where every one of 100 click intervals is one of the two whole ticks around the mean,
     * for 5 judgements in a row (140 intervals): a hand that fast adds a double click or a longer gap.
     */
    AUTOCLICKER_E("AutoClicker", "E", "fast clicks with no human outlier gaps"),
    /**
     * Over all the player's sessions (the long-term profile), too large a share of AutoClickerE's 12.5+ clicks/s
     * windows have at most 2 outlier intervals: a randomised clicker that never stays tight long enough for E.
     */
    AUTOCLICKER_F("AutoClicker", "F", "fast clicks too regular over many sessions"),
    /**
     * 5-10.5 clicks per second whose 100 click intervals vary at most {@code margin} ticks² more than whole ticks force,
     * for 8 judgements in a row (170 intervals): a fixed delay with a few milliseconds of jitter.
     */
    AUTOCLICKER_G("AutoClicker", "G", "slower clicks with a fixed delay"),
    /**
     * {@code margin} blocks of 50 click intervals in a row with the same shortest and longest interval (2+ ticks apart):
     * a random delay between fixed bounds.
     */
    AUTOCLICKER_H("AutoClicker", "H", "click gaps always between the same bounds"),
    /**
     * A run of more than {@code margin} single clicks in consecutive ticks (exactly 20 clicks per second), and a second
     * such run within 20 s: a clicker held down for moments at a time.
     */
    AUTOCLICKER_I("AutoClicker", "I", "clicked in every tick again and again: a clicker held down"),
    /**
     * At 10+ clicks per second, a slow click gap two or more ticks above the usual one is as common as the gap a tick
     * shorter, and not one gap is 1-3 ticks longer: a random delay with a bounded drop (Vape Extra/Extra+).
     */
    AUTOCLICKER_J("AutoClicker", "J", "slow click gaps that stop dead at a fixed longest gap"),
    INVENTORY_WALK_A("InventoryWalk", "A", "moved as if walking while an inventory was open"),
    /** The camera turned while a window was on screen for the whole tick (no mouse look with a screen open). */
    INVENTORY_WALK_B("InventoryWalk", "B", "turned the camera while an inventory was open"),
    /** A tick with a window on screen that the movement engine explains only with movement keys or a jump. */
    INVENTORY_WALK_C("InventoryWalk", "C", "walked or jumped while an inventory was open"),
    /** A position packet closer to the last one than a 1.8.9 client sends, next to an attack (packet criticals). */
    CRITICALS_A("Criticals", "A", "position a 1.8.9 client would not send, next to an attack"),
    /** Back at the height it stood at, in the air, next to an attack (packet criticals). */
    CRITICALS_B("Criticals", "B", "returned to ground height without landing, next to an attack"),
    /** Client ticks slower on the way down after a jump than on the ground while fighting (timer criticals). */
    CRITICALS_C("Criticals", "C", "client ticks slower on the way down while fighting"),
    /** An attack in the air let through ahead of its tick, or a client that answered but did not tick (lag crits). */
    CRITICALS_D("Criticals", "D", "attack sent while its own movement was held back"),
    /** A critical hit after a hop the prediction proves no 1.8.9 input makes (mini jump, low hop, packet hop). */
    CRITICALS_E("Criticals", "E", "critical hit after a hop no 1.8.9 input makes"),
    /** After a sprinting hit on a player, the move kept more than the vanilla 60% of the horizontal motion. */
    KEEPSPRINT_A("KeepSprint", "A", "kept its speed after a sprinting hit"),
    KEEPSPRINT_B("KeepSprint", "B", "lost more speed than vanilla after a sprinting hit"),
    /** While using an item (sword block, bow, food, potion) the input moved the player further than 0.2x allows. */
    NOSLOW_A("NoSlow", "A", "not slowed while using an item"),
    NOSLOW_B("NoSlow", "B", "moved where only an input without the item-use slowdown leads (prediction)"),
    /** Inbound packets held from the moment the player's own knockback arrived, again and again, with smooth ticks. */
    KNOCKBACK_DELAY_A("KnockbackDelay", "A", "held its own knockback back"),
    /** Inbound packets held 15+ ms from the own knockback on, on nearly every knockback (short Knockback Delay). */
    KNOCKBACK_DELAY_B("KnockbackDelay", "B", "held its own knockback back a little, every time"),
    /**
     * Inbound packets held 100+ ms from the own knockback on, with smooth ticks, on more of the last 100 knockbacks than
     * the connection's own rate of such holds explains: rare long holds that never make 3 of 10.
     */
    KNOCKBACK_DELAY_C("KnockbackDelay", "C", "held its own knockback back far more often than its connection lags"),
    /**
     * The client's ticks after its own knockback come later against its tick schedule than after its other
     * transaction answers, on more of the last 100 knockbacks than the connection's own rate explains (a timer slowed
     * on the hit and caught up after).
     */
    KNOCKBACK_DELAY_D("KnockbackDelay", "D", "slowed its own ticks right after its knockback"),
    /**
     * Inbound packets held from the own knockback on while the client also stopped ticking, on more of the last 100
     * knockbacks than the connection's own rate of such frozen holds on its other answer pairs explains.
     */
    KNOCKBACK_DELAY_E("KnockbackDelay", "E", "froze and held its own knockback back far more often than it lags"),
    /** The yaw the server knocks the target back with was turned away for just the hit and turned back after. */
    KNOCKBACK_DISPLACE_A("KnockbackDisplace", "A", "turned its yaw away only for the hit"),
    /** As KnockbackDisplaceA, with the turned yaw held for 2-10 ticks before the hit (Vape HitFlick). */
    KNOCKBACK_DISPLACE_B("KnockbackDisplace", "B", "held its yaw turned away until the hit"),
    /** A returned flick around a hit whose turns away and back were an angle added to the mouse's own yaw. */
    KNOCKBACK_DISPLACE_C("KnockbackDisplace", "C", "turned its yaw away for the hit by an angle no mouse made"),
    /** A block finished before the ticks since its START could have broken it with the held item (FastMine). */
    FASTBREAK_A("FastBreak", "A", "broke a block faster than its hardness and tool allow"),
    /** Block clicks one tick apart, many in a row: a held button clicks every 4th tick (FastPlace delay 0). */
    FASTPLACE_A("FastPlace", "A", "clicked blocks every tick"),
    /** Two block clicks in one tick at different targets: one tick's clicks share one pick (Scaffold, multi-place). */
    FASTPLACE_B("FastPlace", "B", "clicked two different blocks in one tick"),
    /** Clicks exactly 2 or 3 ticks apart, many in a row: a held button clicks every 4th tick (FastPlace delay 1-3). */
    FASTPLACE_C("FastPlace", "C", "clicked blocks at a steady pace faster than a held button"),
    /** A block click on a face whose plane the eye was behind: a ray cannot enter a face from behind. */
    SCAFFOLD_A("Scaffold", "A", "clicked a block face it could not see"),
    /** A block click whose hit point no ray along the tick's look passes through (no or late rotation). */
    SCAFFOLD_B("Scaffold", "B", "clicked a block point it was not looking at"),
    /** A block click whose hit point is beyond the block reach (4.5, 5.0 in creative). */
    SCAFFOLD_C("Scaffold", "C", "clicked a block out of reach"),
    /** A block click inside a look held 1-3 ticks that the player turned into and straight back out of (silent). */
    SCAFFOLD_D("Scaffold", "D", "turned to the block only for the click and straight back"),
    /** Clicks on the same 1/16 point of each new block although the last look would land elsewhere (computed aim). */
    SCAFFOLD_E("Scaffold", "E", "aimed at the same point of every new block"),
    /** A block click on air, a liquid or fire as the client held it: the look ray never stops there. */
    SCAFFOLD_F("Scaffold", "F", "clicked air or a liquid (no block there to click)"),
    /** Block clicks in a row whose ticks turned the look by the same yaw and pitch change, 2+ degrees each (rotations). */
    SCAFFOLD_G("Scaffold", "G", "turned by the same angle for every block click"),
    SCAFFOLD_H("Scaffold", "H", "clicked a point that is not on the face it named"),
    /**
     * The look came back bit for bit to the one it had before turning 30+ degrees (yaw) and 10+ (pitch) away for a
     * block click: silent rotations that hand the camera's own look back.
     */
    SCAFFOLD_I("Scaffold", "I", "came back to the exact look it had before turning to the block"),
    /** A block click (open, use, place) or dig whose every line of sight from the eye crosses full blocks first. */
    INTERACT_A("Interact", "A", "used or dug a block through a wall"),
    /** A block click or dig whose every line of sight from the eye enters another player's box first. */
    INTERACT_B("Interact", "B", "used or dug a block through a player"),
    /** A dig (START or FINISH) of a block farther from the eye than the block reach (4.5, 5.0 in creative). */
    INTERACT_C("Interact", "C", "dug a block out of reach"),
    /** A dig of a block no ray along the tick's look enters (Nuker, digging without turning, freecam). */
    INTERACT_D("Interact", "D", "dug a block it was not looking at"),
    /** A tick's horizontal move needed a longer input than the 1.8.9 keys give, after the motion and friction. */
    SPEED_A("Speed", "A", "moved faster than its keys allow"),
    /** A tick's horizontal input pointed in a direction none of the eight key combinations give at its yaw. */
    SPEED_B("Speed", "B", "moved in a direction its keys cannot give"),
    /** A tick moved with more input than walking while the client said it was not sprinting (NoStop, WTap modules). */
    SPEED_C("Speed", "C", "moved at sprint speed while not sprinting"),
    /** A move in the air (or a takeoff or landing) that 1.8.9 gravity and collisions do not explain, in open air. */
    FLY_A("Fly", "A", "moved up or down against gravity"),
    /** On the ground according to its flying packet, with nothing under the feet that could hold it. */
    FLY_B("Fly", "B", "claimed ground with nothing to stand on"),
    /** A move from the ground to the ground that rose more than the 0.6 step height (Step). */
    STEP_A("Step", "A", "stepped up higher than a block step"),
    /** A move from the ground to the ground that sank faster than the 0.0784 a tick on the ground gives (ReverseStep). */
    STEP_B("Step", "B", "stepped down faster than gravity on the ground"),
    /** A keep-alive answered after a transaction the server wrote later than it (keep-alive answers held back). */
    PINGSPOOF_A("PingSpoof", "A", "keep-alive answered after a later transaction"),
    /** A keep-alive answer whose id the server never sent (made up, or answered twice). */
    PINGSPOOF_B("PingSpoof", "B", "keep-alive answered that was never sent"),
    /** The game's round trip far above the network's (kernel TCP round trip read on the proxy): packets held in the game. */
    PINGSPOOF_C("PingSpoof", "C", "game ping far above the network's own ping (packets held in the client)"),
    /** Transactions answered long after the client's machine acknowledged them, again and again (dynamic FakeLag). */
    PINGSPOOF_D("PingSpoof", "D", "answers held after the client's machine had acknowledged them"),
    /** Game ping far above the server-list ping measured just before the join (constant FakeLag/Backtrack). */
    PINGSPOOF_E("PingSpoof", "E", "game ping far above its server-list ping before the join"),
    /** Game ping far above a keep-alive answered before JoinGame, outside any world (constant FakeLag/Backtrack). */
    PINGSPOOF_F("PingSpoof", "F", "game ping far above its ping at login, before the world"),
    /** An own transaction answer a vanilla client never gives: pending ones skipped, or one never sent or answered. */
    BADPACKETS_A("BadPackets", "A", "transaction answered out of order or never sent"),
    /** An own transaction left unanswered for over a second beyond the fastest round trip while ticks kept coming. */
    BADPACKETS_B("BadPackets", "B", "transaction left unanswered while the client kept ticking"),
    /** A pitch beyond +-90, a hotbar slot outside 0-8 or an attack on itself: values a 1.8.9 client cannot send. */
    BADPACKETS_C("BadPackets", "C", "pitch, slot, attack or right-click target a client cannot send"),
    /** A rotation or held-item slot sent again unchanged; the 1.8.9 client sends both only when they change. */
    BADPACKETS_D("BadPackets", "D", "rotation or held slot sent again unchanged"),
    /** 21+ movement packets in a row without a position; the 1.8.9 client sends one at least every 20 ticks. */
    BADPACKETS_E("BadPackets", "E", "movement packets without a position for over 20 ticks"),
    /** A sent position whose box overlaps a solid full cube that the box at the last sent position did not (Phase). */
    PHASE_A("Phase", "A", "moved into a solid block"),
    /** One tick's move that every 1.8.9 path (y, x, z or a step) takes through a solid full cube (VClip/HClip). */
    PHASE_B("Phase", "B", "moved through a solid block"),
    /** A sent position whose box overlaps any 1.8.9 collision box (door, gate, fence, pane, slab, ...) it did not. */
    PHASE_C("Phase", "C", "moved into a block's collision shape"),
    /** One tick's move that every 1.8.9 path takes through any collision box (HClip through a door, pane or fence). */
    PHASE_D("Phase", "D", "moved through a block's collision shape"),
    /** Two sprint or two sneak actions in one tick; the 1.8.9 client sends at most one of each per tick (NoStop). */
    BADPACKETS_F("BadPackets", "F", "sprint or sneak toggled twice in one tick"),
    /** Sprint resets that stop within a tick of every hit and start the next tick, too often for a hand (WTap). */
    WTAP_A("WTap", "A", "sprint reset after hits too fast and regular for a hand"),
    /** The same sprint action twice in a row; the 1.8.9 client alternates START and STOP per player entity (NoStop). */
    WTAP_B("WTap", "B", "started sprinting again without stopping (NoStop)"),
    /**
     * Stopped sprinting with the forward key down and no 1.8.9 reason (hit, wall, sneak, item, hunger, server echo),
     * to reset the sprint without slowing down (Slinky Sprint Reset "NoStop", SprintTap).
     */
    WTAP_C("WTap", "C", "stopped sprinting while running forward with no reason (NoStop sprint reset)"),
    /** Stopped sprinting in the very tick of its hits and started again without a double tap, too often for a hand. */
    WTAP_D("WTap", "D", "sprint reset locked to the tick of the hit"),
    /** Stopped sprinting the same number of ticks after its hits, too regularly for a hand. */
    WTAP_E("WTap", "E", "sprint reset at a fixed delay after the hit"),
    /** Blocked through incoming hits while holding its own packets, then released and attacked in the burst. */
    BLOCKHIT_A("BlockHit", "A", "held its packets while blocking through hits, then released and attacked"),
    /** Silent through every hurt-resistance span after its hits, then clicked exactly when the target could be hurt again. */
    HITSELECT_A("HitSelect", "A", "clicked only when the target could take damage (HitSelect)"),
    /** Silent next to a player until hit, then a click within a tick of the hit, again and again (wait for first hit). */
    HITSELECT_B("HitSelect", "B", "waited for the first hit, then clicked faster than a reaction"),
    /** A fishing rod reeled in within a tick of the client hearing the bite, again and again (AutoFish). */
    AUTOFISH_A("AutoFish", "A", "reeled in faster than a human reacts to a bite"),
    /** Reeled in on a silent bite (volume-0 splash, 1/8000 hook nudge) sent only to it, which no human perceives. */
    AUTOFISH_B("AutoFish", "B", "reeled in on a silent bait bite only it was sent"),
    /** The position is not one the 1.8.9 movement code can reach with any input (wrong movement). */
    PREDICTION_A("Prediction", "A", "moved where no 1.8.9 input leads"),
    /** Still sprinting a tick after it started blocking with a sword; 1.8.9 stops sprint while using an item. */
    BADPACKETS_G("BadPackets", "G", "kept sprinting while blocking with a sword"),
    /** Attacked, swung, dug or clicked the world while a window was proven open (inventory KillAura). */
    BADPACKETS_H("BadPackets", "H", "attacked or clicked the world with a window open"),
    /**
     * Jumped again within 3 ticks of the last jump (a 2-block ceiling) more often in a row than a hand tapping space
     * keeps up; jumps where the delay could not matter do not end the run.
     */
    JUMP_A("Jump", "A", "jumped again within 3 ticks, every time the delay mattered (NoJumpDelay)"),
    /** The client brand (MC|Brand) names a forbidden client. The client's own word: evidence, not proof. */
    CLIENT_A("Client", "A", "brand of a forbidden client"),
    /** The Forge mod list has a forbidden mod. */
    CLIENT_B("Client", "B", "forbidden Forge mod"),
    /** A forbidden plugin channel was registered or used. */
    CLIENT_C("Client", "C", "forbidden plugin channel"),
    /** The brand does not fit the client (spoofed, sent twice, unprintable, missing) or a malformed mod list. */
    CLIENT_D("Client", "D", "brand does not fit the client (spoofed or tampered)"),
    /**
     * Moved sprinting in a tick 1.8.9 stops the sprint before the move: no forward key (OmniSprint, sprinting sideways
     * or backwards), or food 6 or less (sprint while hungry).
     */
    SPRINT_A("Sprint", "A", "sprinted without the forward key or while hungry (OmniSprint)"),
    SPRINT_B("Sprint", "B", "kept sprinting after hitting a wall or started sprinting while blind"),
    /** Moved at sprint speed while sneaking: 1.8.9 stops the sprint before the move when the sneak key scales the input. */
    SPRINT_C("Sprint", "C", "sprinted while sneaking"),
    /** Joined with another protocol than 1.8's through ViaVersion/ViaRewind; only Reach/Hitbox judge it. */
    CLIENT_E("Client", "E", "joined with a version only Reach/Hitbox judge (1.9+)"),
    /** The Forge version in the mod list belongs to another Minecraft version than the protocol (ViaMCP spoof). */
    CLIENT_F("Client", "F", "Forge version does not fit the joined version (version switcher)"),
    /** The settings packet (C15) is not one 1.8.9 writes (locale, view distance, skin bits) or never came. */
    CLIENT_G("Client", "G", "settings packet not written by a 1.8.9 client (tampered or missing)"),
    /** The brand names a client (Lunar) whose own plugin channel never came: a borrowed brand. */
    CLIENT_H("Client", "H", "brand of a known client without its channel (borrowed brand)"),
    /** The client tells together reach the score threshold: one alert with every reason. */
    CLIENT_I("Client", "I", "several client tells together (hidden or spoofed client)"),
    /** Reported on-ground where the 1.8.9 movement code proves the sent position is in the air (NoFall spoof). */
    GROUNDSPOOF_A("GroundSpoof", "A", "claimed ground in the air (NoFall)"),
    /** Reported in the air where the 1.8.9 movement code proves the sent position landed (NoGround, criticals). */
    GROUNDSPOOF_B("GroundSpoof", "B", "claimed air while standing on the ground (NoGround/Criticals)"),
    /** Dug (START/FINISH) two or more different blocks in one tick; the 1.8.9 client digs one picked block (Nuker). */
    NUKER_A("Nuker", "A", "dug several blocks in one tick"),
    /** START or FINISH on a block that was air, a liquid or fire on the client's screen: the look ray never stops there. */
    NUKER_B("Nuker", "B", "dug air or a liquid (no block there to dig)"),
    /** FINISH or ABORT at a block other than the one the client's last unfinished START named (packet mine). */
    NUKER_C("Nuker", "C", "finished or aborted a block it had not started"),
    /** First click in a container window within a tick of the window appearing, again and again (ChestStealer). */
    CHESTSTEALER_A("ChestStealer", "A", "clicked in a chest faster than a human reacts to it opening"),
    /** Shift-clicked 4+ different slots in one tick, not a shift double-click (ChestStealer). */
    CHESTSTEALER_B("ChestStealer", "B", "shift-clicked many slots in one tick"),
    /** More than 15 aimed clicks on new slots in one second of client ticks (ChestStealer, Refill, InvManager). */
    CHESTSTEALER_C("ChestStealer", "C", "clicked more slots in a second than a hand can"),
    /** Slot change or drop after an item use or attack in the same tick (silent switch: AutoPot, AutoSoup). */
    AUTOPOT_A("AutoPot", "A", "switched slot or dropped after using an item in the same tick"),
    /** Rotation that jumps for the tick of an item use and returns to where it was (silent rotation). */
    AUTOPOT_B("AutoPot", "B", "rotation jumped away for an item use and straight back"),
    /** Over all sessions, most heals (healing potion, soup) came within 2 ticks of the damage before them (AutoPot). */
    AUTOPOT_C("AutoPot", "C", "healed faster than a human reacts to damage, over many sessions"),
    /** Click in the own inventory that was never opened (no C16). */
    REFILL_A("Refill", "A", "clicked in the inventory without opening it"),
    /** First click in the own inventory faster than a human reacts to it opening. */
    REFILL_B("Refill", "B", "clicked in the inventory faster than a human reacts to it opening"),
    /** Ate or drank with ticks beyond real time; the 1.8 server counts eating per flying packet (FastEat). */
    FASTEAT_A("FastEat", "A", "ate with more ticks than real time allows"),
    /** Drew a bow with ticks beyond real time; the 1.8 server counts the draw per flying packet (FastBow). */
    FASTBOW_A("FastBow", "A", "drew a bow with more ticks than real time allows"),
    /** Bow released aimed by a rotation the camera never had: jumped for one tick and straight back (silent aim). */
    FASTBOW_B("FastBow", "B", "rotation jumped away for a bow release and straight back"),
    /** Regenerated with ticks beyond real time; the 1.8 server regenerates per flying packet (Regen). */
    REGEN_A("Regen", "A", "regenerated with more ticks than real time allows"),
    /** Placed blocks under itself, one level higher each, faster than a jump can rise (Tower). */
    TOWER_A("Tower", "A", "towered up faster than a jump rises"),
    /** Skipped ticks while frames kept running, then made them up faster than normal and hit (TickBase). */
    TICKBASE_A("TickBase", "A", "skipped ticks while running, then made them up and hit"),
    /** TickBaseA's pause with a shorter lead: 2 ticks, or more at a high ping. */
    TICKBASE_B("TickBase", "B", "skipped ticks while running (short pause), then made them up and hit"),
    /** Rotation jumped onto the attacked player, on 1.9+ also an end crystal, only for the attack and straight back. */
    KILLAURA_G("KillAura", "G", "turned onto its target only for the attack and straight back"),
    /** Keys turned against every turn of the sent yaw: the walk follows a hidden camera (Movement fix). */
    /** Every click next to a player hit, though the crosshair kept leaving it: clicks only on target (triggerbot). */
    KILLAURA_I("KillAura", "I", "clicked only while the crosshair was on a player (triggerbot)"),
    KILLAURA_H("KillAura", "H", "turned its keys against every rotation (silent aura Movement fix)"),
    /** Entity right click (C02 INTERACT/INTERACT_AT) that Minecraft.rightClickMouse cannot send (aura AutoBlock). */
    KILLAURA_J("KillAura", "J", "right-clicked a player with packets a vanilla click cannot send (aura AutoBlock)"),
    /** Attacked a fake player shown only to it, behind its view, without turning to it (360-degree aura). */
    KILLAURA_K("KillAura", "K", "attacked a bait shown only to it, behind its view"),
    /** Attacked a clone of a guard shown only to it, hidden behind the guard on every line of sight (Prison aura). */
    KILLAURA_L("KillAura", "L", "attacked a guard clone hidden behind the guard"),
    /** Three different players attacked within 10 ticks, each with its own swing (switch aura with a short delay). */
    KILLAURA_M("KillAura", "M", "attacked three different players within half a second (switch aura)"),
    /** Smoothed turn onto a new target: 5 yaw turns in a row a fixed share of the angle left to it, then the switch. */
    KILLAURA_N("KillAura", "N", "turned onto a new target with smoothed aim, then switched to it"),
    /** Item use released (C07) while no item was in use (fake unblock, NoSlow release spam). */
    BADPACKETS_I("BadPackets", "I", "released an item it was not using"),
    /** Teleport (S08) answered with a rotation the teleport did not set (NoRotate). */
    BADPACKETS_J("BadPackets", "J", "answered a teleport with its own rotation (NoRotate)"),
    /** Swing, dig, click, sprint/sneak, slot or window click sent after the tick's flying packet (post). */
    BADPACKETS_K("BadPackets", "K", "sent an action after its tick's movement packet (post)"),
    /** Position sent without moving 0.03 before the 20-tick heartbeat (NoFall/GroundSpoof resends, packet offsets). */
    BADPACKETS_L("BadPackets", "L", "sent a position it had not moved far enough to send"),
    /** Teleport (S08) never answered although a later transaction was (AntiSetback/NoTeleport). */
    BADPACKETS_M("BadPackets", "M", "ignored a teleport (AntiSetback)"),
    /** Attack, swing, dig, click or interact sent while certainly dead (death screen open). */
    BADPACKETS_N("BadPackets", "N", "attacked or clicked while dead"),
    /** C13 abilities sent while the server never allowed flight (Fly that sets isFlying). */
    BADPACKETS_O("BadPackets", "O", "sent flying abilities without being allowed to fly"),
    /** Riding: a {@code C0C} strafe/forward value no 1.8.9 key combination produces (vehicle speed, NaN). */
    BADPACKETS_P("BadPackets", "P", "steered a vehicle with a value no key gives"),
    /** A transaction answer 1.8.9 never gives: to an accepted canary or confirmation, or with accepted = false. */
    BADPACKETS_Q("BadPackets", "Q", "answered a transaction a 1.8.9 client never answers (own answers)"),
    /** C0C steering, horse jump or horse inventory while the client certainly rides nothing (disablers). */
    BADPACKETS_R("BadPackets", "R", "sent riding packets without riding anything"),
    /** A C0E action number the client's per-container counter cannot give (hand-built window clicks). */
    BADPACKETS_S("BadPackets", "S", "clicked a window with an action number its counter cannot give"),
    /** C07/C08/C0B with a field 1.8.9 fills with a constant (hand-built NoSlow/AutoBlock/AutoPot packets). */
    BADPACKETS_T("BadPackets", "T", "sent a packet field a 1.8.9 client never fills that way"),
    /** Attack or right click on a player the client has removed from its world. */
    BADPACKETS_U("BadPackets", "U", "attacked a player its client had already removed"),
    /** A yaw jump of whole turns from a quiet tick: a rotation wrapped to +-180 (1.8.9 never wraps its yaw). */
    BADPACKETS_V("BadPackets", "V", "sent a yaw wrapped by whole turns (rotation computed in +-180)"),
    /** Exact: C07 ABORT or FINISH with no START since the last one (disablers, packet miners). */
    BADPACKETS_X("BadPackets", "X", "stopped digging a block it never started"),
    /** Answers transactions from running frames while sending no flying packet (movement packets cancelled). */
    BADPACKETS_Y("BadPackets", "Y", "kept answering the server without sending its movement packets"),
    /** Horse jump stronger than the held jump key charged, or sent without releasing it (HorseJump). */
    HORSEJUMP_A("HorseJump", "A", "jumped a horse with more power than the jump key charged"),
    /** Hit on a large fireball no look of the tick met within reach (AntiFireball). */
    ANTIFIREBALL_A("AntiFireball", "A", "hit a fireball out of reach or not under the crosshair"),
    /** Exact: hit on a small fireball or wither skull, which the mouse-over never picks (AntiFireball). */
    ANTIFIREBALL_B("AntiFireball", "B", "hit a small fireball or wither skull no crosshair can pick"),
    /** Respawn before the death screen's buttons work (AutoRespawn). */
    AUTORESPAWN_A("AutoRespawn", "A", "respawned before the death screen's buttons work"),
    /** More client packets than a client can send, beyond a burst allowance (packet flood). */
    CRASHER_A("Crasher", "A", "flooded the server with packets"),
    /** Window click with a mode, button or slot the 1.8.9 client never sends. */
    CRASHER_B("Crasher", "B", "window click a client cannot send"),
    /** Book, sign or plugin message spam, or a book beyond the 1.8.9 editor's limits. */
    CRASHER_C("Crasher", "C", "book, sign or plugin message spam or oversized book"),
    /** Position or rotation that is not a finite number or lies outside the world. */
    CRASHER_D("Crasher", "D", "position or rotation not a number or outside the world"),
    /** Chat messages, commands or tab completions beyond what typing or clicking sends (chat/command flood). */
    CRASHER_E("Crasher", "E", "chat, command or tab-complete flood"),
    /** Aim heuristic: combat yaw turns with a constant non-zero acceleration (linear easing), 4 ticks in a row. */
    AIM_A("Aim", "A", "aim turned with constant acceleration"),
    /** Aim heuristic: combat yaw turns that shrink or grow by the same factor (exponential easing), 4 in a row. */
    AIM_B("Aim", "B", "aim eased by a constant factor"),
    /** Aim heuristic: yaw follows the attacked player's angle within 0.05 degrees, 4 ticks in a row. */
    AIM_C("Aim", "C", "aim tracked the target exactly"),
    /** Aim heuristic: 6 of 20 combat yaw turns are the exact same float. */
    AIM_D("Aim", "D", "repeated identical aim turns"),
    /** Aim heuristic: pitch aims at the same height on the target at changing distances, 3 times in 200 ticks. */
    AIM_E("Aim", "E", "aim locked to one height on the target"),
    /** AimAssist: of 30 slow approaches towards the attacked player, at most 1 crosses through it (legit: 2+). */
    AIM_F("Aim", "F", "crosshair settled on targets without crossing through them (aim assist)"),
    /** AimAssist: the mouse step (sensitivity) of pitch changes near fights differs from the one outside them. */
    AIM_G("Aim", "G", "mouse sensitivity changed only during fights (aim assist)"),
    /** Aim smoothing: 5 yaw turns in a row are the same share of the angle left to the target, within a mouse step. */
    AIM_H("Aim", "H", "aim turned a fixed share of the angle left to the target (smoothing)"),
    /** Aim spread: the aim error on 20 hits barely moved while the direction to the target spread 10+ degrees. */
    AIM_I("Aim", "I", "hit the same spot of a moving target every time (aim error spread under 1 degree)"),
    // AimJ (the turn's correlation with the target's moves peaked at 0-1 ticks) and AimO (the yaw tracked with a frozen
    // pitch) went into AimP on 2026-12-22. The IDs are never reused.
    /**
     * GCD fix: in fights, 21 of 24 turns whose float tells land on the float of a turn applied once per tick by whole
     * mouse steps, not on the one a mouse makes frame by frame.
     */
    AIM_K("Aim", "K", "aim turned by whole mouse steps once per tick, not frame by frame like a mouse (GCD fix)"),
    /**
     * One frame per tick: in fights, 96 telling turns in a row land on the float one frame of their whole mouse counts
     * makes, while the player's calm turns are spread over several frames (smoothing in whole mouse steps, no GCD fix).
     */
    AIM_L("Aim", "L", "aim turned by whole mouse steps in one frame per tick in fights, not frame by frame (smoothing)"),
    /**
     * Smoothing assist: in fights each tick's turn closes a share of the angle left to the target with none of a
     * hand's momentum (least-squares share minus momentum over 300 fight ticks above 0.15; legit at most -0.20).
     */
    AIM_M("Aim", "M", "aim closed a share of the angle to the target each tick without a hand's momentum (smoothing)"),
    AIM_N("Aim", "N", "combat mouse acceleration distribution differs from calm turns"),
    /**
     * The aim follows the target without a hand: over 400 fight ticks (or up to 12 times that) the yaw answers the
     * unforeseeable part of the target's moves in the same tick or within 100 ms of the first frame that shows them (a
     * hand needs 150-250 ms), or the yaw tracks the target on 12 ticks of one fight (more at high sensitivity) while the
     * pitch stays the exact same float (legit at most 6).
     */
    AIM_P("Aim", "P", "aim followed the target like no hand can: faster than it can be seen, or with a frozen pitch"),
    PACKETORDER_A("PacketOrder", "A", "clicked an entity and a block, or two different things, in one tick"),
    PACKETORDER_B("PacketOrder", "B", "dug a block without swinging its arm in that tick"),
    /** A C09 neither at the tick start nor directly before its action: slot switched and back (NoSlow/AutoBlock). */
    PACKETORDER_C("PacketOrder", "C", "switched slot where a 1.8.9 client never sends it (NoSlow/AutoBlock switch)"),
    /** A C08 block/use click while a sword block or bow draw from an earlier tick surely still goes on (AutoBlock). */
    AUTOBLOCK_A("AutoBlock", "A", "blocked again without unblocking (C08 while still blocking)"),
    /** A C07 release and a C08 block/use click in one tick, either order; runTick does only one of the two. */
    AUTOBLOCK_B("AutoBlock", "B", "unblocked and blocked in the same tick"),
    PINGSPOOF_G("PingSpoof", "G", "transaction answers held back while keep-alives pass (only C0F delayed)"),
    /** A tick that moved by a knockback arrived before the answer to the transaction written ahead of the S12. */
    PINGSPOOF_H("PingSpoof", "H", "moved by a knockback before answering the transaction sent ahead of it"),
    /** Backtrack, FakeLag, Blink and PingSpoof failures of 2+ checks that add up to more than one confirmed check. */
    LAGSCORE_A("LagScore", "A", "several lag checks failed just below their limits together"),
    // CombatScoreA ("several combat measurements at the edge of legit together") was removed 2026-12-21 (the owner):
    // every cheat trace it flagged is flagged by another check. The ID is never reused.
    /** Switched to the tool for the block in the tick digging started, 2 digs in a row (AutoTool). */
    AUTOTOOL_A("AutoTool", "A", "switched to the right tool in the tick it started digging, dig after dig"),
    /** Another slot in the tick of a hit on a player, hit after hit (AutoWeapon, attribute swap). */
    AUTOTOOL_B("AutoTool", "B", "switched to another slot in the tick of the hit, hit after hit"),
    /** Climbed a ladder or vine faster than 1.8.9 climbs (FastLadder). */
    FASTLADDER_A("FastLadder", "A", "climbed a ladder or vine faster than possible"),
    /**
     * Reach, aim, accuracy, clicks and ping each compared with the player's own earlier minutes (CUSUM): two or more
     * of them shifted towards cheating at the same time (a cheat switched on mid-session).
     */
    SHIFT_A("Shift", "A", "several measurements changed at once against the player's own earlier minutes"),
    /**
     * A right click's hit point ({@code C02 INTERACT_AT}, relative to where the client showed the target) is on no
     * legitimate look ray from any position the client could have shown the target at: the client showed it
     * somewhere else (Misplace) or aimed along a ray it did not send.
     */
    MISPLACE_A("Misplace", "A", "block-hit point shows the target where no legitimate view had it"),
    /**
     * Hits beyond reach under the player's own aim interpretation, counted over a long window: the reach a small
     * Misplace (target drawn a little closer) gives now and then, which ReachA, HitboxB and HitboxC each see too
     * rarely to confirm.
     */
    MISPLACE_B("Misplace", "B", "hits a little beyond reach now and then over a long time (small misplace)"),
    /** A right click's hit point lies outside the vanilla hitbox around the client's own view of the target. */
    HITBOX_D("Hitbox", "D", "block-hit point outside the vanilla hitbox (grown hitbox)"),
    /**
     * A right click's hit point lies on the target's box moved towards the attacker (a Reach module that moves the box
     * instead of lengthening the ray, Drip Lite), outside the vanilla box, where only such a move or a grown box puts it.
     */
    REACH_D("Reach", "D", "block-hit point on the target's box moved towards the player (box-moving reach)"),
    /**
     * WallA's or WallC's proof holds once blocks the 1.8.9 look ray stops on that are not full cubes count too (slabs,
     * stairs, fences, panes, walls, gates, doors, trapdoors, signs, plants, cobwebs), each by its ray shape.
     */
    WALL_D("Wall", "D", "attack through slabs, stairs, fences, panes, doors, plants or cobwebs"),
    WALL_E("Wall", "E", "attack aimed through another player"),
    /** A dig (START or FINISH) of a full cube on a face whose plane every possible eye point is behind. */
    INTERACT_E("Interact", "E", "dug a block face its eye was behind"),
    /** A window click or close while the window was open a whole tick and the last C0B still said sprinting. */
    INVENTORY_WALK_D("InventoryWalk", "D", "clicked or closed a window while still sprinting"),
    CRASHER_F("Crasher", "F", "creative action outside creative or a tab completion longer than the chat field"),
    BADPACKETS_W("BadPackets", "W", "spectated (C18) outside spectator mode"),
    PACKETORDER_D("PacketOrder", "D", "opened or closed a window, clicked in it or dropped in an order no tick sends"),
    PACKETORDER_E("PacketOrder", "E", "picked up and shift-clicked items in the same tick"),
    /** Modern servers: the client moves its vehicle itself; one that climbs, hovers or drops as no vehicle does. */
    VEHICLE_A("Vehicle", "A", "flew a boat or mount (BoatFly)"),
    /** Modern servers: more speed than the last tick's motion, the ground and the keys give. */
    VEHICLE_B("Vehicle", "B", "moved a boat or mount faster than it can go"),
    /** Modern servers: vehicle moves no client tick sends, or a move the server took back and the client ignored. */
    VEHICLE_C("Vehicle", "C", "sent vehicle moves no client sends"),
    /** Hits and places end crystals sooner than a hand can answer to them, or aims at their exact middle. */
    CRYSTALAURA_A("CrystalAura", "A", "placed, hit or aimed at end crystals as no hand can"),
    /** Three clicks and two slot changes within 2 ticks, or exactly as many ticks apart every time. */
    ANCHORAURA_A("AnchorAura", "A", "placed, charged and set off respawn anchors as no hand can"),
    /** A new totem in a hand within 2 ticks of the client seeing one pop, or exactly as many ticks after every pop. */
    AUTOTOTEM_A("AutoTotem", "A", "had a new totem in hand after a pop as no hand can"),
    /** Modern servers: a right click on a block whose point, hand or prediction number the game never sends. */
    INTERACT_F("Interact", "F", "clicked or dug a block as the game never does");

    private final String family;
    private final String letter;
    private final String description;

    CheckType(String family, String letter, String description) {
        this.family = family;
        this.letter = letter;
        this.description = description;
    }

    public String family() {
        return family;
    }

    /** Stable ID such as {@code ReachA}. */
    public String id() {
        return family + letter;
    }

    public String description() {
        return description;
    }

    /** Case-insensitive lookup by {@link #id()}; null if unknown. */
    public static CheckType byId(String id) {
        for (CheckType t : values()) {
            if (t.id().equalsIgnoreCase(id)) {
                return t;
            }
        }
        return null;
    }
}
