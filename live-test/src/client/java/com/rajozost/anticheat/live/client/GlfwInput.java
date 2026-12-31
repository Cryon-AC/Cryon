package com.rajozost.anticheat.live.client;

/** The window of 1.13 to 1.21.11: GLFW calls the game back. */
final class GlfwInput extends GameInput {

    private static final int SHIFT_BIT = 1;

    private final long window;
    private final Object keys;
    private final Object buttons;
    private final Object moves;
    private final Object focus;

    GlfwInput(ClassLoader loader, Object mouseHandler) throws ReflectiveOperationException {
        super(mouseHandler);
        Class<?> glfw = Class.forName("org.lwjgl.glfw.GLFW", true, loader);
        window = (long) glfw.getMethod("glfwGetCurrentContext").invoke(null);
        keys = callback(glfw, "glfwSetKeyCallback");
        buttons = callback(glfw, "glfwSetMouseButtonCallback");
        moves = callback(glfw, "glfwSetCursorPosCallback");
        focus = callback(glfw, "glfwSetWindowFocusCallback");
    }

    /** What the game listens with: taken out and put back. */
    private Object callback(Class<?> glfw, String set) throws ReflectiveOperationException {
        Object old = invoke(glfw, set, window, null);
        invoke(glfw, set, window, old);
        return old;
    }

    @Override
    void focus() throws ReflectiveOperationException {
        invoke(focus, "invoke", window, true);
    }

    @Override
    void tellKey(int key, boolean down, boolean shift) throws ReflectiveOperationException {
        invoke(keys, "invoke", window, key, 0, down ? 1 : 0, shift ? SHIFT_BIT : 0);
    }

    @Override
    void tellButton(int button, boolean down, boolean shift) throws ReflectiveOperationException {
        invoke(buttons, "invoke", window, button, down ? 1 : 0, shift ? SHIFT_BIT : 0);
    }

    @Override
    void tellMove(double x, double y, double right, double down) throws ReflectiveOperationException {
        invoke(moves, "invoke", window, x, y);
    }
}
