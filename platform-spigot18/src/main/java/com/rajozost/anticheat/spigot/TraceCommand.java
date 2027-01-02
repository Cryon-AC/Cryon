package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.replay.ConnectionEventsTee;
import com.rajozost.anticheat.replay.TraceWriter;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code /ac trace <player>}: records a player's packet stream (and the blocks around it) to
 * {@code plugins/Cryon/traces}, for an online player now or for an offline one from the next join.
 */
final class TraceCommand {

    private final Plugin plugin;
    private final SessionRegistry sessions;
    private final File traceDir;
    private final Map<UUID, TraceWriter> traces = new ConcurrentHashMap<>();
    private final Map<UUID, TraceStats> traceStats = new ConcurrentHashMap<>();
    /** File name of each running trace until its writer is closed (the uploader leaves these alone). */
    private final Map<UUID, String> openFiles = new ConcurrentHashMap<>();
    /** Main thread: the blocks written so far for each traced player. */
    private final Map<UUID, TraceBlocks> traceBlocks = new java.util.HashMap<>();
    private org.bukkit.scheduler.BukkitTask blockTask;
    /** Lower-case names of offline players whose next join is traced from its first packet, and who asked. */
    private final Map<String, CommandSender> armedTraces = new ConcurrentHashMap<>();

    TraceCommand(Plugin plugin, SessionRegistry sessions, File traceDir) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.traceDir = traceDir;
    }


    /** Network thread, before the session's first play packet: an armed trace starts here, so it holds the join. */
    void startArmedTrace(Session session) {
        String name = session.user().getName();
        CommandSender sender = name == null ? null : armedTraces.remove(name.toLowerCase(Locale.ROOT));
        UUID id = session.context().uuid();
        if (sender != null && id == null) {
            // No UUID at login (traces are keyed by it): stay armed for the next join instead of failing the login.
            armedTraces.put(name.toLowerCase(Locale.ROOT), sender);
            return;
        }
        if (sender != null && !traces.containsKey(id)) {
            startTrace(sender, session);
        }
    }


    /** {@code /ac trace <name>} for a player who is not online: the trace starts with the next join, or is cancelled. */
    void toggleArmed(CommandSender sender, String name) {
        // Not online: the trace starts with the player's next join (login teleport, chunks, first ticks).
        String key = name.toLowerCase(Locale.ROOT);
        if (armedTraces.remove(key) != null) {
            sender.sendMessage(ChatColor.WHITE + "Trace on join cancelled for " + name);
        } else {
            armedTraces.put(key, sender);
            sender.sendMessage(ChatColor.WHITE + name + " is not online: the trace starts when " + name
                    + " joins. Stop it with /cryon trace " + name + ".");
        }
    }


    /** The traced player left: close the file now instead of holding it open (and unflushed) until shutdown. */
    void closeTrace(Session session) {
        UUID id = session.context().uuid();
        TraceWriter running = id == null ? null : traces.remove(id);
        TraceStats stats = id == null ? null : traceStats.remove(id);
        if (running == null) {
            return;
        }
        String fileName = openFiles.get(id);
        ChannelHelper.runInEventLoop(session.user().getChannel(), () -> {
            session.recorders.setTraceSink(null);
            try {
                running.close();
            } catch (IOException e) {
                plugin.getLogger().warning("Closing trace failed: " + e);
            }
            if (fileName != null) {
                openFiles.remove(id, fileName);
            }
        });
        plugin.getLogger().info("Trace stopped for " + session.context().name() + " (left the server)"
                + (stats == null ? "" : ": " + stats.summary()));
    }


    void toggleTrace(CommandSender sender, Session session) {
        UUID id = session.context().uuid();
        Object channel = session.user().getChannel();
        TraceWriter running = traces.remove(id);
        TraceStats stats = traceStats.remove(id);
        if (running != null) {
            String fileName = openFiles.get(id);
            // Swap back and close on the network thread so no event is written after close.
            ChannelHelper.runInEventLoop(channel, () -> {
                session.recorders.setTraceSink(null);
                try {
                    running.close();
                } catch (IOException e) {
                    plugin.getLogger().warning("Closing trace failed: " + e);
                }
                if (fileName != null) {
                    openFiles.remove(id, fileName);
                }
            });
            sender.sendMessage(ChatColor.WHITE + "Trace stopped for " + session.context().name()
                    + (stats == null ? "" : ": " + stats.summary()));
            return;
        }
        startTrace(sender, session);
    }


    /** Any thread: opens the trace file and attaches it on the session's network thread. */
    private void startTrace(CommandSender sender, Session session) {
        UUID id = session.context().uuid();
        Object channel = session.user().getChannel();
        if (!traceDir.isDirectory() && !traceDir.mkdirs()) {
            sender.sendMessage(ChatColor.RED + "Cannot create " + traceDir);
            return;
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        // A running number first, so the files sort in the order they were recorded.
        String number = String.format(Locale.ROOT, "%03d", nextTraceNumber());
        File file = new File(traceDir, number + "_" + session.context().name() + "-" + stamp + ".actrace");
        try {
            TraceWriter writer = new TraceWriter(new BufferedOutputStream(new FileOutputStream(file), 1 << 16),
                    session.context().name(), id, "recorded by " + sender.getName());
            openFiles.put(id, file.getName());
            traces.put(id, writer);
            TraceStats counts = new TraceStats();
            traceStats.put(id, counts);
            // Speed and jump boost bound the Velocity checks; read here on the main thread, written as synthetic
            // effect records below. {potion id, amplifier}.
            Player tracedPlayer = Bukkit.getPlayer(id);
            java.util.List<int[]> effects = new java.util.ArrayList<>();
            if (tracedPlayer != null) {
                for (org.bukkit.potion.PotionEffect e : tracedPlayer.getActivePotionEffects()) {
                    effects.add(new int[]{e.getType().getId(), e.getAmplifier()});
                }
            }
            ChannelHelper.runInEventLoop(channel, () -> {
                // Close the trace on the first write failure (a full or broken disk) instead of throwing on every
                // record; wired before the snapshot below so even a failure there is contained. The writer then goes
                // quiet, so the live context keeps receiving events.
                writer.onWriteFailure(session.recorders::traceWriteFailed);
                session.recorders.onTraceFailure(cause -> failTrace(session, cause));
                session.recorders.setTraceSink(new ConnectionEventsTee(writer, counts));
                // A trace started mid-session has missed the spawns of players already visible; write their
                // current server positions as synthetic spawns so the replay knows every target.
                long now = System.nanoTime();
                double[] view = new double[6];
                PlayerContext ctx = session.context();
                if (ctx.serverProtocol() != 47) {
                    writer.serverVersion(now, ctx.serverProtocol());
                }
                if (ctx.protocol() != 47) {
                    writer.clientVersion(now, ctx.protocol());
                    if (ctx.tickEndReported()) {
                        writer.clientTickEnd(now);
                    }
                    if (ctx.attackCharge().viaSpeed() > 0.0F) {
                        writer.serverViaAttackSpeed(now, ctx.attackCharge().viaSpeed());
                    }
                }
                if (ctx.viaSettingsReported()) {
                    writer.clientViaSettings(now, ctx.viaSettings());
                }
                if (ctx.keys().inputReported()) {
                    // The keys held now: the client sends them again only when they change.
                    writer.clientInput(now, InputKeys.STATE | ctx.keys().inputKeys());
                }
                // The S1C echoes of the own flags are reported from here on (PredictionA's sprint stops).
                writer.serverSelfFlags(now, -1);
                ctx.self().write(writer, now);
                if (session.heldSlot() >= 0) {
                    // The held slot tells SureUse which inventory updates replace the stack in hand.
                    writer.serverHeldItemChange(now, session.heldSlot());
                }
                if (ctx.selfEntityId() != -1) {
                    writer.serverJoinGame(now, ctx.selfEntityId());
                    for (int[] e : effects) {
                        writer.serverEntityEffect(now, ctx.selfEntityId(), e[0], e[1]);
                    }
                    if (ctx.riding().riding(ctx.selfEntityId())) {
                        writer.serverAttachEntity(now, ctx.selfEntityId(), ctx.riding().vehicle(ctx.selfEntityId()));
                    }
                }
                // A modern server sends positions in blocks and tells the client its reach, scale and pose.
                boolean blocks = ctx.modernSelf() != null;
                if (blocks) {
                    ctx.modernSelf().write(writer, now, ctx.selfEntityId());
                }
                ctx.entities().forEach(p -> {
                    p.writeSpawn(writer, now, blocks);
                    // The client may still show it elsewhere: interpolating, or moves still in flight.
                    p.viewBounds(view);
                    writer.traceEntityView(now, p.entityId(), view[0], view[1], view[2], view[3], view[4], view[5]);
                    p.writeSize(writer, now);
                    if (ctx.riding().riding(p.entityId())) {
                        // The vehicle's position bounds the rider's (RidingReach); it is looked up when an attack is
                        // judged, so a mob vehicle written later in this snapshot is found.
                        writer.serverAttachEntity(now, p.entityId(), ctx.riding().vehicle(p.entityId()));
                    }
                });
                ctx.mobs().forEach(m -> {
                    m.writeSpawn(writer, now, blocks);
                    m.viewBounds(view);
                    writer.traceEntityView(now, m.entityId(), view[0], view[1], view[2], view[3], view[4], view[5]);
                    if (ctx.riding().riding(m.entityId())) {
                        writer.serverAttachEntity(now, m.entityId(), ctx.riding().vehicle(m.entityId()));
                    }
                });
                ctx.hangings().writeSpawns(writer, now);
                ctx.bodies().write(writer, now, ctx.entities());
                if (ctx.camera().cameraEntityId() != -1 && ctx.camera().cameraEntityId() != ctx.selfEntityId()) {
                    writer.serverCamera(now, ctx.camera().cameraEntityId());
                }
                writer.serverGameMode(now, ctx.gameMode().applied());
                if (ctx.gameMode().latest() != ctx.gameMode().applied()) {
                    writer.serverGameMode(now, ctx.gameMode().latest());
                }
                // The chunk columns as BlockSync follows them (the join's new world is written before this starts).
                session.blockSync().traceColumns(writer, now, ctx.latency().ackedSequence());
            });
            if (Bukkit.isPrimaryThread()) {
                startBlockTask();
            } else {
                Bukkit.getScheduler().runTask(plugin, this::startBlockTask);
            }
            sender.sendMessage(ChatColor.WHITE + "Tracing " + session.context().name() + " to " + file.getName());
        } catch (IOException e) {
            sender.sendMessage(ChatColor.RED + "Cannot start trace: " + e.getMessage());
        }
    }


    /**
     * Network thread: a write to a running trace failed (a full or broken disk). Close and remove it with one line,
     * rather than throwing on every packet, socket sample and block scan until the player leaves. The sink is already
     * detached by {@link SessionRecorders#traceWriteFailed}. Idempotent: a second failure finds nothing to close.
     */
    private void failTrace(Session session, Throwable cause) {
        UUID id = session.context().uuid();
        TraceWriter running = id == null ? null : traces.remove(id);
        TraceStats stats = id == null ? null : traceStats.remove(id);
        if (running == null) {
            return;
        }
        String fileName = openFiles.get(id);
        try {
            running.close();
        } catch (IOException e) {
            // The close flushes the buffer, which fails on the same full disk; nothing more to do.
        }
        if (fileName != null) {
            openFiles.remove(id, fileName);
        }
        plugin.getLogger().warning("Trace stopped for " + session.context().name() + ": writing failed (" + cause + ")"
                + (stats == null ? "" : ": " + stats.summary()));
    }


    private void startBlockTask() {
        if (blockTask == null) {
            blockTask = Bukkit.getScheduler().runTaskTimer(plugin,
                    MainTick.timed(com.rajozost.anticheat.core.perf.Perf.Part.TRACE, this::sampleBlocks), 1L, 1L);
        }
    }


    /**
     * Main thread, every tick while a trace runs: writes the blocks around each traced player that are new or changed
     * ({@link TraceBlocks}) on the player's network thread, where the trace is written, if the trace is still the same.
     */
    private void sampleBlocks() {
        if (traces.isEmpty()) {
            traceBlocks.clear();
            if (blockTask != null) {
                blockTask.cancel();
                blockTask = null;
            }
            return;
        }
        traceBlocks.keySet().retainAll(traces.keySet());
        for (Map.Entry<UUID, TraceWriter> e : traces.entrySet()) {
            UUID id = e.getKey();
            Player player = Bukkit.getPlayer(id);
            Session session = sessions.get(id);
            TraceBlocks blocks = player == null || session == null ? null : TraceBlocks.of(traceBlocks, session);
            if (blocks == null) {
                continue;
            }
            org.bukkit.Location at = player.getLocation();
            blocks.prepare(session, player, at.getX(), at.getY(), at.getZ());
            TraceWriter writer = e.getValue();
            blocks.write(session, () -> traces.get(id) == writer, writer);
        }
    }


    File dir() {
        return traceDir;
    }

    /** True while the trace in this file is still being written. */
    boolean isOpen(String fileName) {
        return openFiles.containsValue(fileName);
    }

    void closeAll() {
        for (TraceWriter writer : traces.values()) {
            try {
                writer.close();
            } catch (IOException ignored) {
                // Shutting down; nothing else to do.
            }
        }
        traces.clear();
        traceStats.clear();
        openFiles.clear();
        traceBlocks.clear();
        if (blockTask != null) {
            blockTask.cancel();
            blockTask = null;
        }
    }


    private int nextTraceNumber() {
        int max = 0;
        String[] names = traceDir.list();
        if (names != null) {
            for (String name : names) {
                int underscore = name.indexOf('_');
                if (underscore <= 0) {
                    continue;
                }
                try {
                    max = Math.max(max, Integer.parseInt(name.substring(0, underscore)));
                } catch (NumberFormatException ignored) {
                    // Not a numbered trace.
                }
            }
        }
        // The counter file keeps numbering going when the folder is emptied between tests.
        File counter = new File(traceDir, ".trace-counter");
        try {
            if (counter.isFile()) {
                String saved = new String(java.nio.file.Files.readAllBytes(counter.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8).trim();
                max = Math.max(max, Integer.parseInt(saved));
            }
        } catch (IOException | NumberFormatException ignored) {
            // Fall back to the folder scan.
        }
        int next = max + 1;
        try {
            java.nio.file.Files.write(counter.toPath(),
                    String.valueOf(next).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // Numbering still works from the folder scan.
        }
        return next;
    }
}
