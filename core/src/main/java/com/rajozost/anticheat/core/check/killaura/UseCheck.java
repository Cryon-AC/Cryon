package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SureUse;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * KillAuraE: an attack while the client surely uses an item ({@link SureUse}: blocks, draws a bow, eats),
 * in the tick of the use or of its release, or in most of the meals only the server still eats ({@link GhostMeals}).
 * {@code Minecraft.runTick} drops the clicks made during a use, and handles its attacks before its uses.
 */
final class UseCheck {

    private static final int RELEASE = 1;
    private static final int AFTER_USE = 2;
    private static final int USING = 4;
    private static final int GHOST = 8;

    private final SubCheck check;
    private final SureUse use;
    private final GhostMeals meals = new GhostMeals();
    private long tick;
    /** The tick of the last use, the last kind {@link #surely} in use, and whether this tick had a release or a use. */
    private long useTick;
    private int kind;
    private boolean released;
    private boolean used;

    // The attacks of the current tick, in arrival order.
    private int count;
    private final int[] flags = new int[KillAuraChecks.MAX_TICK_ATTACKS];
    private final int[] targets = new int[KillAuraChecks.MAX_TICK_ATTACKS];

    UseCheck(SubCheck check, int via) {
        this.check = check;
        this.use = new SureUse(via);
    }

    /** A {@code C08} item use. */
    void onUse(PlayerContext player, int itemKind) {
        used = true;
        boolean item = SureUse.judged(itemKind);
        boolean goesOn = surely(player);
        if (goesOn && !item && !Protocols.newerThan18(player.protocol())) {
            return; // a C08 while an earlier use surely goes on (AutoBlockA) does not end that use
        }
        boolean certain = use.start(player, itemKind) && item;
        if (!certain && goesOn) {
            return;
        }
        useTick = tick;
        if (itemKind != ConnectionEvents.USE_NONE) {
            meals.start(player, certain && itemKind == ConnectionEvents.USE_CONSUME);
        }
    }

    void onUseEnd(PlayerContext player, boolean fromServer) {
        use.end(player, fromServer);
        meals.end(player, fromServer, tick);
    }

    void onServerSlot() {
        use.slotSet();
    }

    void onServerFlag(PlayerContext player, boolean using) {
        use.flag(player, using);
    }

    /** The client changed the stack in its hand itself. */
    void onOwnStackChange(PlayerContext player) {
        use.end(player, false);
    }

    void onPlace() {
        used = true;
    }

    void onRelease() {
        released = true;
        for (int i = 0; i < count; i++) {
            flags[i] |= RELEASE;
        }
    }

    void onAttack(PlayerContext player, int target) {
        if (count < KillAuraChecks.MAX_TICK_ATTACKS) {
            targets[count] = target;
            flags[count++] = (released ? RELEASE : 0) | (used ? AFTER_USE : 0)
                    | (surely(player) ? USING : meals.ghost(player, tick) ? GHOST : 0);
        }
    }

    /**
     * A use started in an earlier tick surely still goes on. Creative: the client swaps the stack in hand itself (pick
     * block, creative inventory, C10), which ends its use without a C07 (alfa 2026-11-17, gmc).
     */
    boolean surely(PlayerContext player) {
        // 1.9+: uses come after a tick's attacks and drop those of every later tick, so its own tick needs no
        // exception.
        boolean earlier = Protocols.newerThan18(player.protocol())
                || useTick < tick && player.window().handClicksThisTick() == 0;
        boolean goesOn = use.goesOn(player, player.latency().ackedSequence());
        kind = use.sureKind();
        return earlier && goesOn && !player.gameMode().possibly(GameModeTracker.CREATIVE);
    }

    /** What {@link #surely} found last, for the alerts. */
    String using() {
        return kind == ConnectionEvents.USE_HELD ? " while using an item, such as a shield"
                : kind == ConnectionEvents.USE_BOW ? " while drawing a bow"
                : kind == ConnectionEvents.USE_CONSUME ? " while eating or drinking" : " while blocking with a sword";
    }

    /** The current tick had an item release. */
    boolean released() {
        return released;
    }

    /** The current tick had an item use. */
    boolean used() {
        return used;
    }

    /** {@code oneTick}: the span was surely one tick, so what a release or use forbids in its own tick holds for it. */
    void onTick(PlayerContext player, boolean unknown, boolean oneTick) {
        int judged = oneTick ? RELEASE | AFTER_USE | USING | GHOST : USING | GHOST;
        for (int i = 0; i < count && !unknown; i++) {
            check.judged++;
            int wrong = flags[i] & judged;
            if (wrong == 0) {
                check.pass();
            } else {
                check.fail(player, 1.0D, "attack #" + targets[i] + ((wrong & RELEASE) != 0
                        ? " in the tick of an item release" : (wrong & AFTER_USE) != 0
                        ? " after an item use in the same tick" : (wrong & GHOST) != 0 ? meals.text() : using()));
            }
        }
    }

    /** After every rule of the tick was judged. */
    void endTick(PlayerContext player) {
        if (player.window().handClicksThisTick() > 0 && !Protocols.newerThan18(player.protocol())) {
            // A click on the slot in hand may move the stack away, which ends the use without a packet.
            use.end(player, false);
        }
        meals.onTick(player, tick);
        count = 0;
        released = false;
        used = false;
        tick++;
    }
}
