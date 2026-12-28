package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.replay.ReplayRecorder;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * HotSpot never compiles a method of more than 8,000 bytes of bytecode ({@code HugeMethodLimit},
 * {@code -XX:+DontCompileHugeMethods}): it stays interpreted for good, on every tick. {@code MovementPredictor.tick}
 * grew past it on 2026-12-22, and PredictionA took 75 % longer per call on a live server with the same work done.
 */
class HugeMethodTest {

    /** Below the limit, so that the change that would cross it is not the one that has to split the method. */
    private static final int MOST = 7_500;
    /** {@code /cryon info}, a list of the checks' numbers: runs when staff ask for it. */
    private static final String RARE = "InfoCommand.show";
    /** A static initializer runs once, when its class loads: {@code CheckType}'s grows with every check. */
    private static final String ONCE = "<clinit>";

    @Test
    void noMethodIsTooLongForTheCompiler() throws Exception {
        List<String> tooLong = new ArrayList<>();
        int methods = 0;
        for (Class<?> module : new Class<?>[] {LookVector.class, PlayerContext.class, ReplayRecorder.class,
            CheckService.class}) {
            File at = new File(module.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (at.isDirectory()) {
                try (Stream<Path> files = Files.walk(at.toPath())) {
                    for (Path p : files.filter(f -> f.toString().endsWith(".class")).collect(Collectors.toList())) {
                        methods += check(Files.readAllBytes(p), p.toString(), tooLong);
                    }
                }
                continue;
            }
            try (JarFile jar = new JarFile(at)) {
                for (Enumeration<JarEntry> e = jar.entries(); e.hasMoreElements(); ) {
                    JarEntry entry = e.nextElement();
                    if (entry.getName().endsWith(".class")) {
                        try (InputStream in = jar.getInputStream(entry)) {
                            byte[] bytes = new byte[(int) entry.getSize()];
                            new DataInputStream(in).readFully(bytes);
                            methods += check(bytes, entry.getName(), tooLong);
                        }
                    }
                }
            }
        }
        assertTrue(methods > 5_000, "only " + methods + " methods read");
        assertTrue(tooLong.isEmpty(), "Split these methods (a part that runs rarely, into its own): " + tooLong);
    }

    /** Reads the class file (JVMS 4): adds each method longer than {@link #MOST} to {@code tooLong}. */
    private static int check(byte[] bytes, String path, List<String> tooLong) throws IOException {
        String name = path.substring(path.replace('\\', '/').lastIndexOf('/') + 1).replace(".class", "");
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        in.readInt();
        in.readInt();
        int constants = in.readUnsignedShort();
        String[] text = new String[constants];
        for (int i = 1; i < constants; i++) {
            int tag = in.readUnsignedByte();
            if (tag == 1) {
                text[i] = in.readUTF();
            } else if (tag == 5 || tag == 6) {
                in.readLong();
                i++;
            } else {
                in.readFully(new byte[tag == 15 ? 3 : tag == 7 || tag == 8 || tag == 16 || tag >= 19 ? 2 : 4]);
            }
        }
        in.readFully(new byte[6]);
        in.readFully(new byte[2 * in.readUnsignedShort()]);
        int found = 0;
        for (int kind = 0; kind < 2; kind++) {
            for (int members = in.readUnsignedShort(); members > 0; members--) {
                in.readUnsignedShort();
                String member = text[in.readUnsignedShort()];
                in.readUnsignedShort();
                found += kind;
                for (int attributes = in.readUnsignedShort(); attributes > 0; attributes--) {
                    boolean code = "Code".equals(text[in.readUnsignedShort()]);
                    byte[] body = new byte[in.readInt()];
                    in.readFully(body);
                    if (code) {
                        // max_stack, max_locals, code_length.
                        int length = (body[4] & 0xFF) << 24 | (body[5] & 0xFF) << 16 | (body[6] & 0xFF) << 8
                                | body[7] & 0xFF;
                        if (length > MOST && !RARE.equals(name + "." + member) && !ONCE.equals(member)) {
                            tooLong.add(name + "." + member + " " + length + " bytes");
                        }
                    }
                }
            }
        }
        return found;
    }
}
