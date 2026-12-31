package com.rajozost.anticheat.live.client;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

/**
 * The keyboard and mouse of a running game: every key, button and move goes in where the window hands the game its events,
 * so the game does with it what it does with a player's. Only on the game's own thread.
 */
abstract class GameInput {

    static final int SPACE = 32;
    static final int ONE = 49;
    static final int A = 65;
    static final int D = 68;
    static final int E = 69;
    static final int S = 83;
    static final int W = 87;
    static final int ESCAPE = 256;
    static final int SHIFT = 340;
    static final int CONTROL = 341;
    static final int LEFT = 0;
    static final int RIGHT = 1;

    private final Object mouse;
    private final Set<Integer> held = new HashSet<>();
    private final Set<Integer> pressed = new HashSet<>();

    GameInput(Object mouseHandler) {
        mouse = mouseHandler;
    }

    /** For the window this game has: SDL's from 26.x on, GLFW's before. */
    static GameInput of(ClassLoader loader, Reach reach, Object game) throws ReflectiveOperationException {
        Object mouse = Reach.get(game, "mouseHandler");
        return loader.getResource("org/lwjgl/sdl/SDL_Event.class") != null ? new SdlInput(loader, reach, game, mouse)
                : new GlfwInput(loader, mouse);
    }

    /** The first method with that name and so many parameters. */
    static Object invoke(Object on, String name, Object... arguments) throws ReflectiveOperationException {
        for (Method m : (on instanceof Class ? (Class<?>) on : on.getClass()).getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == arguments.length) {
                m.setAccessible(true);
                return m.invoke(on instanceof Class ? null : on, arguments);
            }
        }
        throw new NoSuchMethodException(name + " of " + on);
    }

    abstract void focus() throws ReflectiveOperationException;

    /** One of the keys above. */
    abstract void tellKey(int key, boolean down, boolean shift) throws ReflectiveOperationException;

    abstract void tellButton(int button, boolean down, boolean shift) throws ReflectiveOperationException;

    /** The pointer came to {@code x, y}, so far from where it was. */
    abstract void tellMove(double x, double y, double right, double down) throws ReflectiveOperationException;

    /** Puts a key down or up, if it is not so already. */
    final void key(int key, boolean down) throws ReflectiveOperationException {
        if (down ? held.add(key) : held.remove(key)) {
            tellKey(key, down, held.contains(SHIFT));
        }
    }

    final void button(int button, boolean down) throws ReflectiveOperationException {
        if (down ? pressed.add(button) : pressed.remove(button)) {
            tellButton(button, down, held.contains(SHIFT));
        }
    }

    final boolean pressed(int button) {
        return pressed.contains(button);
    }

    final void letGo() throws ReflectiveOperationException {
        for (int k : held.toArray(new Integer[0])) {
            key(k, false);
        }
        for (int b : pressed.toArray(new Integer[0])) {
            button(b, false);
        }
    }

    /** Moves the mouse by whole counts, {@code down} towards the player. */
    final void move(int right, int down) throws ReflectiveOperationException {
        if (right != 0 || down != 0) {
            tellMove(x() + right, y() + down, right, down);
        }
    }

    /** Puts the pointer somewhere in the window. */
    final void point(double x, double y) throws ReflectiveOperationException {
        tellMove(x, y, x - x(), y - y());
    }

    final double x() throws ReflectiveOperationException {
        return (double) Reach.get(mouse, "xpos");
    }

    final double y() throws ReflectiveOperationException {
        return (double) Reach.get(mouse, "ypos");
    }
}
