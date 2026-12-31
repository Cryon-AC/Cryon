package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.self.SelfWord;

/**
 * The tick after a modern server's word on what the player does ({@link ClientTick#word}): it may have replaced the
 * sprint, the swim, the glide and the pose the client had, or come later. Each state the client may be in is a start with and
 * without it, and where both end alike, both are kept ({@link TiedStarts}).
 */
final class WordStarts {

    private final ClientState client;
    /** The client began a glide in the last tick, or since the word that still waits for its proof may have come. */
    private boolean startedGlide;
    /** And a ladder may have ended one in such a tick. */
    private boolean endedGlide;

    WordStarts(ClientState client) {
        this.client = client;
    }

    /** Whether {@code start} begins with a sprint, {@code last} that of the tick before. */
    static boolean sprints(PlayerPhysics start, boolean last) {
        boolean other = (start.body & Body.OTHER_SPRINT) != 0;
        start.body &= ~Body.OTHER_SPRINT;
        start.turnedSprint = other;
        return other != last;
    }

    /** The same for one that begins an idle tick, which is tried with either sprint. */
    static boolean idles(PlayerPhysics start, boolean last) {
        start.body &= ~Body.OTHER_SPRINT;
        start.turnedSprint = false;
        return last;
    }

    /** {@code p} in the first idle tick from {@code start}, after one with {@code sprint} or not. */
    static void first(PlayerPhysics p, PlayerPhysics start, boolean sprint) {
        p.turnedSprint = (start.body & Body.OTHER_SPRINT) != 0;
        p.airSprinting = sprint != p.turnedSprint;
    }

    /** Before a tick that is played. */
    void begin(ClientTick t) {
        int n = client.altStartCount;
        boolean told = false;
        client.glideTurns = false;
        if (t.word != 0L) {
            boolean exact = client.exact();
            boolean waits = SelfWord.waits(t.word);
            boolean ladder = false;
            for (int i = 0; i <= n; i++) {
                PlayerPhysics p = client.start(i);
                ladder |= p.onLadder;
                client.glideTurns |= t.ghosts > 0 && SelfWord.turnsGlide(t.word, p.body);
                p.body = SelfWord.settled(t.word, p.body, startedGlide, p.onLadder || endedGlide);
            }
            told = SelfWord.tellsGlide(t.word, startedGlide, ladder || endedGlide);
            startedGlide &= waits;
            endedGlide = waits && (endedGlide || ladder);
            n = join();
            if (exact && n == 0) {
                client.settle = Margins.SETTLED;
                client.motionSlack = 0.0D;
            }
            for (long word = t.word; SelfWord.state(word) != 0; word = SelfWord.rest(word)) {
                begin(SelfWord.state(word), n);
            }
            if (t.ghosts > 0 && SelfWord.passed(t.word) != 0) {
                begin(SelfWord.passed(t.word), n);
            }
            client.opened(n, exact);
        } else {
            startedGlide = false;
            endedGlide = false;
        }
        glides(told);
        startedGlide |= t.startsGlide;
    }

    /**
     * Whether it glides: which of its starts do, and what a tick followed by nearness alone left open. {@code told}: the
     * server did.
     */
    private void glides(boolean told) {
        if (client.glideUnsure && client.exact()) {
            // Where its motion is known again, the next move tells.
            client.glideUnsure = false;
            int n = client.altStartCount;
            for (int i = 0; i <= n; i++) {
                PlayerPhysics from = client.start(i);
                int body = from.body & ~Body.POSE ^ Body.GLIDES;
                body |= (body & Body.GLIDES) != 0 ? Body.LYING : from.sneaking ? Body.CROUCHING : Body.STANDING;
                PlayerPhysics p = known(from, body, client.altStartCount) ? null : client.addStart(from);
                if (p != null) {
                    p.body = body;
                }
            }
            client.opened(n, true);
        }
        client.eitherGlide = false;
        for (int i = 0; i < client.altStartCount; i++) {
            client.eitherGlide |= ((client.altStart(i).body ^ client.state.body) & Body.GLIDES) != 0;
        }
        client.glideUnsure &= client.eitherGlide || !told;
    }

    /** Leaves out the starts the word made alike; how many others are left. */
    private int join() {
        int kept = 0;
        for (int i = 0; i < client.altStartCount; i++) {
            PlayerPhysics p = client.altStarts[i];
            if (!known(p, p.body, kept)) {
                client.altStarts[i] = client.altStarts[kept];
                client.altStarts[kept++] = p;
            }
        }
        client.altStartCount = kept;
        return kept;
    }

    /** Whether one of the starts up to the first {@code n} others is {@code p} with {@code body}. */
    private boolean known(PlayerPhysics p, int body, int n) {
        for (int i = 0; i <= n; i++) {
            PlayerPhysics start = client.start(i);
            if (start.body == body && start.y == p.y && TieEnds.divergence(start, p, body) == 0.0D) {
                return true;
            }
        }
        return false;
    }

    /** {@code body} of a client that ran the last tick with {@code sprint} or not, and was told {@code state} since. */
    static int told(int state, int body, boolean sprint) {
        return SelfWord.body(state, body)
                | (SelfWord.flags(state) && SelfWord.sprints(state) != sprint ? Body.OTHER_SPRINT : 0);
    }

    private void begin(int state, int n) {
        for (int i = 0; i <= n; i++) {
            PlayerPhysics from = client.start(i);
            int body = told(state, from.body, client.lastSprinting);
            PlayerPhysics p = known(from, body, client.altStartCount) ? null : client.addStart(from);
            if (p != null) {
                p.body = body;
            }
        }
    }

    /**
     * After a tick from a start not known: nothing of its motion yet, if the word may have given the client another box
     * than the closest start's, in water where that one is out of it; or if it kept a motion through a teleport that
     * nobody knows, of which a cobweb may have hidden most. {@code landed}: it ended where one of the starts does; if
     * not, somebody pushed it, and the closest may be the wrong one.
     */
    static void learned(BlockStates w, ClientState client, TickStart from, ClientTick t, boolean landed) {
        if (w.table() != null && from.fuzzy && client.settle < Margins.SETTLED
                && (t.word != 0L && from.others > 0 || client.resetUnsure && t.resetKeeps != 0)) {
            client.motionSlack = Margins.MAX_SLACK;
        }
        // Nor if it may have glided: that keeps the whole move, of which any other tick loses some.
        client.glideUnsure |= client.eitherGlide && (from.fuzzy || !landed);
        if (client.glideUnsure) {
            client.settle = 0;
            client.motionSlack = Margins.MAX_SLACK;
        }
    }

    /** Before a tick that is not: what goes on through it. */
    void skipped(ClientTick t) {
        client.state.body = SelfWord.skipped(t.word, client.state.body) | (t.startsGlide ? Body.GLIDES : 0);
        client.glideUnsure &= !SelfWord.tellsGlide(t.word, startedGlide, endedGlide);
        startedGlide = t.startsGlide || startedGlide && SelfWord.waits(t.word);
    }
}
