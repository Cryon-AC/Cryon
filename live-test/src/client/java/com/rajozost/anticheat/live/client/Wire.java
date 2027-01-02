package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.EarlyAnswer;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Random;

/** What a {@link RealClient} writes to its connection, given to the checks as {@code ModernInboundBridge} does. */
final class Wire {

    private static final String[] KEYS = {"forward", "backward", "left", "right", "jump", "shift", "sprint"};
    private static final int[] BITS = {InputKeys.FORWARD, InputKeys.BACKWARD, InputKeys.LEFT, InputKeys.RIGHT,
        InputKeys.JUMP, InputKeys.SHIFT, InputKeys.SPRINT};

    private final PlayerContext player;
    private final int protocol;
    private final EarlyAnswer early = new EarlyAnswer();
    /** Turns the on-ground of every packet that says it is in the air: a player that takes no fall damage. */
    boolean alwaysGround;
    /** Says that it holds the shift key, whether it does or not: a player that sneaks at the speed it walks. */
    boolean alwaysSneaks;
    /**
     * Its sneaks are told as ViaBackwards on a proxy tells a 1.21.6+ server of them: by a timer beside the client's
     * packets, which passes on what it finds.
     */
    Random late;
    private boolean sneaks;
    /** It said that it began to glide, since the server's last tick. */
    boolean startedGlide;
    /** The client's ticks that ended since the server last heard of one. */
    int ended;

    Wire(PlayerContext player, int protocol) {
        this.player = player;
        this.protocol = protocol;
    }

    void write(long now, Object packet) throws ReflectiveOperationException {
        String name = packet.getClass().getName();
        name = name.substring(name.lastIndexOf('.') + 1);
        if (name.startsWith("ServerboundAcceptTeleportationPacket")) {
            confirmed(now, packet);
            return;
        }
        release();
        if (alwaysSneaks && !player.self().sneaking()) {
            player.clientEntityAction(now, ConnectionEvents.ACTION_START_SNEAKING);
        }
        if (late != null && late.nextInt(4) == 0) {
            timer(now);
        }
        if (name.startsWith("ServerboundMovePlayerPacket")) {
            boolean position = (Boolean) Reach.get(packet, "hasPos");
            boolean look = (Boolean) Reach.get(packet, "hasRot");
            boolean ground = (Boolean) Reach.get(packet, "onGround") || alwaysGround;
            double x = position ? (Double) Reach.get(packet, "x") : 0.0D;
            double y = position ? (Double) Reach.get(packet, "y") : 0.0D;
            double z = position ? (Double) Reach.get(packet, "z") : 0.0D;
            float yaw = look ? (Float) Reach.get(packet, "yRot") : 0.0F;
            float pitch = look ? (Float) Reach.get(packet, "xRot") : 0.0F;
            if (!early.offer(protocol, player.pendingTeleports(), now, position, x, y, z, look, yaw, pitch, ground)) {
                player.clientFlying(now, position, x, y, z, look, yaw, pitch, ground);
            }
        } else if (name.startsWith("ServerboundMoveVehiclePacket")) {
            vehicle(now, packet);
        } else if (name.startsWith("ServerboundPlayerCommandPacket")) {
            String action = Reach.get(packet, "action").toString();
            if (action.equals("START_RIDING_JUMP")) {
                player.clientRidingJump(now, (Integer) Reach.get(packet, "data"));
            } else {
                action(now, action);
            }
        } else if (name.startsWith("ServerboundPlayerInputPacket") && protocol < Protocols.V1_21_2) {
            // A rider's.
            player.clientSteerVehicle(now, (Float) Reach.get(packet, "xxa"), (Float) Reach.get(packet, "zza"),
                    (Boolean) Reach.get(packet, "isJumping"), (Boolean) Reach.get(packet, "isShiftKeyDown"));
        } else if (name.startsWith("ServerboundPlayerInputPacket")) {
            input(now, Reach.get(packet, "input"));
        } else {
            throw new IllegalStateException("a packet the checks are not told of: " + name);
        }
    }

    private void timer(long now) {
        if (sneaks != player.self().sneaking()) {
            player.clientEntityAction(now, sneaks ? ConnectionEvents.ACTION_START_SNEAKING
                    : ConnectionEvents.ACTION_STOP_SNEAKING);
        }
    }

    private void release() {
        if (early.held()) {
            early.release(player);
        }
    }

    private void confirmed(long now, Object packet) throws ReflectiveOperationException {
        int id = (Integer) Reach.get(packet, "id");
        if (early.held()) {
            early.confirmed(id, player);
            return;
        }
        player.clientTeleportConfirm(now, id);
        if (Protocols.confirmsWithPosition(protocol)) {
            player.clientFlying(now, true, (Double) Reach.get(packet, "x"), (Double) Reach.get(packet, "y"),
                    (Double) Reach.get(packet, "z"), true, (Float) Reach.get(packet, "yRot"),
                    (Float) Reach.get(packet, "xRot"), false);
        }
    }

    /** A record from 1.21.2 on, of one from 26.3 on. */
    private void vehicle(long now, Object told) throws ReflectiveOperationException {
        Object packet = Reach.field(told.getClass(), "movingTo") != null ? Reach.get(told, "movingTo") : told;
        double[] at = Reach.field(packet.getClass(), "position") != null ? RealClient.numbers(Reach.get(packet, "position"))
                : new double[] {(Double) Reach.get(packet, "x"), (Double) Reach.get(packet, "y"),
                    (Double) Reach.get(packet, "z")};
        player.clientVehicleMove(now, at[0], at[1], at[2], (Float) Reach.get(packet, "yRot"),
                (Float) Reach.get(packet, "xRot"));
    }

    private void action(long now, String action) {
        switch (action) {
            case "START_SNEAKING", "PRESS_SHIFT_KEY":
            case "STOP_SNEAKING", "RELEASE_SHIFT_KEY":
                sneaks = alwaysSneaks || action.startsWith("PRESS") || action.startsWith("START");
                if (late == null) {
                    timer(now);
                }
                break;
            case "START_SPRINTING":
                player.clientEntityAction(now, ConnectionEvents.ACTION_START_SPRINTING);
                break;
            case "STOP_SPRINTING":
                player.clientEntityAction(now, ConnectionEvents.ACTION_STOP_SPRINTING);
                break;
            case "STOP_RIDING_JUMP":
                break;
            case "START_FALL_FLYING":
                player.clientEntityAction(now, ConnectionEvents.ACTION_START_GLIDING);
                startedGlide = true;
                break;
            default:
                throw new IllegalStateException(action);
        }
    }

    private void input(long now, Object input) throws ReflectiveOperationException {
        int keys = alwaysSneaks ? InputKeys.SHIFT : 0;
        for (int i = 0; i < KEYS.length; i++) {
            keys |= (Boolean) Reach.get(input, KEYS[i]) ? BITS[i] : 0;
        }
        player.clientInput(now, keys);
        if (protocol >= Protocols.V1_21_6) {
            sneaks = (keys & InputKeys.SHIFT) != 0;
            timer(now);
        }
    }

    /** {@code ServerboundClientTickEndPacket}, 1.21.2+, as {@code ClientTicks} tells of it. */
    void tickEnd(long now) {
        release();
        ended++;
        if (Protocols.sendsTickEnd(protocol)) {
            if (player.ends().moves() == 0 && !player.ticksMissing(now)) {
                player.clientFlying(now, false, 0.0D, 0.0D, 0.0D, false, 0.0F, 0.0F, player.self().tickGround());
            }
            player.clientTickDone(now);
        }
    }
}
