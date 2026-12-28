package com.rajozost.anticheat.live.client;

/** Where the hollow classes of a client ({@link ClientLoader}) get their answers: one client per JVM. */
public final class Answers {

    /** What {@code LocalPlayer} and the classes around it ask, as {@code Class.method}, the receiver first. */
    interface Source {
        Object answer(String question, Object[] arguments) throws ReflectiveOperationException;
    }

    private static Source source = (question, arguments) -> null;

    private Answers() {
    }

    static void from(Source source) {
        Answers.source = source;
    }

    /** Called by the code {@link ClientLoader} writes. */
    public static Object ask(String question, Object[] arguments) {
        try {
            return source.answer(question, arguments);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(question, e);
        }
    }

    public static boolean truth(Object answer) {
        return answer != null && (Boolean) answer;
    }

    public static Number number(Object answer) {
        return answer == null ? 0 : (Number) answer;
    }
}
