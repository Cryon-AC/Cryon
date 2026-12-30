package com.rajozost.anticheat.live.client;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

/**
 * The keyboard and mouse of a running game: every key, button and move goes in where GLFW hands the game its events, so
 * the game does with it what it does with a player's. Only on the game's own thread.
 */
final class GameInput {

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
    private static final int SHIFT_BIT = 1;

    private final long window;
    private final Object keys;
    private final Object buttons;
    private final Object moves;
    private final Object focus;
    private final Object mouse;
    private final Set<Integer> held = new HashSet<>();
    private final Set<Integer> pressed = new HashSet<>();

    GameInput(ClassLoader loader, Object mouseHandler) throws ReflectiveOperationException {
        Class<?> glfw = Class.forName("org.lwjgl.glfw.GLFW", true, loader);
        window = (long) glfw.getMethod("glfwGetCurrentContext").invoke(null);
        keys = callback(glfw, "glfwSetKeyCallback");
        buttons = callback(glfw, "glfwSetMouseButtonCallback");
        moves = callback(glfw, "glfwSetCursorPosCallback");
        focus = callback(glfw, "glfwSetWindowFocusCallback");
        mouse = mouseHandler;
    }

    /** What the game listens with: taken out and put back. */
    private Object callback(Class<?> glfw, String set) throws ReflectiveOperationException {
        for (Method m : glfw.getMethods()) {
            if (m.getName().equals(set)) {
                Object old = m.invoke(null, window, null);
                m.invoke(null, window, old);
                return old;
            }
        }
        throw new NoSuchMethodException(set);
    }

    private static void invoke(Object callback, Object... arguments) throws ReflectiveOperationException {
        for (Method m : callback.getClass().getMethods()) {
            if (m.getName().equals("invoke") && m.getParameterCount() == arguments.length) {
                m.setAccessible(true);
                m.invoke(callback, arguments);
                return;
            }
        }
        throw new NoSuchMethodException("invoke of " + callback.getClass());
    }

    void focus() throws ReflectiveOperationException {
        invoke(focus, window, true);
    }

    private int modifiers() {
        return held.contains(SHIFT) ? SHIFT_BIT : 0;
    }

    /** Puts a key down or up, if it is not so already. */
    void key(int key, boolean down) throws ReflectiveOperationException {
        if (down ? held.add(key) : held.remove(key)) {
            invoke(keys, window, key, 0, down ? 1 : 0, modifiers());
        }
    }

    void button(int button, boolean down) throws ReflectiveOperationException {
        if (down ? pressed.add(button) : pressed.remove(button)) {
            invoke(buttons, window, button, down ? 1 : 0, modifiers());
        }
    }

    boolean pressed(int button) {
        return pressed.contains(button);
    }

    void letGo() throws ReflectiveOperationException {
        for (int k : held.toArray(new Integer[0])) {
            key(k, false);
        }
        for (int b : pressed.toArray(new Integer[0])) {
            button(b, false);
        }
    }

    /** Moves the mouse by whole counts, {@code down} towards the player. */
    void move(int right, int down) throws ReflectiveOperationException {
        if (right != 0 || down != 0) {
            point((double) Reach.get(mouse, "xpos") + right, (double) Reach.get(mouse, "ypos") + down);
        }
    }

    /** Puts the pointer somewhere in the window. */
    void point(double x, double y) throws ReflectiveOperationException {
        invoke(moves, window, x, y);
    }

    double x() throws ReflectiveOperationException {
        return (double) Reach.get(mouse, "xpos");
    }

    double y() throws ReflectiveOperationException {
        return (double) Reach.get(mouse, "ypos");
    }
}
