package com.rajozost.anticheat.core.check.crasher;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Supplier;

/**
 * CrasherA-F: packets that only exist to lag or crash the server. Each method answers whether the packet failed, so the
 * platform can drop it first (per-check {@code mitigate}). Limits and their sources: {@code docs/checks/crasher.md}.
 * <ul>
 *   <li>A: more than {@value #FLOOD_RATE} packets a second after a burst of {@value #FLOOD_BURST}</li>
 *   <li>B: a window click with a mode, button or slot no screen sends</li>
 *   <li>C: books, signs and plugin messages too often, or a book over the editor's limits</li>
 *   <li>D: a position or rotation that is not finite, or beyond the world</li>
 *   <li>E: chat, commands or tab completions faster than keys give</li>
 *   <li>F: creative packets outside creative, a tab completion longer than the chat field</li>
 * </ul>
 */
public final class CrasherChecks extends CheckFamily {

    static final double FLOOD_RATE = 200.0D;
    static final double FLOOD_BURST = 2000.0D;
    static final double EDIT_RATE = 5.0D;
    static final double EDIT_BURST = 6.0D;
    static final double PAYLOAD_RATE = 20.0D;
    static final double PAYLOAD_BURST = 64.0D;
    static final double CHAT_RATE = 5.0D;
    static final double CHAT_BURST = 20.0D;
    static final double TAB_RATE = 40.0D;
    static final double TAB_BURST = 60.0D;
    /** Slot of a click inside the window on no slot ({@code GuiContainer.mouseReleased}). */
    static final int NO_SLOT = -1;
    static final int MAX_PAGES = 50;
    static final int MAX_PAGE_LENGTH = 256;
    static final int MAX_TITLE_LENGTH = 16;
    static final double MAX_XZ = 3.0E7D;
    static final double MAX_Y = 1.0E6D;
    static final int MAX_SLOT = 89;
    /** CrasherF: characters {@code GuiChat}'s field holds on 1.7-1.10 clients (1.11 raised it to 256). */
    static final int TAB_TEXT_LIMIT = 100;
    /**
     * CrasherG: unpacked item-data bytes a connection may send a second in block places, window clicks and creative
     * actions, refilled steadily ({@link #BYTE_BURST} at once). A full 1.8.9 written book is about 39 KB unpacked at
     * its largest (50 pages of 256 three-byte characters, measured), so the burst holds several and the rate lets a
     * hand place or hold one now and then; a stream of large items a second runs the budget out. Each {@code margin}
     * raises the rate by a kilobyte a second.
     */
    static final double BYTE_RATE = 131_072.0D;
    static final double BYTE_BURST = 524_288.0D;
    /**
     * Packets a connection may send before its session exists (before {@code PlayerJoinEvent}). A 1.8.9 client sends a
     * handful there (settings, brand, a Forge handshake of a few dozen, a keep-alive a second in the terrain screen).
     */
    public static final int BEFORE_JOIN_PACKETS = 256;
    /** Chat messages and commands before the join (CrasherE's burst). */
    public static final int BEFORE_JOIN_CHATS = 20;
    /** Tab completions before the join (CrasherE's burst). */
    public static final int BEFORE_JOIN_TABS = 60;

    /** {@link #onWindowClick}: the player's own inventory (window 0) has 45 slots ({@code ContainerPlayer}). */
    public static final int PLAYER_WINDOW_SLOTS = 45;
    /** {@link #onWindowClick}: a window whose size is not known (only the 0-89 range is judged). */
    public static final int ANY_WINDOW = MAX_SLOT + 1;

    public static final int PAYLOAD_OTHER = 0;
    public static final int PAYLOAD_BOOK = 1;
    public static final int PAYLOAD_SIGN = 2;

    /** {@link #onChat}: a {@code C01} that does not start with '/'. */
    public static final int CHAT_MESSAGE = 0;
    /** {@link #onChat}: a {@code C01} command. */
    public static final int CHAT_COMMAND = 1;
    /** {@link #onChat}: a {@code C14} tab completion. */
    public static final int CHAT_TAB = 2;

    private static final long SECOND = 1_000_000_000L;

    private final SubCheck flood = sub(CheckType.CRASHER_A);
    private final SubCheck click = sub(CheckType.CRASHER_B);
    private final SubCheck payload = sub(CheckType.CRASHER_C);
    private final SubCheck numbers = sub(CheckType.CRASHER_D);
    private final SubCheck chat = sub(CheckType.CRASHER_E);
    private final SubCheck screen = sub(CheckType.CRASHER_F);
    private final SubCheck itemSize = sub(CheckType.CRASHER_G);

    private final Bucket packets = new Bucket(FLOOD_BURST);
    private final Bucket edits = new Bucket(EDIT_BURST);
    private final Bucket payloads = new Bucket(PAYLOAD_BURST);
    private final Bucket chats = new Bucket(CHAT_BURST);
    private final Bucket tabs = new Bucket(TAB_BURST);
    private final Bucket itemBytes = new Bucket(BYTE_BURST);

    private long packetCount;
    private long clicksJudged;
    private long payloadsJudged;
    private long screenJudged;
    private long itemBytesJudged;
    private long droppedFlood;
    private long droppedOther;

    public CrasherChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.CRASHER_A, CheckType.CRASHER_B, CheckType.CRASHER_C, CheckType.CRASHER_D,
                CheckType.CRASHER_E, CheckType.CRASHER_F, CheckType.CRASHER_G);
    }

    /** CrasherA: one client packet arrived. True if it failed (no token left). */
    public boolean onPacket(PlayerContext player, long nanos) {
        packetCount++;
        CheckSettings s = settings(CheckType.CRASHER_A);
        if (!s.enabled) {
            return false;
        }
        if (packets.take(nanos, FLOOD_RATE + s.margin)) {
            return false;
        }
        droppedFlood++;
        if (packets.report(nanos)) {
            flood.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, String.format(
                    "more than %.0f packets a second beyond a burst of %.0f (%d failed in the last second)",
                    FLOOD_RATE + s.margin, FLOOD_BURST, packets.takeFailed()));
        }
        return true;
    }

    /** CrasherB: a window click; {@code mode} is the 1.8 mode (0-6), anything else is invalid. */
    public boolean onWindowClick(PlayerContext player, int slot, int button, int mode, boolean creative) {
        return onWindowClick(player, slot, button, mode, creative, ANY_WINDOW);
    }

    /**
     * CrasherB: a window click on a window with {@code windowSlots} slots on the server ({@link #windowSlots},
     * {@link #PLAYER_WINDOW_SLOTS}, or {@link #ANY_WINDOW} when its size is not known). A slot at or beyond the window's
     * size throws {@code IndexOutOfBoundsException} in {@code Container.getSlot} on the 1.8.8 main thread (every mode
     * looks the slot up); the client only sends slot numbers of its own container, which the same {@code S2D} built.
     */
    public boolean onWindowClick(PlayerContext player, int slot, int button, int mode, boolean creative,
                                 int windowSlots) {
        CheckSettings s = settings(CheckType.CRASHER_B);
        if (!s.enabled || creative) {
            return false;
        }
        clicksJudged++;
        if (validClick(slot, button, mode, windowSlots)) {
            click.pass(s);
            return false;
        }
        droppedOther++;
        click.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, "window click mode " + mode + ", button " + button
                + ", slot " + slot + (windowSlots < ANY_WINDOW ? " of " + windowSlots : "")
                + " (the 1.8.9 client never sends it)");
        return true;
    }

    /** CrasherB without a window size: whether the 1.8.9 client can send this click at all. */
    public static boolean validClick(int slot, int button, int mode) {
        return validClick(slot, button, mode, ANY_WINDOW);
    }

    static boolean validClick(int slot, int button, int mode, int windowSlots) {
        boolean outside = slot == -999;
        if (slot == NO_SLOT) {
            // GuiContainer.mouseReleased with a stack on the cursor over the window but no slot (left/right, shift).
            return (mode == 0 || mode == 1) && (button == 0 || button == 1);
        }
        if (!outside && (slot < 0 || slot > MAX_SLOT || slot >= windowSlots)) {
            return false;
        }
        switch (mode) {
            case 0:
            case 4:
                return button == 0 || button == 1;
            case 1:
                return !outside && (button == 0 || button == 1);
            case 2:
                return !outside && button >= 0 && button <= 8;
            case 3:
                // GuiContainer.mouseClicked sends a pick-block click before it looks at the slot: also at -999.
                return button >= 0 && button <= 15;
            case 5:
                // GuiContainer.mouseReleased: start (stage 0) and end (stage 2) at -999, each added slot (stage 1) on
                // its slot. The 1.8.8 server looks the slot of stage 1 up (Container.getSlot): at -999 it throws.
                return button >= 0 && button <= 10 && button % 4 != 3 && outside != (button % 4 == 1);
            case 6:
                return !outside && button == 0;
            default:
                return false;
        }
    }

    /**
     * CrasherB: the slots of the server's container for an {@code S2D} of {@code type} that names {@code count} slots
     * (1.8.8 {@code EntityPlayer}): the window's own slots plus the 36 of the player's inventory. Crafting tables,
     * enchanting tables and anvils are opened with a count of 0 ({@code openTileEntity}); their containers have 10, 2 and
     * 3 slots of their own. Never smaller than the client's container for the same packet.
     */
    public static int windowSlots(String type, int count) {
        int own = Math.max(0, count);
        if ("minecraft:crafting_table".equals(type)) {
            own = Math.max(own, 10);
        } else if ("minecraft:enchanting_table".equals(type)) {
            own = Math.max(own, 2);
        } else if ("minecraft:anvil".equals(type)) {
            own = Math.max(own, 3);
        }
        return Math.min(ANY_WINDOW, own + 36);
    }

    /** Slots of a chest window (9 in a row) for an {@code S2D} of {@code type}, or 0 for any other window. */
    public static int chestSlots(String type, int count) {
        boolean chest = "minecraft:chest".equals(type) || "minecraft:container".equals(type);
        return chest && count > 0 && count <= 54 && count % 9 == 0 ? count : 0;
    }

    /** CrasherC: a book edit, sign update or other plugin message ({@link #PAYLOAD_BOOK} ...). */
    public boolean onPayload(PlayerContext player, long nanos, int kind) {
        CheckSettings s = settings(CheckType.CRASHER_C);
        if (!s.enabled) {
            return false;
        }
        payloadsJudged++;
        boolean edit = kind != PAYLOAD_OTHER;
        Bucket bucket = edit ? edits : payloads;
        if (bucket.take(nanos, (edit ? EDIT_RATE : PAYLOAD_RATE) + s.margin)) {
            payload.pass(s);
            return false;
        }
        droppedOther++;
        if (bucket.report(nanos)) {
            payload.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, String.format("%s spam: %d over %.0f a second",
                    kind == PAYLOAD_BOOK ? "book edit" : kind == PAYLOAD_SIGN ? "sign update" : "plugin message",
                    bucket.takeFailed(), (edit ? EDIT_RATE : PAYLOAD_RATE) + s.margin));
        }
        return true;
    }

    /** CrasherC: the content of a book edit. */
    public boolean onBook(PlayerContext player, int pages, int longestPage, int titleLength) {
        CheckSettings s = settings(CheckType.CRASHER_C);
        if (!s.enabled) {
            return false;
        }
        if (pages <= MAX_PAGES && longestPage <= MAX_PAGE_LENGTH && titleLength <= MAX_TITLE_LENGTH) {
            return false;
        }
        droppedOther++;
        payload.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, String.format("book with %d pages, longest %d"
                + " characters, title %d (the book editor allows 50, 256, 16)", pages, longestPage, titleLength));
        return true;
    }

    /**
     * CrasherC: a book edit whose item PacketEvents could not read. The 1.8.9 client writes the book with the same
     * serializer the server reads it with, so a legit edit is always readable; one that is not was made by hand, and
     * the server's reader is not stricter everywhere (it accepts one more level of NBT nesting than PacketEvents),
     * so it may still take a book that was never judged.
     */
    public boolean onUnreadableBook(PlayerContext player) {
        CheckSettings s = settings(CheckType.CRASHER_C);
        if (!s.enabled) {
            return false;
        }
        droppedOther++;
        payload.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, "book edit that cannot be read as an item");
        return true;
    }

    /** CrasherE: a chat message, command or tab completion ({@link #CHAT_MESSAGE} ...). True if it failed. */
    public boolean onChat(PlayerContext player, long nanos, int kind) {
        CheckSettings s = settings(CheckType.CRASHER_E);
        if (!s.enabled) {
            return false;
        }
        boolean tab = kind == CHAT_TAB;
        Bucket bucket = tab ? tabs : chats;
        double rate = (tab ? TAB_RATE : CHAT_RATE) + s.margin;
        if (bucket.take(nanos, rate)) {
            // No decay per message (as CrasherA): the tokens a flood earns back would cancel its own failures.
            return false;
        }
        droppedOther++;
        if (bucket.report(nanos)) {
            chat.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, String.format("%s flood: %d over %.0f a second beyond a"
                    + " burst of %.0f", tab ? "tab-complete" : kind == CHAT_COMMAND ? "command" : "chat",
                    bucket.takeFailed(), rate, tab ? TAB_BURST : CHAT_BURST));
        }
        return true;
    }

    /**
     * CrasherF: a {@code C10} creative inventory action. {@code creative}: the client may be in creative (or its game
     * mode is not known yet). True if it failed. The 1.8.8 server ignores the action outside creative, but only after
     * it decoded the item's NBT, which is what item crashers send it for.
     */
    public boolean onCreativeAction(PlayerContext player, boolean creative) {
        CheckSettings s = settings(CheckType.CRASHER_F);
        if (!s.enabled || creative) {
            return false;
        }
        screenJudged++;
        droppedOther++;
        screen.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT,
                "creative inventory action (C10) outside creative (the 1.8.9 client never sends it)");
        return true;
    }

    /**
     * CrasherF: a {@code C14} tab completion of {@code length} characters. {@code exempt}: the client may be in creative
     * (a command block's field) or its version is not known yet. Judged for 1.7-1.10 clients only. True if it failed.
     */
    public boolean onTabText(PlayerContext player, int length, boolean exempt) {
        CheckSettings s = settings(CheckType.CRASHER_F);
        int protocol = player.protocol();
        if (!s.enabled || exempt || protocol < 0 || protocol >= Protocols.V1_11) {
            return false;
        }
        screenJudged++;
        if (length <= TAB_TEXT_LIMIT + (int) s.margin) {
            screen.pass(s);
            return false;
        }
        droppedOther++;
        screen.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, "tab completion of " + length
                + " characters (the chat field holds " + TAB_TEXT_LIMIT + ")");
        return true;
    }

    /**
     * CrasherG: the unpacked byte size of an item-carrying client packet (block place, window click or creative
     * action). The server reads the item's NBT on its main thread, and Cryon reads it on the network thread. A token
     * budget of bytes, {@link #BYTE_BURST} at once and {@link #BYTE_RATE} a second, well above a hand placing or holding
     * a full written book. True once the budget is spent; alert only ({@code noMitigation}).
     */
    public boolean onItemBytes(PlayerContext player, long nanos, int bytes) {
        CheckSettings s = settings(CheckType.CRASHER_G);
        if (!s.enabled || bytes <= 0) {
            return false;
        }
        itemBytesJudged++;
        double rate = BYTE_RATE + s.margin * 1024.0D;
        if (itemBytes.take(nanos, rate, bytes)) {
            return false;
        }
        if (itemBytes.report(nanos)) {
            itemSize.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, String.format(
                    "item data over the budget: this packet %d bytes, %d packets over %.0f KB a second (burst %.0f KB)",
                    bytes, itemBytes.takeFailed(), rate / 1024.0D, BYTE_BURST / 1024.0D));
        }
        return true;
    }

    /**
     * CrasherA/B: packets dropped before the session existed (between the server's PLAY handler and
     * {@code PlayerJoinEvent}, where the platform judges without a session): {@code flood} beyond the
     * {@link #BEFORE_JOIN_PACKETS} a client sends there, {@code invalid} clicks, book edits and sign updates the client
     * cannot send before it is in the world. Reported once, when the session sees its first packet.
     */
    public void onBeforeJoin(PlayerContext player, int flood, int invalid) {
        if (flood > 0) {
            CheckSettings s = settings(CheckType.CRASHER_A);
            if (s.enabled) {
                droppedFlood += flood;
                this.flood.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, flood
                        + " packets before the join beyond " + BEFORE_JOIN_PACKETS);
            }
        }
        if (invalid > 0) {
            CheckSettings s = settings(CheckType.CRASHER_B);
            if (s.enabled) {
                droppedOther += invalid;
                click.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, invalid
                        + " window clicks, book edits or sign updates before the join (the 1.8.9 client never sends them)");
            }
        }
    }

    /** Whether CrasherD is on: a flying packet {@link #onFlying} keeps out of the models is then the server's to cancel. */
    public boolean numbersOn() {
        return settings(CheckType.CRASHER_D).enabled;
    }

    /** CrasherD's rule alone: a position or rotation that is not finite, or a position outside the world. */
    public static boolean invalidNumbers(boolean hasPos, double x, double y, double z, boolean hasLook, float yaw,
                                         float pitch) {
        return hasPos && !(Math.abs(x) <= MAX_XZ && Math.abs(z) <= MAX_XZ && Math.abs(y) <= MAX_Y)
                || hasLook && !(Float.isFinite(yaw) && Float.isFinite(pitch));
    }

    /**
     * CrasherD: the numbers of a flying packet. True if one is not finite or outside the world, also with CrasherD off:
     * such a packet never reaches the checks' models (a NaN rotation would stay in every rotation-based check).
     */
    public boolean onFlying(PlayerContext player, boolean hasPos, double x, double y, double z, boolean hasLook,
                            float yaw, float pitch) {
        if (!invalidNumbers(hasPos, x, y, z, hasLook, yaw, pitch)) {
            return false;
        }
        CheckSettings s = settings(CheckType.CRASHER_D);
        if (!s.enabled) {
            return true;
        }
        droppedOther++;
        numbers.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, hasPos ? String.format(
                "position %s/%s/%s, rotation %s/%s", x, y, z, yaw, pitch) : "rotation " + yaw + "/" + pitch);
        return true;
    }

    /** Token bucket; also counts failures per second so a flood reports once a second. */
    private static final class Bucket {
        private final double capacity;
        private double tokens;
        private long last = Long.MIN_VALUE;
        private long reportedAt = Long.MIN_VALUE;
        private int failed;

        Bucket(double capacity) {
            this.capacity = capacity;
            this.tokens = capacity;
        }

        boolean take(long nanos, double rate) {
            return take(nanos, rate, 1.0D);
        }

        /** Refills by {@code rate} per second and takes {@code cost} tokens; false (a failure) if too few are left. */
        boolean take(long nanos, double rate, double cost) {
            if (last != Long.MIN_VALUE && nanos > last) {
                tokens = Math.min(capacity, tokens + (nanos - last) * rate / SECOND);
            }
            last = Math.max(last, nanos);
            if (tokens >= cost) {
                tokens -= cost;
                return true;
            }
            failed++;
            return false;
        }

        boolean report(long nanos) {
            if (reportedAt != Long.MIN_VALUE && nanos - reportedAt < SECOND) {
                return false;
            }
            reportedAt = nanos;
            return true;
        }

        int takeFailed() {
            int f = failed;
            failed = 0;
            return f;
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    /** Client packets counted by CrasherA. */
    public long packets() {
        return packetCount;
    }

    public long clicksJudged() {
        return clicksJudged;
    }

    public long payloadsJudged() {
        return payloadsJudged;
    }

    /** CrasherF: creative actions outside creative and tab completions judged. */
    public long screenJudged() {
        return screenJudged;
    }

    /** CrasherG: item-carrying packets whose byte size was counted against the budget. */
    public long itemBytesJudged() {
        return itemBytesJudged;
    }

    /** Packets that failed CrasherA / B-F (dropped when the check's mitigation is on). */
    public long failedFlood() {
        return droppedFlood;
    }

    public long failedOther() {
        return droppedOther;
    }
}
