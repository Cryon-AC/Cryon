package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.util.adventure.AdventureSerializer;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * The texts of tab entries and objectives with their colour codes. Adventure's Component is not on the compile path, and
 * PacketEvents may relocate it: reflection.
 */
final class TabNames {

    private final Method fromLegacy;
    private final Method toLegacy;
    private final Method getDisplayName;
    private final Method setDisplayName;
    private final Method getTitle;
    private final Constructor<WrapperPlayServerPlayerInfo.PlayerData> newPlayerData;

    private TabNames() throws ReflectiveOperationException {
        fromLegacy = AdventureSerializer.class.getMethod("fromLegacyFormat", String.class);
        Class<?> component = fromLegacy.getReturnType();
        toLegacy = AdventureSerializer.class.getMethod("toLegacyFormat", component);
        getDisplayName = WrapperPlayServerPlayerInfo.PlayerData.class.getMethod("getDisplayName");
        setDisplayName = WrapperPlayServerPlayerInfo.PlayerData.class.getMethod("setDisplayName", component);
        getTitle = WrapperPlayServerScoreboardObjective.class.getMethod("getDisplayName");
        newPlayerData = WrapperPlayServerPlayerInfo.PlayerData.class.getConstructor(component, UserProfile.class,
                GameMode.class, int.class);
    }

    /** Null if this PacketEvents has them not. */
    static TabNames find(Logger logger) {
        try {
            return new TabNames();
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("Anti-ESP: tab display names unavailable (" + e + "); anti-esp.names is ignored.");
            return null;
        }
    }

    boolean has(WrapperPlayServerPlayerInfo.PlayerData entry) {
        try {
            return getDisplayName.invoke(entry) != null;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("tab display name", e);
        }
    }

    void set(WrapperPlayServerPlayerInfo.PlayerData entry, String legacyText) {
        try {
            setDisplayName.invoke(entry, fromLegacy.invoke(null, legacyText));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("tab display name", e);
        }
    }

    WrapperPlayServerPlayerInfo.PlayerData entry(UUID uuid, String name, String legacyText) {
        try {
            return newPlayerData.newInstance(fromLegacy.invoke(null, legacyText), new UserProfile(uuid, name),
                    GameMode.SURVIVAL, 0);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("tab display name", e);
        }
    }

    String title(WrapperPlayServerScoreboardObjective objective) {
        try {
            Object title = getTitle.invoke(objective);
            return title == null ? "" : (String) toLegacy.invoke(null, title);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("objective title", e);
        }
    }
}
