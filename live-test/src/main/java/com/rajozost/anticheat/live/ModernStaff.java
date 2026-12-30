package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

/** A 1.21.11 operator that stands still, runs commands and clicks in the menu they open. */
public final class ModernStaff implements ModernClient.Script {

    private static final int S_CONTAINER_SET_CONTENT = 0x12;
    private static final int S_OPEN_SCREEN = 0x39;
    private static final int C_CHAT_COMMAND = 0x06;
    private static final int C_CONTAINER_CLICK = 0x11;
    private static final int MOST_TEXT = 4096;

    /** Bodies by packet id, for the client's next tick. */
    private final Queue<Object[]> next = new ConcurrentLinkedQueue<>();
    private final List<String> chat = new CopyOnWriteArrayList<>();
    private volatile int window;
    private volatile int state;
    private volatile int opened;
    private volatile String title = "";

    /** {@code command} without its slash. */
    public void command(String command) {
        next.add(new Object[]{C_CHAT_COMMAND, new Buf().writeString(command)});
    }

    /** A left click in the open window, on a cursor that holds nothing. */
    public void click(int slot) {
        next.add(new Object[]{C_CONTAINER_CLICK, new Buf().writeVarInt(window).writeVarInt(state).writeShort(slot)
                .writeByte(0).writeVarInt(0).writeVarInt(0).writeBoolean(false)});
    }

    /** Windows the server opened. */
    public int opened() {
        return opened;
    }

    /** The last window's title, as it was on the wire. */
    public String title() {
        return title;
    }

    /** Whether one text with all of {@code parts} reached the player. */
    public boolean heard(String... parts) {
        return chat.stream().anyMatch(line -> {
            for (String part : parts) {
                if (!line.contains(part)) {
                    return false;
                }
            }
            return true;
        });
    }

    @Override
    public void packet(int id, Buf in) {
        if (id == S_OPEN_SCREEN) {
            window = in.readVarInt();
            title = text(in);
            opened++;
        } else if (id == S_CONTAINER_SET_CONTENT) {
            if (in.readVarInt() == window) {
                state = in.readVarInt();
            }
        } else if (in.readable() < MOST_TEXT) {
            String text = text(in);
            if (text.contains("Cryon")) {
                chat.add(text);
            }
        }
    }

    private static String text(Buf in) {
        return new String(in.array(), in.readerIndex(), in.readable(), StandardCharsets.UTF_8);
    }

    @Override
    public void tick(int tick, Connection out) throws IOException {
        for (Object[] p = next.poll(); p != null; p = next.poll()) {
            out.send((Integer) p[0], (Buf) p[1]);
        }
    }

    @Override
    public float yaw(int tick, float now) {
        return now;
    }
}
