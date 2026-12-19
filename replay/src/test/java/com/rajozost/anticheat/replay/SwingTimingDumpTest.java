package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.lang.reflect.Proxy;

/** Research dump: arrival nanos of every flying (F), swing (S), attack (A), dig (D) and place (P) packet. */
class SwingTimingDumpTest {

    @Test
    @EnabledIfSystemProperty(named = "swingdump", matches = ".+")
    void dump() throws Exception {
        File outDir = new File(System.getProperty("swingdump.out", "swingdump"));
        outDir.mkdirs();
        for (String dir : System.getProperty("swingdump").split(":")) {
            dumpDir(new File(dir), outDir, new File(dir).getName());
        }
    }

    private static void dumpDir(File dir, File outDir, String prefix) throws Exception {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        java.util.Arrays.sort(list);
        for (File f : list) {
            if (f.isDirectory()) {
                dumpDir(f, outDir, prefix + "__" + f.getName());
            } else if (f.getName().endsWith(".actrace")) {
                String name = (prefix + "__" + f.getName().replace(".actrace", ".tsv")).replaceAll("[^A-Za-z0-9._+-]", "_");
                try (InputStream in = new BufferedInputStream(new FileInputStream(f));
                     PrintWriter w = new PrintWriter(new File(outDir, name), "UTF-8")) {
                    TraceReader reader = new TraceReader(in);
                    PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                    ConnectionEvents proxy = (ConnectionEvents) Proxy.newProxyInstance(
                            ConnectionEvents.class.getClassLoader(), new Class<?>[]{ConnectionEvents.class},
                            (p, m, args) -> {
                                String n = m.getName();
                                char k = n.equals("clientFlying") ? 'F' : n.equals("clientSwing") ? 'S'
                                        : n.equals("clientAttack") ? 'A' : n.equals("clientDigging") ? 'D'
                                        : n.equals("clientBlockPlace") ? 'P' : n.equals("clientTransaction") ? 'T'
                                        : n.equals("clientKeepAlive") ? 'K' : n.equals("clientEntityAction") ? 'E' : 0;
                                if (k != 0) {
                                    w.print(k);
                                    w.print('\t');
                                    w.println(args[0]);
                                }
                                return m.invoke(ctx, args);
                            });
                    reader.replay(proxy);
                } catch (Exception e) {
                    // cut-off trace
                }
            }
        }
    }
}
