package com.rajozost.anticheat.core.self;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * Whether a packet comes while the client surely uses an item since an earlier tick ({@link SureUse}: blocks, draws a
 * bow, eats): {@code Minecraft.runTick} then drops attacks (AutoBlockC) and digs (PacketOrderH). Network thread, fed by
 * the check's own {@link com.rajozost.anticheat.core.PlayerEvents.ItemUseListener} calls.
 */
public final class UseTicks {

    private final SureUse use;
    private long tick;
    /** The tick of the last use, and the last kind {@link #surely} in use. */
    private long useTick;
    private int kind;
    private boolean certain;

    /** {@code via}: the {@link com.rajozost.anticheat.core.version.SwordBlocking} feature bits of this server. */
    public UseTicks(int via) {
        this.use = new SureUse(via);
    }

    /** A {@code C08} item use: false if an earlier use surely goes on, which this one does not end. */
    public boolean onUse(PlayerContext player, int itemKind) {
        certain = false;
        boolean item = SureUse.judged(itemKind);
        boolean goesOn = surely(player);
        if (goesOn && !item && !Protocols.newerThan18(player.protocol())) {
            return false; // a C08 while an earlier use surely goes on (AutoBlockA) does not end that use
        }
        certain = use.start(player, itemKind) && item;
        if (!certain && goesOn) {
            return false;
        }
        useTick = tick;
        return true;
    }

    /** The last {@link #onUse} surely started to use its item: no packet under way may end it. */
    public boolean certain() {
        return certain;
    }

    public void onUseEnd(PlayerContext player, boolean fromServer) {
        use.end(player, fromServer);
    }

    /** An {@code S09}: {@link SureUse#slotSet}. */
    public void onServerSlot() {
        use.slotSet();
    }

    public void onServerFlag(PlayerContext player, boolean using) {
        use.flag(player, using);
    }

    /**
     * A use started in an earlier tick surely still goes on. Creative: the client swaps the stack in hand itself (pick
     * block, creative inventory, C10), which ends its use without a C07 (alfa 2026-11-17, gmc).
     */
    public boolean surely(PlayerContext player) {
        // 1.9+: uses come after a tick's attacks and drop those of every later tick, so its own tick needs no
        // exception.
        boolean earlier = Protocols.newerThan18(player.protocol())
                || useTick < tick && player.window().handClicksThisTick() == 0;
        boolean goesOn = use.goesOn(player, player.latency().ackedSequence());
        kind = use.sureKind();
        return earlier && goesOn && !player.gameMode().possibly(GameModeTracker.CREATIVE);
    }

    /** What {@link #surely} found last, for the alerts. */
    public String using() {
        return kind == ConnectionEvents.USE_HELD ? " while using an item, such as a shield"
                : kind == ConnectionEvents.USE_BOW ? " while drawing a bow"
                : kind == ConnectionEvents.USE_CONSUME ? " while eating or drinking" : " while blocking with a sword";
    }

    /** After every rule of the tick was judged. */
    public void endTick(PlayerContext player) {
        if (player.window().handClicksThisTick() > 0 && !Protocols.newerThan18(player.protocol())) {
            // A click on the slot in hand may move the stack away, which ends the use without a packet.
            use.end(player, false);
        }
        tick++;
    }

    public long tick() {
        return tick;
    }
}
