package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * Opt-in research dump for the sprint-reset and hit-select checks: per trace one line with the client ticks as
 * {@code ;}-separated groups of letters in arrival order. {@code A} attack on a player the client was sent, {@code a}
 * on a mob, {@code x} on an unknown id, {@code w} arm swing, {@code S}/{@code T} stop/start sprinting, {@code N}/{@code n}
 * start/stop sneaking, {@code U} item use ({@code C08} face 255), {@code R} release, {@code H} slot change, {@code V}
 * the player's own knockback written, {@code K} the tick the client processed it (answered the transaction after it),
 * {@code E} a knockback written for an entity the player attacked (its hit landed on the server), {@code D} a dig,
 * {@code P} a block click, and at the end of a tick {@code g} when its flying packet was on the ground. {@code -Dwtapdump=<dirs, ':'-separated> -Dwtapdump.out=<file>}.
 * {@code <file>.stats} gets WTapD/E per trace: the most locked and same-delay resets in a window, failures/violations.
 */
class WTapDumpTest {

    @Test
    @EnabledIfSystemProperty(named = "wtapdump", matches = ".+")
    void dump() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("wtapdump").split(":")) {
            collect(new File(dir), files);
        }
        String outName = System.getProperty("wtapdump.out", "wtapdump.tsv");
        try (PrintWriter out = new PrintWriter(outName, "UTF-8");
             PrintWriter stats = new PrintWriter(outName + ".stats", "UTF-8")) {
            for (File f : files) {
                StringBuilder sb = new StringBuilder();
                WTapChecks wtap = new WTapChecks(CheckConfig::defaults, v -> { });
                HitSelectChecks hitSelect = new HitSelectChecks(CheckConfig::defaults, v -> { });
                boolean[] legacy = {false};
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    TraceReader reader = new TraceReader(in);
                    PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                    ctx.addListeners(wtap);
                    ctx.addListeners(hitSelect);
                    long[] kb = {-1};
                    int[] self = {Integer.MIN_VALUE};
                    int[] lastTarget = {Integer.MIN_VALUE};
                    ctx.addFlagListener((p, cause, target) -> {
                        switch (cause) {
                            case ATTACK:
                                lastTarget[0] = target;
                                sb.append(p.entities().get(target) != null ? 'A'
                                        : p.mobs().get(target) != null ? 'a' : 'x');
                                break;
                            case STOP_SPRINTING:
                                sb.append('S');
                                break;
                            case START_SPRINTING:
                                sb.append('T');
                                break;
                            case USE_ITEM:
                                sb.append('U');
                                break;
                            case RELEASE_ITEM:
                                sb.append('R');
                                break;
                            case HELD_ITEM:
                                sb.append('H');
                                break;
                            default:
                                break;
                        }
                    });
                    ctx.addTickListener((p, n) -> {
                        legacy[0] |= p.legacyClient();
                        if (kb[0] >= 0 && p.latency().ackedSequence() > kb[0]) {
                            sb.append('K');
                            kb[0] = -1;
                        }
                        if (p.self().onGround()) {
                            sb.append('g');
                        }
                        sb.append(';');
                    });
                    NoOpConnectionEvents spy = new NoOpConnectionEvents() {
                        @Override
                        public void serverJoinGame(long nanos, int id) {
                            self[0] = id;
                        }

                        @Override
                        public void clientSwing(long nanos) {
                            sb.append('w');
                        }

                        @Override
                        public void clientDigging(long nanos, int action) {
                            sb.append('D');
                        }

                        @Override
                        public void clientBlockPlace(long nanos, int face) {
                            if (face != 255) {
                                sb.append('P');
                            }
                        }

                        @Override
                        public void clientEntityAction(long nanos, int action) {
                            if (action == ConnectionEvents.ACTION_START_SNEAKING) {
                                sb.append('N');
                            } else if (action == ConnectionEvents.ACTION_STOP_SNEAKING) {
                                sb.append('n');
                            }
                        }

                        @Override
                        public void serverEntityVelocity(long nanos, int id, int vx, int vy, int vz) {
                            if (id == self[0]) {
                                sb.append('V');
                                if (kb[0] < 0) {
                                    kb[0] = Long.MAX_VALUE;
                                }
                            } else if (id == lastTarget[0]) {
                                sb.append('E');
                            }
                        }
                    };
                    // The spy sees each packet before the context, so the sequence of an own knockback is read after.
                    ConnectionEvents seq = new NoOpConnectionEvents() {
                        @Override
                        public void serverEntityVelocity(long nanos, int id, int vx, int vy, int vz) {
                            if (id == self[0] && kb[0] == Long.MAX_VALUE) {
                                kb[0] = ctx.latency().sentSequence();
                            }
                        }
                    };
                    reader.replay(new ConnectionEventsTee(spy, new ConnectionEventsTee(ctx, seq)));
                } catch (java.io.EOFException e) {
                    sb.append("!EOF");
                } catch (Exception e) {
                    sb.append("!ERR").append(e);
                }
                out.println(f.getPath() + "\t" + (legacy[0] ? "1.7" : "1.8") + "\t" + sb);
                stats.println(String.format("%s\tresets %d\tD best %d fail %d viol %d\tE best %d fail %d viol %d"
                                + "\tdoubleTap %d echo %d\tA fail %d\tHS samples %d onTime %d late %d C fail %d",
                        f.getPath(), wtap.lockJudged(), wtap.bestLocked(),
                        wtap.failures(CheckType.WTAP_D), wtap.violations(CheckType.WTAP_D), wtap.bestSameDelay(),
                        wtap.failures(CheckType.WTAP_E), wtap.violations(CheckType.WTAP_E), wtap.doubleTapStarts(),
                        wtap.echoStarts(), wtap.failures(CheckType.WTAP_A), hitSelect.samples(),
                        hitSelect.bestOnTime(), hitSelect.bestLateBand(), hitSelect.failures(CheckType.HITSELECT_C)));
            }
        }
    }

    private static void collect(File dir, List<File> files) {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        java.util.Arrays.sort(list);
        for (File f : list) {
            if (f.isDirectory()) {
                collect(f, files);
            } else if (f.getName().endsWith(".actrace")) {
                files.add(f);
            }
        }
    }
}
