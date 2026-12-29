package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.self.SelfWord;

/**
 * The tick after a modern server's word on what the player does ({@link ClientTick#word}): it may have replaced the
 * sprint, the swim, the glide and the pose the client had, or come later. Each state the client may be in is a start with and
 * without it, and where both end alike, both are kept ({@link TiedStarts}).
 */
final class WordStarts {

    private final ClientState client;
    /** The client began a glide in the last tick. */
    private boolean startedGlide;

    WordStarts(ClientState client) {
        this.client = client;
    }

    /** Whether {@code start} begins with a sprint, {@code last} that of the tick before. */
    static boolean sprints(PlayerPhysics start, boolean last) {
        boolean other = (start.body & Body.OTHER_SPRINT) != 0;
        start.body &= ~Body.OTHER_SPRINT;
        return other != last;
    }

    /** Before a tick that is played. */
    void begin(ClientTick t) {
        int n = client.altStartCount;
        if (t.word != 0L) {
            boolean exact = client.exact();
            for (int i = 0; i <= n; i++) {
                PlayerPhysics p = client.start(i);
                p.body = SelfWord.settled(t.word, p.body, startedGlide);
            }
            for (long word = t.word; SelfWord.state(word) != 0; word = SelfWord.rest(word)) {
                begin(SelfWord.state(word), n);
            }
            client.opened(n, exact);
        }
        startedGlide = t.startsGlide;
    }

    private void begin(int state, int n) {
        int sprint = SelfWord.flags(state) && SelfWord.sprints(state) != client.lastSprinting ? Body.OTHER_SPRINT : 0;
        for (int i = 0; i <= n; i++) {
            PlayerPhysics from = client.start(i);
            int body = SelfWord.body(state, from.body) | sprint;
            PlayerPhysics p = body == from.body ? null : client.addStart(from);
            if (p != null) {
                p.body = body;
            }
        }
    }

    /** Before a tick that is not: what goes on through it. */
    void skipped(ClientTick t) {
        client.state.body = SelfWord.skipped(t.word, client.state.body) | (t.startsGlide ? Body.GLIDES : 0);
        startedGlide = t.startsGlide;
    }
}
