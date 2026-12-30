package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.sim.HumanClicks;

import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * The hands of {@link KitPlay}'s player: buttons and keys in real time, which the client reads once a frame. They fight
 * with the clicks of the corpus' hands, and do in between what a kit fight asks for: the rod before a hit, a bow shot, a
 * golden apple, a splash potion at the own feet, soup and its bowl thrown away, a pearl, block-hits, the inventory, the
 * chat, blocks placed and dug.
 */
final class KitHands {

    private static final long MS = 1_000_000L;

    private static final int ATTACK_DOWN = 0;
    private static final int ATTACK_UP = 1;
    private static final int USE_DOWN = 2;
    private static final int USE_UP = 3;
    private static final int KEY = 4;
    private static final int DROP = 5;
    private static final int INVENTORY = 6;
    private static final int WHEEL = 7;
    private static final int CHAT = 8;

    private static final int SWORD_SLOT = 0;
    private static final int BLOCK_SLOT = 1;
    private static final int SHOVEL_SLOT = 2;
    private static final int ROD_SLOT = 3;
    private static final int BOW_SLOT = 4;
    private static final int APPLE_SLOT = 5;

    private final KitPlay kit;
    private final Random k;
    private final HumanClicks clicks;
    private final PriorityQueue<long[]> events =
            new PriorityQueue<>(Comparator.<long[]>comparingLong(e -> e[0]).thenComparingLong(e -> e[3]));
    private long order;
    /** The next press of a series, and until when the hands are busy with something else. */
    private long nextClick;
    private long busyUntil;
    private long activityUntil;
    private boolean clicking;
    private boolean building;
    private boolean digging;
    private long lookDownUntil;
    private long lastFrame;

    KitHands(KitPlay kit, long seed) {
        this.kit = kit;
        this.k = new Random(seed * 0xE7037ED1A0B428DBL + 5);
        HumanClicks.Skill[] skills = HumanClicks.CORPUS;
        HumanClicks.Skill skill = skills[k.nextInt(skills.length)];
        this.clicks = new HumanClicks(skill == HumanClicks.UNKNOWN ? skills[0] : skill, k);
    }

    private void at(long time, int kind, int value) {
        events.add(new long[]{time, kind, value, order++});
    }

    /** Minecraft.runTick's mouse and keyboard loops: everything pressed since the last frame. */
    void frame(long now) {
        boolean late = now - lastFrame > 200L * MS;
        lastFrame = now;
        while (!events.isEmpty() && events.peek()[0] <= now) {
            long[] e = events.poll();
            int value = (int) e[2];
            boolean gui = kit.gui != KitPlay.GUI_NONE;
            switch ((int) e[1]) {
                case ATTACK_DOWN:
                    if (!gui) {
                        kit.attackDown = true;
                        kit.attacks++;
                    }
                    break;
                case ATTACK_UP:
                    kit.attackDown = false;
                    break;
                case USE_DOWN:
                    if (!gui) {
                        kit.useDown = true;
                        kit.uses++;
                    }
                    break;
                case USE_UP:
                    kit.useDown = false;
                    break;
                case KEY:
                    if (!gui) {
                        kit.hotkeys[value] = true;
                    }
                    break;
                case WHEEL:
                    // A wheel turned while the game stood still over 200 ms is lost (Minecraft.runTick).
                    if (!gui && !late) {
                        kit.f.slot = Math.floorMod(kit.f.slot + value, 9);
                    }
                    break;
                case DROP:
                    if (!gui) {
                        kit.drops++;
                    }
                    break;
                case INVENTORY:
                    if (!gui) {
                        kit.inventoryKey = true;
                    }
                    break;
                case CHAT:
                    if (!gui) {
                        kit.openGui(KitPlay.GUI_CHAT, 0, now + (400L + k.nextInt(2500)) * MS);
                    }
                    break;
                default:
                    throw new IllegalStateException("key " + e[1]);
            }
        }
    }

    void guiOpened(long until) {
        // The player notices, and lets go of everything; it goes on once the screen is closed.
        events.clear();
        busyUntil = until + (100L + k.nextInt(250)) * MS;
        activityUntil = busyUntil;
        clicking = false;
    }

    /** The pitch the player turns to: down to the own feet for a potion, else what the activity asks for. */
    float pitch(float wanted, long now) {
        return now < lookDownUntil ? 78.0F + k.nextInt(8) : wanted;
    }

    void think(long now) {
        if (kit.gui != KitPlay.GUI_NONE) {
            return;
        }
        if (now >= activityUntil) {
            choose(now);
        }
        if (now < busyUntil) {
            return;
        }
        PacketFuzzer f = kit.f;
        if (clicking) {
            fight(now);
        } else if (building && now >= nextClick) {
            if (k.nextInt(3) == 0) {
                // The button held down: a click every four ticks.
                long hold = 250L + k.nextInt(900);
                at(now, USE_DOWN, 0);
                at(now + hold * MS, USE_UP, 0);
                nextClick = now + (hold + 120L + k.nextInt(300)) * MS;
            } else {
                press(now, USE_DOWN, USE_UP, 45 + k.nextInt(50));
                nextClick = now + (100L + k.nextInt(170)) * MS;
            }
        } else if (digging && now >= nextClick) {
            long hold = f.placed > 0 ? 200L + k.nextInt(1800) : 60L;
            at(now, ATTACK_DOWN, 0);
            at(now + hold * MS, ATTACK_UP, 0);
            nextClick = now + (hold + 100L + k.nextInt(400)) * MS;
        }
    }

    private void press(long time, int down, int up, int ms) {
        at(time, down, 0);
        at(time + ms * MS, up, 0);
    }

    private void choose(long now) {
        PacketFuzzer f = kit.f;
        clicking = false;
        building = false;
        digging = false;
        int pick = k.nextInt(100);
        if (pick < 60) {
            clicking = true;
            clicks.start(now / 1e6D);
            f.intent = PacketFuzzer.I_FIGHT;
            key(now, SWORD_SLOT);
        } else if (pick < 75 && f.placed < 40) {
            building = true;
            f.intent = PacketFuzzer.I_BUILD;
            key(now, BLOCK_SLOT);
        } else if (pick < 87) {
            digging = true;
            f.intent = PacketFuzzer.I_DIG;
            key(now, k.nextInt(4) == 0 ? k.nextInt(9) : SHOVEL_SLOT);
        } else {
            f.intent = PacketFuzzer.I_WALK;
        }
        busyUntil = Math.max(busyUntil, now + (80L + k.nextInt(200)) * MS);
        nextClick = busyUntil;
        activityUntil = now + (2000L + k.nextInt(9000)) * MS;
        if (!clicking && k.nextInt(3) == 0) {
            at(now + (300L + k.nextInt(1500)) * MS, k.nextBoolean() ? INVENTORY : CHAT, 0);
        }
    }

    /** A number key, or now and then the wheel, notch by notch. */
    private long key(long time, int slot) {
        if (k.nextInt(4) > 0) {
            at(time, KEY, slot);
            return time;
        }
        int from = kit.f.slot;
        int d = Math.floorMod(slot - from, 9);
        int step = d <= 4 ? 1 : -1;
        long t = time;
        for (int i = 0; i < Math.min(d, 9 - d); i++) {
            at(t, WHEEL, step);
            t += (18L + k.nextInt(40)) * MS;
        }
        return t;
    }

    private void fight(long now) {
        if (now >= nextClick) {
            double ms = clicks.interval();
            press(now, ATTACK_DOWN, ATTACK_UP, (int) Math.max(15.0D, Math.min(ms * 0.8D, 35 + k.nextInt(60))));
            nextClick = now + (long) (ms * 1e6D);
        }
        int pick = k.nextInt(1000);
        if (pick < 25) {
            // A block-hit.
            press(now + k.nextInt(60) * MS, USE_DOWN, USE_UP, 40 + k.nextInt(200));
        } else if (pick < 33) {
            rod(now);
        } else if (pick < 37) {
            bow(now);
        } else if (pick < 41) {
            apple(now);
        } else if (pick < 49) {
            special(now, 6 + k.nextInt(3));
        } else if (pick < 51) {
            // A flick of the wheel and back.
            at(now, WHEEL, 1);
            at(now + (60L + k.nextInt(300)) * MS, WHEEL, -1);
        } else if (pick < 52) {
            at(now, k.nextBoolean() ? INVENTORY : CHAT, 0);
        }
    }

    private void rod(long now) {
        long t = key(now + 30L * MS, ROD_SLOT) + (40L + k.nextInt(150)) * MS;
        press(t, USE_DOWN, USE_UP, 40 + k.nextInt(70));
        t += (120L + k.nextInt(500)) * MS;
        if (k.nextInt(3) == 0) {
            press(t, USE_DOWN, USE_UP, 40 + k.nextInt(70));
            t += (60L + k.nextInt(200)) * MS;
        }
        back(t);
    }

    private void bow(long now) {
        long t = key(now + 30L * MS, BOW_SLOT) + (40L + k.nextInt(200)) * MS;
        int hold = 150 + k.nextInt(1200);
        press(t, USE_DOWN, USE_UP, hold);
        // Quicker hands take the sword before they let go.
        back(t + (hold + k.nextInt(160) - 40L) * MS);
    }

    private void apple(long now) {
        long t = key(now + 30L * MS, APPLE_SLOT) + (30L + k.nextInt(150)) * MS;
        int hold = k.nextInt(5) == 0 ? 200 + k.nextInt(1300) : 1650 + k.nextInt(900);
        press(t, USE_DOWN, USE_UP, hold);
        back(t + (hold + k.nextInt(200) - 60L) * MS);
    }

    private void special(long now, int slot) {
        int item = kit.count[slot] > 0 ? kit.item[slot] : 0;
        if (item == 0 || item == KitPlay.BOWL) {
            return;
        }
        long t = key(now + 30L * MS, slot) + (40L + k.nextInt(160)) * MS;
        if (item == KitPlay.POTION) {
            t += (100L + k.nextInt(200)) * MS;
            lookDownUntil = t + 60L * MS;
        }
        press(t, USE_DOWN, USE_UP, 40 + k.nextInt(80));
        t += (90L + k.nextInt(200)) * MS;
        if (item == KitPlay.SOUP) {
            at(t, DROP, 0);
            t += (50L + k.nextInt(100)) * MS;
        } else if (item == KitPlay.SNOWBALL && k.nextBoolean()) {
            int n = 1 + k.nextInt(5);
            for (int i = 0; i < n; i++) {
                press(t, USE_DOWN, USE_UP, 35 + k.nextInt(50));
                t += (110L + k.nextInt(120)) * MS;
            }
        }
        back(t);
    }

    private void back(long time) {
        long t = key(Math.max(time, lastFrame), SWORD_SLOT);
        busyUntil = t + k.nextInt(120) * MS;
        nextClick = Math.max(nextClick, busyUntil);
        activityUntil = Math.max(activityUntil, busyUntil + 1000L * MS);
    }
}
