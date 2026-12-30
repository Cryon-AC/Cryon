package com.mojang.text2speech;
public interface Narrator {
    void say(String text, boolean interrupt, float volume);
    void clear();
    boolean active();
    void destroy();
    static Narrator getNarrator() {
        return new Narrator() {
            public void say(String text, boolean interrupt, float volume) { }
            public void clear() { }
            public boolean active() { return false; }
            public void destroy() { }
        };
    }
    class InitializeException extends Exception { public InitializeException(String m) { super(m); } }
}
