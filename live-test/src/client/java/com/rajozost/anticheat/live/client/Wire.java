package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

/** What a {@link RealClient} writes to its connection, given to the checks as {@code ModernInboundBridge} does. */
final class Wire {

    private static final String[] KEYS = {"forward", "backward", "left", "right", "jump", "shift", "sprint"};
    private static final int[] BITS = {InputKeys.FORWARD, InputKeys.BACKWARD, InputKeys.LEFT, InputKeys.RIGHT,
        InputKeys.JUMP, InputKeys.SHIFT, InputKeys.SPRINT};

    private final PlayerContext player;
    private final int protocol;
    private boolean moved;
    /** Turns the on-ground of every packet that says it is in the air: a player that takes no fall damage. */
    boolean alwaysGround;

    Wire(PlayerContext player, int protocol) {
        this.player = player;
        this.protocol = protocol;
    }

    void write(long now, Object packet) throws ReflectiveOperationException {
        String name = packet.getClass().getName();
        name = name.substring(name.lastIndexOf('.') + 1);
        if (name.startsWith("ServerboundMovePlayerPacket")) {
            moved = true;
            boolean position = (Boolean) Reach.get(packet, "hasPos");
            boolean look = (Boolean) Reach.get(packet, "hasRot");
            player.clientFlying(now, position, position ? (Double) Reach.get(packet, "x") : 0.0D,
                    position ? (Double) Reach.get(packet, "y") : 0.0D, position ? (Double) Reach.get(packet, "z") : 0.0D,
                    look, look ? (Float) Reach.get(packet, "yRot") : 0.0F, look ? (Float) Reach.get(packet, "xRot") : 0.0F,
                    (Boolean) Reach.get(packet, "onGround") || alwaysGround);
        } else if (name.startsWith("ServerboundPlayerCommandPacket")) {
            action(now, Reach.get(packet, "action").toString());
        } else if (name.startsWith("ServerboundPlayerInputPacket")) {
            input(now, Reach.get(packet, "input"));
        } else {
            throw new IllegalStateException("a packet the checks are not told of: " + name);
        }
    }

    private void action(long now, String action) {
        switch (action) {
            case "PRESS_SHIFT_KEY":
                player.clientEntityAction(now, ConnectionEvents.ACTION_START_SNEAKING);
                break;
            case "RELEASE_SHIFT_KEY":
                player.clientEntityAction(now, ConnectionEvents.ACTION_STOP_SNEAKING);
                break;
            case "START_SPRINTING":
                player.clientEntityAction(now, ConnectionEvents.ACTION_START_SPRINTING);
                break;
            case "STOP_SPRINTING":
                player.clientEntityAction(now, ConnectionEvents.ACTION_STOP_SPRINTING);
                break;
            default:
                throw new IllegalStateException(action);
        }
    }

    private void input(long now, Object input) throws ReflectiveOperationException {
        int keys = 0;
        for (int i = 0; i < KEYS.length; i++) {
            keys |= (Boolean) Reach.get(input, KEYS[i]) ? BITS[i] : 0;
        }
        player.clientInput(now, keys);
        boolean sneaks = (keys & InputKeys.SHIFT) != 0;
        if (protocol >= Protocols.V1_21_6 && sneaks != player.self().sneaking()) {
            player.clientEntityAction(now, sneaks ? ConnectionEvents.ACTION_START_SNEAKING
                    : ConnectionEvents.ACTION_STOP_SNEAKING);
        }
    }

    /** {@code ServerboundClientTickEndPacket}, 1.21.2+: the bridge gives the checks a tick for one that sent no move. */
    void tickEnd(long now) {
        if (Protocols.sendsTickEnd(protocol) && !moved) {
            player.clientFlying(now, false, 0.0D, 0.0D, 0.0D, false, 0.0F, 0.0F, player.self().onGround());
        }
        moved = false;
    }
}
