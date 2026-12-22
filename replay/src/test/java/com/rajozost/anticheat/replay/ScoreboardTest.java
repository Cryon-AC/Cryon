package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockHitChecks;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.fly.FlyChecks;
import com.rajozost.anticheat.core.check.keepsprint.KeepSprintChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.knockbackdisplace.KnockbackDisplaceChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.noslow.NoSlowChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import com.rajozost.anticheat.core.check.fastbow.FastBowChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Opt-in scoreboard: replays every .actrace under -Dscoreboard=<dir> (recursively) through all offline checks and
 * writes one TSV row per trace and check that raised anything: violations, confirmed violations and the trace time
 * (s) of the first violation and the first confirmed one. Run: ./gradlew :replay:test --tests '*ScoreboardTest*'
 * -Dscoreboard=<dir> -Dscoreboard.out=<file>.
 */
class ScoreboardTest {

    @Test
    @EnabledIfSystemProperty(named = "scoreboard", matches = ".+")
    void scoreboard() throws Exception {
        List<File> files = new ArrayList<>();
        collect(new File(System.getProperty("scoreboard")), files);
        Collections.sort(files);
        try (PrintWriter out = new PrintWriter(System.getProperty("scoreboard.out", "scoreboard.tsv"), "UTF-8")) {
            out.println("file\tduration_s\tattacks\tcheck\tviolations\tconfirmed\tfirst_s\tfirst_confirmed_s"
                    + "\tfirst_confirmed_attack");
            for (File f : files) {
                try {
                    run(f, out);
                } catch (Exception e) {
                    out.println(f + "\tERROR " + e);
                }
                out.flush();
            }
        }
    }

    private static void collect(File dir, List<File> files) {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        for (File f : list) {
            if (f.isDirectory()) {
                collect(f, files);
            } else if (f.getName().endsWith(".actrace")) {
                files.add(f);
            }
        }
    }

    private static final class Stat {
        int violations;
        int confirmed;
        double first = -1;
        double firstConfirmed = -1;
        int firstConfirmedAttack = -1;
    }

    private static void run(File file, PrintWriter out) throws Exception {
        Supplier<CheckConfig> cfg = CheckConfig::defaults;
        long[] now = {0, -1};
        int[] attacks = {0};
        Map<CheckType, Stat> stats = new EnumMap<>(CheckType.class);
        ViolationSink sink = v -> {
            Stat s = stats.computeIfAbsent(v.check, k -> new Stat());
            double t = (now[0] - now[1]) / 1e9;
            s.violations++;
            if (s.first < 0) {
                s.first = t;
            }
            if (v.confirmed) {
                s.confirmed++;
                if (s.firstConfirmed < 0) {
                    s.firstConfirmed = t;
                    s.firstConfirmedAttack = attacks[0];
                }
            }
        };
        CombatChecks checks = new CombatChecks(cfg, sink);
        TimerChecks timer = new TimerChecks(cfg, sink);
        KillAuraChecks killAura = new KillAuraChecks(cfg, sink);
        LagChecks lag = new LagChecks(cfg, sink);
        VelocityChecks velocity = new VelocityChecks(cfg, sink);
        AutoClickerChecks clicker = new AutoClickerChecks(cfg, sink);
        CriticalsChecks criticals = new CriticalsChecks(cfg, sink);
        KeepSprintChecks keepSprint = new KeepSprintChecks(cfg, sink);
        NoSlowChecks noSlow = new NoSlowChecks(cfg, sink);
        MotionView plainOpenAir = new MotionView() {
            @Override
            public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
                return true;
            }

            @Override
            public boolean plainFloor(double x, double y, double z, long acked) {
                return true;
            }
        };
        SpeedChecks speed = new SpeedChecks(cfg, sink);
        MotionView calmNoBlocks = new MotionView() {
            @Override
            public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
                return false;
            }

            @Override
            public boolean calm(double a, double b, double c, double d, double e, double f, long acked) {
                return true;
            }

            @Override
            public boolean plainFloor(double x, double y, double z, long acked) {
                return true;
            }
        };
        KnockbackDelayChecks knockbackDelay = new KnockbackDelayChecks(cfg, sink);
        KnockbackDisplaceChecks knockbackDisplace = new KnockbackDisplaceChecks(cfg, sink);
        FastBreakChecks fastBreak = new FastBreakChecks(cfg, sink);
        FlyChecks fly = new FlyChecks(cfg, sink);
        PingSpoofChecks pingSpoof = new PingSpoofChecks(cfg, sink);
        BadPacketsChecks badPackets = new BadPacketsChecks(cfg, sink);
        EntityWallChecks entityWalls = new EntityWallChecks(cfg, sink);
        AutoFishChecks autoFish = new AutoFishChecks(cfg, sink);
        WTapChecks wtap = new WTapChecks(cfg, sink);
        HitSelectChecks hitSelect = new HitSelectChecks(cfg, sink);
        VelocityHitChecks velocityHit = new VelocityHitChecks(cfg, sink);
        BlockHitChecks blockHit = new BlockHitChecks(cfg, sink);
        FastBowChecks fastBow = new FastBowChecks(cfg, sink, timer);
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addAttackListener((p, a) -> attacks[0]++);
            ctx.addAttackListener(checks);
            ctx.addInteractListener(checks);
            ctx.addTickListener(timer);
            ctx.addAttackListener(killAura);
            ctx.addTickListener(killAura);
            ctx.addFlagListener(killAura);
            ctx.addItemUseListener(killAura);
            ctx.addPlaceListener(killAura);
            ctx.addDigListener(killAura);
            ctx.addAttackListener(lag);
            ctx.addTickListener(lag);
            ctx.addTransactionListener(lag);
            ctx.addKeepAliveListener(lag);
            ctx.addMotionListener(lag);
            ctx.addAttackListener(velocity);
            ctx.addTickListener(velocity);
            ctx.addMotionListener(velocity);
            ctx.addItemUseListener(velocity);
            ctx.addTickListener((p, nanos) -> velocity.drain(plainOpenAir));
            ctx.addTickListener(clicker);
            ctx.addTickListener(criticals);
            ctx.addAttackListener(criticals);
            ctx.addTransactionListener(criticals);
            ctx.addAttackListener(keepSprint);
            ctx.addTickListener(keepSprint);
            ctx.addMotionListener(keepSprint);
            ctx.addFlagListener(keepSprint);
            ctx.addTickListener((p, nanos) -> keepSprint.drain(plainOpenAir));
            ctx.addTickListener(noSlow);
            ctx.addMotionListener(noSlow);
            ctx.addItemUseListener(noSlow);
            ctx.addFlagListener(noSlow);
            ctx.addTickListener((p, nanos) -> noSlow.drain(plainOpenAir));
            ctx.addTickListener(speed);
            ctx.addMotionListener(speed);
            ctx.addTickListener((p, nanos) -> speed.drain(calmNoBlocks));
            ctx.addMotionListener(knockbackDelay);
            ctx.addTransactionListener(knockbackDelay);
            ctx.addTickListener(knockbackDelay);
            ctx.addAttackListener(knockbackDisplace);
            ctx.addTickListener(knockbackDisplace);
            ctx.addDigListener(fastBreak);
            ctx.addTickListener(fastBreak);
            ctx.addMotionListener(fastBreak);
            ctx.addAttackListener(entityWalls);
            ctx.addTickListener(entityWalls);
            ctx.addTickListener(fly);
            ctx.addKeepAliveListener(pingSpoof);
            ctx.addTransactionListener(badPackets);
            ctx.addTickListener(badPackets);
            ctx.addFlagListener(badPackets);
            ctx.addItemUseListener(badPackets);
            ctx.addFishListener(autoFish);
            ctx.addTransactionListener(autoFish);
            ctx.addTickListener(autoFish);
            ctx.addItemUseListener(autoFish);
            ctx.addFlagListener(autoFish);
            ctx.addFlagListener(wtap);
            ctx.addTickListener(wtap);
            ctx.addMotionListener(wtap);
            ctx.addFlagListener(hitSelect);
            ctx.addTickListener(hitSelect);
            ctx.addMotionListener(hitSelect);
            ctx.addItemUseListener(hitSelect);
            ctx.addAttackListener(velocityHit);
            ctx.addTickListener(velocityHit);
            ctx.addMotionListener(velocityHit);
            ctx.addItemUseListener(blockHit);
            ctx.addFlagListener(blockHit);
            ctx.addMotionListener(blockHit);
            ctx.addTransactionListener(blockHit);
            ctx.addTickListener(blockHit);
            ctx.addMotionListener(fly);
            ctx.addTickListener((p, nanos) -> fly.drain(plainOpenAir));
            ctx.addItemUseListener(fastBow);
            ctx.addTickListener(fastBow);
            ctx.addFlagListener(fastBow);
            ConnectionEvents clock = (ConnectionEvents) Proxy.newProxyInstance(ConnectionEvents.class.getClassLoader(),
                    new Class<?>[]{ConnectionEvents.class}, (proxy, m, args) -> {
                        if (args != null && args.length > 0 && args[0] instanceof Long) {
                            now[0] = (Long) args[0];
                            if (now[1] < 0) {
                                now[1] = now[0];
                            }
                        }
                        return null;
                    });
            CrasherChecks crasher = new CrasherChecks(cfg, sink);
            reader.replay(new ConnectionEventsTee(clock, new ConnectionEventsTee(ctx, new CrasherFeed(ctx, crasher))));
        }
        double duration = (now[0] - now[1]) / 1e9;
        String name = file.getPath();
        if (stats.isEmpty()) {
            out.printf("%s\t%.1f\t%d\t-\t0\t0\t-\t-\t-%n", name, duration, attacks[0]);
        }
        for (Map.Entry<CheckType, Stat> e : stats.entrySet()) {
            Stat s = e.getValue();
            out.printf("%s\t%.1f\t%d\t%s\t%d\t%d\t%.1f\t%s\t%s%n", name, duration, attacks[0], e.getKey().id(),
                    s.violations, s.confirmed, s.first, s.firstConfirmed < 0 ? "-" : String.format("%.1f",
                            s.firstConfirmed), s.firstConfirmedAttack < 0 ? "-" : s.firstConfirmedAttack);
        }
    }
}
