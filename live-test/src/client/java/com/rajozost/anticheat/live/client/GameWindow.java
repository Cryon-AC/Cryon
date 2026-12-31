package com.rajozost.anticheat.live.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * What {@link GamePlayer} does in an open window: moves the pointer from one slot to the next, most of them with something in
 * them, clicks there in one of the ways a player can, and leaves with Escape.
 */
final class GameWindow {

    private final Reach reach;
    private final GameInput input;
    private final Random random;
    /** The slots it still wants to click, and where in the window the pointer is on its way to; null: nowhere. */
    private int left;
    private double[] pointer;
    private double pointerFrom;
    private double pointerFor;
    private double pointerX;
    private double pointerY;
    /** When it lets the button go again; 0: not pressed. */
    private double clickEnds;

    GameWindow(Reach reach, GameInput input, Random random) {
        this.reach = reach;
        this.input = input;
        this.random = random;
    }

    /** It is about to open one, to click so many slots. */
    void visit(int slots) {
        left = slots;
        pointer = null;
        clickEnds = 0.0D;
    }

    /** One frame of it; true when it has left. */
    boolean frame(double now, Object screen) throws ReflectiveOperationException {
        if (pointer == null) {
            if (input.pressed(GameInput.RIGHT)) {
                input.letGo(); // it opened a chest with it
            }
            if (Reach.field(screen.getClass(), "menu") == null || Reach.field(screen.getClass(), "leftPos") == null
                    || left-- <= 0) {
                input.letGo();
                input.key(GameInput.ESCAPE, true);
                input.key(GameInput.ESCAPE, false);
                return true;
            }
            next(now, screen);
            return false;
        }
        double t = Math.min(1.0D, (now - pointerFrom) / pointerFor);
        double s = t * t * (3.0D - 2.0D * t);
        input.point(Math.rint(pointerX + (pointer[0] - pointerX) * s), Math.rint(pointerY + (pointer[1] - pointerY) * s));
        if (now < pointerFrom + pointerFor + 40.0D) {
            return false;
        }
        if (clickEnds == 0.0D) {
            click();
            clickEnds = now + 40.0D + random.nextInt(50);
        } else if (now > clickEnds) {
            input.letGo();
            clickEnds = 0.0D;
            pointer = null;
        }
        return false;
    }

    private void next(double now, Object screen) throws ReflectiveOperationException {
        List<?> slots = (List<?>) Reach.get(Reach.get(screen, "menu"), "slots");
        List<Object> full = new ArrayList<>();
        for (Object s : slots) {
            if ((boolean) reach.call(s, "hasItem")) {
                full.add(s);
            }
        }
        Object slot = !full.isEmpty() && random.nextInt(4) != 0 ? full.get(random.nextInt(full.size()))
                : slots.get(random.nextInt(slots.size()));
        pointer = new double[] {(int) Reach.get(screen, "leftPos") + (int) Reach.get(slot, "x") + 3 + random.nextInt(10),
            (int) Reach.get(screen, "topPos") + (int) Reach.get(slot, "y") + 3 + random.nextInt(10)};
        pointerX = input.x();
        pointerY = input.y();
        pointerFrom = now;
        pointerFor = 90.0D + random.nextInt(250);
    }

    private void click() throws ReflectiveOperationException {
        int what = random.nextInt(10);
        input.key(GameInput.SHIFT, what < 5);
        if (what == 9) {
            int slot = GameInput.ONE + random.nextInt(9);
            input.key(slot, true);
            input.key(slot, false);
        } else {
            input.button(what == 8 ? GameInput.RIGHT : GameInput.LEFT, true);
        }
    }
}
