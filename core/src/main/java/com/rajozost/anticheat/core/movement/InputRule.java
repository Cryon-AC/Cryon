package com.rajozost.anticheat.core.movement;

/**
 * What the client's own code does to its input before a move: an input that breaks one of these is no input of the
 * client's release, however well it explains the position. {@link MovementPredictor#broken} names the one a tick broke;
 * the facts per release stand in {@code docs/checks/prediction.md}.
 */
public enum InputRule {

    // Judged by where the tick ends (byPlace), then by the packets or a run of ticks.

    /** The item in use scales both keys by 0.2. */
    ITEM("NoSlow", true, "with the item's slowdown"),
    /** A window on the screen holds every key up. */
    WINDOW("InventoryWalk", true, "without keys"),
    /** A sneaking player's keys are scaled by 0.3, which stops the sprint. */
    SNEAK("SneakSprint", false, "at walk speed"),
    /** Without the forward key the sprint stops. */
    FORWARD("OmniSprint", false, "with the forward key"),
    /** A sprinting hit on a player takes 40 % of the attacker's sideways motion before the move. */
    HIT("KeepSprint", false, "slowed by its hit"),
    /** The sprint stops only for a reason: here none was left but the forward key, and that was down. */
    STOP("NoStop", false, "without the forward key"),
    /** A 1.21.2+ client moves by the keys it reports. */
    KEYS("WrongKeys", false, "with the reported keys"),
    /** A move that hit a wall stops the sprint. */
    WALL("WallSprint", false, null),
    /** The sprint stops at 6 food or less. */
    HUNGER("HungrySprint", false, null),
    /** No sprint starts while blind. */
    BLIND("BlindSprint", false, null),
    /** A sprint starts by the sprint key or a second press of the forward key, which 1.21.2+ clients report. */
    START("AutoSprint", false, null),
    /** A held jump key jumps again only 10 ticks after the last jump. */
    JUMP("NoJumpDelay", false, null);

    /** The cheat a break of the rule is known as (alerts). */
    public final String cheat;
    /** A break sets the player back to where the closest allowed input ends. */
    public final boolean setsBack;
    /** The inputs the rule allows (alerts); null if where the tick ends does not decide. */
    public final String allowed;

    InputRule(String cheat, boolean setsBack, String allowed) {
        this.cheat = cheat;
        this.setsBack = setsBack;
        this.allowed = allowed;
    }

    /** Whether where the tick ended decides: no allowed input ends there. */
    public boolean byPlace() {
        return allowed != null;
    }

    int bit() {
        return 1 << ordinal();
    }
}
