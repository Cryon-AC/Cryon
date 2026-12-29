package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.protocol.util.LegacyComponent;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Team;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;

/**
 * Who a player that only one client is shown claims to be: an entity id from the server's own counter, a name nobody
 * online has with a real skin and ping in the tab list, and a team with the original's colours that hides the name tag.
 */
final class CopyIdentity {

    private static final String[] FIRST = {"Mads", "Noah", "Oliver", "Emil", "Lucas", "Victor", "Magnus", "Frederik",
            "William", "Oscar", "Alfred", "Malthe", "Elias", "Aksel", "Viggo", "Anton", "Johan", "Storm", "Lasse",
            "Mikkel", "Philip", "Jonas", "Sebastian", "Kasper", "Tobias", "Nikolaj", "Mathias", "Simon", "Felix",
            "Silas", "Benjamin", "Marcus", "Theo", "Albert", "August", "Carl", "Liam", "Adam", "Hugo", "Arthur"};
    private static final String[] WORDS = {"Pvp", "Dk", "Gamer", "YT", "HD", "Pro", "Kid", "Boy", "Mc", "Craft",
            "Legend", "King", "Ninja", "Wolf", "Fox", "Bear", "Shadow", "Storm", "Ice", "Fire"};
    private static final int MAX_NAME = 16;

    private static IntSupplier entityIds;

    final int entityId;
    final UUID uuid;
    final String name;
    private final WrapperPlayServerPlayerInfo.PlayerData tabLine;
    private final String team;
    private final WrapperPlayServerTeams.ScoreBoardTeamInfo teamInfo;

    private CopyIdentity(int entityId, UserProfile profile, WrapperPlayServerPlayerInfo.PlayerData tabLine,
                         WrapperPlayServerTeams.ScoreBoardTeamInfo teamInfo) {
        this.entityId = entityId;
        this.uuid = profile.getUUID();
        this.name = profile.getName();
        this.tabLine = tabLine;
        this.teamInfo = teamInfo;
        this.team = Integer.toString(ThreadLocalRandom.current().nextInt(1 << 20, 1 << 30), 36);
    }

    /**
     * Main thread. A new identity for {@code viewer}, with {@code skin} and, if positive, {@code ping}. {@code source}:
     * whose team colours it takes, or null for a visible name tag. Null if this PacketEvents cannot write its packets.
     */
    static CopyIdentity create(Player viewer, Player source, List<TextureProperty> skin, int ping) {
        UserProfile profile = new UserProfile(UUID.randomUUID(), freeName(), skin);
        WrapperPlayServerPlayerInfo.PlayerData line = tabLine(profile,
                ping > 0 ? ping : ThreadLocalRandom.current().nextInt(25, 90));
        if (line == null) {
            return null;
        }
        WrapperPlayServerTeams.ScoreBoardTeamInfo info = null;
        if (source != null) {
            Team colours = viewer.getScoreboard() == null ? null : viewer.getScoreboard().getEntryTeam(source.getName());
            info = teamInfo(colours == null ? "" : colours.getPrefix(), colours == null ? "" : colours.getSuffix());
            if (info == null) {
                return null;
            }
        }
        return new CopyIdentity(nextEntityId(), profile, line, info);
    }

    /**
     * Main thread. An identity under {@code name}, whoever else has it, with a visible name tag. Null if this PacketEvents
     * cannot write its packets.
     */
    static CopyIdentity named(String name, List<TextureProperty> skin) {
        UserProfile profile = new UserProfile(UUID.randomUUID(), name, skin);
        WrapperPlayServerPlayerInfo.PlayerData line = tabLine(profile, 0);
        return line == null ? null : new CopyIdentity(nextEntityId(), profile, line, null);
    }

    /** Network thread, before the spawn. */
    void writeJoin(User user) {
        user.sendPacketSilently(new WrapperPlayServerPlayerInfo(WrapperPlayServerPlayerInfo.Action.ADD_PLAYER, tabLine));
        if (teamInfo != null) {
            user.sendPacketSilently(new WrapperPlayServerTeams(team, WrapperPlayServerTeams.TeamMode.CREATE, teamInfo,
                    Collections.singletonList(name)));
        }
    }

    /** Network thread, after the destroy. */
    void writeLeave(User user) {
        if (teamInfo != null) {
            user.sendPacketSilently(new WrapperPlayServerTeams(team, WrapperPlayServerTeams.TeamMode.REMOVE,
                    (WrapperPlayServerTeams.ScoreBoardTeamInfo) null, Collections.<String>emptyList()));
        }
        user.sendPacketSilently(new WrapperPlayServerPlayerInfo(WrapperPlayServerPlayerInfo.Action.REMOVE_PLAYER, tabLine));
    }

    /** The constructors name Adventure's Component, which is not on the compile path. */
    static WrapperPlayServerPlayerInfo.PlayerData tabLine(UserProfile profile, int ping) {
        try {
            for (Constructor<?> k : WrapperPlayServerPlayerInfo.PlayerData.class.getConstructors()) {
                Class<?>[] p = k.getParameterTypes();
                if (p.length == 4 && p[1] == UserProfile.class && p[2] == GameMode.class && p[3] == int.class) {
                    return (WrapperPlayServerPlayerInfo.PlayerData) k.newInstance(null, profile, GameMode.SURVIVAL, ping);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
        return null;
    }

    /** As above. */
    private static WrapperPlayServerTeams.ScoreBoardTeamInfo teamInfo(String prefix, String suffix) {
        try {
            Constructor<LegacyComponent> text = LegacyComponent.class.getConstructor(String.class);
            for (Constructor<?> k : WrapperPlayServerTeams.ScoreBoardTeamInfo.class.getConstructors()) {
                Class<?>[] p = k.getParameterTypes();
                if (p.length == 7 && p[0] == LegacyComponent.class) {
                    return (WrapperPlayServerTeams.ScoreBoardTeamInfo) k.newInstance(text.newInstance(""),
                            text.newInstance(prefix), text.newInstance(suffix),
                            WrapperPlayServerTeams.NameTagVisibility.NEVER, WrapperPlayServerTeams.CollisionRule.ALWAYS,
                            null, WrapperPlayServerTeams.OptionData.NONE);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
        return null;
    }

    private static String freeName() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        String name = randomName(r);
        while (Bukkit.getPlayerExact(name) != null) {
            name = randomName(r);
        }
        return name;
    }

    /** A name as players pick them. */
    static String randomName(ThreadLocalRandom r) {
        String first = FIRST[r.nextInt(FIRST.length)];
        String word = WORDS[r.nextInt(WORDS.length)];
        String name;
        switch (r.nextInt(5)) {
            case 0:
                name = first + r.nextInt(1, 100);
                break;
            case 1:
                name = first + "_" + word;
                break;
            case 2:
                name = first.toLowerCase(Locale.ROOT) + r.nextInt(2000, 2016);
                break;
            case 3:
                name = word + first + r.nextInt(10);
                break;
            default:
                name = first + word + r.nextInt(1, 10);
                break;
        }
        return name.length() > MAX_NAME ? name.substring(0, MAX_NAME) : name;
    }

    /** Main thread. An id no entity has or will get; above every player's where the server's counter is out of reach. */
    static int nextEntityId() {
        if (entityIds == null) {
            entityIds = entityIds(Bukkit.getServer().getClass().getPackage().getName());
        }
        return entityIds.getAsInt();
    }

    /** The server's own counter: an int on 1.8, on modern servers the entity class' only static {@link AtomicInteger}. */
    private static IntSupplier entityIds(String server) {
        try {
            for (Field f : Class.forName("net.minecraft.world.entity.Entity").getDeclaredFields()) {
                if (f.getType() == AtomicInteger.class && Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    return ((AtomicInteger) f.get(null))::incrementAndGet;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException notModern) {
            // The packages before 1.17.
        }
        try {
            Field f = Class.forName("net.minecraft.server." + server.substring(server.lastIndexOf('.') + 1) + ".Entity")
                    .getDeclaredField("entityCount");
            f.setAccessible(true);
            f.getInt(null);
            return () -> takeNext(f);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return CopyIdentity::aboveEveryPlayer;
        }
    }

    private static int takeNext(Field count) {
        try {
            int id = count.getInt(null);
            count.setInt(null, id + 1);
            return id;
        } catch (IllegalAccessException e) {
            return aboveEveryPlayer();
        }
    }

    private static int aboveEveryPlayer() {
        int most = 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            most = Math.max(most, p.getEntityId());
        }
        return most + ThreadLocalRandom.current().nextInt(100_000, 200_000);
    }
}
