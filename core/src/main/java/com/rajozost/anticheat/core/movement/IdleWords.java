package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.self.SelfWord;

/**
 * Ticks the client ran without a packet, between or after which the server's word on its own sprint, swim and pose came
 * ({@link SelfWord}): a word that came before them all is one of the starts ({@link WordStarts}).
 */
final class IdleWords {

    private final ClientState client;
    private final InputSearch search;
    private final IdleTicks idle;
    /** The idle ticks before the word. */
    private final PlayerPhysics before = new PlayerPhysics();

    IdleWords(ClientState client, InputSearch search, IdleTicks idle) {
        this.client = client;
        this.search = search;
        this.idle = idle;
    }

    /** From {@link ClientState#state} and the {@code starts} others: whether one of them is closer than all before. */
    boolean search(BlockStates w, ClientTick t, int starts) {
        boolean closer = false;
        for (long word = t.word; SelfWord.state(word) != 0; word = SelfWord.rest(word)) {
            for (int si = 0; si <= starts && search.bestScore > Margins.LANDED; si++) {
                closer |= runs(client.start(si), w, t, SelfWord.state(word), client.lastSprinting);
                if (client.lastSprinting != t.sprinting || t.ghostSprintEither) {
                    closer |= runs(client.start(si), w, t, SelfWord.state(word), !client.lastSprinting);
                }
            }
        }
        return closer;
    }

    /** Every run of one input held, as in {@link IdleTicks#idleRuns}. */
    private boolean runs(PlayerPhysics from, BlockStates w, ClientTick t, int word, boolean sprint) {
        boolean closer = false;
        boolean wet = from.inWater || from.inLava || Surroundings.nearLiquid(w, from);
        int most = Math.min(t.ghosts, ClientTick.MAX_GHOSTS);
        for (int in = 0; in < (wet ? 18 : 9) && search.bestScore > Margins.LANDED; in++) {
            if (sprint && InputRun.FORWARD[in % 9] != 1 && (from.body & Body.SWIMS) == 0) {
                continue;
            }
            before.copyFrom(from);
            boolean last = client.lastSprinting;
            for (int n = 1; n <= most && step(before, w, t, in, wet, sprint, last); n++) {
                last = sprint;
                int told = WordStarts.told(word, before.body, sprint);
                if (told == before.body) {
                    continue;
                }
                search.idleNow.copyFrom(before);
                search.idleNow.body = told;
                int after = n;
                do {
                    idle.ghostSeen = true;
                    search.curStart = InputSearch.GHOST_START;
                    search.idleNowSprint = sprint;
                    closer |= idle.searchEnd(w, t, wet, false);
                } while (++after <= most && search.bestScore > Margins.LANDED
                        && step(search.idleNow, w, t, in, wet, sprint, sprint));
            }
        }
        return closer;
    }

    /** One idle tick; whether the client would have sent nothing after it. */
    private boolean step(PlayerPhysics p, BlockStates w, ClientTick t, int in, boolean wet, boolean sprint, boolean last) {
        if (search.runs.spent()) {
            return false;
        }
        boolean crouched = p.sneaking;
        boolean turned = (p.body & Body.OTHER_SPRINT) != 0;
        search.prepareIdle(p, t, sprint, client.lastSneaking, client.preferTrig);
        p.turnedSprint = turned;
        p.airSprinting = last != turned;
        p.crouched = crouched;
        p.struck = false;
        p.dry = !wet;
        p.tick(w, InputRun.FORWARD[in % 9], InputRun.STRAFE[in % 9], in >= 9, t.itemUse == 1);
        p.poses.endPose(w);
        search.runs.simulations++;
        return client.idles(p);
    }
}
