package com.rajozost.anticheat.live.client;

import java.lang.reflect.Method;
import java.util.Map;

/** The window of 26.x: the game polls SDL for events and hands each to {@code SDLEventHandler}. */
final class SdlInput extends GameInput {

    private static final int FOCUS_GAINED = 0x20E;
    private static final int KEY_DOWN = 0x300;
    private static final int KEY_UP = 0x301;
    private static final int MOTION = 0x400;
    private static final int BUTTON_DOWN = 0x401;
    private static final int BUTTON_UP = 0x402;
    private static final short LEFT_SHIFT = 1;
    /** Our keys as {scancode, keycode}. */
    private static final Map<Integer, int[]> KEYS = Map.of(SPACE, new int[] {44, ' '}, A, new int[] {4, 'a'},
            D, new int[] {7, 'd'}, E, new int[] {8, 'e'}, S, new int[] {22, 's'}, W, new int[] {26, 'w'},
            ESCAPE, new int[] {41, 27}, SHIFT, new int[] {225, 0x400000E1}, CONTROL, new int[] {224, 0x400000E0});

    private final Class<?> events;
    private final Class<?> keyboard;
    private final Object handler;
    private final Object window;
    private final int id;

    SdlInput(ClassLoader loader, Reach reach, Object game, Object mouseHandler) throws ReflectiveOperationException {
        super(mouseHandler);
        events = Class.forName("org.lwjgl.sdl.SDL_Event", true, loader);
        keyboard = Class.forName("org.lwjgl.sdl.SDLKeyboard", true, loader);
        handler = Reach.get(game, "sdlEventHandler");
        window = Reach.get(game, "window");
        id = (int) invoke(Class.forName("org.lwjgl.sdl.SDLVideo", true, loader), "SDL_GetWindowID",
                reach.call(window, "handle"));
    }

    /** Never freed: the game reads it again when it comes to the task it makes of it. */
    private Object event(int type) throws ReflectiveOperationException {
        return invoke(invoke(events, "calloc"), "type", type);
    }

    private void hand(String to, Object event) throws ReflectiveOperationException {
        Method m = handler.getClass().getDeclaredMethod(to, events);
        m.setAccessible(true);
        m.invoke(handler, event);
    }

    private void shift(boolean down) throws ReflectiveOperationException {
        invoke(keyboard, "SDL_SetModState", down ? LEFT_SHIFT : (short) 0);
    }

    @Override
    void focus() throws ReflectiveOperationException {
        Object event = event(FOCUS_GAINED);
        invoke(invoke(event, "window"), "windowID", id);
        invoke(window, "handleEvent", event);
    }

    @Override
    void tellKey(int key, boolean down, boolean shift) throws ReflectiveOperationException {
        int[] codes = key >= ONE && key < ONE + 9 ? new int[] {30 + key - ONE, key} : KEYS.get(key);
        shift(shift);
        Object event = event(down ? KEY_DOWN : KEY_UP);
        Object data = invoke(event, "key");
        invoke(data, "windowID", id);
        invoke(data, "scancode", codes[0]);
        invoke(data, "key", codes[1]);
        invoke(data, "mod", shift ? LEFT_SHIFT : (short) 0);
        invoke(data, "down", down);
        hand("handleKeyEvent", event);
    }

    @Override
    void tellButton(int button, boolean down, boolean shift) throws ReflectiveOperationException {
        shift(shift);
        Object event = event(down ? BUTTON_DOWN : BUTTON_UP);
        Object data = invoke(event, "button");
        invoke(data, "windowID", id);
        invoke(data, "button", (byte) (button == LEFT ? 1 : 3));
        invoke(data, "down", down);
        hand("handleMouseButtonEvent", event);
    }

    @Override
    void tellMove(double x, double y, double right, double down) throws ReflectiveOperationException {
        Object event = event(MOTION);
        Object data = invoke(event, "motion");
        invoke(data, "windowID", id);
        invoke(data, "x", (float) x);
        invoke(data, "y", (float) y);
        invoke(data, "xrel", (float) right);
        invoke(data, "yrel", (float) down);
        hand("handleMouseMotionEvent", event);
    }
}
