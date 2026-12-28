package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.self.SelfWord;

/**
 * The tick after a modern server's word on what the player does ({@link ClientTick#word}): it may have replaced the
 * sprint, the swim and the pose the client had, or come later. Each state the client may be in is a start with and
 * without it, and where both end alike, both are kept ({@link TiedStarts}).
 */
final class WordStarts {

    private final ClientState client;

    WordStarts(ClientState client) {
        this.client = client;
    }

    /** Whether {@code start} begins with a sprint, {@code last} that of the tick before. */
    static boolean sprints(PlayerPhysics start, boolean last) {
        boolean other = (start.body & Body.OTHER_SPRINT) != 0;
        start.body &= ~Body.OTHER_SPRINT;
        return other != last;
    }

    void begin(ClientTick t) {
        boolean exact = client.settle >= Margins.SETTLED || client.altStartCount > 0 && !client.altLearning;
        int n = client.altStartCount;
        for (int word = t.word; word != 0; word >>>= SelfWord.BITS) {
            int sprint = SelfWord.flags(word) && SelfWord.sprints(word) != client.lastSprinting
                    ? Body.OTHER_SPRINT : 0;
            for (int i = 0; i <= n && client.altStartCount < client.altStarts.length; i++) {
                PlayerPhysics from = client.start(i);
                int body = SelfWord.body(word, from.body) | sprint;
                if (body != from.body) {
                    PlayerPhysics p = client.altStart(client.altStartCount++);
                    p.copyFrom(from);
                    p.body = body;
                }
            }
        }
        if (client.altStartCount > n) {
            if (exact) {
                client.settle = 0;
            } else {
                client.altLearning = true;
            }
        }
    }
}
