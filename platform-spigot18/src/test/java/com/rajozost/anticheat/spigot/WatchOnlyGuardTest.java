package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Nothing acts on a player behind {@link WatchOnly}'s back. Every method of the plugin that cancels or rewrites a packet or
 * event, sends one, moves, kicks or bans ({@link #ACTS}) is in {@link #KNOWN}: with the method that asks whether it may,
 * which the test holds to asking, or with why it needs no asking. A new one fails here until it is listed.
 */
class WatchOnlyGuardTest {

    /** Methods of Bukkit and PacketEvents that do something to a player, a packet or an event. */
    private static final Set<String> ACTS = new HashSet<>(Arrays.asList("setCancelled", "markForReEncode", "sendPacket",
            "sendPacketSilently", "writePacket", "writePacketSilently", "receivePacket", "receivePacketSilently",
            "fireChannelReadInContext", "closeConnection", "kickPlayer", "teleport", "setVelocity", "setFallDistance",
            "setItemInHand", "setHealth", "damage", "setDamage", "setGameMode", "setSprinting", "setSneaking",
            "setFlying", "setAllowFlight", "setWalkSpeed", "setFlySpeed", "setFoodLevel", "setExhaustion", "setSaturation",
            "setFireTicks", "setNoDamageTicks", "setLastDamage", "addPotionEffect", "removePotionEffect", "eject",
            "leaveVehicle", "updateInventory", "closeInventory", "openInventory", "sendBlockChange", "hidePlayer",
            "showPlayer", "setBanned", "addBan", "dispatchCommand", "performCommand", "chat", "setType", "setData"));
    /** What a method that asks calls: the switch itself, or a setting that answers off while it is on. */
    private static final Set<String> ASKS = new HashSet<>(Arrays.asList("WatchOnly.allows", "WatchOnly.on",
            "ServerSettings.shieldInUse", "ServerSettings.swordBlockFix", "ServerSettings.itemUseFix",
            "ServerSettings.swordWearWaits", "ServerSettings.clientRules"));
    /** Cryon's own pings, which every check needs: the client answers them by itself, and the server never asked. */
    private static final String OWN_PING = "-ping";
    /**
     * The number of a dig or click, where ViaVersion gives an older client's the same one every time: the server only
     * says it back, and that client is never told.
     */
    private static final String OWN_NUMBER = "-number";
    /** A place the client was told before, by the server itself. */
    private static final String TOLD = "-told";
    /** The staff member who uses the menu. */
    private static final String MENU = "-menu";
    /** The staff member who asked to see a replay with {@code /cryon play}: nobody else is moved or sent anything. */
    private static final String PLAYBACK = "-playback";
    /** What acts, how many times it does, and what asks for it. */
    private static final Map<String, Known> KNOWN = new TreeMap<>();

    static {
        known("ActionNumbers.needed", 1, OWN_NUMBER);
        known("BanService.execute", 3, "BanService.enforce");
        known("CheckMenu.onChat", 1, MENU);
        known("CheckMenu.onClick", 2, MENU);
        known("CheckMenu.onDrag", 1, MENU);
        known("CheckMenu.show", 1, MENU);
        known("CheckMenu.stop", 1, MENU);
        known("SettingsPages.clickSettings", 1, MENU);
        known("CheckRegistry.fallDebt", 1, "CheckRegistry.fallDebt");
        known("SlotPacket.set", 1, "ItemBait.allowed", "TotemBait.allowed");
        known("ItemBait.write", 1, "ItemBait.allowed");
        // Anti-ESP works by the settings the plugin hands it; the made-up names by those a session starts with.
        // anti-esp.behind-walls is part of ServerSettings.shieldInUse: nobody is hidden while watch-only is on.
        known("HiddenPackets.spawnKept", 1, "SightService.start");
        known("HiddenPackets.keepsBack", 1, "SightService.start");
        for (String[] shield : new String[][] {{"EspShield.attributes", "2"}, {"EspShield.equipment", "1"},
            {"EspShield.rewrite", "5"}, {"EspShield.spawnPlayer", "1"}, {"NameShield.join", "1"},
            {"NameShield.playerInfo", "1"}, {"NameShield.refreshAll", "2"}, {"NameShield.remove", "1"},
            {"NameStands.attach", "1"}, {"NameStands.destroy", "1"}, {"NameStands.hide", "1"},
            {"NameStands.lines", "1"}, {"NameStands.metadata", "1"}, {"NameStands.spawned", "1"},
            {"NameStands.takeLine", "1"}, {"NameStands.teleport", "2"}, {"NameStands.tick", "1"},
            {"ScoreShield.after", "1"}, {"ScoreShield.left", "1"}, {"ScoreShield.removed", "1"},
            {"ScoreShield.score", "2"}}) {
            known(shield[0], Integer.parseInt(shield[1]), "AntiCheatPlugin.onEnable");
        }
        for (String[] shield : new String[][] {{"attributes", "2"}, {"equipment", "1"}, {"metadata", "2"},
            {"rewrite", "2"}}) {
            known("ModernShield." + shield[0], Integer.parseInt(shield[1]), "AntiCheatPlugin.enableModern");
        }
        known("NameStand.run", 1, "CheckRegistry.attach");
        for (String[] bait : new String[][] {{"flag", "3"}, {"particles", "2"}, {"pull", "1"}, {"splash", "1"},
            {"write", "2"}}) {
            known("FishBait." + bait[0], Integer.parseInt(bait[1]), "FishBaitService.no");
        }
        known("FakePops.pop", 2, "FakePops.allowed");
        known("ForgeProbe.send", 2, "CheckRegistry.clientRules");
        known("ModProbe.ask", 5, "CheckRegistry.clientRules");
        known("ModProbe.named", 1, "CheckRegistry.clientRules"); // the answer to it
        known("HitHold.release", 1, "HitHoldBridge.handle");
        known("HitHoldBridge.handle", 1, "HitHoldBridge.handle");
        known("HitMitigation.attack", 1, "HitMitigation.attack");
        known("InboundBridge.drop", 1, "InboundBridge.drop");
        // The timer's extra tick, the answers to three of our own pings, and a dig at AutoMineA's bait.
        known("InboundBridge.handleReceive", 5, "InboundBridge.handleReceive", "MineBaitService.tick",
                "MineBaitService.force");
        known("ItemUseFix.replaceHand", 1, "ItemUseFix.release", "ItemUseFix.onAttack");
        for (String copy : new String[] {"CopyIdentity.writeJoin", "CopyIdentity.writeLeave", "LastHitCopy.after",
            "LastHitCopy.despawn", "LastHitCopy.moved", "LastHitCopy.spawn", "LastHitCopy.status", "LastHitCopy.takes",
            "LastHitCopy.turned", "LastHitCopy.writeData"}) {
            known(copy, 0, "LastHitService.inUse", "LastHitService.probe");
        }
        for (String dummy : new String[] {"despawn", "move", "spawn", "takes", "weaken"}) {
            known("LastHitDummy." + dummy, 0, "LastHitService.probe");
        }
        known("LegacyEngine.send", 1, OWN_PING);
        known("ModernInboundBridge.handleReceive", 1, OWN_PING);
        known("ModernInboundBridge.keepAlive", 1, OWN_PING);
        known("OutboundBridge.handleSend", 1, "CheckRegistry.attach"); // the sword's wear
        known("OwnPackets.placeVehicle", 1, TOLD);
        known("OwnPackets.send", 1, OWN_PING);
        known("OwnPackets.write", 1, "OreBaitService.tick"); // XRayA's ores
        known("OwnPackets.sendTransaction", 1, OWN_PING);
        known("OwnPackets.writeTransactionBeforeSend", 1, OWN_PING);
        known("StatusPingProbe.writeJoinPing", 1, OWN_PING);
        known("OwnPackets.sendBlocks", 1, "Setbacks.guard");
        known("OwnPackets.sendSelfVelocity", 1, "Setbacks.guard");
        known("PlaybackFigure.act", 3, PLAYBACK);
        known("PlaybackFigure.hide", 1, PLAYBACK);
        known("PlaybackFigure.move", 2, PLAYBACK);
        known("PlaybackFigure.pose", 1, PLAYBACK);
        known("PlaybackFigure.spawn", 3, PLAYBACK);
        known("PlaybackHomes.back", 4, PLAYBACK);
        known("PlaybackService.moveTo", 3, PLAYBACK);
        known("PlaybackStage.look", 1, PLAYBACK);
        known("PlaybackStage.takes", 1, PLAYBACK);
        known("SetbackTeleport.keepLook", 1, "Setbacks.guard");
        known("SetbackTeleport.send", 1, "Setbacks.guard");
        known("Setbacks.askedSetback", 1, "Setbacks.guard");
        known("Setbacks.blinkSetback", 1, "Setbacks.guard");
        known("Setbacks.predictionSetback", 1, "Setbacks.guard");
        known("TotemBait.write", 1, "TotemBait.allowed");
        known("ArrowPathBlocker.hide", 1, "Pinger.run");
        known("ArrowPathBlocker.show", 1, "Pinger.run");
        known("ArrowPathBlocker.takes", 1, "Pinger.run");
        known("TriggerBait.takes", 1, "Pinger.run");
        known("UnseenPlayer.hide", 2, "Pinger.run");
        known("UnseenPlayer.show", 6, "Pinger.run");
        known("VelocityProbe.force", 1, "VelocityProbe.force");
        known("VelocityProbe.tick", 1, "VelocityProbe.tick");
        known("VersionGate.kick", 1, "VersionGate.kick");
        known("WallService.onHit", 1, "WallService.onHit");
        known("WornSword.send", 1, "CheckRegistry.attach");
    }

    private static final class Known {
        final int times;
        final String[] askedBy;

        Known(int times, String[] askedBy) {
            this.times = times;
            this.askedBy = askedBy;
        }
    }

    /** {@code times} 0: any number. */
    private static void known(String method, int times, String... askedBy) {
        KNOWN.put(method, new Known(times, askedBy));
    }

    @Test
    void whateverActsOnAPlayerAsksFirst() throws IOException {
        Map<String, List<String>> calls = calls();
        List<String> problems = new ArrayList<>();
        Set<String> gone = new TreeSet<>(KNOWN.keySet());
        for (Map.Entry<String, List<String>> e : calls.entrySet()) {
            List<String> acts = e.getValue().stream().filter(c -> c.startsWith("!")).collect(Collectors.toList());
            Known known = KNOWN.get(e.getKey());
            if (acts.isEmpty()) {
                continue;
            }
            gone.remove(e.getKey());
            if (known == null || known.times != 0 && known.times != acts.size()) {
                problems.add(e.getKey() + " acts " + acts.size() + " times " + acts + (known == null ? ", not listed"
                        : ", listed with " + known.times) + ": ask WatchOnly.allows first, then list it");
            }
        }
        for (String method : gone) {
            problems.add(method + " no longer acts: take it out of the list");
        }
        for (Known known : KNOWN.values()) {
            for (String by : known.askedBy) {
                if (!by.startsWith("-") && calls.getOrDefault(by, new ArrayList<>()).stream().noneMatch(ASKS::contains)) {
                    problems.add(by + " no longer asks whether Cryon may act");
                }
            }
        }
        assertTrue(problems.isEmpty(), () -> String.join("\n", problems));
    }

    /**
     * {@code Class.method} to the {@code Class.method}s it calls or refers to, {@code !} in front of those that act; a lambda
     * counts as the method around it.
     */
    private static Map<String, List<String>> calls() throws IOException {
        Map<String, List<String>> calls = new TreeMap<>();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(Paths.get("build/classes/java/main"))) {
            files = walk.filter(p -> p.toString().endsWith(".class")).collect(Collectors.toList());
        }
        assertTrue(files.size() > 100, "only " + files.size() + " classes read");
        for (Path file : files) {
            ClassReader reader = new ClassReader(Files.readAllBytes(file));
            String owner = simple(reader.getClassName());
            reader.accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                    String method = name.startsWith("lambda$") ? name.split("\\$")[1] : name;
                    List<String> to = calls.computeIfAbsent(owner + "." + method, k -> new ArrayList<>());
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitMethodInsn(int op, String type, String called, String d, boolean itf) {
                            to.add(call(type, called));
                        }

                        @Override
                        public void visitInvokeDynamicInsn(String n, String d, Handle bootstrap, Object... args) {
                            for (Object arg : args) {
                                if (arg instanceof Handle) {
                                    to.add(call(((Handle) arg).getOwner(), ((Handle) arg).getName()));
                                }
                            }
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG);
        }
        return calls;
    }

    private static String call(String type, String method) {
        boolean acts = !type.startsWith("com/rajozost/") && !type.startsWith("java") && ACTS.contains(method);
        return (acts ? "!" : "") + simple(type) + "." + method;
    }

    /** {@code CheckMenu} from {@code com/rajozost/.../CheckMenu$1}. */
    private static String simple(String type) {
        String name = type.substring(type.lastIndexOf('/') + 1);
        int inner = name.indexOf('$');
        return inner > 0 ? name.substring(0, inner) : name;
    }
}
