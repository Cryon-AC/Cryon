package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;

/** Which rules a recording holds the facts for. A rule without them is not judged: its answer would mean nothing. */
final class RecordingRules {

    private RecordingRules() {
    }

    /** Whether the trace has the blocks the rule is judged on, or the rule needs none. */
    static boolean hasBlocks(TraceFile trace, CheckType rule) {
        return needsOwnBlocks(rule) ? trace.script != null : trace.blocks || !needsBlocks(rule);
    }

    /**
     * Judged on every move against exactly the blocks the client had in that tick. {@link ReplayBlocks} rebuilds them for
     * 1.8 clients; for 1.9+ ones the trace's own come a tick late, which takes their bridging for a step.
     */
    static boolean needsOwnBlocks(CheckType rule) {
        return PredictionChecks.judges(rule) || rule.family().equals("Phase");
    }

    /** Judged against the blocks around the player, which only {@code /cryon trace} and {@code /cryon test} record. */
    static boolean needsBlocks(CheckType rule) {
        switch (rule) {
            case WALL_A:
            case WALL_C:
            case WALL_D:
            case INTERACT_A:
                return true;
            default:
                return needsOwnBlocks(rule);
        }
    }

    /**
     * Judged on what no trace holds: the client's brand and channels (Client), packets dropped before they are recorded
     * (Crasher), the server's own bait and guard, the block the server had where the client clicked (ScaffoldF and H,
     * NukerB: a block placed the moment before comes a tick late in a trace), or who around the player was dead,
     * spectating or asleep (the covers of WallB, WallE and InteractB).
     */
    static boolean needsServer(CheckType rule) {
        switch (rule) {
            case AUTOFISH_B:
            case SCAFFOLD_F:
            case SCAFFOLD_H:
            case NUKER_B:
            case KILLAURA_L:
            case WALL_B:
            case WALL_E:
            case INTERACT_B:
                return true;
            default:
                return rule.family().equals("Client") || rule.family().equals("Crasher");
        }
    }
}
