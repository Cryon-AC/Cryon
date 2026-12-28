package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.LiveHumansTest.Human;
import com.rajozost.anticheat.live.LiveHumansTest.Link;
import com.rajozost.anticheat.live.net.LagProxy;
import com.rajozost.anticheat.live.script.Bridger;
import com.rajozost.anticheat.live.script.Builder;
import com.rajozost.anticheat.live.script.ChestUser;
import com.rajozost.anticheat.live.script.Eater;
import com.rajozost.anticheat.live.script.Fighter;
import com.rajozost.anticheat.live.script.Walker;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * The bots of the scenario {@code rough} (docs/LIVE-TEST.md, "Bad lines and slow computers"): honest 1.8.9 players, every
 * line with every computer once as a fighter against another such player, and one of each line that walks, builds,
 * bridges or empties a chest.
 */
final class RoughRoster {

    private static final int GROUND = 4;

    /** A line as {@code tools/lines.c} carries it, and one with a machine in between that ends TCP. */
    enum Way {
        NEAR("delay=12 jitter=1"),
        FAR("delay=125 jitter=8 loss=0.5"),
        VERY_FAR("delay=200 jitter=20 loss=1"),
        JITTER("delay=40 jitter=35 loss=2"),
        LOSSY("delay=35 jitter=4 loss=4.5 burst=30"),
        WIFI("delay=20 jitter=4 loss=0.5 burst=20 stall=4 stallmin=60 stallmax=300"),
        UPLOAD("delay=25 jitter=3 loss=0.5 fill=12 fillfor=5 fillms=220"),
        MOBILE("delay=45 jitter=15 loss=1.5 burst=30 stall=8 stallmin=80 stallmax=500 wander=40"),
        /** A gaming VPN: the player's 60 ms behind it are not the server's to see. */
        VPN("delay=10 jitter=1"),
        /** The same with uploads behind it: nothing tells the server's kernel that the line is full. */
        VPN_UPLOAD("delay=5 jitter=1");

        final String line;

        Way(String line) {
            this.line = line;
        }

        Link link() {
            LagProxy.Profile between = this == VPN ? new LagProxy.Profile("60 ms", 30, 12, 1.0D).fastRetransmit()
                    : this == VPN_UPLOAD
                    ? new LagProxy.Profile("40 ms", 20, 3, 0.3D).fastRetransmit().uploads(12.0D, 5.0D, 250.0D) : null;
            return new Link(name().toLowerCase(Locale.ROOT).replace("_", ""), between).tcp(line);
        }
    }

    /** What the player plays on. */
    enum Machine {
        GOOD(144, 0.0D, 0.0D, 0, 0),
        /** Few frames, and hitches between them. */
        LOW_FPS(14, 0.0D, 3.0D, 60, 350),
        /** Every tick takes long: it catches up all the time. */
        SLOW_TICKS(60, 36.0D, 0.0D, 0, 0),
        /** Stands still again and again, at any place of a frame. */
        FREEZES(75, 6.0D, 6.0D, 150, 1500),
        /** Small ones, all the time (garbage collection). */
        STUTTER(100, 12.0D, 30.0D, 60, 220);

        final int fps;
        final double tickMs;
        final double freezes;
        final int min;
        final int max;

        Machine(int fps, double tickMs, double freezes, int min, int max) {
            this.fps = fps;
            this.tickMs = tickMs;
            this.freezes = freezes;
            this.min = min;
            this.max = max;
        }

        Computer computer() {
            return this == GOOD ? null : new Computer(tickMs, freezes, min, max);
        }
    }

    private final List<Human> humans = new ArrayList<>();
    private final Random random;
    private long seed;
    private int row;

    private RoughRoster(long seed) {
        this.seed = 0x524F55L + seed * 1000L;
        random = new Random(seed);
    }

    /**
     * {@code seed} 0 is the one CI plays; another draws other players and other duels. {@code only}: the ways to play on,
     * by name and with a comma between them, each as much more often; empty for all.
     */
    static List<Human> of(long seed, String only) {
        RoughRoster r = new RoughRoster(seed);
        List<Integer> ways = new ArrayList<>();
        int wanted = only.isEmpty() ? Way.values().length : only.split(",").length;
        for (int copy = 0; copy < Way.values().length / wanted; copy++) {
            for (Way w : Way.values()) {
                if (only.isEmpty() || Arrays.asList(only.split(",")).contains(w.name())) {
                    ways.add(w.ordinal());
                }
            }
        }
        Machine[] machines = Machine.values();
        String[] styles = {"combo", "knockback", "blockhit", "bridgefight", "eater"};
        // Every way with every machine once. The opponent is one of them too: another way, another machine.
        List<int[]> players = new ArrayList<>();
        for (int m = 0; m < machines.length; m++) {
            for (int w : ways) {
                players.add(new int[] {w, m});
            }
        }
        Collections.shuffle(players, r.random);
        for (int i = 0; i + 1 < players.size(); i += 2) {
            r.duel(styles[(i / 2 + (int) seed) % styles.length], players.get(i), players.get(i + 1));
        }
        String[] calm = {"walk", "build", "bridge", "chest"};
        for (int i = 0; i < ways.size(); i++) {
            for (int k = 0; k < 2; k++) {
                r.alone(calm[(i + 2 * k + (int) seed) % calm.length],
                        new int[] {ways.get(i), (i + 2 * k + 1) % machines.length});
            }
        }
        return r.humans;
    }

    private static String tag(int[] player) {
        String way = Way.values()[player[0]].link().tag;
        return way.substring(0, Math.min(way.length(), 5)) + player[1];
    }

    private Human add(String name, String behaviour, int[] player, double x, double y, double z, float yaw,
                      Bot.Script script) {
        Machine m = Machine.values()[player[1]];
        Human h = new Human(name, behaviour, Way.values()[player[0]].link(), seed++, x, y, z, yaw, script)
                .frames(m.fps, 0.0D);
        h.computer = m.computer();
        h.machine = m.name().toLowerCase(Locale.ROOT);
        humans.add(h);
        return h;
    }

    private void duel(String style, int[] one, int[] other) {
        int z = row++ * 40;
        String[] names = {"R" + tag(one) + "a" + row, "R" + tag(other) + "b" + row};
        boolean bridge = style.equals("bridgefight");
        boolean knockback = style.equals("knockback");
        boolean block = style.equals("blockhit");
        Human[] pair = new Human[2];
        for (int i = 0; i < 2; i++) {
            String target = names[1 - i];
            boolean eats = style.equals("eater") && i == 0;
            Fighter d = eats ? new Eater(target) : LiveHumansTest.duelist(target, 8.0D + 3.0D * random.nextDouble(),
                    0.5D + 0.4D * random.nextDouble(), block ? 0.3D : 0.0D, knockback ? 0.35D : 0.08D);
            Human h = add(names[i], style, i == 0 ? one : other, i == 0 ? 0.5D : 4.5D, bridge ? GROUND + 1 : GROUND,
                    z + 0.5D, i == 0 ? -90.0F : 90.0F, d);
            h.activity("attacks", 5, () -> h.bot.attacksSent);
            if (knockback || block) {
                h.setup.add("give " + h.name + " iron_sword 1 0" + (knockback ? " {ench:[{id:19s,lvl:2s}]}" : ""));
                h.knockbackSword = knockback;
            }
            if (eats) {
                d.skill = LiveHumansTest.nextHand();
                h.setup.add("give " + h.name + " golden_apple 64");
            }
            pair[i] = h;
        }
        pair[0].rival = pair[1];
        if (bridge) {
            pair[0].setup.add(String.format(Locale.ROOT, "fill -20 %d %d 25 %d %d stone", GROUND, z - 1, GROUND, z + 1));
        }
    }

    private void alone(String what, int[] player) {
        int z = row++ * 40;
        String name = "R" + tag(player) + what.charAt(0) + row;
        if (what.equals("walk")) {
            Walker w = new Walker(0.5D, z + 0.5D, 8);
            Human h = add(name, what, player, 0.5D, GROUND, z + 0.5D, 0.0F, w);
            h.activity("ticks", 600, () -> (int) h.bot.ticks);
        } else if (what.equals("build")) {
            Builder b = new Builder(0.5D, z + 0.5D);
            Human h = add(name, what, player, 0.5D, GROUND, z + 0.5D, 0.0F, b);
            h.dirtStacks = 6;
            h.activity("blocks placed", 5, () -> b.placements);
        } else if (what.equals("bridge")) {
            Bridger b = new Bridger(GROUND + 2, z, 300);
            Human h = add(name, what, player, -1.5D, GROUND + 3, z + 0.5D, 90.0F, b);
            h.setup.add(String.format(Locale.ROOT, "fill -3 %d %d 0 %d %d stone", GROUND + 2, z, GROUND + 2, z));
            h.dirtStacks = 6;
            h.activity("blocks placed", 10, () -> b.placed);
        } else {
            ChestUser c = new ChestUser(2, GROUND, z);
            Human h = add(name, what, player, 0.5D, GROUND, z + 0.5D, -90.0F, c);
            h.setup.add("setblock 2 " + GROUND + " " + z + " chest 0 replace {Items:[" + LiveServerTest.chestItems()
                    + "]}");
            h.activity("stacks taken", 1, () -> c.taken);
        }
    }
}
