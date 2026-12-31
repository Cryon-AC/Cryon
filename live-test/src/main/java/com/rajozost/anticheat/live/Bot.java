package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.tracking.Boats;
import com.rajozost.anticheat.core.sim.VanillaTimer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.LockSupport;

/**
 * A scripted 1.8.9 client: protocol 47 over a real socket, the client's world from the chunk packets, other players
 * interpolated as {@code EntityOtherPlayerMP}, and its own movement through the core's {@link PlayerPhysics} (the 1.8.9
 * movement code). It runs the client's frame loop: queued packets at the start of a frame, then the due ticks
 * ({@code Minecraft.runTick}: pick, clicks, the player's update and its packets, other players), then the frame's mouse
 * turn ({@code setAngles} with whole mouse counts). Keep-alives are answered on the network thread. Everything the
 * client does in which order is from {@code docs/reference/client-1.8.9.md}.
 *
 * <p>A {@link Script} drives it once per tick through the public input fields: keys, a turn, clicks. Cheat scripts
 * change what the client does through the cheat fields ({@link #timerSpeed}, {@link #entityReach},
 * {@link #ignoreVelocity}, {@link #noSlow}, {@link #holdOutgoing}, {@link #holdInbound}) or send packets by hand.
 */
public class Bot {

    /** What a bot does each tick. */
    public interface Script {
        /** Once, on the bot's thread, after the first position from the server. */
        default void start(Bot bot) {
        }

        /** Every client tick, after the pick and before the clicks and the player's update. */
        void tick(Bot bot);

        /** After the movement of a tick, before its packets: cheats change the result here. */
        default void afterMove(Bot bot) {
        }
    }

    // ---- 1.8 play packet ids ---------------------------------------------------------------------------------------
    static final int C_KEEP_ALIVE = 0x00;
    static final int C_CHAT = 0x01;
    static final int C_USE_ENTITY = 0x02;
    static final int C_FLYING = 0x03;
    static final int C_POSITION = 0x04;
    static final int C_LOOK = 0x05;
    static final int C_POSITION_LOOK = 0x06;
    static final int C_DIGGING = 0x07;
    static final int C_PLACE = 0x08;
    static final int C_HELD_ITEM = 0x09;
    static final int C_ANIMATION = 0x0A;
    static final int C_ENTITY_ACTION = 0x0B;
    static final int C_CLOSE_WINDOW = 0x0D;
    static final int C_CLICK_WINDOW = 0x0E;
    static final int C_TRANSACTION = 0x0F;
    static final int C_SETTINGS = 0x15;
    static final int C_STATUS = 0x16;
    static final int C_PLUGIN_MESSAGE = 0x17;

    public static final int ACTION_START_SNEAKING = 0;
    public static final int ACTION_STOP_SNEAKING = 1;
    public static final int ACTION_START_SPRINTING = 3;
    public static final int ACTION_STOP_SPRINTING = 4;

    private static final int BOW = 261;
    private static final int ARROW = 262;

    static final UUID SPRINT_MODIFIER = UUID.fromString("662A6B8D-DA3E-4C1C-8813-96EA6097278D");

    public final String name;
    public final Random random;
    private final Script script;
    private Connection conn;
    /** Packets per socket read, handed over whole: a frame sees all or none of what arrived together. */
    private final ConcurrentLinkedQueue<ArrayList<Object[]>> inbox = new ConcurrentLinkedQueue<>();
    private ArrayList<Object[]> reading = new ArrayList<>();
    private volatile boolean running;
    private Thread thread;
    /** Why the connection ended, or null while it is open. */
    public volatile String disconnectReason;
    public final List<String> chat = new CopyOnWriteArrayList<>();

    // ---- client state --------------------------------------------------------------------------------------------
    public final ClientWorld world = new ClientWorld();
    public final PlayerPhysics p = new PlayerPhysics();
    private final Map<Integer, RemotePlayer> players = new HashMap<>();
    public int entityId;
    public int gameMode;
    /** {@code doneLoadingTerrain}: the first S08 arrived. */
    public volatile boolean spawned;
    /** JoinGame arrived: the client has a player and ticks it. */
    private boolean inWorld;
    /** The script was started (the first tick in a loaded chunk after the first S08). */
    private boolean started;
    /** The client has the chunk it stands in, as of the last frame: for other threads, {@link #world} is not. */
    public volatile boolean onChunk;
    public float yaw;
    public float pitch;
    /** {@code rotationYawHead}: the yaw of the last tick's update, which the pick at the start of a tick uses (T6). */
    private float headYaw;
    private double lastX = Double.NaN;
    private double lastY;
    private double lastZ;
    private float lastYaw;
    private float lastPitch;
    private int positionUpdateTicks;
    /** {@code isSprinting()}: the client's sprint flag. */
    public boolean sprinting;
    private boolean serverSprintState;
    private boolean serverSneakState;
    /** The sprint flag at the end of the last update ({@code jumpMovementFactor}). */
    private boolean sprintAfterMove;
    /** Whether the movement-speed attribute holds the sprint modifier. */
    private boolean modSprint;
    private double speedBase = 0.10000000149011612D;
    private final List<double[]> speedModifiers = new ArrayList<>();
    private boolean prevForwardKey;
    private boolean prevSneakInput;
    private int sprintToggleTimer;
    /** Attacks the pick sent, and every swing. */
    public int attacksSent;
    public int swings;
    public int placesSent;
    public int teleportsReceived;
    /** Teleports that turned the view by relative 0 (yaw and pitch): the plugin's setbacks keep the client's look. */
    public int lookKeepingTeleports;
    /** Respawn packets ({@code S07}) received. */
    public volatile int respawns;
    public float health = 20.0F;
    /** Health lost in all (half hearts; healing in between does not count). */
    public volatile float healthLost;
    public int food = 20;
    public boolean allowFlying;
    public long ticks;
    private int respawnIn = -1;
    /** {@code EntityLivingBase.deathTime}: the dead player ticks (no input) until it is removed at 20. */
    private int deathTime;

    // inventory: window 0 slots (36-44 hotbar)
    public final int[][] inventory = new int[45][];
    public int heldSlot;
    private int sentHeldSlot;
    /** The sword in hand has the Knockback enchantment (the bots skip an item's NBT). */
    public boolean knockbackSword;
    public int openWindow;
    public int[][] windowSlots;
    /** The last opened window's title (chat JSON). */
    public volatile String windowTitle = "";
    public int windowSize;
    private short nextAction;
    /** A screen is open (inventory or a container): keys are up. */
    public boolean screenOpen;
    public boolean usingItem;
    /** {@code EntityPlayer.itemInUse}: the use ends when another stack object is in hand. */
    private int[] usedStack;
    private int leftClickCounter;
    private int rightClickDelay;

    // ---- the pick of this tick ---------------------------------------------------------------------------------
    public RemotePlayer hitEntity;
    public double hitEntityDistance;
    /** Block hit: x, y, z, face, or {@code hitBlock[0] == Integer.MIN_VALUE} for none. */
    public final int[] hitBlock = {Integer.MIN_VALUE, 0, 0, 0};
    public final Vec3 hitVec = new Vec3();
    public double hitBlockDistance;
    /** Entity hit: where the pick's ray entered its box, and the position the box was around (as shown). */
    /** Distance along {@code look} from a point inside {@code box} to where the ray leaves it. */
    private static double exitDistance(double ex, double ey, double ez, Vec3 look, Aabb box) {
        double t = Double.POSITIVE_INFINITY;
        if (look.x != 0.0D) {
            t = Math.min(t, ((look.x > 0.0D ? box.maxX : box.minX) - ex) / look.x);
        }
        if (look.y != 0.0D) {
            t = Math.min(t, ((look.y > 0.0D ? box.maxY : box.minY) - ey) / look.y);
        }
        if (look.z != 0.0D) {
            t = Math.min(t, ((look.z > 0.0D ? box.maxZ : box.minZ) - ez) / look.z);
        }
        return t;
    }

    public final Vec3 entityHitVec = new Vec3();
    private double hitShownX;
    private double hitShownY;
    private double hitShownZ;
    /** Right clicks on players sent ({@code C02 INTERACT_AT} + {@code INTERACT}). */
    public int entityClicks;

    // ---- input, set by the script each tick ---------------------------------------------------------------------
    public int forward;
    public int strafe;
    public boolean jump;
    public boolean sneakKey;
    public boolean sprintKey;
    /** Left clicks in this tick; a tick that catches up behind another in the same frame has none. */
    public int attackClicks;
    /** LWJGL fills the mouse buffer once per frame, so every click of a frame is handled in its first tick. */
    private boolean firstOfFrame;
    /** The attack key is held: digs the block under the crosshair ({@link Digger}). A press is a click as well. */
    public boolean attackKey;
    private final Digger digger = new Digger();
    /** Blocks this client broke. */
    public int blocksDug;
    /** Right-click presses in this tick, and whether the use key is held. */
    public int usePresses;
    public boolean useKey;
    /** Degrees to turn until the next tick, spread over the frames as whole mouse counts. */
    public float turnYaw;
    public float turnPitch;
    private int pendingYawCounts;
    /**
     * 1.8.9 ticks from JoinGame on, before its first position; newer clients only once they have it (1.9-1.12: the
     * chunk under the player is loaded first, 1.21.4: until the level is loaded).
     */
    protected boolean tickBeforeSpawn = true;
    /** 1.9-1.16.3, and 1.21.4+ until it has loaded: no player tick while the chunk under the player is not there. */
    protected boolean skipUnloaded;
    /** Without its chunk the player sinks at 0.1 a tick; from 1.16.4 (ClientLevel.hasChunk is always true) it falls. */
    protected boolean sinksUnloaded = true;
    /** 1.21.4+: only until the first loaded one after a join or respawn, at most this many ticks; 0 always. */
    protected int worldLoadTicks;
    private int loadingTicks;
    /** Eye height while sneaking ({@code Protocols.sneakEyeHeight}: 1.54 up to 1.13.2, 1.27 from 1.14). */
    public float sneakEye = 1.62F - 0.08F;
    /** The pick: a player's box grows by this ({@code Protocols.pickBorder}). */
    protected double pickBorder = Aabb.COLLISION_BORDER;
    /** The pick aims with the current yaw (1.11+), not the head yaw of the last tick. */
    protected boolean pickCurrentYaw;
    /** {@code LookVector} formula of the look vector ({@code Protocols.lookFormula}). */
    protected int lookFormula = LookVector.FORMULA_LEGACY;
    /** 1.9+: a click on an entity sends the attack, then the swing. */
    protected boolean swingAfterAttack;
    /** Keeps the fraction of a mouse count a turn left over for the next tick (instead of rounding each tick). */
    public boolean carrySubCounts;
    private double yawRemainder;
    private double pitchRemainder;
    private int pendingPitchCounts;
    /** {@code gameSettings.mouseSensitivity} (0.5 = 100 %). */
    public float sensitivity = 0.5F;
    public int fps = 60;
    /**
     * Chance per second of a frame hitch (garbage collection, a background program): the next frame comes 60 to
     * {@link #hitchMaxMs} ms late.
     */
    public double hitchPerSecond;
    public int hitchMaxMs = 350;
    /**
     * Frames on a fixed schedule ({@code Display.sync}: an FPS cap, e.g. an unfocused limit while tabbed out) instead of
     * the frame time varying by +-15 %. At 20 or 10 fps the frames lock to the server's ticks.
     */
    public boolean steadyFrames;
    /** What its computer costs besides the frame rate; null = nothing. Set before {@link #connect}. */
    public Computer computer;
    /** The address it connects from; null = any. */
    public java.net.InetAddress from;
    /** The script runs only while this is on; before, the bot stands still (keys up). */
    public volatile boolean go;

    // ---- cheats -------------------------------------------------------------------------------------------------
    /** Client ticks per 50 ms (Timer). */
    public volatile double timerSpeed = 1.0D;
    /** The pick's entity reach (Reach). */
    public double entityReach = 3.0D;
    /** Shows every other player this much closer, horizontally (Misplace): the pick and hit points use it. */
    public double misplace;
    /** Ignore own velocity packets (Velocity 0 %). */
    public boolean ignoreVelocity;
    /** Own velocity packets taken. */
    public int knockbacks;
    /** Keep full speed and sprint while using an item (NoSlow). */
    public boolean noSlow;
    /** Never say that the use key is up again (NoItemRelease). */
    public boolean noRelease;
    /** Uses the key ended ({@code C07}, or with {@link #noRelease} none), and uses a slot packet ended under the key. */
    public int usesReleased;
    public int usesEndedByServer;
    /** When each release was kept back, wall clock. */
    public final List<Long> keptBack = new CopyOnWriteArrayList<>();
    /** No slowdown and no sprint stop on a sprint hit (KeepSprint). */
    public boolean keepSprint;
    /** Sprint without telling the server: it hears no START_SPRINTING (NoStop, silent sprint). */
    public boolean silentSprint;
    /**
     * Answer the server's transactions ({@code C0F}) only this long after the frame that read them, at the start of a
     * later frame; keep-alives and everything else as usual (a ping spoof that delays only transactions).
     */
    public long transactionDelayNanos;
    /** Delayed transaction answers: {due nanos, window, action}, oldest first. Bot thread only. */
    private final java.util.ArrayDeque<long[]> delayedTransactions = new java.util.ArrayDeque<>();
    /** The same for keep-alives, once the player is in a world (a lag module passes everything before it has one). */
    public volatile long keepAliveDelayNanos;
    /** Delayed keep-alive answers: {due nanos, id}, oldest first. */
    private final java.util.Queue<long[]> delayedKeepAlives = new java.util.concurrent.ConcurrentLinkedQueue<>();
    /** Frames handle nothing the server sent while this is on (Blink In); the ticks go on. */
    public boolean holdInbound;
    /** Hold every outgoing packet (Blink) until {@link #releaseHeld}. */
    private boolean holdOutgoing;
    private final List<Object[]> held = new ArrayList<>();

    public Bot(String name, long seed, Script script) {
        if (name.length() > 16) {
            throw new IllegalArgumentException(name + ": the server closes the connection on a name over 16 characters");
        }
        this.name = name;
        this.random = new Random(seed);
        this.script = script;
        p.onGround = true;
    }

    // ---- lifecycle ----------------------------------------------------------------------------------------------

    public void connect(String host, int port) throws IOException {
        if (computer != null) {
            computer.seed(random.nextLong());
        }
        conn = open(host, port);
        running = true;
        conn.startReading("bot-net-" + name, new Connection.Listener() {
            @Override
            public void onPacket(int id, Buf in) {
                if (computer != null) {
                    computer.network();
                }
                receive(id, in);
            }

            @Override
            public void onReadDrained() {
                if (!reading.isEmpty()) {
                    synchronized (emptying) {
                        inbox.add(reading);
                    }
                    reading = new ArrayList<>();
                }
            }

            @Override
            public void onClosed(String reason) {
                if (disconnectReason == null) {
                    disconnectReason = reason;
                }
                running = false;
            }
        });
        thread = new Thread(this::loop, "bot-" + name);
        thread.setDaemon(true);
        thread.start();
    }

    /** Opens the connection and logs in (a newer client: its own protocol and login). */
    protected Connection open(String host, int port) throws IOException {
        return Connection.login(host, port, name, Connection.PROTOCOL_1_8, from);
    }

    /** On the network thread, for every play packet as it arrives. */
    protected void receive(int id, Buf in) {
        if (id == 0x00) {
            // NetHandlerPlayClient.handleKeepAlive runs on the network thread (T10).
            int answer = in.readVarInt();
            if (keepAliveDelayNanos > 0 && spawned) {
                delayedKeepAlives.add(new long[] {System.nanoTime() + keepAliveDelayNanos, answer});
            } else {
                send(C_KEEP_ALIVE, new Buf().writeVarInt(answer));
            }
        } else if (id == 0x40) {
            disconnectReason = "kicked: " + in.readString();
        } else {
            deliver(id, in);
        }
    }

    /** Network thread: hands a packet (1.8 id and layout) to the next frame, with the rest of this read. */
    protected final void deliver(int id, Buf in) {
        if (!drainsArrivals()) {
            // Minecraft.addScheduledTask waits for the frame that empties the queue, and with it every later packet,
            // also the keep-alives this thread answers.
            synchronized (emptying) {
                reading.add(new Object[] {id, in});
            }
            return;
        }
        reading.add(new Object[] {id, in});
    }

    /** Players this client knows by name before they spawn (offline UUIDs), as the tab list would name them. */
    public void knowPlayer(String playerName) {
        tabNames.put(Connection.offlineUuid(playerName), playerName);
    }

    public boolean connected() {
        return running && disconnectReason == null;
    }

    public void disconnect() {
        running = false;
        if (conn != null) {
            conn.close();
        }
        if (thread != null) {
            try {
                thread.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ---- sending ------------------------------------------------------------------------------------------------

    /** Any thread. A packet with a 1.8 id and layout (a newer client translates it to its own). */
    public void send(int id, Buf payload) {
        sendRaw(id, payload);
    }

    /** Any thread: a packet as it goes on the wire. Held while {@link #holdOutgoing} is on. */
    protected void sendRaw(int id, Buf payload) {
        synchronized (held) {
            if (holdOutgoing) {
                held.add(new Object[] {id, payload});
                return;
            }
        }
        try {
            conn.send(id, payload);
        } catch (IOException e) {
            if (disconnectReason == null) {
                disconnectReason = "send failed: " + e;
            }
            running = false;
        }
    }

    /** Blink: from now on every outgoing packet is held. */
    public void holdOutgoing() {
        synchronized (held) {
            holdOutgoing = true;
        }
    }

    /** Blink: sends every held packet in one burst and stops holding. */
    public void releaseHeld() {
        synchronized (held) {
            holdOutgoing = false;
            int n = held.size();
            int[] ids = new int[n];
            Buf[] payloads = new Buf[n];
            for (int i = 0; i < n; i++) {
                ids[i] = (Integer) held.get(i)[0];
                payloads[i] = (Buf) held.get(i)[1];
            }
            held.clear();
            try {
                conn.sendBurst(ids, payloads, n);
            } catch (IOException e) {
                running = false;
            }
        }
    }

    public void chatMessage(String message) {
        send(C_CHAT, new Buf().writeString(message));
    }

    // ---- frame loop ---------------------------------------------------------------------------------------------

    /** Whether a frame also handles the packets that arrive while it empties its queue (1.14+). */
    protected boolean drainsArrivals() {
        return false;
    }

    private final VanillaTimer timer = new VanillaTimer();
    private long lastFrame;
    private double partialTicks;

    /** {@code Minecraft.Timer.updateTimer}: at most ten ticks a frame, and what else was due is lost. */
    private int dueTicks(long now) {
        double elapsed = lastFrame == 0L ? 0.0D : (now - lastFrame) / 1.0E6D;
        lastFrame = now;
        partialTicks += (Protocols.steadyTimer(world.protocol()) ? elapsed : timer.frame(elapsed)) / 50.0D * timerSpeed;
        int whole = (int) partialTicks;
        partialTicks -= whole;
        return Math.min(whole, 10);
    }

    /** 1.7.10 handles the server's packets in the tick, after its pick, not at the start of a frame. */
    protected boolean packetsInTick() {
        return false;
    }

    private void loop() {
        long nextFrame = Long.MIN_VALUE;
        while (running) {
            long frameStart = System.nanoTime();
            int due = dueTicks(frameStart);
            try {
                if (!packetsInTick() || !inWorld) {
                    processInbox();
                }
                while (!delayedTransactions.isEmpty() && frameStart - delayedTransactions.peek()[0] >= 0) {
                    long[] tx = delayedTransactions.poll();
                    send(C_TRANSACTION, new Buf().writeByte((int) tx[1]).writeShort((short) tx[2]).writeBoolean(true));
                }
                while (!delayedKeepAlives.isEmpty() && frameStart - delayedKeepAlives.peek()[0] >= 0) {
                    send(C_KEEP_ALIVE, new Buf().writeVarInt((int) delayedKeepAlives.poll()[1]));
                }
                // 1.8.9 ticks from JoinGame on, also while the terrain downloads and where its chunk has not arrived
                // (ChunkProviderClient.chunkExists is always true): the player falls at 0.098 a tick there.
                if (inWorld && (spawned || tickBeforeSpawn)) {
                    onChunk = world.loaded(floor(p.x), floor(p.z));
                    if (!started && spawned && onChunk) {
                        started = true;
                        script.start(this);
                    }
                    for (int n = 0; n < due; n++) {
                        firstOfFrame = n == 0;
                        runTick();
                    }
                    mouseFrame();
                }
            } catch (RuntimeException e) {
                disconnectReason = "bot error: " + e;
                e.printStackTrace();
                running = false;
                break;
            }
            long frame = 1_000_000_000L / fps;
            long wait;
            if (steadyFrames) {
                // Display.sync: the next frame at a fixed interval after the last one's due time, not after it ran.
                nextFrame = nextFrame == Long.MIN_VALUE || System.nanoTime() - nextFrame > frame ? frameStart + frame
                        : nextFrame + frame;
                wait = nextFrame - System.nanoTime();
            } else {
                frame += (long) ((random.nextDouble() - 0.5D) * frame * 0.3D);
                wait = frameStart + frame - System.nanoTime();
            }
            if (hitchPerSecond > 0.0D && random.nextDouble() < hitchPerSecond / fps) {
                wait = Math.max(wait, 0L) + (60 + random.nextInt(Math.max(1, hitchMaxMs - 60))) * 1_000_000L;
            }
            if (wait > 0) {
                LockSupport.parkNanos(wait);
            }
        }
    }

    /**
     * The packets queued when the frame started. Up to 1.13 the frame holds the lock on {@code scheduledTasks} while it
     * empties it, so what arrives meanwhile waits for the next frame; from 1.14 ({@code BlockableEventLoop.runAllTasks})
     * it is handled too, in a frame whose due ticks are already counted.
     */
    private void processInbox() {
        if (holdInbound) {
            return;
        }
        if (drainsArrivals()) {
            empty(Integer.MAX_VALUE);
            return;
        }
        synchronized (emptying) {
            empty(inbox.size());
        }
    }

    /** Held by a frame while it empties the {@link #inbox} (up to 1.13). */
    private final Object emptying = new Object();

    private void empty(int packets) {
        int left = packets;
        ArrayList<Object[]> read;
        int freezeBefore = computer == null ? -1 : random.nextInt(left == Integer.MAX_VALUE ? 1 : left + 1);
        while (left-- > 0 && (read = inbox.poll()) != null) {
            if (freezeBefore-- == 0) {
                computer.betweenPackets(fps);
            }
            for (Object[] e : read) {
                handle((Integer) e[0], (Buf) e[1]);
            }
        }
        if (freezeBefore >= 0) {
            computer.betweenPackets(fps);
        }
    }

    /** One frame's share of the turn, as whole mouse counts through {@code setAngles}. */
    private void mouseFrame() {
        if (screenOpen) {
            // A screen takes the mouse: the camera does not turn (EntityRenderer: inGameHasFocus).
            pendingYawCounts = 0;
            pendingPitchCounts = 0;
            return;
        }
        if (pendingYawCounts == 0 && pendingPitchCounts == 0) {
            return;
        }
        int dx = half(pendingYawCounts);
        int dy = half(pendingPitchCounts);
        pendingYawCounts -= dx;
        pendingPitchCounts -= dy;
        float f = sensitivity * 0.6F + 0.2F;
        float f1 = f * f * f * 8.0F;
        float f2 = (float) dx * f1;
        float f3 = (float) dy * f1;
        // Entity.setAngles; dy counts the mouse moving up, which lowers the pitch.
        yaw = (float) ((double) yaw + (double) f2 * 0.15D);
        pitch = (float) ((double) pitch - (double) f3 * 0.15D);
        pitch = Math.max(-90.0F, Math.min(90.0F, pitch));
    }

    private static int half(int v) {
        if (v == 0) {
            return 0;
        }
        int h = v / 2;
        return h != 0 ? h : v;
    }

    /** The yaw once the counts not yet drawn have turned the view: where the hand is. */
    public float handYaw() {
        return (float) (yaw + pendingYawCounts * mouseStep());
    }

    /** As {@link #handYaw}; mouse up lowers the pitch. */
    public float handPitch() {
        return (float) (pitch - pendingPitchCounts * mouseStep());
    }

    /** Degrees per mouse count at this sensitivity. */
    public double mouseStep() {
        float f = sensitivity * 0.6F + 0.2F;
        float f1 = f * f * f * 8.0F;
        return (double) f1 * 0.15D;
    }

    /** Whether {@code LocalPlayer.tick} runs this tick: see {@link #skipUnloaded}. */
    protected boolean playerTicks() {
        boolean loaded = !skipUnloaded || world.loaded(floor(p.x), floor(p.z));
        if (worldLoadTicks > 0) {
            // 1.21.4+ LocalPlayer.hasClientLoaded: once true it stays so until the next join or respawn.
            loadingTicks = loaded ? worldLoadTicks : loadingTicks + 1;
            return loadingTicks >= worldLoadTicks;
        }
        return loaded;
    }

    // ---- Minecraft.runTick --------------------------------------------------------------------------------------

    private void runTick() {
        ticks++;
        if (rightClickDelay > 0) {
            rightClickDelay--;
        }
        if (respawnIn > 0 && --respawnIn == 0) {
            send(C_STATUS, new Buf().writeVarInt(0));
        }
        spend(0);
        // PlayerControllerMP.updateController: a changed hotbar slot is synced at the start of the tick.
        if (packetsInTick()) {
            // 1.7.10: getMouseOver, then updateController with the item sync and the server's packets.
            pick();
            syncHeldItem();
            processInbox();
        } else {
            syncHeldItem();
            pick();
        }
        attackClicks = 0;
        usePresses = 0;
        if (health > 0.0F && go && started) {
            script.tick(this);
        } else if (!go) {
            forward = 0;
            strafe = 0;
            jump = false;
            sneakKey = false;
            sprintKey = false;
            useKey = false;
            attackKey = false;
        }
        if (!firstOfFrame) {
            attackClicks = 0;
        }
        // The turn is spread over the frames until the next tick.
        double step = mouseStep();
        if (screenOpen) {
            turnYaw = 0.0F;
            turnPitch = 0.0F;
        }
        if (carrySubCounts) {
            // A mouse sensor reports whole counts and keeps the part of a count the hand moved for the next report.
            yawRemainder += turnYaw / step;
            pitchRemainder += -turnPitch / step;
            int cy = (int) yawRemainder;
            int cp = (int) pitchRemainder;
            yawRemainder -= cy;
            pitchRemainder -= cp;
            pendingYawCounts += cy;
            pendingPitchCounts += cp;
        } else {
            pendingYawCounts += (int) Math.round(turnYaw / step);
            pendingPitchCounts += (int) Math.round(-turnPitch / step);
        }
        turnYaw = 0.0F;
        turnPitch = 0.0F;
        if (leftClickCounter > 0) {
            leftClickCounter--;
        }
        if (!screenOpen && health > 0.0F) {
            if (usingItem) {
                if (!useKey) {
                    stopUsingItem();
                }
                // Clicks while an item is in use are dropped.
            } else {
                for (int i = 0; i < attackClicks; i++) {
                    clickMouse();
                }
                for (int i = 0; i < usePresses; i++) {
                    rightClickMouse();
                }
            }
            if (useKey && rightClickDelay == 0 && !usingItem) {
                rightClickMouse();
            }
            // sendClickBlockToController: with the attack key up again a miss locks only this tick's clicks.
            if (!attackKey) {
                leftClickCounter = 0;
            }
            if (leftClickCounter <= 0 && !usingItem) {
                if (attackKey && hitBlock[0] != Integer.MIN_VALUE
                        && world.state(hitBlock[0], hitBlock[1], hitBlock[2]) != 0) {
                    digger.hold(this);
                } else if (!attackKey || hitBlock[0] == Integer.MIN_VALUE) {
                    ticksSinceLastSwing = digger.release(this) ? 0 : ticksSinceLastSwing;
                }
            }
        }
        spend(1);
        if (!playerTicks()) {
            // 1.9+: LocalPlayer.tick returns early (and sends nothing).
        } else if (health > 0.0F) {
            playerUpdate();
        } else if (deathTime < 20) {
            deathTime++;
            playerUpdate();
        }
        for (RemotePlayer r : players.values()) {
            r.tick(world);
        }
        world.boats.tick();
        spend(2);
        afterTick();
    }

    /** A {@link Computer} that needs time for its ticks. */
    private void spend(int place) {
        if (computer != null) {
            if (place == 0) {
                computer.startTick();
            }
            computer.inTick(place);
        }
    }

    /** At the end of every client tick (1.21.2+: the tick end packet). */
    protected void afterTick() {
    }

    /** {@code EntityRenderer.getMouseOver(1.0F)}: the block, then an entity closer than it (T1, T2, T9). */
    private void pick() {
        hitEntity = null;
        hitBlock[0] = Integer.MIN_VALUE;
        if (!spawned) {
            return;
        }
        double ex = p.x;
        double ey = p.y + (double) eyeHeight();
        double ez = p.z;
        Vec3 look = LookVector.variant(lookFormula, 0, pickCurrentYaw ? yaw : headYaw, pitch, new Vec3());
        double reach = gameMode == 1 ? 5.0D : 4.5D;
        hitBlockDistance = rayBlocks(ex, ey, ez, look.x, look.y, look.z, reach);
        double limit = hitBlock[0] == Integer.MIN_VALUE ? reach : hitBlockDistance;
        Aabb box = new Aabb();
        RemotePlayer best = null;
        double bestD = limit;
        for (RemotePlayer r : players.values()) {
            double sx = r.x;
            double sz = r.z;
            if (misplace > 0.0D) {
                double dx = r.x - p.x;
                double dz = r.z - p.z;
                double dist = Math.sqrt(dx * dx + dz * dz);
                double shift = Math.min(misplace, dist * 0.5D);
                if (dist > 1.0e-6D) {
                    sx -= dx / dist * shift;
                    sz -= dz / dist * shift;
                }
            }
            r.box(box);
            box.minX += sx - r.x;
            box.maxX += sx - r.x;
            box.minZ += sz - r.z;
            box.maxZ += sz - r.z;
            box.expand(pickBorder);
            double d = Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, box);
            if (d == 0.0D || d < bestD || (best == null && d == 0.0D)) {
                if (d <= reach) {
                    best = r;
                    bestD = d;
                    hitShownX = sx;
                    hitShownY = r.y;
                    hitShownZ = sz;
                    // Eye inside the box: calculateIntercept from inside finds the exit face, so the hit point is
                    // still on the box surface (never the eye).
                    double t = d == 0.0D ? exitDistance(ex, ey, ez, look, box) : d;
                    entityHitVec.set(ex + look.x * t, ey + look.y * t, ez + look.z * t);
                }
            }
        }
        if (best != null) {
            double cut = gameMode == 1 ? 6.0D : entityReach;
            if (bestD * look.length() > cut) {
                // A pointed entity beyond 3.0 leaves a miss, not the block behind it (1.7.10: the block).
                if (!Protocols.legacy(world.protocol())) {
                    hitBlock[0] = Integer.MIN_VALUE;
                }
                return;
            }
            hitEntity = best;
            hitEntityDistance = bestD;
            hitBlock[0] = Integer.MIN_VALUE;
        }
    }

    private final BoxList rayBoxes = new BoxList();
    private final Aabb rayBox = new Aabb();

    /** {@code World.rayTraceBlocks} through collision boxes; fills {@link #hitBlock}, returns the distance. */
    private double rayBlocks(double ox, double oy, double oz, double dx, double dy, double dz, double reach) {
        int steps = (int) Math.ceil(reach * 8.0D) + 1;
        int lx = Integer.MIN_VALUE;
        int ly = 0;
        int lz = 0;
        for (int i = 0; i <= steps; i++) {
            double t = reach * i / steps;
            int bx = floor(ox + dx * t);
            int by = floor(oy + dy * t);
            int bz = floor(oz + dz * t);
            for (int ax = Math.min(bx, lx == Integer.MIN_VALUE ? bx : lx); ax <= Math.max(bx, lx == Integer.MIN_VALUE ? bx : lx); ax++) {
                for (int ay = Math.min(by, lx == Integer.MIN_VALUE ? by : ly); ay <= Math.max(by, lx == Integer.MIN_VALUE ? by : ly); ay++) {
                    for (int az = Math.min(bz, lx == Integer.MIN_VALUE ? bz : lz); az <= Math.max(bz, lx == Integer.MIN_VALUE ? bz : lz); az++) {
                        testBlock(ax, ay, az, ox, oy, oz, dx, dy, dz, reach);
                    }
                }
            }
            if (hitBlock[0] != Integer.MIN_VALUE) {
                return hitBlockDistance;
            }
            lx = bx;
            ly = by;
            lz = bz;
        }
        return reach;
    }

    private void testBlock(int x, int y, int z, double ox, double oy, double oz, double dx, double dy, double dz,
                           double reach) {
        int state = world.state(x, y, z);
        if (state == 0) {
            return;
        }
        int id = state >>> 4;
        if (id >= 8 && id <= 11) {
            return; // liquids are not picked
        }
        rayBoxes.clear();
        BlockShapes.collect(world, x, y, z, x - 0.001, y - 0.001, z - 0.001, x + 1.001, y + 1.001, z + 1.001, rayBoxes);
        for (int i = 0; i < rayBoxes.size(); i++) {
            rayBox.set(rayBoxes.minX(i), rayBoxes.minY(i), rayBoxes.minZ(i), rayBoxes.maxX(i), rayBoxes.maxY(i),
                    rayBoxes.maxZ(i));
            if (rayBox.contains(ox, oy, oz)) {
                continue;
            }
            double d = Intersections.rayEntryDistance(ox, oy, oz, dx, dy, dz, rayBox);
            if (d <= reach && (hitBlock[0] == Integer.MIN_VALUE || d < hitBlockDistance)) {
                hitBlockDistance = d;
                hitBlock[0] = x;
                hitBlock[1] = y;
                hitBlock[2] = z;
                double hx = ox + dx * d;
                double hy = oy + dy * d;
                double hz = oz + dz * d;
                hitVec.set(hx, hy, hz);
                hitBlock[3] = face(rayBox, hx, hy, hz);
            }
        }
    }

    private static int face(Aabb b, double x, double y, double z) {
        double best = Math.abs(y - b.minY);
        int face = 0;
        double[] d = {Math.abs(y - b.maxY), Math.abs(z - b.minZ), Math.abs(z - b.maxZ), Math.abs(x - b.minX),
                Math.abs(x - b.maxX)};
        for (int i = 0; i < d.length; i++) {
            if (d[i] < best) {
                best = d[i];
                face = i + 1;
            }
        }
        return face; // 0 down, 1 up, 2 north, 3 south, 4 west, 5 east
    }

    public float eyeHeight() {
        return sneakKey && !screenOpen ? sneakEye : 1.62F;
    }

    /** {@code Minecraft.clickMouse}. */
    private void clickMouse() {
        if (leftClickCounter > 0) {
            return;
        }
        if (!swingAfterAttack) {
            swing();
        }
        if (hitEntity != null) {
            syncHeldItem();
            send(C_USE_ENTITY, new Buf().writeVarInt(hitEntity.entityId).writeVarInt(1));
            attacksSent++;
            // EntityPlayer.attackTargetEntityWithCurrentItem: a sprint hit slows and stops the sprint (V5). 1.9+: only
            // with the sprint's knockback, which needs the attack charged above 0.9 (getCooledAttackStrength(0.5F)).
            // A Knockback sword slows on every hit, sprinting or not; the 1.21+ client does not know the enchantment.
            boolean charged = !swingAfterAttack || attackStrength() > 0.9F;
            boolean sword = knockbackSword && world.protocol() < Protocols.V1_21;
            if (hitEntity.slowsAttacker() && (sprinting && charged || sword) && !keepSprint) {
                p.motionX *= 0.6D;
                p.motionZ *= 0.6D;
                setSprinting(false);
            }
            ticksSinceLastSwing = 0; // resetCooldown
        } else if (hitBlock[0] != Integer.MIN_VALUE) {
            // Only a script that holds the attack key digs; a human would start breaking the block here.
            leftClickCounter = 0;
            if (attackKey) {
                digger.press(this);
            }
        } else {
            if (gameMode != 1) {
                leftClickCounter = 10;
            }
            ticksSinceLastSwing = 0; // 1.9+: a miss resets the cooldown too
        }
        if (swingAfterAttack) {
            swing();
        }
    }

    /** 1.9+: ticks since the last attack or miss ({@code ticksSinceLastSwing}), counted in the player's tick. */
    protected int ticksSinceLastSwing;
    /** 1.9+: the attack speed attribute (what the server's translator gives the client; 4.0 with an empty hand). */
    protected double attackSpeed = 4.0D;

    /** {@code getCooledAttackStrength(0.5F)}. */
    private float attackStrength() {
        float period = (float) (1.0D / attackSpeed * 20.0D);
        return Math.max(0.0F, Math.min(1.0F, ((float) ticksSinceLastSwing + 0.5F) / period));
    }

    public void swing() {
        swings++;
        send(C_ANIMATION, new Buf());
    }

    /** A swing and an attack on any entity in the order of this client's release, without the pick (cheats). */
    public void hit(RemotePlayer r) {
        if (!swingAfterAttack) {
            swing();
        }
        attack(r);
        if (swingAfterAttack) {
            swing();
        }
    }

    /** A {@code C02} ATTACK on any entity, without the pick (cheats). */
    public void attack(RemotePlayer r) {
        send(C_USE_ENTITY, new Buf().writeVarInt(r.entityId).writeVarInt(1));
    }

    /** {@code Minecraft.rightClickMouse}. */
    private void rightClickMouse() {
        rightClickDelay = 4;
        int[] held = inventory[36 + heldSlot];
        boolean useItem = true;
        if (hitEntity != null) {
            // PlayerControllerMP.isPlayerRightClickingOnEntity: the hit point relative to the entity as shown, then
            // interactWithEntitySendPacket; a player is not interactable, so the held item is used too.
            syncHeldItem();
            float fx = (float) (entityHitVec.x - hitShownX);
            float fy = (float) (entityHitVec.y - hitShownY);
            float fz = (float) (entityHitVec.z - hitShownZ);
            send(C_USE_ENTITY, new Buf().writeVarInt(hitEntity.entityId).writeVarInt(2).writeFloat(fx).writeFloat(fy)
                    .writeFloat(fz));
            send(C_USE_ENTITY, new Buf().writeVarInt(hitEntity.entityId).writeVarInt(0));
            entityClicks++;
            useItem = true;
        } else if (hitBlock[0] != Integer.MIN_VALUE) {
            int bx = hitBlock[0];
            int by = hitBlock[1];
            int bz = hitBlock[2];
            float fx = (float) (hitVec.x - bx);
            float fy = (float) (hitVec.y - by);
            float fz = (float) (hitVec.z - bz);
            int clicked = world.state(bx, by, bz) >>> 4;
            boolean activated = clicked == 54 || clicked == 146 || clicked == 58 || clicked == 61 || clicked == 130;
            boolean block = held != null && held[0] > 0 && held[0] < 256;
            syncHeldItem();
            sendPlace(bx, by, bz, hitBlock[3], held, fx, fy, fz);
            useItem = false;
            if (activated) {
                swing();
            } else if (block) {
                // ItemBlock.onItemUse: the client places the block itself (prediction) unless it would hit an entity.
                int[] o = offset(bx, by, bz, hitBlock[3]);
                if (canPlace(o[0], o[1], o[2])) {
                    world.set(o[0], o[1], o[2], (held[0] << 4) | (held[2] & 15));
                    held[1]--;
                    if (held[1] <= 0) {
                        inventory[36 + heldSlot] = null;
                    }
                    swing();
                }
            }
        }
        if (useItem && held != null) {
            syncHeldItem();
            send(C_PLACE, new Buf().writeLong(-1L).writeByte(255).writeItem(held[0], held[1], held[2])
                    .writeByte(0).writeByte(0).writeByte(0));
            if (isSword(held[0]) || isFood(held[0]) || held[0] == BOW && hasArrow()) {
                usingItem = true;
                usedStack = held;
            }
        }
    }

    private boolean canPlace(int x, int y, int z) {
        if (world.state(x, y, z) != 0) {
            return false;
        }
        Aabb own = new Aabb().setPlayer(p.x, p.y, p.z);
        if (own.maxX > x && own.minX < x + 1 && own.maxY > y && own.minY < y + 1 && own.maxZ > z && own.minZ < z + 1) {
            return false;
        }
        Aabb other = new Aabb();
        for (RemotePlayer r : players.values()) {
            r.box(other);
            if (other.maxX > x && other.minX < x + 1 && other.maxY > y && other.minY < y + 1 && other.maxZ > z
                    && other.minZ < z + 1) {
                return false;
            }
        }
        return true;
    }

    public static int[] offset(int x, int y, int z, int face) {
        switch (face) {
            case 0:
                return new int[] {x, y - 1, z};
            case 1:
                return new int[] {x, y + 1, z};
            case 2:
                return new int[] {x, y, z - 1};
            case 3:
                return new int[] {x, y, z + 1};
            case 4:
                return new int[] {x - 1, y, z};
            default:
                return new int[] {x + 1, y, z};
        }
    }

    /** A {@code C08} on a block, as {@code PlayerControllerMP.onPlayerRightClick} sends it. Also for cheats. */
    public void sendPlace(int x, int y, int z, int face, int[] held, float fx, float fy, float fz) {
        Buf b = new Buf().writePosition(x, y, z).writeByte(face);
        if (held == null) {
            b.writeShort(-1);
        } else {
            b.writeItem(held[0], held[1], held[2]);
        }
        b.writeByte((int) (fx * 16.0F)).writeByte((int) (fy * 16.0F)).writeByte((int) (fz * 16.0F));
        placesSent++;
        send(C_PLACE, b);
    }

    /** Up to 1.8.9 the use compares the stack by identity, 1.9+ by item. */
    private boolean stillInHand() {
        int[] hand = inventory[36 + heldSlot];
        return hand == usedStack || swingAfterAttack && hand != null && usedStack != null && hand[0] == usedStack[0];
    }

    /**
     * The attack key on the block under the crosshair, as {@code PlayerControllerMP} sends it: {@code C07} START with its
     * swing ({@code start}), else the ABORT once the key is up. For cheats; the legit bots never dig. False if the
     * crosshair is on no block.
     */
    public boolean dig(boolean start) {
        if (hitBlock[0] == Integer.MIN_VALUE) {
            return false;
        }
        syncHeldItem();
        if (start) {
            swing();
        }
        send(C_DIGGING, new Buf().writeByte(start ? 0 : 1).writePosition(hitBlock[0], hitBlock[1], hitBlock[2])
                .writeByte(start ? hitBlock[3] : 0));
        return true;
    }

    /** The client uses {@code held} from now on, until {@link #useKey} is let go: a bow, after its {@code C08}. */
    public void draw(int[] held) {
        usingItem = true;
        usedStack = held;
        useKey = true;
    }

    private void stopUsingItem() {
        syncHeldItem();
        usingItem = false;
        usesReleased++;
        if (noRelease) {
            keptBack.add(System.currentTimeMillis());
            return;
        }
        send(C_DIGGING, new Buf().writeByte(5).writePosition(0, 0, 0).writeByte(0));
    }

    /**
     * Cheat: another slot and back within one server tick, which ends the use for this client only (the server finds the
     * same stack in hand at its next tick and goes on).
     */
    public void flickSlot() {
        send(C_HELD_ITEM, new Buf().writeShort((heldSlot + 1) % 9));
        send(C_HELD_ITEM, new Buf().writeShort(heldSlot));
        usingItem = false;
    }

    private void syncHeldItem() {
        if (heldSlot != sentHeldSlot) {
            sentHeldSlot = heldSlot;
            send(C_HELD_ITEM, new Buf().writeShort(heldSlot));
        }
    }

    /** A window click with an empty hand on any window and slot (crasher scripts: GuiContainer never sends it). */
    public void rawWindowClick(int window, int slot, int button, int mode) {
        nextAction++;
        send(C_CLICK_WINDOW, new Buf().writeByte(window).writeShort(slot).writeByte(button).writeShort(nextAction)
                .writeByte(mode).writeShort(-1));
    }

    /** A hotbar key: the slot is synced by the next click or at the start of the next tick. */
    public void selectSlot(int slot) {
        heldSlot = slot;
    }

    /** {@code InventoryPlayer.hasItem}: without an arrow {@code ItemBow.onItemRightClick} draws nothing. */
    private boolean hasArrow() {
        for (int slot = 9; slot < 45; slot++) {
            if (inventory[slot] != null && inventory[slot][0] == ARROW) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSword(int id) {
        return id == 267 || id == 268 || id == 272 || id == 276 || id == 283;
    }

    private static boolean isFood(int id) {
        return id == 260 || id == 297 || id == 320 || id == 364 || id == 366 || id == 391 || id == 393 || id == 400
                || id == 322;
    }

    private void setSprinting(boolean s) {
        sprinting = s;
        // EntityLivingBase.setSprinting: the modifier follows every call.
        modSprint = s;
    }

    private float moveSpeed() {
        double d0 = speedBase;
        for (double[] m : speedModifiers) {
            if (m[1] == 0) {
                d0 += m[0];
            }
        }
        double d1 = d0;
        for (double[] m : speedModifiers) {
            if (m[1] == 1) {
                d1 += d0 * m[0];
            }
        }
        for (double[] m : speedModifiers) {
            if (m[1] == 2) {
                d1 *= 1.0D + m[0];
            }
        }
        if (modSprint) {
            d1 *= 1.0D + 0.30000001192092896D;
        }
        return (float) Math.max(0.0D, Math.min(1024.0D, d1));
    }

    /** {@code EntityPlayerSP.onUpdate}: onLivingUpdate (sprint rules, movement), then onUpdateWalkingPlayer. */
    private void playerUpdate() {
        if (usingItem && !stillInHand()) {
            usingItem = false; // EntityPlayer.onUpdate: clearItemInUse, no C07
            usesEndedByServer++;
        }
        // isMovementBlocked: a dead player gets no input.
        boolean noInput = screenOpen || health <= 0.0F;
        int keyForward = noInput ? 0 : forward;
        int keyStrafe = noInput ? 0 : strafe;
        boolean keyJump = !noInput && jump;
        boolean keySneak = !noInput && sneakKey;
        boolean keySprint = !noInput && sprintKey;
        boolean slowed = usingItem && !noSlow;
        // MovementInputFromOptions: moveForward (scaled by sneaking), then x0.2 for an item in use.
        float moveForward = keyForward;
        if (keySneak) {
            moveForward = (float) ((double) moveForward * 0.3D);
        }
        if (slowed) {
            moveForward *= 0.2F;
        }
        boolean canSprint = (float) food > 6.0F || allowFlying;
        float f = 0.8F;
        if (sprintToggleTimer > 0) {
            sprintToggleTimer--;
        }
        boolean wasForward = prevForwardKey;
        if (p.onGround && !prevSneakInput && !wasForward && moveForward >= f && !sprinting && canSprint && !slowed) {
            if (sprintToggleTimer <= 0 && !keySprint) {
                sprintToggleTimer = 7;
            } else {
                setSprinting(true);
            }
        }
        if (!sprinting && moveForward >= f && canSprint && !slowed && keySprint) {
            setSprinting(true);
        }
        if (sprinting && (moveForward < f || p.collidedHorizontally || !canSprint)) {
            setSprinting(false);
        }
        if (noSlow && usingItem && keySprint && moveForward >= f && !sprinting) {
            setSprinting(true);
        }
        prevForwardKey = moveForward >= f;
        prevSneakInput = keySneak;
        p.yaw = yaw;
        p.sneaking = keySneak;
        p.airSprinting = sprintAfterMove;
        p.sprinting = sprinting;
        p.moveSpeed = moveSpeed();
        p.tick(world, keyForward, keyStrafe, keyJump, slowed);
        // 1.9+: the pose changes at the end of the tick, the box with it (a low ceiling); nothing before.
        p.crouched = keySneak;
        p.endPose(world);
        if (sinksUnloaded && !world.loaded((int) p.x, (int) p.z)) {
            // EntityLivingBase.moveEntityWithHeading: the move found no blocks there; motionY = -0.1 (posY > 0) instead
            // of gravity, then the drag. It casts the position, so just below 0 it asks the chunk above.
            p.motionY = (p.y > 0.0D ? -0.1D : 0.0D) * 0.9800000190734863D;
        }
        if (go && started) {
            script.afterMove(this);
        }
        sprintAfterMove = sprinting;
        headYaw = yaw;
        ticksSinceLastSwing++;
        beforeMovementPackets(keyForward, keyStrafe, keyJump, keySneak, keySprint);
        // onUpdateWalkingPlayer
        boolean shownSprint = sprinting && !silentSprint;
        if (shownSprint != serverSprintState) {
            send(C_ENTITY_ACTION, new Buf().writeVarInt(entityId)
                    .writeVarInt(shownSprint ? ACTION_START_SPRINTING : ACTION_STOP_SPRINTING).writeVarInt(0));
            serverSprintState = shownSprint;
        }
        if (keySneak != serverSneakState) {
            send(C_ENTITY_ACTION, new Buf().writeVarInt(entityId)
                    .writeVarInt(keySneak ? ACTION_START_SNEAKING : ACTION_STOP_SNEAKING).writeVarInt(0));
            serverSneakState = keySneak;
        }
        sendFlying(p.x, p.y, p.z, yaw, pitch, p.onGround);
    }

    /** After the move, before the sprint/sneak actions and the movement packet (1.21.2+: the input packet). */
    protected void beforeMovementPackets(int keyForward, int keyStrafe, boolean keyJump, boolean keySneak,
                                         boolean keySprint) {
    }

    /** The flying packet {@code onUpdateWalkingPlayer} sends (M1, M2); cheats may pass other values. */
    protected void sendFlying(double x, double y, double z, float yawOut, float pitchOut, boolean ground) {
        double dx = x - lastX;
        double dy = y - lastY;
        double dz = z - lastZ;
        double dyaw = (double) (yawOut - lastYaw);
        double dpitch = (double) (pitchOut - lastPitch);
        boolean pos = Double.isNaN(lastX) || dx * dx + dy * dy + dz * dz > 9.0E-4D || positionUpdateTicks >= 20;
        boolean look = dyaw != 0.0D || dpitch != 0.0D;
        if (pos && look) {
            send(C_POSITION_LOOK, new Buf().writeDouble(x).writeDouble(y).writeDouble(z).writeFloat(yawOut)
                    .writeFloat(pitchOut).writeBoolean(ground));
        } else if (pos) {
            send(C_POSITION, new Buf().writeDouble(x).writeDouble(y).writeDouble(z).writeBoolean(ground));
        } else if (look) {
            send(C_LOOK, new Buf().writeFloat(yawOut).writeFloat(pitchOut).writeBoolean(ground));
        } else {
            send(C_FLYING, new Buf().writeBoolean(ground));
        }
        positionUpdateTicks++;
        if (pos) {
            lastX = x;
            lastY = y;
            lastZ = z;
            positionUpdateTicks = 0;
        }
        if (look) {
            lastYaw = yawOut;
            lastPitch = pitchOut;
        }
    }

    // ---- windows ------------------------------------------------------------------------------------------------

    /** Opens the inventory (E): {@code C16} OPEN_INVENTORY_ACHIEVEMENT, keys up. */
    public void openInventory() {
        send(C_STATUS, new Buf().writeVarInt(2));
        screenOpen = true;
        openWindow = 0;
    }

    /** Closes the open screen ({@code C0D}). */
    public void closeScreen() {
        send(C_CLOSE_WINDOW, new Buf().writeByte(openWindow));
        screenOpen = false;
        openWindow = 0;
        windowSlots = null;
    }

    /**
     * Shift-click (mode 1) on a slot of the open window, carrying the stack in it ({@code Container.slotClick} returns
     * the moved stack); the client moves it into its own inventory.
     */
    public void shiftClick(int slot) {
        int[] item = windowSlots == null ? inventory[slot] : windowSlots[slot];
        nextAction++;
        Buf b = new Buf().writeByte(openWindow).writeShort(slot).writeByte(0).writeShort(nextAction).writeByte(1);
        if (item == null) {
            b.writeShort(-1);
        } else {
            b.writeItem(item[0], item[1], item[2]);
        }
        send(C_CLICK_WINDOW, b);
        if (item != null && windowSlots != null) {
            windowSlots[slot] = null;
            for (int s = windowSlots.length - 1; s >= windowSize; s--) {
                if (windowSlots[s] == null) {
                    windowSlots[s] = item;
                    inventory[s - windowSize + 9] = item;
                    break;
                }
            }
        }
    }

    /** A plain left (button 0) or right (button 1) click on a slot of the open window. */
    public void click(int slot, int button) {
        int[] item = windowSlots[slot];
        nextAction++;
        Buf b = new Buf().writeByte(openWindow).writeShort(slot).writeByte(button).writeShort(nextAction).writeByte(0);
        if (item == null) {
            b.writeShort(-1);
        } else {
            b.writeItem(item[0], item[1], item[2]);
        }
        send(C_CLICK_WINDOW, b);
    }

    // ---- packets ------------------------------------------------------------------------------------------------

    /** It stands on a boat, or leans against one. */
    public boolean atBoat() {
        BoxList boxes = world.solids();
        for (int i = 0; boxes != null && i < boxes.size(); i++) {
            if (boxes.maxX(i) > p.x - 0.31D && boxes.minX(i) < p.x + 0.31D && boxes.maxY(i) > p.y - 0.01D
                    && boxes.minY(i) < p.y + 1.81D && boxes.maxZ(i) > p.z - 0.31D && boxes.minZ(i) < p.z + 0.31D) {
                return true;
            }
        }
        return false;
    }

    public Collection<RemotePlayer> players() {
        return players.values();
    }

    public RemotePlayer player(String playerName) {
        for (RemotePlayer r : players.values()) {
            if (playerName.equals(r.name)) {
                return r;
            }
        }
        return null;
    }

    private final Map<UUID, Integer> tabPings = new HashMap<>();
    private final Map<UUID, String> tabNames = new HashMap<>();
    private static final java.util.regex.Pattern TEXT = java.util.regex.Pattern.compile("\"text\":\"((?:[^\"\\\\]|\\\\.)*)\"");

    /** The plain text of a chat component: every "text" value in order (or the JSON string), without formatting codes. */
    static String displayText(String json) {
        String t = json.trim();
        if (t.length() >= 2 && t.charAt(0) == '"' && t.charAt(t.length() - 1) == '"') {
            // A plain text component written compactly as a JSON string (Adventure's default).
            return t.substring(1, t.length() - 1).replaceAll("\u00a7.", "");
        }
        StringBuilder b = new StringBuilder();
        java.util.regex.Matcher m = TEXT.matcher(json);
        while (m.find()) {
            b.append(m.group(1));
        }
        return b.toString().replaceAll("\u00a7.", "");
    }
    private final Map<Integer, UUID> entityUuids = new HashMap<>();
    private final int[] pos = new int[3];

    protected void handle(int id, Buf in) {
        switch (id) {
            case 0x01: { // Join Game
                entityId = in.readInt();
                gameMode = in.readUnsignedByte() & 7;
                newPlayer();
                inWorld = true;
                // NetHandlerPlayClient.handleJoinGame: settings, then the brand.
                send(C_SETTINGS, new Buf().writeString("en_US").writeByte(8).writeByte(0).writeBoolean(true)
                        .writeByte(0x7F));
                send(C_PLUGIN_MESSAGE, new Buf().writeString("MC|Brand").writeString("vanilla"));
                break;
            }
            case 0x02:
                chat.add(in.readString());
                break;
            case 0x04: { // Entity Equipment: 0 is the hand, an item id of -1 no item
                RemotePlayer r = players.get(in.readVarInt());
                if (r != null && in.readShort() > 0) {
                    r.armored |= in.readShort() >= 0;
                }
                break;
            }
            case 0x06: { // Update Health
                float now = in.readFloat();
                healthLost += Math.max(0.0F, health - now);
                health = now;
                food = in.readVarInt();
                if (health <= 0.0F && respawnIn < 0) {
                    // GuiGameOver enables its buttons after 20 ticks; a person clicks Respawn a while after that.
                    respawnIn = 30 + random.nextInt(31);
                    deathTime = 0;
                } else if (health > 0.0F) {
                    respawnIn = -1;
                }
                break;
            }
            case 0x07: // Respawn
                world.clear();
                players.clear();
                usingItem = false;
                sprinting = false;
                modSprint = false;
                newPlayer();
                respawns++;
                break;
            case 0x08:
                teleport(in);
                break;
            case 0x09:
                heldSlot = in.readByte();
                sentHeldSlot = heldSlot;
                break;
            case 0x0C: { // Spawn Player
                int eid = in.readVarInt();
                UUID uuid = in.readUuid();
                RemotePlayer r = new RemotePlayer(eid, world.protocol(), in.readInt(), in.readInt(), in.readInt());
                r.name = tabNames.get(uuid);
                r.ping = tabPings.getOrDefault(uuid, -1);
                if (in.readable() > 0) { // a newer client's bot hands on only the place
                    in.skip(1 + 1 + 2);
                    r.metadata(in.readMetadata());
                }
                entityUuids.put(eid, uuid);
                players.put(eid, r);
                break;
            }
            case 0x0E: { // Spawn Object
                int eid = in.readVarInt();
                if (in.readByte() == Boats.TYPE && world.protocol() == Protocols.V1_8) {
                    world.boats.spawn(eid, in.readInt(), in.readInt(), in.readInt());
                }
                break;
            }
            case 0x0F: { // Spawn Mob
                int eid = in.readVarInt();
                int type = in.readUnsignedByte();
                if (!RemoteMob.known(type)) {
                    // Anti-ESP's name stands: no crosshair meets a marker (EntityArmorStand.canBeCollidedWith).
                    break;
                }
                RemoteMob m = new RemoteMob(eid, world.protocol(), type, in.readInt(), in.readInt(), in.readInt(),
                        random);
                in.skip(3);
                m.velocity(in.readShort() / 8000.0D, in.readShort() / 8000.0D, in.readShort() / 8000.0D);
                m.metadata(in.readMetadata());
                players.put(eid, m);
                break;
            }
            case 0x12: { // Entity Velocity
                int eid = in.readVarInt();
                if (eid == entityId && !ignoreVelocity) {
                    p.motionX = in.readShort() / 8000.0D;
                    p.motionY = in.readShort() / 8000.0D;
                    p.motionZ = in.readShort() / 8000.0D;
                    knockbacks++;
                } else if (eid != entityId && players.containsKey(eid)) {
                    players.get(eid).velocity(in.readShort() / 8000.0D, in.readShort() / 8000.0D,
                            in.readShort() / 8000.0D);
                } else if (eid != entityId) {
                    world.boats.velocity(eid, in.readShort(), in.readShort(), in.readShort());
                }
                break;
            }
            case 0x13: { // Destroy Entities
                int n = in.readVarInt();
                for (int i = 0; i < n; i++) {
                    int eid = in.readVarInt();
                    players.remove(eid);
                    world.boats.remove(eid);
                }
                break;
            }
            case 0x15:
            case 0x16:
            case 0x17: {
                int eid = in.readVarInt();
                RemotePlayer r = players.get(eid);
                if (r != null) {
                    if (id == 0x16) {
                        r.rotate();
                    } else {
                        r.move(in.readByte(), in.readByte(), in.readByte());
                        if (id == 0x17) {
                            in.readByte();
                            in.readByte();
                        }
                        r.walked |= in.readBoolean();
                    }
                } else {
                    world.boats.move(id, eid, in);
                }
                break;
            }
            case 0x18: {
                int eid = in.readVarInt();
                RemotePlayer r = players.get(eid);
                if (r != null) {
                    r.teleport(in.readInt(), in.readInt(), in.readInt());
                } else {
                    world.boats.move(id, eid, in);
                }
                break;
            }
            case 0x1A: { // Entity Status: 9 = the own meal is finished, 2 = hurt
                int eid = in.readInt();
                int status = in.readByte();
                RemotePlayer r = players.get(eid);
                if (eid == entityId && status == 9) {
                    usingItem = false;
                } else if (r != null && status == 2) {
                    r.hurts++;
                }
                break;
            }
            case 0x1C: { // Entity Metadata: the server's sprint flag for the own entity (V9), others' sneak flag
                int eid = in.readVarInt();
                if (eid == entityId) {
                    int flags = in.readMetadataFlags();
                    if (flags >= 0) {
                        sprinting = (flags & 0x08) != 0;
                    }
                } else {
                    RemotePlayer r = players.get(eid);
                    if (r != null) {
                        r.metadata(in.readMetadata()); // the sneak flag, health
                    }
                }
                break;
            }
            case 0x1D: { // Entity Effect
                int eid = in.readVarInt();
                int effect = in.readByte();
                int amp = in.readByte();
                if (eid == entityId && effect == 8) {
                    p.jumpBoost = amp + 1;
                }
                break;
            }
            case 0x1E: {
                int eid = in.readVarInt();
                if (eid == entityId && in.readByte() == 8) {
                    p.jumpBoost = 0;
                }
                break;
            }
            case 0x20:
                properties(in);
                break;
            case 0x21:
                world.chunkData(in);
                break;
            case 0x22:
                world.multiBlockChange(in);
                break;
            case 0x23:
                world.blockChange(in);
                break;
            case 0x26:
                world.chunkBulk(in);
                break;
            case 0x27: { // Explosion: removes its blocks, adds the player's motion (V2)
                int ex = (int) in.readFloat();
                int ey = (int) in.readFloat();
                int ez = (int) in.readFloat();
                in.skip(4);
                // Explosion.doExplosionB: the client removes these blocks itself.
                for (int n = in.readInt(); n > 0; n--) {
                    world.set(ex + in.readByte(), ey + in.readByte(), ez + in.readByte(), 0);
                }
                if (!ignoreVelocity) {
                    p.motionX += in.readFloat();
                    p.motionY += in.readFloat();
                    p.motionZ += in.readFloat();
                }
                break;
            }
            case 0x2B: {
                int reason = in.readUnsignedByte();
                float value = in.readFloat();
                if (reason == 3) {
                    gameMode = (int) value;
                }
                break;
            }
            case 0x2D: { // Open Window
                openWindow = in.readUnsignedByte();
                in.readString();
                windowTitle = in.readString();
                windowSize = in.readUnsignedByte();
                windowSlots = new int[windowSize + 36][];
                for (int i = 0; i < 36; i++) {
                    windowSlots[windowSize + i] = inventory[9 + i];
                }
                screenOpen = true;
                nextAction = 0;
                break;
            }
            case 0x2E:
                in.readUnsignedByte();
                screenOpen = false;
                openWindow = 0;
                windowSlots = null;
                break;
            case 0x2F: { // Set Slot
                int window = in.readByte();
                int slot = in.readShort();
                int[] item = in.readItem();
                int[] v = item[0] < 0 ? null : item;
                if (window == 0 && slot >= 0 && slot < 45) {
                    inventory[slot] = v;
                } else if (window == openWindow && windowSlots != null && slot >= 0 && slot < windowSlots.length) {
                    windowSlots[slot] = v;
                    if (slot >= windowSize) {
                        inventory[slot - windowSize + 9] = v;
                    }
                }
                break;
            }
            case 0x30: { // Window Items
                int window = in.readUnsignedByte();
                int n = in.readShort();
                for (int i = 0; i < n; i++) {
                    int[] item = in.readItem();
                    int[] v = item[0] < 0 ? null : item;
                    if (window == 0 && i < 45) {
                        inventory[i] = v;
                    } else if (window == openWindow && windowSlots != null && i < windowSlots.length) {
                        windowSlots[i] = v;
                    }
                }
                break;
            }
            case 0x32: { // Confirm Transaction (P2)
                int window = in.readByte();
                short action = (short) in.readShort();
                boolean accepted = in.readBoolean();
                if (!accepted && (window == 0 || window == openWindow)) {
                    if (transactionDelayNanos > 0) {
                        delayedTransactions.add(new long[] {System.nanoTime() + transactionDelayNanos, window, action});
                    } else {
                        send(C_TRANSACTION, new Buf().writeByte(window).writeShort(action).writeBoolean(true));
                    }
                }
                break;
            }
            case 0x38: { // Player List Item: names for the spawned players
                int action = in.readVarInt();
                int n = in.readVarInt();
                for (int i = 0; i < n; i++) {
                    UUID uuid = in.readUuid();
                    if (action != 0) {
                        break; // only "add" carries the name first; the rest is not needed
                    }
                    String playerName = in.readString();
                    tabNames.put(uuid, playerName);
                    int props = in.readVarInt();
                    for (int k = 0; k < props; k++) {
                        in.readString();
                        in.readString();
                        if (in.readBoolean()) {
                            in.readString();
                        }
                    }
                    in.readVarInt();
                    tabPings.put(uuid, in.readVarInt());
                    if (in.readBoolean()) {
                        // Anti-ESP names: the profile carries the shared fake name, the display name the real one.
                        String shown = displayText(in.readString());
                        if (!shown.isEmpty()) {
                            tabNames.put(uuid, shown);
                        }
                    }
                }
                break;
            }
            case 0x39: { // Player Abilities
                int flags = in.readByte();
                allowFlying = (flags & 0x04) != 0;
                break;
            }
            default:
                break;
        }
    }

    /** {@code NetHandlerPlayClient.handlePlayerPosLook} (M4): moved at once, answered with a C06 on-ground false. */
    /**
     * A new {@code EntityPlayerSP} (JoinGame, Respawn): {@code setDimensionAndSpawnPlayer} and a new {@code WorldClient}
     * put the spawn at (8, 64, 8), so it stands at (8.5, 65, 8.5) in rotation 0/0, unmoved, with nothing reported yet.
     * It ticks there until the S08 arrives.
     */
    private void newPlayer() {
        loadingTicks = 0;
        p.x = 8.5D;
        p.y = 65.0D;
        p.z = 8.5D;
        p.motionX = 0.0D;
        p.motionY = 0.0D;
        p.motionZ = 0.0D;
        p.onGround = false;
        p.collidedHorizontally = false;
        p.jumpTicks = 0;
        yaw = 0.0F;
        pitch = 0.0F;
        headYaw = 0.0F;
        lastX = Double.NaN;
        lastYaw = 0.0F;
        lastPitch = 0.0F;
        positionUpdateTicks = 0;
        serverSprintState = false;
        serverSneakState = false;
        sprintAfterMove = false;
        pendingYawCounts = 0;
        pendingPitchCounts = 0;
    }

    protected void teleport(Buf in) {
        double x = in.readDouble();
        double y = in.readDouble();
        double z = in.readDouble();
        float tyaw = in.readFloat();
        float tpitch = in.readFloat();
        int flags = in.readByte();
        if ((flags & 0x01) != 0) {
            x += p.x;
        } else {
            p.motionX = 0.0D;
        }
        if ((flags & 0x02) != 0) {
            y += p.y;
        } else {
            p.motionY = 0.0D;
        }
        if ((flags & 0x04) != 0) {
            z += p.z;
        } else {
            p.motionZ = 0.0D;
        }
        if ((flags & 0x18) == 0x18 && tyaw == 0.0F && tpitch == 0.0F) {
            lookKeepingTeleports++;
        }
        if ((flags & 0x10) != 0) { // X_ROT
            tpitch += pitch;
        }
        if ((flags & 0x08) != 0) { // Y_ROT
            tyaw += yaw;
        }
        teleportsReceived++;
        p.x = x;
        p.y = y;
        p.z = z;
        // 1.8.9: setPositionAndRotation -> setRotation stores yaw % 360 and pitch % 360, and the C06 answer carries those.
        // 1.19.3+ keeps the yaw as sent, and the server corrects a bot in the yaw it turned to, maybe several turns round.
        yaw = Protocols.teleportYaw(world.protocol(), tyaw);
        pitch = Protocols.teleportPitch(world.protocol(), tpitch);
        pendingYawCounts = 0;
        pendingPitchCounts = 0;
        beforeTeleportAnswer();
        send(C_POSITION_LOOK, new Buf().writeDouble(p.x).writeDouble(p.y).writeDouble(p.z).writeFloat(yaw)
                .writeFloat(pitch).writeBoolean(false));
        placed();
    }

    /** The first position puts the player into its world. */
    protected final void placed() {
        if (!spawned) {
            headYaw = yaw;
            spawned = true;
        }
    }

    /** Turns not drawn yet are lost with a teleport. */
    protected final void dropTurn() {
        pendingYawCounts = 0;
        pendingPitchCounts = 0;
    }

    /** 1.9+: the teleport is confirmed before its position answer. */
    protected void beforeTeleportAnswer() {
    }

    private void properties(Buf in) {
        int eid = in.readVarInt();
        int n = in.readInt();
        for (int i = 0; i < n; i++) {
            String key = in.readString();
            double base = in.readDouble();
            int mods = in.readVarInt();
            boolean speed = eid == entityId && key.equals("generic.movementSpeed");
            if (speed) {
                speedBase = base;
                speedModifiers.clear();
                modSprint = false;
            }
            for (int m = 0; m < mods; m++) {
                UUID uuid = in.readUuid();
                double amount = in.readDouble();
                int op = in.readByte();
                if (speed) {
                    if (uuid.equals(SPRINT_MODIFIER)) {
                        modSprint = true;
                    } else {
                        speedModifiers.add(new double[] {amount, op});
                    }
                }
            }
        }
    }

    // ---- helpers for scripts ------------------------------------------------------------------------------------

    public static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }

    /** The yaw and pitch from the eye to a point (degrees, exact). */
    public float[] rotationTo(double x, double y, double z) {
        double dx = x - p.x;
        double dy = y - (p.y + eyeHeight());
        double dz = z - p.z;
        double h = Math.sqrt(dx * dx + dz * dz);
        float ty = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0D);
        float tp = (float) -Math.toDegrees(Math.atan2(dy, h));
        return new float[] {ty, tp};
    }

    /** The shortest signed yaw difference to {@code target}. */
    public static float wrap(float d) {
        d %= 360.0F;
        if (d >= 180.0F) {
            d -= 360.0F;
        }
        if (d < -180.0F) {
            d += 360.0F;
        }
        return d;
    }

    public int countItem(int id) {
        int n = 0;
        for (int[] s : inventory) {
            if (s != null && s[0] == id) {
                n += s[1];
            }
        }
        return n;
    }

    public int hotbarSlotOf(int id) {
        for (int i = 0; i < 9; i++) {
            int[] s = inventory[36 + i];
            if (s != null && s[0] == id) {
                return i;
            }
        }
        return -1;
    }

    public boolean onGround() {
        return p.onGround;
    }
}
