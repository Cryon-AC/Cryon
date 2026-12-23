package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.perf.Perf;
import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.event.UserLoginEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.world.Location;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientClickWindow;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientChatMessage;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientTabComplete;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientClientStatus;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientCloseWindow;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientSettings;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientEntityAction;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientSteerVehicle;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerAbilities;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerBlockPlacement;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPluginMessage;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientWindowConfirmation;
import com.github.retrooper.packetevents.protocol.player.User;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.killaura.AuraBaitChecks;
import com.rajozost.anticheat.core.check.killaura.GuardCloneChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.proxyprobe.ProbeProtocol;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client-to-server packets into the core. Registered at the lowest priority so it sees every packet the client sent,
 * before other plugins cancel or rewrite them. Also owns the session lifecycle. Runs on the connection's network
 * thread.
 */
final class InboundBridge implements PacketListener {

    private final SessionRegistry sessions;

    private final CheckService checks;
    /** The server engine (item lookups, dig targets): one implementation per server, inlined by the JIT. */
    private final ServerEngine engine;
    /** BlinkG behind a proxy: the proxy's answers arrive as plugin messages on this connection; null otherwise. */
    private volatile ProxyQueueProbe proxyProbe;

    private volatile ClientVersions versions;

    void setVersions(ClientVersions versions) {
        this.versions = versions;
    }

    void setProxyProbe(ProxyQueueProbe probe) {
        this.proxyProbe = probe;
    }

    /**
     * Plugin messages that arrived before the player's session existed (Forge registers its channels at login
     * success, before the join): handed to the session's ClientChecks with its first packet. At most
     * {@value #MAX_PENDING} per connection; dropped when it leaves.
     */
    private final ConcurrentHashMap<User, List<Object[]>> pending = new ConcurrentHashMap<>();
    private static final int MAX_PENDING = 16;
    /** Connections that logged in and have no session yet ({@link #beforeJoin}); removed at the first packet with one. */
    private final ConcurrentHashMap<User, BeforeJoin> beforeJoin = new ConcurrentHashMap<>();

    /** PingSpoofF's join keep-alives; null behind BungeeCord or before the plugin has started it. */
    private volatile StatusPingProbe statusProbe;

    void setStatusProbe(StatusPingProbe probe) {
        this.statusProbe = probe;
    }

    private static int settingsChat(WrapperPlayClientSettings settings) {
        return settings.getChatVisibility().ordinal() * 2 + (settings.isChatColors() ? 1 : 0);
    }

    /** One settings packet ({@code C15}): the raw skin-part byte goes to ClientG, the seven 1.8.9 parts to alts. */
    private static void settings(Session session, String locale, int viewDistance, int chat, int skin) {
        session.setClientSettings(locale, viewDistance, chat, skin & 0x7F);
        ClientChecks client = session.check(ClientChecks.class);
        if (client != null) {
            client.onSettings(session.context(), locale, viewDistance, skin & 0xFF);
        }
    }

    InboundBridge(SessionRegistry sessions, CheckService checks) {
        this.sessions = sessions;
        this.checks = checks;
        this.engine = sessions.engine();
    }

    @Override
    public void onUserLogin(UserLoginEvent event) {
        open(sessions, event);
    }

    /** Creates the session of a player who joined, with the entity id and game mode the server gave it. */
    static void open(SessionRegistry sessions, UserLoginEvent event) {
        Object joined = event.getPlayer();
        if (joined instanceof org.bukkit.entity.Player) {
            // PacketEvents fills the profile when LOGIN_SUCCESS is encoded or from its own join listener; either can
            // come after this event (#206). The session's context takes its identity once, now: the same values.
            org.bukkit.entity.Player p = (org.bukkit.entity.Player) joined;
            com.github.retrooper.packetevents.protocol.player.UserProfile profile = event.getUser().getProfile();
            if (profile.getUUID() == null) {
                profile.setUUID(p.getUniqueId());
            }
            if (profile.getName() == null) {
                profile.setName(p.getName());
            }
        }
        Session session = sessions.create(event.getUser());
        // The server writes JOIN_GAME before this event fires, so the session never sees it and would not know the
        // player's own entity id (VelocityA/B judge only the player's own S12) or game mode (a creative player would be
        // judged as survival: ScaffoldC/InteractC at 4.5 instead of 5.0). Take both from Bukkit instead. The client
        // applied the join's game mode before any transaction the session sends.
        Object player = event.getPlayer();
        if (player instanceof org.bukkit.entity.Player) {
            org.bukkit.entity.Player p = (org.bukkit.entity.Player) player;
            int id = p.getEntityId();
            int mode = gameModeId(p.getGameMode());
            ChannelHelper.runInEventLoop(event.getUser().getChannel(), () -> {
                if (session.context().selfEntityId() == -1) {
                    session.sink().serverJoinGame(System.nanoTime(), id);
                }
                if (mode != -1 && !session.context().gameMode().known()) {
                    session.sink().serverGameMode(System.nanoTime(), mode);
                }
                followJoin(session, sessions.takeChunkUnseen(event.getUser()));
            });
        }
    }

    /**
     * Network thread, before anything the server writes after the join. The {@code S01} (or the {@code S07} of a world
     * change in a join listener) went out before the session existed, so the bridge could not follow its new world. The
     * client's chunks all come after it, except where the player was online before this session began or a chunk was
     * already sent ({@code chunksUnseen}): from here on a column sent nothing is empty on the client.
     */
    static void followJoin(Session session, boolean chunksUnseen) {
        if (chunksUnseen || session.startedLate() || !session.engine().fullPlatform() || !session.followsBlocks()) {
            return;
        }
        LatencyTracker latency = session.context().latency();
        if (session.blockSync().followJoin(latency.sentSequence())) {
            session.blockSync().traceColumns(session.sink(), System.nanoTime(), latency.ackedSequence());
        }
    }

    /** The client may be in creative, or its game mode is not known yet (seeded from Bukkit right after the join). */
    private static boolean creativePossible(Session session) {
        GameModeTracker mode = session.context().gameMode();
        return !mode.known() || mode.possibly(GameModeTracker.CREATIVE);
    }

    /** The protocol id of a Bukkit game mode (S01/S2B value), or -1. */
    static int gameModeId(org.bukkit.GameMode mode) {
        if (mode == null) {
            return -1;
        }
        switch (mode) {
            case SURVIVAL:
                return GameModeTracker.SURVIVAL;
            case CREATIVE:
                return GameModeTracker.CREATIVE;
            case ADVENTURE:
                return GameModeTracker.ADVENTURE;
            case SPECTATOR:
                return GameModeTracker.SPECTATOR;
            default:
                return -1;
        }
    }

    /**
     * Network thread, before the session exists: the server's PLAY handler takes packets from the moment the login
     * ends, the session starts in {@code PlayerJoinEvent}. Crasher judges what it can without one: at most
     * {@link CrasherChecks#BEFORE_JOIN_PACKETS} packets (chat and tab completion within CrasherE's bursts), no window
     * click the client never sends, no book edit or sign update (the client is not in the world yet). True if the
     * packet was dropped (with CrasherA's/B's mitigation); counted either way and reported when the session starts.
     */
    private boolean beforeJoin(PacketReceiveEvent event, PacketTypeCommon type) {
        BeforeJoin b = beforeJoin.get(event.getUser());
        if (b == null) {
            return false;
        }
        boolean flood;
        boolean invalid = false;
        synchronized (b) {
            b.packets++;
            if (type == PacketType.Play.Client.CHAT_MESSAGE) {
                b.chats++;
            } else if (type == PacketType.Play.Client.TAB_COMPLETE) {
                b.tabs++;
            }
            flood = b.packets > CrasherChecks.BEFORE_JOIN_PACKETS || b.chats > CrasherChecks.BEFORE_JOIN_CHATS
                    || b.tabs > CrasherChecks.BEFORE_JOIN_TABS;
            if (!flood) {
                if (type == PacketType.Play.Client.CLICK_WINDOW) {
                    WrapperPlayClientClickWindow click = new WrapperPlayClientClickWindow(event);
                    invalid = !CrasherChecks.validClick(click.getSlot(), click.getButton(),
                            click.getWindowClickType().ordinal());
                } else if (type == PacketType.Play.Client.UPDATE_SIGN) {
                    invalid = true;
                } else if (type == PacketType.Play.Client.PLUGIN_MESSAGE) {
                    invalid = BookPayloads.isBook(new WrapperPlayClientPluginMessage(event).getChannelName());
                }
            }
            if (flood) {
                b.flood++;
            } else if (invalid) {
                b.invalid++;
            }
        }
        if (flood && checks.punishments().mitigate(CheckType.CRASHER_A)
                || invalid && checks.punishments().mitigate(CheckType.CRASHER_B)) {
            event.setCancelled(true);
            return true;
        }
        return false;
    }

    /** Packets of one connection before its session exists ({@link #beforeJoin}). */
    private static final class BeforeJoin {
        int packets;
        int chats;
        int tabs;
        int flood;
        int invalid;
    }

    @Override
    public void onUserDisconnect(UserDisconnectEvent event) {
        beforeJoin.remove(event.getUser());
        pending.remove(event.getUser());
        sessions.remove(event.getUser());
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        long t0 = System.nanoTime();
        try {
            handleReceive(event);
        } finally {
            Perf.record(Perf.Section.INBOUND, System.nanoTime() - t0);
        }
    }

    private void handleReceive(PacketReceiveEvent event) {
        Session session = sessions.get(event.getUser());
        PacketTypeCommon type = event.getPacketType();
        StatusPingProbe joinProbe = statusProbe;
        if (type == PacketType.Play.Client.KEEP_ALIVE && joinProbe != null
                && joinProbe.takeJoinPing(event.getUser(), new WrapperPlayClientKeepAlive(event).getId(), System.nanoTime())) {
            // The keep-alive written after JoinGame (PingSpoofF); the server never sent it.
            event.setCancelled(true);
            return;
        }
        if (session == null) {
            if (type == PacketType.Login.Client.LOGIN_START) {
                // A login under this instance: its PLAY packets before the session are judged (not those of players
                // already online at a /reload, who get no session).
                beforeJoin.putIfAbsent(event.getUser(), new BeforeJoin());
                return;
            }
            if (type instanceof PacketType.Play.Client && !beforeJoin.isEmpty() && beforeJoin(event, type)) {
                return;
            }
            Object[] early = null;
            if (type == PacketType.Play.Client.PLUGIN_MESSAGE) {
                WrapperPlayClientPluginMessage msg = new WrapperPlayClientPluginMessage(event);
                early = new Object[]{msg.getChannelName(), msg.getData()};
            } else if (type == PacketType.Play.Client.CLIENT_SETTINGS) {
                // ClientG: handleJoinGame writes the settings before the brand; keep them like the plugin messages.
                WrapperPlayClientSettings settings = new WrapperPlayClientSettings(event);
                early = new Object[]{settings.getLocale(), settings.getViewDistance(), settingsChat(settings),
                        (int) settings.getSkinMask()};
            }
            if (early != null) {
                List<Object[]> list = pending.computeIfAbsent(event.getUser(), u -> new ArrayList<>());
                synchronized (list) {
                    if (list.size() < MAX_PENDING) {
                        list.add(early);
                    }
                }
            }
            return;
        }
        if (type != PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT) {
            session.flushUse();
        }
        if (!pending.isEmpty()) {
            List<Object[]> early = pending.remove(event.getUser());
            if (early != null && session.check(ClientChecks.class) != null) {
                synchronized (early) {
                    for (Object[] m : early) {
                        if (m.length == 4) {
                            settings(session, (String) m[0], (Integer) m[1], (Integer) m[2], (Integer) m[3]);
                        } else if (ClientVersions.VIA_DETAILS.equals(m[0])) {
                            ClientVersions v = versions;
                            if (v != null) {
                                v.onViaDetails(session, (byte[]) m[1]);
                            }
                        } else {
                            session.check(ClientChecks.class).onPluginMessage(session.context(), (String) m[0],
                                    (byte[]) m[1]);
                        }
                    }
                }
            }
        }
        long now = System.nanoTime();
        if (!beforeJoin.isEmpty()) {
            BeforeJoin dropped = beforeJoin.remove(event.getUser());
            CrasherChecks c = session.check(CrasherChecks.class);
            if (dropped != null && c != null && (dropped.flood > 0 || dropped.invalid > 0)) {
                c.onBeforeJoin(session.context(), dropped.flood, dropped.invalid);
            }
        }
        ConnectionEvents sink = session.sink();
        if (session.context().selfEntityId() == -1 && event.getPlayer() instanceof org.bukkit.entity.Player) {
            // JOIN_GAME went out before the session existed, and onUserLogin's task can run after packets already read
            // (the answer to a spawn plugin's S08 from PlayerJoinEvent): the join comes first.
            sink.serverJoinGame(now, ((org.bukkit.entity.Player) event.getPlayer()).getEntityId());
        }
        CrasherChecks crasher = session.check(CrasherChecks.class);
        if (crasher != null && crasher.onPacket(session.context(), now)) {
            // CrasherA: beyond any burst a client can send. Neither the checks nor (with mitigation) the server see it.
            if (checks.punishments().mitigate(CheckType.CRASHER_A)) {
                event.setCancelled(true);
            }
            return;
        }

        if (type == PacketType.Play.Client.PLAYER_FLYING
                || type == PacketType.Play.Client.PLAYER_POSITION
                || type == PacketType.Play.Client.PLAYER_ROTATION
                || type == PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION) {
            session.markInWorld();
            WrapperPlayClientPlayerFlying flying = new WrapperPlayClientPlayerFlying(event);
            Location loc = flying.getLocation();
            boolean hasPos = flying.hasPositionChanged();
            boolean hasLook = flying.hasRotationChanged();
            if (!(session.context().skipsTicks() && !hasPos && !hasLook
                    && flying.isOnGround() == session.context().self().onGround())) {
                // Not the translator's idle filler for a 1.9+ client (PlayerContext.tickStatusOnly): its own clock
                // says nothing of the client's ticks, so the silence probes (BlinkB) keep running through it.
                session.markFlying(now);
            }
            if (crasher != null && crasher.onFlying(session.context(), hasPos, loc.getX(), loc.getY(), loc.getZ(), hasLook,
                    loc.getYaw(), loc.getPitch())) {
                // CrasherD: not a number or outside the world; kept out of the checks' models either way (also off).
                if (checks.punishments().mitigate(CheckType.CRASHER_D) && crasher.numbersOn()) {
                    event.setCancelled(true);
                }
                return;
            }
            SelfState self = session.context().self();
            if (hasPos && hasLook && session.offerUse(now, loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(),
                    loc.getPitch(), flying.isOnGround())) {
                // Maybe written for a use-item packet (1.17+, UseRotations): the next packet tells.
                return;
            }
            sink.clientFlying(now, hasPos, hasPos ? loc.getX() : 0, hasPos ? loc.getY() : 0, hasPos ? loc.getZ() : 0,
                    hasLook, hasLook ? loc.getYaw() : 0F, hasLook ? loc.getPitch() : 0F, flying.isOnGround());
            session.noteTeleportAnswers();
            ClientChecks client = session.check(ClientChecks.class);
            if (client != null && client.takeForgeProbe()) {
                ForgeProbe.send(event.getUser());
            }
            TimerChecks timer = session.check(TimerChecks.class);
            if (timer != null && timer.takeExcessTick() && checks.timerDrop() && session.fullChecks()) {
                // A tick beyond real time (TimerA): the server never runs it, so timer gives no extra movement, eating,
                // regeneration or bow ticks. Judged and recorded above like any other. Not for Via clients (only
                // flagged there).
                event.setCancelled(true);
                session.countDroppedTick();
            }
        } else if (type == PacketType.Play.Client.INTERACT_ENTITY) {
            WrapperPlayClientInteractEntity interact = new WrapperPlayClientInteractEntity(event);
            AuraBaitChecks bait = session.check(AuraBaitChecks.class);
            if (bait != null && bait.isBait(interact.getEntityId(), now)) {
                // The bait exists only on this client: judged here, never seen by the other checks or the server.
                if (interact.getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
                    sink.clientHiddenAttack(now, interact.getEntityId());
                    bait.baitAttacked(session.context(), now);
                }
                event.setCancelled(true);
                return;
            }
            GuardCloneService.Clone test = session.guardClone();
            if (test != null && test.testGuardId == interact.getEntityId()) {
                // The staff test's fake guard: only this client has it.
                if (interact.getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
                    sink.clientHiddenAttack(now, interact.getEntityId());
                    test.onTestGuardHit(now);
                }
                event.setCancelled(true);
                return;
            }
            GuardCloneChecks clone = session.check(GuardCloneChecks.class);
            if (clone != null && clone.isClone(interact.getEntityId(), now)) {
                // The guard clone exists only on this client: judged here, never seen by the server, so the guard
                // takes no damage from an aura that targets it.
                if (interact.getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
                    sink.clientHiddenAttack(now, interact.getEntityId());
                    // The verdict reaches the shown clone through GuardCloneChecks.Writer.hitJudged.
                    boolean drop = clone.cloneAttacked(session.context(), now);
                    GuardCloneService.Clone shown = session.guardClone();
                    int guard = clone.guardId();
                    if (!drop && guard >= 0 && shown != null && shown.testGuardId < 0) {
                        // A vanilla client could have had the clone under its crosshair (it peeked out from behind
                        // the guard): the hit goes to the guard, so a legit player never loses it. The checks still
                        // never see it (their geometry would judge it against the guard's box).
                        interact.setEntityId(guard);
                        event.markForReEncode(true);
                        return;
                    }
                    if (shown != null) {
                        shown.onHit(now);
                    }
                }
                event.setCancelled(true);
                return;
            }
            if (interact.getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
                long overflow = session.context().droppedAttacks();
                sink.clientAttack(now, interact.getEntityId());
                if (session.context().droppedAttacks() != overflow && session.fullChecks()) {
                    // Beyond the attacks one client tick is judged for (16): no check sees it, so the server never
                    // applies it. Costs a 1.8.9 client nothing: clicks it buffered over a freeze all go in one tick, at
                    // the same target, inside its hurt resistance. (1.9+ skip idle flying packets, so a span is not
                    // one tick there.)
                    event.setCancelled(true);
                    session.countCancelledAttack();
                } else if (checks.shouldCancelAttack(session, now)) {
                    // Still judged and reported by the checks; only the server never applies it.
                    event.setCancelled(true);
                    session.countCancelledAttack();
                } else {
                    // Held by HitHoldBridge until the tick's flying packet brings the verdict.
                    session.markAttackToHold(session.context().attackSerial());
                }
            } else if (interact.getAction() == WrapperPlayClientInteractEntity.InteractAction.INTERACT_AT) {
                // The hit point relative to the entity, as the floats on the wire (KillAuraJ).
                Vector3f at = interact.getTarget().orElse(null);
                sink.clientInteractEntity(now, interact.getEntityId(), true, at == null ? Float.NaN : at.getX(),
                        at == null ? Float.NaN : at.getY(), at == null ? Float.NaN : at.getZ());
            } else {
                sink.clientInteractEntity(now, interact.getEntityId(), false, Float.NaN, Float.NaN, Float.NaN);
            }
        } else if (type == PacketType.Play.Client.PLUGIN_MESSAGE) {
            WrapperPlayClientPluginMessage msg = new WrapperPlayClientPluginMessage(event);
            String channel = msg.getChannelName();
            ProxyQueueProbe probe = proxyProbe;
            if (crasher != null && !(probe != null && ProbeProtocol.CHANNEL.equals(channel))) {
                boolean book = BookPayloads.isBook(channel);
                boolean failed = crasher.onPayload(session.context(), now,
                        book ? CrasherChecks.PAYLOAD_BOOK : CrasherChecks.PAYLOAD_OTHER);
                if (!failed && book) {
                    failed = BookPayloads.judge(crasher, session.context(), msg.getData());
                }
                if (failed) {
                    if (checks.punishments().mitigate(CheckType.CRASHER_C)) {
                        event.setCancelled(true);
                    }
                    return;
                }
            }
            ClientChecks client = session.check(ClientChecks.class);
            ClientVersions v = versions;
            if (v != null && ClientVersions.VIA_DETAILS.equals(channel)) {
                // The proxy's ViaVersion names the client's own version (not the client's word behind a proxy).
                v.onViaDetails(session, msg.getData());
            } else if (probe != null && ProbeProtocol.CHANNEL.equals(channel)) {
                // The proxy's answer to BlinkG's question; the server has no use for it. Not the client's word.
                event.setCancelled(true);
                probe.onMessage(session, msg.getData());
            } else if (client != null) {
                client.onPluginMessage(session.context(), channel, msg.getData());
                if (ClientChecks.BRAND.equals(channel) || ClientChecks.FML_HANDSHAKE.equals(channel)) {
                    checks.logClient(session.context().name(), client.summary());
                }
            }
        } else if (type == PacketType.Play.Client.UPDATE_SIGN) {
            if (crasher != null && crasher.onPayload(session.context(), now, CrasherChecks.PAYLOAD_SIGN)
                    && checks.punishments().mitigate(CheckType.CRASHER_C)) {
                event.setCancelled(true);
            }
        } else if (type == PacketType.Play.Client.CHAT_MESSAGE || type == PacketType.Play.Client.TAB_COMPLETE) {
            // CrasherE: commands and tab completions run on the main thread; Spigot only limits plain chat.
            if (crasher != null) {
                int kind = type == PacketType.Play.Client.TAB_COMPLETE ? CrasherChecks.CHAT_TAB
                        : new WrapperPlayClientChatMessage(event).getMessage().startsWith("/")
                        ? CrasherChecks.CHAT_COMMAND : CrasherChecks.CHAT_MESSAGE;
                if (crasher.onChat(session.context(), now, kind) && checks.punishments().mitigate(CheckType.CRASHER_E)) {
                    event.setCancelled(true);
                } else if (kind == CrasherChecks.CHAT_TAB && crasher.onTabText(session.context(),
                        new WrapperPlayClientTabComplete(event).getText().length(),
                        session.versionPending() || creativePossible(session))
                        && checks.punishments().mitigate(CheckType.CRASHER_F)) {
                    // CrasherF: longer than GuiChat's field; every tab completion runs on the main thread.
                    event.setCancelled(true);
                }
            }
        } else if (type == PacketType.Play.Client.CREATIVE_INVENTORY_ACTION) {
            // CrasherF: the client sends it only in creative; the server ignores it otherwise (after decoding the item).
            if (crasher != null && crasher.onCreativeAction(session.context(), creativePossible(session))
                    && checks.punishments().mitigate(CheckType.CRASHER_F)) {
                event.setCancelled(true);
            }
        } else if (type == PacketType.Play.Client.ANIMATION) {
            sink.clientSwing(now);
        } else if (type == PacketType.Play.Client.SPECTATE) {
            // BadPacketsW: only the spectator menu sends it.
            sink.clientRawFields(now, ConnectionEvents.RAW_SPECTATE, 0, 0, 0, 0, 0);
        } else if (type == PacketType.Play.Client.ENTITY_ACTION) {
            WrapperPlayClientEntityAction action = new WrapperPlayClientEntityAction(event);
            WrapperPlayClientEntityAction.Action a = action.getAction();
            sink.clientRawFields(now, ConnectionEvents.RAW_ENTITY_ACTION, legacyActionId(a), action.getEntityId(),
                    action.getJumpBoost(), 0, 0);
            int code;
            if (a == WrapperPlayClientEntityAction.Action.START_SNEAKING) {
                code = ConnectionEvents.ACTION_START_SNEAKING;
            } else if (a == WrapperPlayClientEntityAction.Action.STOP_SNEAKING) {
                code = ConnectionEvents.ACTION_STOP_SNEAKING;
            } else if (a == WrapperPlayClientEntityAction.Action.START_SPRINTING) {
                code = ConnectionEvents.ACTION_START_SPRINTING;
            } else if (a == WrapperPlayClientEntityAction.Action.STOP_SPRINTING) {
                code = ConnectionEvents.ACTION_STOP_SPRINTING;
            } else if (a == WrapperPlayClientEntityAction.Action.OPEN_HORSE_INVENTORY) {
                code = ConnectionEvents.ACTION_OPEN_HORSE_INVENTORY;
            } else if (a == WrapperPlayClientEntityAction.Action.START_JUMPING_WITH_HORSE) {
                // 1.8 action 5, RIDING_JUMP: the jump power the client charged.
                sink.clientRidingJump(now, action.getJumpBoost());
                return;
            } else {
                return;
            }
            sink.clientEntityAction(now, code);
        } else if (type == PacketType.Play.Client.PLAYER_ABILITIES) {
            WrapperPlayClientPlayerAbilities abilities = new WrapperPlayClientPlayerAbilities(event);
            int flags = (abilities.isInGodMode().orElse(false) ? 1 : 0) | (abilities.isFlying() ? 2 : 0)
                    | (abilities.isFlightAllowed().orElse(false) ? 4 : 0)
                    | (abilities.isInCreativeMode().orElse(false) ? 8 : 0);
            sink.clientAbilities(now, flags);
        } else if (type == PacketType.Play.Client.STEER_VEHICLE) {
            WrapperPlayClientSteerVehicle steer = new WrapperPlayClientSteerVehicle(event);
            sink.clientSteerVehicle(now, steer.getSideways(), steer.getForward(), steer.isJump(), steer.isUnmount());
        } else if (type == PacketType.Play.Client.WINDOW_CONFIRMATION) {
            WrapperPlayClientWindowConfirmation tx = new WrapperPlayClientWindowConfirmation(event);
            sink.clientTransaction(now, tx.getWindowId(), tx.getActionId(), tx.isAccepted());
            if (tx.getWindowId() == 0 && tx.getActionId() < 0) {
                // Our own ping; the server has no use for it.
                event.setCancelled(true);
            }
        } else if (type == PacketType.Play.Client.KEEP_ALIVE) {
            long id = new WrapperPlayClientKeepAlive(event).getId();
            sink.clientKeepAlive(now, id);
            if (session.takeProbe(id)) {
                // Our own probe; the server never sent it.
                event.setCancelled(true);
            }
        } else if (type == PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT) {
            WrapperPlayClientPlayerBlockPlacement place = new WrapperPlayClientPlayerBlockPlacement(event);
            int face = place.getFaceId();
            if (face == ConnectionEvents.PLACE_FACE_USE_ITEM) {
                session.takeUse();
            } else {
                session.flushUse();
            }
            Vector3i rawPos = place.getBlockPosition();
            Vector3f rawCursor = place.getCursorPosition();
            int cursorBytes = (Math.round(rawCursor.getX() * 16.0F) & 0xFF) << 16
                    | (Math.round(rawCursor.getY() * 16.0F) & 0xFF) << 8 | (Math.round(rawCursor.getZ() * 16.0F) & 0xFF);
            ItemStack carried = place.getItemStack().orElse(null);
            if (carried == null || carried.getType() == null || carried.getType() == ItemTypes.AIR) {
                cursorBytes |= ConnectionEvents.RAW_PLACE_NO_ITEM;
            }
            sink.clientRawFields(now, ConnectionEvents.RAW_PLACE, face, rawPos.getX(), rawPos.getY(), rawPos.getZ(),
                    cursorBytes);
            if (face == ConnectionEvents.PLACE_FACE_USE_ITEM) {
                // Before the server handles it: the held item (AutoPotC) and what it does when used (NoSlowA).
                int used = engine.heldItem(event.getPlayer(), session.heldSlot());
                sink.traceUsedItem(now, used < 0 ? -1 : used >>> 16, used < 0 ? 0 : used & 0xFFFF);
                sink.traceItemUse(now, engine.itemUse(event.getPlayer(), session.heldSlot()));
            }
            sink.clientBlockPlace(now, face);
            Vector3i clicked = place.getBlockPosition();
            ItemStack placeItem = place.getItemStack().orElse(null);
            ClientBlockChanges.placed(session, engine.heldItemId(event.getPlayer(), session.heldSlot()),
                    clicked.getX(), clicked.getY(), clicked.getZ(), face, cursorBytes,
                    placeItem == null || placeItem.isEmpty() ? 0 : placeItem.getType().getId(ClientVersion.V_1_8), now);
            if (face != ConnectionEvents.PLACE_FACE_USE_ITEM) {
                // The 1.8 cursor is three unsigned bytes (1/16 block) that PacketEvents divides by 16 (FastPlaceB).
                Vector3i pos = place.getBlockPosition();
                Vector3f cursor = place.getCursorPosition();
                sink.placeTarget(now, pos.getX(), pos.getY(), pos.getZ(), Math.round(cursor.getX() * 16.0F) & 0xFF,
                        Math.round(cursor.getY() * 16.0F) & 0xFF, Math.round(cursor.getZ() * 16.0F) & 0xFF);
            }
        } else if (type == PacketType.Play.Client.HELD_ITEM_CHANGE) {
            int slot = new WrapperPlayClientHeldItemChange(event).getSlot();
            session.setHeldSlot(slot);
            sink.clientHeldItemChange(now, slot);
        } else if (type == PacketType.Play.Client.CLICK_WINDOW) {
            WrapperPlayClientClickWindow click = new WrapperPlayClientClickWindow(event);
            // Before CrasherB may drop it: the client counted it either way (BadPacketsS).
            sink.clientClickAction(now, click.getActionNumber().orElse(0));
            if (crasher != null && crasher.onWindowClick(session.context(), click.getSlot(), click.getButton(),
                    click.getWindowClickType().ordinal(),
                    session.context().gameMode().possibly(GameModeTracker.CREATIVE),
                    session.windowSlots(click.getWindowId()))) {
                // CrasherB: a click the client never sends (a wrong button throws on the server's main thread).
                if (checks.punishments().mitigate(CheckType.CRASHER_B)) {
                    event.setCancelled(true);
                }
                return;
            }
            ItemStack item = click.getCarriedItemStack();
            sink.clientClickedItem(now, item == null || item.isEmpty() ? -1 : item.getType().getId(ClientVersion.V_1_8));
            // WindowClickType is declared in the 1.8 mode order (PICKUP = 0, QUICK_MOVE = 1, ...).
            sink.clientWindowClick(now, click.getWindowId(), click.getSlot(), click.getButton(),
                    click.getWindowClickType().ordinal());
        } else if (type == PacketType.Play.Client.CLOSE_WINDOW) {
            sink.clientCloseWindow(now, new WrapperPlayClientCloseWindow(event).getWindowId());
            session.closeOpenWindow();
        } else if (type == PacketType.Play.Client.CLIENT_SETTINGS) {
            // Alt linking (AltService) and ClientG; a handful per session.
            WrapperPlayClientSettings settings = new WrapperPlayClientSettings(event);
            settings(session, settings.getLocale(), settings.getViewDistance(), settingsChat(settings),
                    settings.getSkinMask());
        } else if (type == PacketType.Play.Client.CLIENT_STATUS) {
            WrapperPlayClientClientStatus.Action action = new WrapperPlayClientClientStatus(event).getAction();
            if (action == WrapperPlayClientClientStatus.Action.OPEN_INVENTORY_ACHIEVEMENT) {
                sink.clientStatus(now, ConnectionEvents.STATUS_OPEN_INVENTORY);
            } else if (action == WrapperPlayClientClientStatus.Action.PERFORM_RESPAWN) {
                sink.clientStatus(now, ConnectionEvents.STATUS_PERFORM_RESPAWN);
            }
        } else if (type == PacketType.Play.Client.PLAYER_DIGGING) {
            WrapperPlayClientPlayerDigging dig = new WrapperPlayClientPlayerDigging(event);
            DiggingAction action = dig.getAction();
            Vector3i digPos = dig.getBlockPosition();
            sink.clientRawFields(now, ConnectionEvents.RAW_DIG, action.getId(ServerVersion.V_1_8_8), digPos.getX(),
                    digPos.getY(), digPos.getZ(), dig.getBlockFaceId());
            sink.clientDigging(now, action.getId(ServerVersion.V_1_8_8));
            int state = -1;
            // Whether a START may have broken the block at once on the client; a cancel never does.
            boolean mayBreak = action != DiggingAction.CANCELLED_DIGGING;
            if (action == DiggingAction.START_DIGGING || action == DiggingAction.FINISHED_DIGGING) {
                Object player = event.getPlayer();
                if (player instanceof org.bukkit.entity.Player) {
                    state = engine.digTarget(sink, now, (org.bukkit.entity.Player) player,
                            session.context().heldSlot(), dig.getBlockPosition());
                    mayBreak = action == DiggingAction.FINISHED_DIGGING
                            || session.context().gameMode().possibly(GameModeTracker.CREATIVE)
                            || engine.mayBreakAtOnce((org.bukkit.entity.Player) player,
                                    session.context().heldSlot(), state, hasteLevel(session),
                                    session.context().protocol());
                    if (state >= 0 && ScaffoldChecks.unpickable(state >>> 4)
                            && session.check(NukerChecks.class) != null) {
                        // NukerB: the server has no block there; before blockDug marks it, whether the client had one.
                        Vector3i p = dig.getBlockPosition();
                        session.blockSync().digTarget(p.getX(), p.getY(), p.getZ(),
                                action == DiggingAction.FINISHED_DIGGING, state, now,
                                session.context().latency().ackedSequence());
                    }
                }
            }
            if (action == DiggingAction.START_DIGGING || action == DiggingAction.CANCELLED_DIGGING
                    || action == DiggingAction.FINISHED_DIGGING) {
                // The client breaks blocks itself (at once in creative or for an instant break, else at FINISH) before
                // the server answers, which may refuse (WorldGuard) and send the block back: for WallA and PredictionA
                // the block is unsettled until the server's answer has been processed (a cobweb broken while
                // standing in it, then restored).
                Vector3i p = dig.getBlockPosition();
                session.blockSync().blockDug(p.getX(), p.getY(), p.getZ(),
                        action == DiggingAction.FINISHED_DIGGING, mayBreak, state,
                        session.context().latency().sentSequence(), now, session.context().latency().ackedSequence());
            }
        }
    }

    /** The most levels of Haste the client may have; without FastBreak's tracking, more than any it could. */
    private static int hasteLevel(Session session) {
        FastBreakChecks effects = session.check(FastBreakChecks.class);
        return effects == null ? Short.MAX_VALUE : effects.hasteLevel(session.context());
    }

    /** The 1.8 {@code C0B} action id (0 sneak, 1 unsneak, 2 leave bed, 3/4 sprint, 5 riding jump, 6 horse inventory). */
    private static int legacyActionId(WrapperPlayClientEntityAction.Action a) {
        switch (a) {
            case START_SNEAKING:
                return 0;
            case STOP_SNEAKING:
                return 1;
            case LEAVE_BED:
                return 2;
            case START_SPRINTING:
                return 3;
            case STOP_SPRINTING:
                return 4;
            case START_JUMPING_WITH_HORSE:
                return 5;
            case OPEN_HORSE_INVENTORY:
                return 6;
            default:
                return 7;
        }
    }
}
