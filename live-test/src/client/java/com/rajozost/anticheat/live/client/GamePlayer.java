package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.sim.HumanHand;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.regex.Pattern;

/**
 * Plays the game as a person does: looks with a hand fitted to real players, holds keys, clicks at a person's pace, and goes
 * from one thing to the next. Knows only what the game shows its own player.
 */
final class GamePlayer implements Runnable {

    /** The middle of what it plays in, on both axes: a chest stands there ({@link GameArena}). */
    static final int HOME = -200;
    /** Where the feet are on the flat ground of a modern server. */
    static final int FLAT = -60;

    private static final int GROUND = Integer.getInteger("player.ground", FLAT);

    /** The last three need what only a new game has ({@link GameArena#NEW_HOTBAR}). */
    private enum Mode { FIGHT, ROAM, RIDE, BUILD, DIG, BAG, CHEST, USE, GLIDE, SPIN, WIND }

    /** {@code -Dplayer.kit=new}: it plays with an elytra, a trident, wind charges and a mace, too. */
    private static final boolean NEW = "new".equals(System.getProperty("player.kit"));

    /**
     * {@code -Dplayer.only=USE -Dplayer.slot=3}: one thing only, with that slot, to see it again; {@code FIGHT}: the
     * other player only, with both buttons.
     */
    private static final Mode ONLY = System.getProperty("player.only") == null ? null
            : Mode.valueOf(System.getProperty("player.only"));
    private static final int USED = Integer.getInteger("player.slot", -1);

    /** What a player can sit down on without more than a right click. */
    private static final Pattern SEAT = Pattern.compile("Boat|Raft|Horse|Camel|HappyGhast|Nautilus");

    private static final long FRAME_MS = 8L;
    /** Who has just joined stands and looks around first. */
    private static final double ARRIVED_MS = 8000.0D;
    /** It never opens one: ClientJ's question was on the screen. */
    static final String SAW_ANVIL = "PLAYER saw an anvil's window";

    private final Reach reach;
    private final ClassLoader loader;
    private final Random random;
    private final HumanHand hand;
    private final int[] counts = new int[2];
    private Object game;
    private GameInput input;
    private GameWindow window;
    private Object self;
    private Mode mode = Mode.ROAM;
    private double until;
    private double last;
    private double start;
    /** Where it wants to look. */
    private double yaw;
    private double pitch;
    private double nextLook;
    private double nextClick;
    private double clickEnds;
    private boolean guards;
    private double nextGuard;
    private double guardEnds;
    private double pace = 130.0D;
    private double nextKeys;
    private int strafe;
    /** The window it wanted has opened, or it sits on what it wanted to ride. */
    private boolean opened;
    /** What it goes to ride, and how often it went for each kind. */
    private Object seat;
    private final Map<Class<?>, Integer> rides = new HashMap<>();
    private int clicks;
    private final int[] modes = new int[Mode.values().length];

    GamePlayer(Reach reach, ClassLoader loader, long seed) {
        this.reach = reach;
        this.loader = loader;
        random = new Random(seed);
        hand = new HumanHand(HumanHand.CORPUS[random.nextInt(HumanHand.CORPUS.length)], random);
    }

    @Override
    public void run() {
        try {
            while (true) {
                Thread.sleep(FRAME_MS);
                if (game == null) {
                    game = reach.callStatic(reach.type("client.Minecraft"), "getInstance");
                    continue;
                }
                CountDownLatch done = new CountDownLatch(1);
                reach.call(game, "execute", (Runnable) () -> {
                    try {
                        frame(System.nanoTime() / 1.0E6D);
                    } catch (Throwable t) {
                        System.out.println("PLAYER " + t);
                        t.printStackTrace(System.out);
                    }
                    done.countDown();
                });
                done.await();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private void frame(double now) throws ReflectiveOperationException {
        self = Reach.get(game, "player");
        if (self == null || Reach.get(game, "level") == null || shown("overlay") != null) {
            return;
        }
        if (input == null) {
            input = GameInput.of(loader, reach, game);
            input.focus();
            window = new GameWindow(reach, input, random);
            start = now + 3000.0D;
            last = now;
            yaw = number(self, "getYRot");
        }
        double dt = now - last;
        last = now;
        if (now < start || dt <= 0.0D) {
            return;
        }
        Object screen = shown("screen");
        if (screen != null && screen.getClass().getSimpleName().equals("AnvilScreen")) {
            System.out.println(SAW_ANVIL);
        }
        if (screen != null && screen.getClass().getSimpleName().equals("DeathScreen")) {
            input.letGo();
            reach.call(self, "respawn");
            return;
        }
        if (screen == null && !(boolean) reach.call(Reach.get(game, "mouseHandler"), "isMouseGrabbed")) {
            input.button(GameInput.LEFT, true); // into the window
            input.button(GameInput.LEFT, false);
            return;
        }
        if (now < start + ARRIVED_MS && screen == null) {
            lookAround(now);
            look(now, dt);
            return;
        }
        if (now > until && screen == null) {
            next(now);
        }
        if (screen != null) {
            opened = true;
            if (window.frame(now, screen)) {
                until = 0.0D;
            }
            return;
        }
        switch (mode) {
            case FIGHT -> fight(now);
            case BUILD -> build(now);
            case DIG -> dig(now);
            case BAG -> bag(now);
            case CHEST -> chest(now);
            case USE -> use(now);
            case RIDE -> ride(now);
            case GLIDE -> glide(now);
            case SPIN -> spin(now);
            case WIND -> wind(now);
            default -> roam(now);
        }
        look(now, dt);
    }

    private void next(double now) throws ReflectiveOperationException {
        if (mode == Mode.WIND) { // up in the air with a mace
            fightNow(now);
            return;
        }
        int r = random.nextInt(NEW ? 200 : 100);
        mode = r >= 170 ? Mode.WIND : r >= 150 ? Mode.SPIN : r >= 125 ? Mode.GLIDE : r < 45 || r >= 100 ? Mode.FIGHT : r < 60 ? Mode.ROAM
                : r < 66 ? Mode.RIDE : r < 73 ? Mode.BUILD : r < 80 ? Mode.DIG : r < 87 ? Mode.BAG
                : r < 93 ? Mode.CHEST : Mode.USE;
        if (ONLY != null) {
            mode = ONLY;
        }
        if (reach.call(self, "getVehicle") != null) {
            mode = Mode.RIDE;
        }
        modes[mode.ordinal()]++;
        until = now + 3000.0D + random.nextInt(6000);
        opened = false;
        seat = null;
        input.letGo();
        pace = 95.0D + random.nextInt(90);
        clickEnds = 0.0D;
        guards = ONLY != null || random.nextInt(3) == 0;
        slot(switch (mode) {
            case BUILD -> 1;
            case DIG -> 2;
            case GLIDE -> 3;
            case SPIN -> 4;
            case WIND -> 5;
            case USE -> USED < 0 ? 3 + random.nextInt(5) : USED;
            default -> guards && NEW ? 6 : 0;
        });
        System.out.println("PLAYER " + mode + " at " + x(self) + " " + y(self) + " " + z(self) + " clicks " + clicks);
    }

    private void fightNow(double now) throws ReflectiveOperationException {
        input.button(GameInput.RIGHT, false);
        mode = Mode.FIGHT;
        until = now + 2000.0D;
        slot(0);
    }

    private void slot(int slot) throws ReflectiveOperationException {
        input.key(GameInput.ONE + slot, true);
        input.key(GameInput.ONE + slot, false);
    }

    // ---- Hands -----------------------------------------------------------------------------------------------------

    private void look(double now, double dt) throws ReflectiveOperationException {
        float y = (float) number(self, "getYRot");
        float p = (float) number(self, "getXRot");
        double wanted = y + wrap(yaw - y);
        double f = 0.5D * 0.6D + 0.2D;
        hand.frame(now, dt, wanted, pitch, y, p, f * f * f * 8.0D * 0.15D, counts);
        input.move(counts[0], -counts[1]);
    }

    /** Clicks a button again and again, down for 40 to 90 ms. */
    private void clicks(double now, int button) throws ReflectiveOperationException {
        if (input.pressed(button)) {
            if (now > clickEnds) {
                input.button(button, false);
            }
        } else if (now > nextClick) {
            input.button(button, true);
            clicks++;
            clickEnds = now + 40.0D + random.nextInt(50);
            nextClick = now + Math.max(60.0D, pace + random.nextGaussian() * pace * 0.25D);
        }
    }

    private void walk(double now, boolean forward, boolean sprint) throws ReflectiveOperationException {
        input.key(GameInput.W, forward);
        input.key(GameInput.CONTROL, forward && sprint);
        if (now > nextKeys) {
            nextKeys = now + 200.0D + random.nextInt(900);
            strafe = random.nextInt(3) - 1;
            input.key(GameInput.SPACE, random.nextInt(4) == 0);
            input.key(GameInput.SHIFT, random.nextInt(12) == 0);
        }
        input.key(GameInput.A, strafe < 0);
        input.key(GameInput.D, strafe > 0);
    }

    // ---- What it does ----------------------------------------------------------------------------------------------

    private void lookAround(double now) throws ReflectiveOperationException {
        if (now > nextLook) {
            nextLook = now + 400.0D + random.nextInt(2500);
            yaw = home() ? yaw + random.nextGaussian() * 60.0D : yaw;
            pitch = random.nextGaussian() * 15.0D;
        }
    }

    private void roam(double now) throws ReflectiveOperationException {
        lookAround(now);
        walk(now, true, random.nextInt(400) != 0);
    }

    /** Turns back when it is far off. */
    private boolean home() throws ReflectiveOperationException {
        double x = x(self) - HOME;
        double z = z(self) - HOME;
        if (x * x + z * z > 14.0D * 14.0D) {
            yaw = Math.toDegrees(Math.atan2(x, -z));
            return false;
        }
        return true;
    }

    private void fight(double now) throws ReflectiveOperationException {
        Class<?> whom = reach.type(ONLY == null ? "world.entity.LivingEntity" : "world.entity.player.Player");
        // TriggerBotC's trap: nobody sees it.
        Object target = nearest(e -> whom.isInstance(e) && (boolean) reach.call(e, "isAlive")
                && !(boolean) reach.call(e, "isInvisible"));
        if (target == null || !home()) {
            roam(now);
            return;
        }
        lookAt(target, 0.6D);
        double nearest = distance(target);
        walk(now, nearest > 2.0D, true);
        if (nearest < 25.0D) {
            clicks(now, GameInput.LEFT);
            if (guards) {
                guard(now);
            }
        }
    }

    /** The nearest of the kind it went for least: a boat or an animal that nobody rides. */
    private Object newSeat() throws ReflectiveOperationException {
        for (int i = 0; i <= modes[Mode.RIDE.ordinal()]; i++) {
            int times = i;
            Object found = nearest(e -> rides.getOrDefault(e.getClass(), 0) == times && free(e));
            if (found != null) {
                rides.put(found.getClass(), times + 1);
                return found;
            }
        }
        return null;
    }

    private boolean free(Object e) throws ReflectiveOperationException {
        return SEAT.matcher(e.getClass().getSimpleName()).matches() && !(Boolean) reach.call(e, "isRemoved")
                && ((List<?>) reach.call(e, "getPassengers")).isEmpty();
    }

    /** Sits down on what it chose, takes it about, and gets off again. */
    private void ride(double now) throws ReflectiveOperationException {
        if (reach.call(self, "getVehicle") != null) {
            if (!opened) {
                opened = true;
                input.letGo();
                until = now + 3000.0D + random.nextInt(5000);
            }
            roam(now);
            input.key(GameInput.SHIFT, until - now < 300.0D);
            return;
        }
        if (!opened && seat == null && !home()) {
            roam(now);
            return;
        }
        seat = opened ? null : seat == null ? newSeat() : seat;
        if (seat == null || !free(seat)) {
            until = now;
            return;
        }
        lookAt(seat, 0.5D);
        walk(now, distance(seat) > 4.0D, false);
        input.key(GameInput.SHIFT, false);
        if (Reach.get(game, "crosshairPickEntity") == seat) {
            clicks(now, GameInput.RIGHT);
        }
    }

    /**
     * Taps the other button as well, as one who hits with a sword up: with none to raise it is a right click on them. Not
     * on a boat, which it would sit down in.
     */
    private void guard(double now) throws ReflectiveOperationException {
        if (input.pressed(GameInput.RIGHT)) {
            if (now > guardEnds) {
                input.button(GameInput.RIGHT, false);
            }
        } else if (now > nextGuard && !vehicle(Reach.get(game, "crosshairPickEntity"))) {
            input.button(GameInput.RIGHT, true);
            guardEnds = now + 30.0D + random.nextInt(120);
            nextGuard = now + 200.0D + random.nextInt(700);
        }
    }

    private boolean vehicle(Object entity) throws ReflectiveOperationException {
        return entity != null && !reach.type("world.entity.LivingEntity").isInstance(entity);
    }

    private void build(double now) throws ReflectiveOperationException {
        home();
        pitch = 78.0D;
        input.key(GameInput.S, true);
        input.key(GameInput.SHIFT, true);
        input.button(GameInput.RIGHT, now % 1500.0D < 1200.0D);
    }

    private void dig(double now) throws ReflectiveOperationException {
        if (now > nextLook) {
            nextLook = now + 700.0D + random.nextInt(1500);
            yaw += random.nextGaussian() * 40.0D;
            pitch = 35.0D + random.nextInt(40);
        }
        input.button(GameInput.LEFT, now % 4000.0D < 3500.0D);
    }

    /** Eats, shoots, throws: whatever lies in that slot. */
    private void use(double now) throws ReflectiveOperationException {
        roam(now);
        input.button(GameInput.RIGHT, now % 2600.0D < 2100.0D);
    }

    /** Jumps, opens its elytra in the air and flies on rockets, up and down and round its home. */
    private void glide(double now) throws ReflectiveOperationException {
        boolean flies = (boolean) reach.call(self, "isFallFlying");
        if (now > nextLook) {
            nextLook = now + 300.0D + random.nextInt(1200);
            yaw = home() ? yaw + random.nextGaussian() * 50.0D : yaw;
            pitch = y(self) > GROUND + 30 ? 30.0D : -10.0D + random.nextGaussian() * 25.0D;
        }
        input.key(GameInput.W, true);
        input.key(GameInput.CONTROL, true);
        input.key(GameInput.SPACE, !flies && now % 240.0D < 120.0D);
        input.button(GameInput.RIGHT, flies && now % 1800.0D < 80.0D);
    }

    /** Throws itself with its trident, which rain lets it do anywhere. */
    private void spin(double now) throws ReflectiveOperationException {
        roam(now);
        input.button(GameInput.RIGHT, now % 1500.0D < 1000.0D);
    }

    /** A wind charge at its own feet, in a jump. */
    private void wind(double now) throws ReflectiveOperationException {
        if (!opened) {
            opened = true;
            until = now + 700.0D;
        }
        pitch = 88.0D;
        input.key(GameInput.W, true);
        input.key(GameInput.SPACE, until - now < 300.0D);
        input.button(GameInput.RIGHT, until - now < 220.0D);
    }

    private void bag(double now) throws ReflectiveOperationException {
        if (opened) {
            until = now;
            return;
        }
        opened = true;
        input.letGo();
        window.visit(4 + random.nextInt(10));
        input.key(GameInput.E, true);
        input.key(GameInput.E, false);
    }

    private void chest(double now) throws ReflectiveOperationException {
        double dx = HOME + 0.5D - x(self);
        double dz = HOME + 0.5D - z(self);
        double flat = Math.sqrt(dx * dx + dz * dz);
        yaw = Math.toDegrees(Math.atan2(-dx, dz));
        pitch = -Math.toDegrees(Math.atan2(GROUND + 0.5D - number(self, "getEyeY"), flat));
        input.key(GameInput.W, flat > 2.5D);
        input.key(GameInput.SPACE, flat > 2.5D && (boolean) Reach.get(self, "horizontalCollision"));
        if (opened) {
            until = now;
        } else if (flat < 3.0D) {
            window.visit(5 + random.nextInt(12));
            clicks(now, GameInput.RIGHT);
        }
    }

    // ---- What it sees ----------------------------------------------------------------------------------------------

    private interface Seen {
        boolean fits(Object entity) throws ReflectiveOperationException;
    }

    /** The nearest entity like that within 16 blocks, or null. */
    private Object nearest(Seen like) throws ReflectiveOperationException {
        Object found = null;
        double nearest = 16.0D * 16.0D;
        for (Object e : (Iterable<?>) reach.call(Reach.get(game, "level"), "entitiesForRendering")) {
            double d = e == self ? nearest : distance(e);
            if (d < nearest && like.fits(e)) {
                nearest = d;
                found = e;
            }
        }
        return found;
    }

    /** At {@code share} of its height. */
    private void lookAt(Object e, double share) throws ReflectiveOperationException {
        double dx = x(e) - x(self);
        double dy = y(e) + number(e, "getBbHeight") * share - number(self, "getEyeY");
        double dz = z(e) - z(self);
        yaw = Math.toDegrees(Math.atan2(-dx, dz));
        pitch = -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
    }

    /** The screen or the overlay on top: the game's own before 26.x, then its Gui's. */
    private Object shown(String what) throws ReflectiveOperationException {
        return Reach.get(Reach.field(game.getClass(), what) != null ? game : Reach.get(game, "gui"), what);
    }

    private double distance(Object e) throws ReflectiveOperationException {
        double dx = x(e) - x(self);
        double dy = y(e) - y(self);
        double dz = z(e) - z(self);
        return dx * dx + dy * dy + dz * dz;
    }

    private double x(Object e) throws ReflectiveOperationException {
        return number(e, "getX");
    }

    private double y(Object e) throws ReflectiveOperationException {
        return number(e, "getY");
    }

    private double z(Object e) throws ReflectiveOperationException {
        return number(e, "getZ");
    }

    private double number(Object e, String method) throws ReflectiveOperationException {
        return ((Number) reach.call(e, method)).doubleValue();
    }

    private static double wrap(double degrees) {
        double d = degrees % 360.0D;
        return d >= 180.0D ? d - 360.0D : d < -180.0D ? d + 360.0D : d;
    }
}
