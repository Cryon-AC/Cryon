package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.LiveHumansTest.Human;
import com.rajozost.anticheat.live.script.Fighter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Puts the bots of {@link LiveHumansTest} where they start, builds their courses and waits until each one is ready. On a
 * slow machine a bot is moved before it has the chunk: its client falls through the world until the server moves it back,
 * and a script that starts meanwhile does nothing for the rest of the run.
 */
final class Starts {

    /** How often a bot that is not ready is moved away and back, which sends it the chunks and players again. */
    private static final int PLACE_AGAIN = 2;
    /** The slow ones get time first, a busy server sends their chunks late. */
    private static final long WAIT_NANOS = 10_000_000_000L;

    private final TestServer server;
    private final List<Human> humans;
    /** For the report: every bot that was not ready and why, one line each. */
    private final StringBuilder late;
    /** The respawns each bot had when it got its items. */
    private final Map<Human, Integer> lives = new HashMap<>();

    Starts(TestServer server, List<Human> humans, StringBuilder late) {
        this.server = server;
        this.humans = humans;
        this.late = late;
    }

    /** Places every bot; returns the ones that never got ready, and why. */
    List<String> place() throws IOException, InterruptedException {
        for (Human x : humans) {
            toCourse(x);
        }
        // Courses are built once a bot stands next to them (the chunks are loaded), then the items.
        Thread.sleep(4000);
        build(humans);
        Thread.sleep(3000);
        for (Human x : humans) {
            move(x, x.x);
        }
        Thread.sleep(3000);
        Map<Human, String> astray = waitReady();
        for (int i = 0; i < PLACE_AGAIN && !astray.isEmpty(); i++) {
            placeAgain(astray.keySet());
            astray = waitReady();
        }
        List<String> problems = new ArrayList<>();
        astray.forEach((x, why) -> problems.add(x.name + " is not ready at its start: " + why));
        return problems;
    }

    private void placeAgain(Collection<Human> astray) throws IOException, InterruptedException {
        for (Human x : astray) {
            server.command(String.format(Locale.ROOT, "tp %s %.2f %.2f %.2f", x.name, x.x + 100.0D, x.y + 1.0D, x.z));
        }
        Thread.sleep(1500);
        for (Human x : astray) {
            toCourse(x);
        }
        Thread.sleep(3000);
        // The course again: it is not there if its chunks were not.
        build(astray);
        Thread.sleep(1000);
        for (Human x : astray) {
            move(x, x.x);
        }
        Thread.sleep(1000);
    }

    private void toCourse(Human x) throws IOException {
        move(x, Double.isNaN(x.setupX) ? x.x : x.setupX);
        server.command("effect " + x.name + " 11 100000 255 true");
    }

    private void move(Human x, double toX) throws IOException {
        server.command(String.format(Locale.ROOT, "tp %s %.2f %.2f %.2f %.1f 0", x.name, toX, x.y, x.z, x.yaw));
    }

    /** The courses, and the items of every bot that has none yet or lost them when it died. */
    private void build(Collection<Human> bots) throws IOException {
        for (Human x : bots) {
            Integer life = lives.put(x, x.bot.respawns);
            boolean items = life == null || life != x.bot.respawns;
            for (String cmd : x.setup) {
                if (items || !cmd.startsWith("give ")) {
                    server.command(cmd);
                }
            }
        }
    }

    /** Waits until every bot is ready; the ones that were not when the time was up, and why. */
    private Map<Human, String> waitReady() throws InterruptedException {
        long until = System.nanoTime() + WAIT_NANOS;
        while (humans.stream().anyMatch(x -> astray(x) != null) && System.nanoTime() < until) {
            Thread.sleep(250);
        }
        Map<Human, String> astray = new LinkedHashMap<>();
        for (Human x : humans) {
            String why = astray(x);
            if (why != null) {
                astray.put(x, why);
                late.append("- ").append(x.name).append(": ").append(why).append(deaths(x)).append('\n');
            }
        }
        return astray;
    }

    /** Every death of the bot so far, as LiveHelper logs it. */
    private String deaths(Human x) {
        String death = "LIVEDEATH " + x.name + " ";
        return server.output(0).stream().filter(l -> l.contains(death))
                .map(l -> "; died: " + l.substring(l.indexOf(death) + death.length())).collect(Collectors.joining());
    }

    /**
     * Why a bot is not ready to start: it stands elsewhere, has no chunk or no course under it, or does not see its
     * opponent where that one stands.
     */
    private String astray(Human x) {
        if (Math.abs(x.bot.p.x - x.x) > 1.0D || Math.abs(x.bot.p.z - x.z) > 1.0D) {
            return String.format(Locale.ROOT, "stands at %.2f %.2f %.2f, not at %.2f %.2f %.2f", x.bot.p.x, x.bot.p.y,
                    x.bot.p.z, x.x, x.y, x.z);
        }
        if (!x.bot.onChunk) {
            return "has no chunk under it";
        }
        if (x.y - x.bot.p.y > 1.5D && !x.bot.p.inWater) {
            return String.format(Locale.ROOT, "fell to %.2f from its start at %.2f", x.bot.p.y, x.y);
        }
        return x.script instanceof Fighter ? unseen(x, ((Fighter) x.script).targetName()) : null;
    }

    private String unseen(Human x, String opponent) {
        for (Human other : humans) {
            if (!other.name.equals(opponent)) {
                continue;
            }
            RemotePlayer seen = x.bot.player(opponent);
            if (seen == null) {
                return "does not see " + opponent;
            }
            if (Math.abs(seen.x - other.x) > 1.0D || Math.abs(seen.z - other.z) > 1.0D) {
                return String.format(Locale.ROOT, "sees %s at %.2f %.2f %.2f, not at %.2f %.2f %.2f", opponent, seen.x,
                        seen.y, seen.z, other.x, other.y, other.z);
            }
        }
        return null;
    }
}
