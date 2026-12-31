package com.rajozost.anticheat.core.check.client;

import java.util.List;

/**
 * One name for an item on an anvil the player never sees: {@link #mark}, then each of {@link #texts} by its key, as
 * nothing where the client does not have it. The client writes the name out in its own language and sends it back.
 */
public final class ModQuestion {

    public final String mark;
    public final List<String> texts;

    ModQuestion(String mark, List<String> texts) {
        this.mark = mark;
        this.texts = texts;
    }
}
