package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.scaffold.SilentClickChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.replay.NoOpConnectionEvents;
import com.rajozost.anticheat.replay.TraceReader;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** A trace {@code /cryon trace} recorded on the modern server: its clicks, and what a replay of it judges and fails. */
final class ModernTrace {

    /** The clicks, digs, uses, slots and windows of the client, one line each. */
    final List<String> clicks = new ArrayList<>();
    /** Entity ids and places of the end crystals the client was shown, and how many of them were removed. */
    final List<String> crystals = new ArrayList<>();
    int crystalsGone;
    /** Attacks in the trace, and how many of them the combat checks judged as it was replayed. */
    int attacks;
    long judged;
    /** Every failure, confirmed or not. */
    final List<String> flags = new ArrayList<>();

    ModernTrace(Path file) throws IOException {
        List<Integer> crystalIds = new ArrayList<>();
        read(file, new NoOpConnectionEvents() {
            @Override
            public void traceUsedItem(long nanos, int itemId, int data) {
                clicks.add("item " + itemId);
            }

            @Override
            public void traceItemUse(long nanos, int kind) {
                clicks.add("does " + kind);
            }

            @Override
            public void clientBlockPlace(long nanos, int face) {
                clicks.add("click " + face);
            }

            @Override
            public void placeTarget(long nanos, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
                clicks.add("at " + x + " " + y + " " + z + ", " + cursorX + " " + cursorY + " " + cursorZ);
            }

            @Override
            public void clientOffhand(long nanos, int kind, int item, int use, int x, int y, int z, int face) {
                clicks.add("off hand " + kind + ": " + item + " " + use + " " + x + " " + y + " " + z + " " + face);
            }

            @Override
            public void clientDigging(long nanos, int action) {
                clicks.add("dig " + action);
            }

            @Override
            public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency) {
                clicks.add("digs " + x + " " + y + " " + z + " with " + itemId);
            }

            @Override
            public void clientHeldItemChange(long nanos, int slot) {
                clicks.add("slot " + slot);
            }

            @Override
            public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
                clicks.add("window " + windowId + " " + slot + " " + button + " " + mode);
            }

            @Override
            public void clientCloseWindow(long nanos, int windowId) {
                clicks.add("closed " + windowId);
            }

            @Override
            public void serverEntitySpawn(long nanos, int entityId, int type, double x, double y, double z) {
                if (type == ConnectionEvents.SPAWN_END_CRYSTAL) {
                    crystalIds.add(entityId);
                    crystals.add(x + " " + y + " " + z);
                }
            }

            @Override
            public void serverDestroyEntities(long nanos, int[] entityIds) {
                for (int id : entityIds) {
                    crystalsGone += crystalIds.contains(id) ? 1 : 0;
                }
            }

            @Override
            public void clientAttack(long nanos, int entityId) {
                attacks++;
            }
        });
        PlayerContext player = new PlayerContext(null, "trace");
        ViolationSink sink = v -> {
            String failure = v.check.id() + " count=" + v.count + " confirmed=" + v.confirmed;
            if (!LiveModernServerTest.byChance(failure)) {
                flags.add(failure + " " + v.detail);
            }
        };
        // CheckRegistry.attachModern
        player.addListeners(new TimerChecks(CheckConfig::defaults, sink));
        BadPacketsChecks packets = new BadPacketsChecks(CheckConfig::defaults, sink);
        packets.addAnswerListeners(player);
        packets.addPostListener(player);
        packets.addTargetListeners(player);
        CombatChecks combat = new CombatChecks(CheckConfig::defaults, sink);
        player.addListeners(combat);
        player.addListeners(new KillAuraChecks(CheckConfig::defaults, sink));
        player.addListeners(new AutoClickerChecks(CheckConfig::defaults, sink));
        player.addListeners(new PacketOrderChecks(CheckConfig::defaults, sink));
        player.addListeners(new SilentClickChecks(CheckConfig::defaults, sink));
        read(file, player);
        judged = combat.evaluatedAttacks();
    }

    private static void read(Path file, ConnectionEvents sink) throws IOException {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
            new TraceReader(in).replay(sink);
        }
    }
}
