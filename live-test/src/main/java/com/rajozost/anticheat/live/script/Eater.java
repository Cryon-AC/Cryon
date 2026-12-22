package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;

/** Legit: a {@link Fighter} that eats a golden apple between two exchanges (the use key held until it is eaten). */
public final class Eater extends Fighter {
    static final int GOLDEN_APPLE = 322;

    /** Apples eaten. */
    public int eaten;
    private int apples;
    private long nextMeal = 60;

    public Eater(String targetName) {
        super(targetName);
    }

    @Override
    public void tick(Bot b) {
        super.tick(b);
        int left = b.countItem(GOLDEN_APPLE);
        if (b.useKey && left < apples) {
            eaten += apples - left;
            b.useKey = false;
            nextMeal = b.ticks + 40 + b.random.nextInt(60);
        }
        apples = left;
        if (!b.useKey && left > 0 && b.ticks >= nextMeal) {
            b.selectSlot(b.hotbarSlotOf(GOLDEN_APPLE));
            b.useKey = true;
        }
        if (b.useKey) {
            b.attackClicks = 0;
        }
    }
}
