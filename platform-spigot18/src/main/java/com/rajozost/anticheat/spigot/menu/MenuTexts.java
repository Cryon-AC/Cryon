package com.rajozost.anticheat.spigot.menu;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.spigot.Punisher;

import java.util.EnumMap;
import java.util.Map;

/** What each rule and each Anti-ESP switch is called and does, in the menu's words. */
final class MenuTexts {

    private static final Map<CheckType, String> CHECK_TEXT = new EnumMap<>(CheckType.class);

    static {

        CHECK_TEXT.put(CheckType.REACH_A, "The aim line's distance to the target is over reach.");
        CHECK_TEXT.put(CheckType.REACH_B, "Even the target's closest point is over reach.");
        CHECK_TEXT.put(CheckType.REACH_C, "Right-clicked a player or mob further away than reach (aura AutoBlock range).");
        CHECK_TEXT.put(CheckType.HITBOX_A, "The aim line does not hit the hitbox.");
        CHECK_TEXT.put(CheckType.HITBOX_B, "The aim line only hits within reach if the hitbox is bigger.");
        CHECK_TEXT.put(CheckType.HITBOX_D, "A block-hit's hit point lies outside the vanilla hitbox (bigger hitbox).");
        CHECK_TEXT.put(CheckType.REACH_D, "A block-hit's hit point lies on the target's hitbox moved closer to the player"
                + " (reach that moves the box, Drip Lite).");
        CHECK_TEXT.put(CheckType.MISPLACE_A, "A block-hit's hit point is off every aim line to where the target really"
                + " was: the client showed it moved.");
        CHECK_TEXT.put(CheckType.MISPLACE_B, "Now and then a hit a little over reach, remembered over hundreds of hits.");
        CHECK_TEXT.put(CheckType.KILLAURA_A, "Attack packets in an order vanilla never sends.");
        CHECK_TEXT.put(CheckType.KILLAURA_D, "Combat rotation not made by a mouse.");
        CHECK_TEXT.put(CheckType.KILLAURA_E, "Hit while the sword was blocking (AutoBlock) or in the same tick as a block.");
        CHECK_TEXT.put(CheckType.KILLAURA_F, "Turned 15+ degrees in one tick exactly onto a player and stopped (aura snap).");
        CHECK_TEXT.put(CheckType.WALL_A, "Attack through a solid wall.");
        CHECK_TEXT.put(CheckType.WALL_B, "Attack through another player.");
        CHECK_TEXT.put(CheckType.WALL_C, "Aimed through a solid wall, even though a small part of the target could be seen.");
        CHECK_TEXT.put(CheckType.WALL_D, "Attack through slabs, stairs, fences, panes, doors, plants or cobwebs, which stop a vanilla hit too.");
        CHECK_TEXT.put(CheckType.WALL_E, "Attack aimed through another player: the look ray reaches that player first, so a vanilla hit lands on them.");
        CHECK_TEXT.put(CheckType.TIMER_A, "The client ticks faster than 20 per second.");
        CHECK_TEXT.put(CheckType.TIMER_B, "The client ticks slower than 20 per second.");
        CHECK_TEXT.put(CheckType.BACKTRACK_A, "Incoming packets held back during combat.");
        CHECK_TEXT.put(CheckType.BACKTRACK_B, "Incoming packets held back a large part of the time, also out of combat.");
        CHECK_TEXT.put(CheckType.BACKTRACK_C, "Incoming packets held back briefly from one hit to the next.");
        CHECK_TEXT.put(CheckType.BACKTRACK_F, "Answers were late when the opponent moved away next and early when it"
                + " came closer, or the answer sent after others moved was held back and the one before it not: the"
                + " client claims to see others later (smart Backtrack), at any ping.");
        CHECK_TEXT.put(CheckType.BACKTRACK_G, "The fastest answer is slower in fight after fight than out of combat: a"
                + " fixed Backtrack, from a few milliseconds in 3 fights to 60 ms+ in 2, at any ping.");
        CHECK_TEXT.put(CheckType.BACKTRACK_E, "Hits only land where the opponent stood longer ago than the player's "
                + "ping explains. The hit is rejected (no damage, no knockback). Log only.");
        CHECK_TEXT.put(CheckType.FAKELAG_A, "Own packets held back during combat.");
        CHECK_TEXT.put(CheckType.FAKELAG_C, "Keep-alive sent past own packets that were held back.");
        CHECK_TEXT.put(CheckType.FAKELAG_D, "Own packets held, or the whole client stopped, until the player attacks or"
                + " the target is in reach, stall after stall (FakeLag with flush on attack, LagRange), at any ping.");
        CHECK_TEXT.put(CheckType.BLINK_B, "Ticks held back while the connection provably worked.");
        CHECK_TEXT.put(CheckType.BLINK_D, "Ticks held back under a second, equally long many times in a row.");
        CHECK_TEXT.put(CheckType.BLINK_E, "Ticks held back for 2 s or more while the client handled the server's"
                + " packets on time (long blink, e.g. from spawn to a safe zone).");
        CHECK_TEXT.put(CheckType.BLINK_F, "Ticks held back over half a second twice in 30 s at low ping,"
                + " whatever the length and direction (repeated blink).");
        CHECK_TEXT.put(CheckType.BLINK_G, "The server's packets held back after the client's machine received them,"
                + " while the player keeps ticking (Blink In). Linux and direct connection only (not behind a proxy).");
        CHECK_TEXT.put(CheckType.VELOCITY_E, "Jumps exactly in the knockback tick again and again, but never too early "
                + "(jump reset module, e.g. Drip Legit).");
        CHECK_TEXT.put(CheckType.VELOCITY_G, "Hits exactly in the tick the knockback lands, far more often than the player's "
                + "own click rate allows (the hit cuts 40 % of the knockback: attack-reduce velocity).");
        CHECK_TEXT.put(CheckType.VELOCITY_I, "Jumps in the very tick the knockback lands far more often than a tick "
                + "before it (jump reset module, also one that hops at random to hide it).");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_A, "Clicks faster than the allowed rate.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_B, "Clicks spread by a program: long pauses never come in pairs.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_C, "Clicks far faster than a human for half a second.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_D, "Clicks in almost every tick: too even for a hand.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_E, "Fast clicks without a single double click or long gap: no hand.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_G, "5-10 clicks/s on a fixed delay: steadier than a hand.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_H, "Click gaps always between the same shortest and longest: a random delay with bounds.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_I, "A click in every tick again and again: a clicker held down for moments.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_J, "Slow click gaps that stop dead at one longest gap: a random delay with a fixed drop.");
        CHECK_TEXT.put(CheckType.INVENTORY_WALK_A, "Moved as if walking with an inventory open.");
        CHECK_TEXT.put(CheckType.INVENTORY_WALK_B, "Turned the camera with an inventory open (the mouse does not steer the camera in a GUI).");
        CHECK_TEXT.put(CheckType.INVENTORY_WALK_C, "Walked or jumped with an inventory open: the movement needs keys, which a GUI releases (InvMove).");
        CHECK_TEXT.put(CheckType.INVENTORY_WALK_D, "Clicked or closed a window while still sprinting: a GUI releases the keys in its first tick (InvMove).");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DELAY_B, "Held back its knockback slightly, every time.");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DELAY_C, "Holds back its knockback now and then, far more often than its "
                + "connection lags (rare long holds).");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DELAY_D, "Slows its own ticks right after its knockback and catches up later "
                + "(timer on the hit).");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DELAY_E, "Froze and held back its knockback far more often than its "
                + "connection lags (holds hidden behind stopped ticks).");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DISPLACE_B, "Kept yaw turned away until the hit.");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DISPLACE_C, "Yaw turned away for the hit at an angle no mouse made.");
        CHECK_TEXT.put(CheckType.CRITICALS_A, "Position packet a 1.8.9 client does not send, at a hit.");
        CHECK_TEXT.put(CheckType.CRITICALS_B, "Back at ground height in the air without landing, at a hit.");
        CHECK_TEXT.put(CheckType.CRITICALS_C, "The client ticks slower on the way down after a jump during combat.");
        CHECK_TEXT.put(CheckType.CRITICALS_D, "Hit sent while movement was held back in the air.");
        CHECK_TEXT.put(CheckType.CRITICALS_E, "Critical hit after a mini hop no 1.8.9 key gives (MiniJump, LowHop, packet hop).");
        CHECK_TEXT.put(CheckType.FASTBREAK_A, "Broke a block faster than hardness and tool allow.");
        CHECK_TEXT.put(CheckType.FASTPLACE_A, "Clicked every tick many times in a row (held button: every 4th).");
        CHECK_TEXT.put(CheckType.PHASE_A, "Went into a full block it was not in before (vanilla collision always stops).");
        CHECK_TEXT.put(CheckType.PHASE_B, "Got through a full block in one tick, which no 1.8.9 movement can.");
        CHECK_TEXT.put(CheckType.PHASE_C, "Went into a door, gate, fence, pane, slab or other block shape it was not in before.");
        CHECK_TEXT.put(CheckType.PHASE_D, "Got through a door, gate, fence, pane or other block shape in one tick.");
        CHECK_TEXT.put(CheckType.PREDICTION_A, "Stood somewhere no 1.8.9 input can lead to (deviation from the "
                + "predicted position).");
        CHECK_TEXT.put(CheckType.GROUNDSPOOF_A, "Said \"on ground\" mid-air where the position is exactly a fall "
                + "(NoFall: avoids fall damage).");
        CHECK_TEXT.put(CheckType.GROUNDSPOOF_B, "Said \"in the air\" where the position is exactly a landing on the ground "
                + "(NoGround/Criticals: free critical hits).");
        CHECK_TEXT.put(CheckType.SPRINT_A, "Sprinted sideways/backwards (no forward input explains the movement)"
                + " or with 6 or less food.");
        CHECK_TEXT.put(CheckType.JUMP_A, "Jumped again within 3 ticks of the last jump (2-block ceiling) more than 16 "
                + "times in a row without ever waiting on the ground; open-ground jumps do not end the run.");
        CHECK_TEXT.put(CheckType.SCAFFOLD_A, "Clicked a block face the eyes were behind.");
        CHECK_TEXT.put(CheckType.SCAFFOLD_B, "Clicked a point it was not looking at.");
        CHECK_TEXT.put(CheckType.SCAFFOLD_C, "Clicked a block further away than 4.5 blocks.");
        CHECK_TEXT.put(CheckType.SCAFFOLD_D, "Turned towards the block only for the click and straight back (silent rotations).");
        CHECK_TEXT.put(CheckType.SCAFFOLD_E, "Hit the same point on every new block, even though the aim had to move (computed aim).");
        CHECK_TEXT.put(CheckType.SCAFFOLD_F, "Clicked air, water, lava or fire, which the crosshair can never stop on (AirPlace, LiquidPlace).");
        CHECK_TEXT.put(CheckType.SCAFFOLD_H, "Clicked a point that is not on the block face it named (the block goes where the crosshair could not put it).");
        CHECK_TEXT.put(CheckType.SCAFFOLD_I, "Turned away to place a block and came back to exactly the same look as before (silent rotations).");
        CHECK_TEXT.put(CheckType.CLIENT_A, "The brand (MC|Brand) contains a banned client name.");
        CHECK_TEXT.put(CheckType.CLIENT_B, "The Forge mod list has a banned mod.");
        CHECK_TEXT.put(CheckType.CLIENT_C, "Registered or used a banned plugin channel.");
        CHECK_TEXT.put(CheckType.AUTOBLOCK_A, "Sent a new block (C08) while the sword block from an earlier tick was still running, without releasing (vanilla never right-clicks during use). Packet/fake AutoBlock.");
        CHECK_TEXT.put(CheckType.AUTOBLOCK_B, "Released (C07) and blocked (C08) in the same tick (vanilla only does one per tick). AutoBlock around the hit, NoSlow switch.");
        CHECK_TEXT.put(CheckType.PACKETORDER_A, "Hit/right-clicked an entity and a block, or two different things, in the same tick (vanilla: one crosshair target per tick). Aura + Scaffold/Nuker, multi-aura.");
        CHECK_TEXT.put(CheckType.PACKETORDER_C, "Switched hotbar slot where a 1.8.9 client never sends it: in the middle of a tick, or back in the tick after a click. NoSlow and AutoBlock switch modes, AutoPot, AutoSoup, AutoTool.");
        CHECK_TEXT.put(CheckType.PACKETORDER_D, "Opened the inventory, dropped an item or clicked a window in an order no tick sends, or fought in the tick a window closed (AutoArmor, InventoryCleaner, AutoPot, ChestStealer).");
        CHECK_TEXT.put(CheckType.CRYSTALAURA_A, "Places and hits end crystals the moment the last one is gone or the new one is there, before a hand can react, aims at their exact middle, or hits exactly as many ticks apart every time.");
        CHECK_TEXT.put(CheckType.ANCHORAURA_A, "Places, charges and sets off respawn anchors within 2 ticks, or in exactly the same ticks every time.");
        CHECK_TEXT.put(CheckType.AUTOTOTEM_A, "Has a new totem in hand within 2 ticks of seeing one pop, or exactly as many ticks after every pop.");
        CHECK_TEXT.put(CheckType.PACKETORDER_E, "Picked up and shift-clicked items in the same tick (vanilla: all clicks of a tick see the same shift key). AutoArmor, InventoryCleaner, Refill.");
        CHECK_TEXT.put(CheckType.PACKETORDER_B, "Dug (START/FINISH) without an arm swing in the same tick (vanilla always swings). Packet Nuker, FastBreak, GhostHand.");
        CHECK_TEXT.put(CheckType.AUTOTOOL_A, "Switched to the tool in the tick digging started, twice or more in a row.");
        CHECK_TEXT.put(CheckType.AUTOTOOL_B, "Switched to another slot in the tick of the hit in 14 of the last 16 hits on players.");
        CHECK_TEXT.put(CheckType.NUKER_A, "Dug two or more different blocks in one tick (vanilla: one).");
        CHECK_TEXT.put(CheckType.NUKER_B, "Started or finished digging air, water, lava or fire, which the crosshair can never stop on.");
        CHECK_TEXT.put(CheckType.NUKER_C, "Finished or aborted a block other than the one it started (vanilla: always the started block).");
        CHECK_TEXT.put(CheckType.CHESTSTEALER_A, "Clicked in a chest at most one tick after it opened, three times in a row.");
        CHECK_TEXT.put(CheckType.CHESTSTEALER_B, "Shift-clicked four or more different slots in one tick.");
        CHECK_TEXT.put(CheckType.CHESTSTEALER_C, "Clicked more than 15 different slots in one second (provisional, log only).");
        CHECK_TEXT.put(CheckType.AUTOPOT_A, "Switched slot or dropped an item in the same tick as a hit or an item use.");
        CHECK_TEXT.put(CheckType.AUTOPOT_B, "The aim jumped away for an item use and exactly back, twice.");
        CHECK_TEXT.put(CheckType.AUTOPOT_C, "Over all sessions, most heals (potion, soup) came within 2 ticks of the hit before them (no human reaction).");
        CHECK_TEXT.put(CheckType.REFILL_A, "Clicked in its inventory without having opened it.");
        CHECK_TEXT.put(CheckType.REFILL_B, "Clicked in the inventory at most one tick after it opened, three times in a row.");
        CHECK_TEXT.put(CheckType.FASTBOW_B, "The aim jumped away when the bow was released and exactly back (silent bow aimbot), twice.");
        CHECK_TEXT.put(CheckType.TICKBASE_A, "Skipped ticks while frames provably ran (answers to transactions), then"
                + " made them up and hit.");
        CHECK_TEXT.put(CheckType.TICKBASE_B, "Like TickBaseA with a shorter proof (a pause of 2 ticks, or more at a"
                + " high ping).");
        CHECK_TEXT.put(CheckType.TOWER_A, "Placed blocks under itself, one layer higher each time, in fewer ticks than a jump takes.");
        CHECK_TEXT.put(CheckType.CLIENT_D, "The brand does not match the client (fake, sent twice, missing).");
        CHECK_TEXT.put(CheckType.CLIENT_E, "Joined with a version other than 1.8 (Via): only Reach/Hitbox, Timer, Velocity, KillAura, AutoClicker and PredictionA judge it.");
        CHECK_TEXT.put(CheckType.CLIENT_F, "The Forge version does not match the version it joined with (version switcher).");
        CHECK_TEXT.put(CheckType.CLIENT_G, "The settings packet (C15) is not written by a 1.8.9 client or never came.");
        CHECK_TEXT.put(CheckType.CLIENT_H, "The brand says Lunar, but Lunar's own channel never came (borrowed brand).");
        CHECK_TEXT.put(CheckType.CLIENT_I, "Several client signs together: hidden or forged client (combined score).");
        CHECK_TEXT.put(CheckType.INTERACT_A, "Used or dug a block through a wall of full blocks.");
        CHECK_TEXT.put(CheckType.INTERACT_B, "Used or dug a block through another player.");
        CHECK_TEXT.put(CheckType.INTERACT_C, "Dug a block further away than 4.5 blocks.");
        CHECK_TEXT.put(CheckType.INTERACT_D, "Dug a block it was not looking at.");
        CHECK_TEXT.put(CheckType.INTERACT_F, "Clicked or dug a block as the game never does: past its look, out of reach,"
                + " with the off hand alone or with a made-up packet (modern servers).");
        CHECK_TEXT.put(CheckType.INTERACT_E, "Dug a face of a block that faces away from its eye (Nuker, packet miner).");
        CHECK_TEXT.put(CheckType.FASTPLACE_C, "Clicked at a fixed beat every 2nd or 3rd tick many times in a row (held button: every 4th).");
        CHECK_TEXT.put(CheckType.FASTPLACE_B, "Clicked two different blocks in the same tick.");
        CHECK_TEXT.put(CheckType.PINGSPOOF_A, "Answered a keep-alive after a transaction sent later.");
        CHECK_TEXT.put(CheckType.PINGSPOOF_B, "Answered a keep-alive the server never sent.");
        CHECK_TEXT.put(CheckType.PINGSPOOF_E, "The in-game ping is far above the ping from the server list right before join (constant FakeLag/Backtrack, also behind TCPShield).");
        CHECK_TEXT.put(CheckType.PINGSPOOF_G, "Transaction answers held back while keep-alives get through: the ping that lag checks and the hit window use is inflated (FakeLag/Backtrack that only delays C0F).");
        CHECK_TEXT.put(CheckType.PINGSPOOF_H, "Moved by a knockback in a tick sent before the answer to the transaction written ahead of it: ping spoof that holds keep-alive and transaction answers while the ticks go out (impossible for vanilla at any ping).");
        CHECK_TEXT.put(CheckType.PINGSPOOF_F, "The in-game ping is far above the ping measured at login, before the client had a world (constant FakeLag/Backtrack, also on Direct Connect and behind TCPShield).");
        CHECK_TEXT.put(CheckType.PINGSPOOF_D, "Transaction answers held back long after the client's machine had"
                + " received them, again and again (FakeLag only in fights). Low ping only.");
        CHECK_TEXT.put(CheckType.PINGSPOOF_C, "The game's ping far above the network's own ping (the server's TCP measurement): packets held back in the client (FakeLag/Backtrack). Requires Linux and a direct connection.");
        CHECK_TEXT.put(CheckType.BADPACKETS_A, "Skipped transactions or answered one that was never sent.");
        CHECK_TEXT.put(CheckType.BADPACKETS_C, "Pitch over 90, hotbar slot outside 0-8, or a hit or right click on itself.");
        CHECK_TEXT.put(CheckType.BADPACKETS_D, "Sent the same rotation or the same hotbar slot again unchanged.");
        CHECK_TEXT.put(CheckType.HITSELECT_A, "No click in the 9 ticks after 20 hits in a row (target within reach), next hit in tick 10-12 at least 18 times.");
        CHECK_TEXT.put(CheckType.HITSELECT_B, "Stood by a player without clicking, got hit and clicked within 1 tick, far more often than its own pauses end so (waits for the first hit).");
        CHECK_TEXT.put(CheckType.BLOCKHIT_A, "Held packets back so that its sword block stayed up on the server: through a hit, or between its own hits (AutoBlock).");
        CHECK_TEXT.put(CheckType.WTAP_B, "NoStop: sent START_SPRINTING again without STOP in between, so every hit gets sprint knockback. 1.8.9 always alternates between START and STOP.");
        CHECK_TEXT.put(CheckType.WTAP_A, "Stopped sprinting in the tick of the hit and started again the next tick, 12 of the last 16 resets.");
        CHECK_TEXT.put(CheckType.WTAP_D, "Stopped sprinting in the very tick of its hit on a player and started again without a double tap or the server's echo, 18 of the last 20 resets.");
        CHECK_TEXT.put(CheckType.WTAP_E, "Stopped sprinting the same number of ticks (1+) after its hit on a player in 40 resets in a row.");
        CHECK_TEXT.put(CheckType.BADPACKETS_F, "Two sprint or two sneak packets in the same tick (NoStop).");
        CHECK_TEXT.put(CheckType.BADPACKETS_G, "Kept sprinting while blocking with the sword (NoSlow).");
        CHECK_TEXT.put(CheckType.KILLAURA_H, "The keys turn against every single rotation, so the walking follows a hidden "
                + "camera (silent aura with Movement fix).");
        CHECK_TEXT.put(CheckType.KILLAURA_I, "Only clicks when the aim is on a player (triggerbot): no misses even when the target slides out, "
                + "or only misses while the aim is on the target.");
        CHECK_TEXT.put(CheckType.KILLAURA_M, "Hit three different players within half a second, each hit with its own "
                + "swing, and went on turning from one to the next faster than a hand keeps up (switch aura).");
        CHECK_TEXT.put(CheckType.KILLAURA_J, "Right-click on a player with packets a vanilla click cannot send (aura AutoBlock "
                + "with interact).");
        CHECK_TEXT.put(CheckType.KILLAURA_G, "The aim jumped onto the target only for the hit and exactly back (silent aura).");
        CHECK_TEXT.put(CheckType.AIM_H, "5 turns in a row were the same share of the angle left to the target (smoothing), or most turns onto a player were at full speed from their first tick.");
        CHECK_TEXT.put(CheckType.AIM_M, "Over 15 seconds of fighting each turn closed a share of the angle left to the target without "
                + "carrying on from the last turn like a hand does. Catches smoothing aim assists, also when spread over every frame.");
        CHECK_TEXT.put(CheckType.AIM_P, "The aim followed the target like no hand can: over 20+ seconds of fighting it answered the target's sudden "
                + "moves within 100 ms of seeing them (a human needs 150-250 ms), or it tracked the target for 12+ ticks while the pitch did not "
                + "move at all. Catches tracking auras and aim assists, also ones that only help the player's own hand.");
        CHECK_TEXT.put(CheckType.BADPACKETS_I, "Released an item (C07) it was not using (fake unblock, NoSlow spam).");
        CHECK_TEXT.put(CheckType.ANTIFIREBALL_A, "Hit a fireball from beyond reach or without looking at it.");
        CHECK_TEXT.put(CheckType.ANTIFIREBALL_B, "Hit a blaze's small fireball or a wither skull, which no crosshair can hit.");
        CHECK_TEXT.put(CheckType.VEHICLE_A, "Boat or mount hung in the air, rose or fell as vanilla physics does not (BoatFly).");
        CHECK_TEXT.put(CheckType.VEHICLE_B, "Boat or mount went faster than its last move, the ground and its keys allow.");
        CHECK_TEXT.put(CheckType.VEHICLE_C, "Vehicle moves no client sends: two in one tick, without a vehicle, or ignoring the server's correction.");
        CHECK_TEXT.put(CheckType.HORSEJUMP_A, "Horse jump with more power than the ticks the space bar was held (full jump on a tap).");
        CHECK_TEXT.put(CheckType.BADPACKETS_J, "Answered a teleport with its own rotation instead of the server's (NoRotate).");
        CHECK_TEXT.put(CheckType.BADPACKETS_Q, "Answered a decoy transaction that 1.8.9 never answers: the client makes its own answers (disabler, ping spoof, backtrack).");
        CHECK_TEXT.put(CheckType.BADPACKETS_T, "Sent C07/C08/C0B with fields 1.8.9 always fills the same way (e.g. release at -1,-1,-1): the packet is hand-built (NoSlow, AutoBlock, AutoPot).");
        CHECK_TEXT.put(CheckType.BADPACKETS_V, "Yaw jumped whole turns (e.g. 179 to -179) from a calm tick: rotation computed in ±180 and sent without adding it to the client's yaw (aura). 1.8.9 never wraps yaw.");
        CHECK_TEXT.put(CheckType.BADPACKETS_W, "Sent a spectate packet outside spectator mode (only the spectator menu sends it).");
        CHECK_TEXT.put(CheckType.BADPACKETS_X, "Aborted a dig it had not started, or finished two digs with one start (disabler, packet miner). 1.8.9 only aborts a dig it started.");
        CHECK_TEXT.put(CheckType.BADPACKETS_Y, "Kept answering the server but sent no movement packets (Freecam, PotionSaver, Freeze). 1.8.9 sends one every tick, also when standing still.");
        CHECK_TEXT.put(CheckType.BADPACKETS_U, "Hit a player the client had already removed from its world (aura with a stored target, backtrack).");
        CHECK_TEXT.put(CheckType.BADPACKETS_S, "Click in a window with a click number the client's counter cannot give: the click is hand-built (InvManager, ChestStealer, AutoArmor).");
        CHECK_TEXT.put(CheckType.BADPACKETS_R, "Sent riding packets (C0C, horse jump, horse inventory) without sitting on anything (disabler).");
        CHECK_TEXT.put(CheckType.BADPACKETS_P, "Steered a horse/boat (C0C) with a value no keys can give (vehicle speed).");
        CHECK_TEXT.put(CheckType.BADPACKETS_O, "Sent flying abilities (C13) although the server did not allow flight (Fly).");
        CHECK_TEXT.put(CheckType.BADPACKETS_N, "Hit, swung or clicked while the player was dead (the death screen was open).");
        CHECK_TEXT.put(CheckType.BADPACKETS_M, "Ignored a teleport from the server (AntiSetback/NoTeleport): never answered S08.");
        CHECK_TEXT.put(CheckType.BADPACKETS_L, "Sent a position without having moved 0.03 block (NoFall, GroundSpoof, packet Criticals).");
        CHECK_TEXT.put(CheckType.BADPACKETS_K, "Sent swing, click, slot switch or sprint after the tick's movement packet (post).");
        CHECK_TEXT.put(CheckType.CRASHER_A, "More packets than a client can send (packet flood).");
        CHECK_TEXT.put(CheckType.CRASHER_B, "Window click with a mode, button or slot 1.8.9 never sends.");
        CHECK_TEXT.put(CheckType.CRASHER_C, "Spam with books, signs or plugin messages, or a book over the limits.");
        CHECK_TEXT.put(CheckType.CRASHER_D, "Position or rotation that is not a number or lies outside the world.");
        CHECK_TEXT.put(CheckType.CRASHER_E, "More chat messages, commands or tab completions than typing or clicking sends (flood).");
        CHECK_TEXT.put(CheckType.CRASHER_F, "A creative inventory packet outside creative, or a tab completion longer than the chat field holds.");
        CHECK_TEXT.put(CheckType.BADPACKETS_H, "Hit, swung, dug or clicked with a window open (inventory aura).");
        CHECK_TEXT.put(CheckType.AUTOFISH_A, "Reeled the rod in at most one tick after the bite, three times in a row.");
        CHECK_TEXT.put(CheckType.AUTOFISH_B, "Reeled the rod in on a silent fake bite that only it was sent (bait),"
                + " three times in a row. Off by default.");
        CHECK_TEXT.put(CheckType.BADPACKETS_E, "Over 20 movement packets in a row without a position (Freecam).");
        CHECK_TEXT.put(CheckType.BADPACKETS_B, "Left a transaction unanswered for over a second while it kept ticking.");
    }

    static String ruleText(CheckType type) {
        String via = viaText(type.family());
        return description(type) + (via == null ? "" : " " + via);
    }

    /**
     * How a 1.9+ client (ViaVersion) is judged by this family: its version branch (CheckRegistry.attach, the
     * non-fullChecks branch, and Punisher.viaFlagOnly); null when only 1.8.9 and 1.7 clients are.
     */
    static String viaText(String family) {
        if (family.equals("Reach") || family.equals("Hitbox")) {
            return "1.9+ clients: judged with their version's reach and hitboxes.";
        }
        return Punisher.viaFlagOnly(family)
                ? "1.9+ clients: judged with their version's rules (flag only, no setback, hit cancel or ban)." : null;
    }

    static String description(CheckType type) {
        String text = CHECK_TEXT.get(type);
        return text == null ? type.description() : text;
    }

    static String shieldName(ShieldOption option) {
        switch (option) {
            case HEALTH:
                return "Health";
            case EFFECTS:
                return "Effects";
            case EQUIPMENT:
                return "Equipment";
            case NAMES:
                return "Names";
            default:
                return option.key();
        }
    }

    static String shieldText(ShieldOption option) {
        switch (option) {
            case HEALTH:
                return "Fake health and absorption for other players.";
            case EFFECTS:
                return "Hide other players' potion effects.";
            case EQUIPMENT:
                return "Strip durability and enchants from others' equipment (the glint stays).";
            case NAMES:
                return "Nametags and Teams modules see one shared fake name on everyone.";
            default:
                return option.description() + ".";
        }
    }

    private MenuTexts() {
    }
}
