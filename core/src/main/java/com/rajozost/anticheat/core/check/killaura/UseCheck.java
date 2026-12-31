package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.self.UseTicks;

/**
 * KillAuraE: an attack while the client surely uses an item ({@link UseTicks}: blocks, draws a bow, eats),
 * in the tick of the use or of its release, or in most of the meals only the server still eats ({@link GhostMeals}).
 * {@code Minecraft.runTick} drops the clicks made during a use, and handles its attacks before its uses.
 */
final class UseCheck {

    private static final int RELEASE = 1;
    private static final int AFTER_USE = 2;
    private static final int USING = 4;
    private static final int GHOST = 8;

    private final SubCheck check;
    private final UseTicks use;
    private final GhostMeals meals = new GhostMeals();
    /** Whether this tick had a release or a use. */
    private boolean released;
    private boolean used;

    // The attacks of the current tick, in arrival order.
    private int count;
    private final int[] flags = new int[KillAuraChecks.MAX_TICK_ATTACKS];
    private final int[] targets = new int[KillAuraChecks.MAX_TICK_ATTACKS];

    UseCheck(SubCheck check, int via) {
        this.check = check;
        this.use = new UseTicks(via);
    }

    /** A {@code C08} item use. */
    void onUse(PlayerContext player, int itemKind) {
        used = true;
        if (use.onUse(player, itemKind) && itemKind != ConnectionEvents.USE_NONE) {
            meals.start(player, use.certain() && itemKind == ConnectionEvents.USE_CONSUME);
        }
    }

    void onUseEnd(PlayerContext player, boolean fromServer) {
        use.onUseEnd(player, fromServer);
        meals.end(player, fromServer, use.tick());
    }

    void onServerSlot() {
        use.onServerSlot();
    }

    void onServerSlot() {
        use.slotSet();
    }

    void onServerFlag(PlayerContext player, boolean using) {
        use.onServerFlag(player, using);
    }

    /** The client changed the stack in its hand itself. */
    void onOwnStackChange(PlayerContext player) {
        use.onUseEnd(player, false);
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
                    | (surely(player) ? USING : meals.ghost(player, use.tick()) ? GHOST : 0);
        }
    }

    /** {@link UseTicks#surely}. */
    boolean surely(PlayerContext player) {
        return use.surely(player);
    }

    /** What {@link #surely} found last, for the alerts. */
    String using() {
        return use.using();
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
        meals.onTick(player, use.tick());
        use.endTick(player);
        count = 0;
        released = false;
        used = false;
    }
}
