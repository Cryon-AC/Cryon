package com.rajozost.anticheat.live.helper;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The server's side of {@code LiveModernBlocksTest}: what a server with other plugins does to a region that clients
 * build in (blocks set with and without physics, shown to one player alone, chunks sent again, breaks and places
 * cancelled), and, for every tick of those clients, what Cryon's {@code ClientBlocks} says they see there. It asks right
 * after Cryon's own work of the tick, as the checks do. All by reflection: the helper compiles against the 1.8.8 API,
 * and Cryon has no such output itself.
 */
final class LiveBlocks implements Listener {

    /** One change in so many ticks, of each kind. */
    private static final int SET_EVERY = 4;
    private static final int SHOW_EVERY = 25;
    private static final int REFRESH_EVERY = 80;
    private static final String[] SIDES = {"minX", "minY", "minZ", "maxX", "maxY", "maxZ"};
    private static final String[] SETS = {"air", "air", "air", "stone", "slime_block", "oak_fence", "white_carpet", "sand",
        "dragon_head", "honey_block"};

    /** A client whose ticks are written down: {id, answered transaction, nanos} per tick, from its network thread. */
    private static final class Client {
        final Player player;
        Object feed;
        Object blocks;
        final Queue<long[]> ticks = new ConcurrentLinkedQueue<>();

        Client(Player player) {
            this.player = player;
        }
    }

    private final Plugin plugin;
    private final World world;
    private final int[] from = new int[3];
    private final int[] size = new int[3];
    private final int cancelPercent;
    private final Random random;
    private final List<Client> clients = new ArrayList<>();
    private final PrintWriter out;
    private final Object reader;
    private final Method state;
    private final Method now;
    private final Method unsent;
    private final Method enter;
    private final Method begin;
    private final int task;
    private int cancelled;
    private int sets;
    private int shows;
    private int refreshes;

    /** {@code start <file> <x> <y> <z> <sizeX> <sizeY> <sizeZ> <percent of clicks cancelled> <seed> <player...>}. */
    LiveBlocks(JavaPlugin plugin, String[] args) throws ReflectiveOperationException, IOException {
        this.plugin = plugin;
        for (int i = 0; i < 3; i++) {
            from[i] = Integer.parseInt(args[2 + i]);
            size[i] = Integer.parseInt(args[5 + i]);
        }
        cancelPercent = Integer.parseInt(args[8]);
        random = new Random(Long.parseLong(args[9]));
        Object service = null;
        for (RegisteredListener l : HandlerList.getRegisteredListeners(plugin.getServer().getPluginManager()
                .getPlugin("Cryon"))) {
            if (l.getListener().getClass().getSimpleName().equals("BlockService")) {
                service = l.getListener();
            }
        }
        reader = field(((Object[]) field(service, "lanes"))[0], "world");
        begin = method(reader, "begin");
        enter = method(reader, "enter");
        now = method(reader, "state");
        unsent = method(reader, "unsent");
        world = plugin.getServer().getWorlds().get(0);
        Method found = null;
        for (int i = 10; i < args.length; i++) {
            Client c = new Client(plugin.getServer().getPlayer(args[i]));
            for (Object session : (Iterable<?>) call(field(service, "sessions"), "all")) {
                if (c.player.getUniqueId().equals(call(call(session, "user"), "getUUID"))) {
                    c.feed = call(session, "blocks");
                    c.blocks = call(c.feed, "client");
                    listen(c, call(session, "context"));
                }
            }
            found = method(c.blocks, "state");
            clients.add(c);
        }
        state = found;
        out = new PrintWriter(Files.newBufferedWriter(Paths.get(args[1])));
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        // Created after Cryon's task, so it runs after that in every tick.
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L).getTaskId();
    }

    /** The client's ticks by their rotation (100 ticks a degree), as Cryon's checks get them. */
    private static void listen(Client c, Object context) throws ReflectiveOperationException {
        Method add = method(context, "addTickListener");
        Object self = field(context, "self");
        Object latency = field(context, "latency");
        Method yaw = method(self, "yaw");
        Method answered = method(latency, "ackedSequence");
        InvocationHandler tick = (proxy, method, args) -> {
            if (method.getName().equals("onClientTick")) {
                c.ticks.add(new long[] {Math.round((Float) yaw.invoke(self) * 100.0D), (Long) answered.invoke(latency),
                        (Long) args[1]});
            }
            return method.getName().equals("hashCode") ? (Object) System.identityHashCode(proxy)
                    : method.getName().equals("equals") ? (Object) (proxy == args[0]) : null;
        };
        Class<?> type = add.getParameterTypes()[0];
        add.invoke(context, Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, tick));
    }

    private void tick() {
        try {
            begin.invoke(reader);
            for (Client c : clients) {
                // In a tick in which Cryon judges nobody's ticks they wait here as well.
                if (c.player.isOnline() && (Boolean) field(c.feed, "whole")) {
                    enter.invoke(reader, c.player, call(c.feed, "shown"));
                    for (long[] t = c.ticks.poll(); t != null; t = c.ticks.poll()) {
                        write(c, t);
                    }
                }
            }
            change();
        } catch (ReflectiveOperationException e) {
            plugin.getLogger().severe("LIVEBLOCKS " + e + " " + e.getCause());
        }
    }

    /** Name, tick, answered transaction, then per cell what Cryon says and what the server's world holds. */
    private void write(Client c, long[] t) throws ReflectiveOperationException {
        StringBuilder line = new StringBuilder(c.player.getName()).append(' ').append(t[0]).append(' ').append(t[1]);
        for (int y = from[1]; y < from[1] + size[1]; y++) {
            for (int z = from[2]; z < from[2] + size[2]; z++) {
                for (int x = from[0]; x < from[0] + size[0]; x++) {
                    Object is = now.invoke(reader, x, y, z);
                    line.append(' ').append(state.invoke(c.blocks, x, y, z, is, unsent.invoke(reader, x, y, z), t[1], t[2]))
                            .append(',').append(is);
                }
            }
        }
        out.println(line);
    }

    private void change() throws ReflectiveOperationException {
        if (random.nextInt(SET_EVERY) == 0) {
            sets++;
            Object data = data();
            Block b = cell().getBlock();
            method(b, "setBlockData", 2).invoke(b, data, random.nextBoolean());
        }
        if (random.nextInt(SHOW_EVERY) == 0) {
            shows++;
            Player p = clients.get(random.nextInt(clients.size())).player;
            Object data = data();
            for (Method m : p.getClass().getMethods()) {
                if (m.getName().equals("sendBlockChange") && m.getParameterTypes().length == 2) {
                    m.invoke(p, cell(), data);
                }
            }
        }
        if (random.nextInt(REFRESH_EVERY) == 0) {
            refreshes++;
            Location l = cell();
            method(world, "refreshChunk", 2).invoke(world, l.getBlockX() >> 4, l.getBlockZ() >> 4);
        }
    }

    private Object data() throws ReflectiveOperationException {
        return plugin.getServer().getClass().getMethod("createBlockData", String.class).invoke(plugin.getServer(),
                "minecraft:" + SETS[random.nextInt(SETS.length)]);
    }

    /** A cell of the region outside the players' columns. */
    private Location cell() {
        while (true) {
            Location l = new Location(world, from[0] + random.nextInt(size[0]), from[1] + random.nextInt(size[1]),
                    from[2] + random.nextInt(size[2]));
            boolean free = true;
            for (Client c : clients) {
                Location at = c.player.getLocation();
                free &= at.getBlockX() != l.getBlockX() || at.getBlockZ() != l.getBlockZ();
            }
            if (free) {
                return l;
            }
        }
    }

    @EventHandler
    public void onBreak(BlockBreakEvent event) {
        cancel(event);
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent event) {
        cancel(event);
    }

    private void cancel(Cancellable event) {
        if (random.nextInt(100) < cancelPercent) {
            cancelled++;
            event.setCancelled(true);
        }
    }

    /** What it did. */
    String stop() {
        plugin.getServer().getScheduler().cancelTask(task);
        HandlerList.unregisterAll(this);
        out.close();
        return sets + " set, " + shows + " shown to one player, " + refreshes + " chunks sent again, " + cancelled
                + " clicks cancelled";
    }

    /**
     * Every block state of the server: its id, the state in Cryon's table, its name and the server's own collision
     * boxes, outline and what is clicked inside of it at the origin with nothing around ({@code getCollisionShape},
     * {@code getShape}, {@code getInteractionShape}): six numbers a box, with spaces between.
     */
    static void states(String file) throws ReflectiveOperationException, IOException {
        ServerSide server = new ServerSide();
        Object registry = server.constant("net.minecraft.world.level.block.Block", "BLOCK_STATE_REGISTRY");
        Method byId = server.method("net.minecraft.core.IdMapper", "byId", int.class);
        int size = (Integer) server.method("net.minecraft.core.IdMapper", "size").invoke(registry);
        Class<?> cryon = server.type("com.rajozost.anticheat.spigot.engine.modern.ServerBlocks");
        short[] states = (short[]) field(cryon, null, "STATES");
        Object nothing = server.constant("net.minecraft.world.level.EmptyBlockGetter", "INSTANCE");
        Object origin = server.constant("net.minecraft.core.BlockPos", "ZERO");
        String[] kinds = {"getCollisionShape", "getShape", "getInteractionShape"};
        Method[] shapes = new Method[kinds.length];
        for (int k = 0; k < kinds.length; k++) {
            shapes[k] = server.method("net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase", kinds[k],
                    server.type("net.minecraft.world.level.BlockGetter"), server.type("net.minecraft.core.BlockPos"));
        }
        Method boxes = server.method("net.minecraft.world.phys.shapes.VoxelShape", "toAabbs");
        Field[] sides = new Field[SIDES.length];
        for (int k = 0; k < SIDES.length; k++) {
            sides[k] = server.field("net.minecraft.world.phys.AABB", SIDES[k]);
        }
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(Paths.get(file)))) {
            for (int i = 0; i < size; i++) {
                Object state = byId.invoke(registry, i);
                out.print(i + "\t" + states[i] + "\t" + state + "\t");
                for (int k = 0; k < shapes.length; k++) {
                    for (Object box : (List<?>) boxes.invoke(shapes[k].invoke(state, nothing, origin))) {
                        for (Field side : sides) {
                            out.print(side.get(box) + " ");
                        }
                    }
                    out.print(k == shapes.length - 1 ? "\n" : "\t");
                }
            }
        }
        table(cryon, file + ".table");
    }

    /** Cryon's block table, a line per state: what {@code BlockTable.Builder.add} takes. */
    private static void table(Class<?> cryon, String file) throws ReflectiveOperationException, IOException {
        Object table = field(cryon, null, "TABLE");
        int first = (Integer) field(table.getClass(), table, "FIRST");
        int size = (Integer) call(table, "size");
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(Paths.get(file)))) {
            for (int state = first; state < first + size; state++) {
                for (String kind : new String[] {"boxes", "outline"}) {
                    for (double side : (double[]) method(table, kind, 1).invoke(table, state)) {
                        out.print(side + " ");
                    }
                    out.print("\t");
                }
                for (String kind : new String[] {"friction", "speed", "jump", "fluid", "traits"}) {
                    out.print(method(table, kind, 1).invoke(table, state) + (kind.equals("traits") ? "\n" : "\t"));
                }
            }
        }
    }

    private static Object field(Object of, String name) throws ReflectiveOperationException {
        return field(of.getClass(), of, name);
    }

    private static Object field(Class<?> type, Object of, String name) throws ReflectiveOperationException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getName().equals(name)) {
                    f.setAccessible(true);
                    return f.get(of);
                }
            }
        }
        throw new NoSuchFieldException(type + "." + name);
    }

    private static Object call(Object of, String name) throws ReflectiveOperationException {
        return method(of, name, 0).invoke(of);
    }

    private static Method method(Object of, String name) throws NoSuchMethodException {
        return method(of, name, -1);
    }

    private static Method method(Object of, String name, int parameters) throws NoSuchMethodException {
        for (Class<?> c = of.getClass(); c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && !m.isBridge()
                        && (parameters < 0 || m.getParameterTypes().length == parameters)) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        throw new NoSuchMethodException(of.getClass() + "." + name);
    }
}
