package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.version.Protocols;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.GZIPInputStream;

/** A trace on disk, plain ({@code /cryon trace}) or gzipped ({@code /cryon record}), read once ahead of its replay. */
final class TraceFile {

    private static final int BUFFER = 1 << 16;

    final File file;
    String player;
    UUID uuid;
    int protocol = Protocols.V1_8;
    int serverProtocol = Protocols.V1_8;
    /** {@code ViaSettings} bits, or -1: the server had no ViaVersion, or the trace is older than the record. */
    int viaSettings = -1;
    /** The blocks around the player were recorded. */
    boolean blocks;
    /**
     * It starts in the middle of a session while the player sprints, and does not say so (until 2026-12-28): the first
     * thing the client tells of its sprint is that it stops.
     */
    boolean sprintsUntold;
    /** The blocks of a 1.8 client's trace in the order the server changed them, or null. */
    BlockScript script;
    /** Equal for two copies of one recording, zipped or not. */
    long fingerprint;
    /** Why the file could not be read to its end, or null; a file that only stops early is not damaged. */
    String damage;

    private TraceFile(File file) {
        this.file = file;
    }

    /** Every trace in {@code in} and its folders, or {@code in} itself; sorted by path. */
    static List<File> list(File in) throws IOException {
        List<File> files = new ArrayList<>();
        collect(in, files);
        files.sort(null);
        if (files.isEmpty()) {
            throw new IOException("no .actrace or .actrace.gz at " + in);
        }
        return files;
    }

    private static void collect(File in, List<File> out) {
        File[] children = in.listFiles();
        if (children == null) {
            String name = in.getName();
            // ".part": still being written when the folder was copied.
            if (in.isFile() && name.matches(".*\\.actrace(\\.gz)?(\\.part)?")) {
                out.add(in);
            }
            return;
        }
        for (File child : children) {
            collect(child, out);
        }
    }

    static InputStream open(File file) throws IOException {
        InputStream in = new BufferedInputStream(new FileInputStream(file), BUFFER);
        try {
            in.mark(2);
            boolean zipped = in.read() == 0x1F && in.read() == 0x8B;
            in.reset();
            return zipped ? new BufferedInputStream(new GZIPInputStream(in, BUFFER), BUFFER) : in;
        } catch (IOException | RuntimeException e) {
            in.close();
            throw e;
        }
    }

    /** Reads the whole file; throws when not even its header can be read. */
    static TraceFile read(File file) throws IOException {
        TraceFile trace = new TraceFile(file);
        CRC32 crc = new CRC32();
        long[] records = new long[1];
        try (InputStream in = new CheckedInputStream(open(file), crc)) {
            TraceReader reader = new TraceReader(in);
            trace.player = reader.playerName();
            trace.uuid = reader.uuid();
            Facts facts = trace.new Facts();
            try {
                while (reader.step(facts)) {
                    records[0]++;
                }
            } catch (IOException | RuntimeException e) {
                trace.damage = e.toString();
            }
        }
        if (trace.blocks && !Protocols.newerThan18(trace.protocol) && trace.serverProtocol == Protocols.V1_8) {
            try (InputStream in = open(file)) {
                BlockScript script = BlockScript.read(in);
                trace.script = script.playable() ? script : null;
            }
        }
        trace.fingerprint = records[0] << 32 | crc.getValue();
        return trace;
    }

    private final class Facts extends NoOpConnectionEvents {
        private boolean midSession;
        private boolean sprintTold;

        @Override
        public void traceSelfState(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
            midSession = true;
        }

        @Override
        public void clientEntityAction(long nanos, int action) {
            if (action == ACTION_START_SPRINTING || action == ACTION_STOP_SPRINTING) {
                sprintsUntold |= midSession && !sprintTold && action == ACTION_STOP_SPRINTING;
                sprintTold = true;
            }
        }

        @Override
        public void clientVersion(long nanos, int version) {
            protocol = version;
        }

        @Override
        public void serverVersion(long nanos, int version) {
            serverProtocol = version;
        }

        @Override
        public void clientViaSettings(long nanos, int settings) {
            viaSettings = settings;
        }

        @Override
        public void traceBlock(long nanos, int x, int y, int z, int state) {
            blocks = true;
        }

        @Override
        public void traceScan(long nanos, boolean reset, int x0, int y0, int z0, int x1, int y1, int z1) {
            blocks = true;
        }
    }
}
