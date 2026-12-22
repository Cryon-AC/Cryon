package com.rajozost.anticheat.core.check.crasher;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Supplier;

/**
 * CrasherA-F: packets that only exist to lag or crash the server. Each method answers whether the packet failed, so
 * the platform can drop it before the server handles it (per-check {@code mitigate}). See
 * {@code docs/checks/crasher.md}.
 *
 * <ul>
 *   <li><b>CrasherA</b> (flood): every client packet takes a token from a bucket of {@value #FLOOD_BURST} that refills
 *       at {@value #FLOOD_RATE} per second (+ {@code margin}). A 1.8.9 client sends at most ~150 a second (traces: legit
 *       maximum 148 in any second); after a stall of its uplink it delivers what it held at once, which the burst
 *       covers up to a ~30 s stall (the server's read timeout). A packet with no token fails.</li>
 *   <li><b>CrasherB</b> (window click): a mode, button or slot {@code GuiContainer} never sends. Modes 0/1/4 use
 *       buttons 0-1, mode 2 a hotbar index 0-8, mode 5 the drag stages 0-2/4-6/8-10, mode 6 button 0; mode 3 (pick
 *       block) any mouse button 0-15. Slots are 0-89 (a double chest with the inventory), -999 outside the window
 *       (modes 0, 3, 4 and 5 only) or -1 inside it on no slot (modes 0 and 1 with button 0-1: a cursor stack released
 *       there, which the 1.8.8 server ignores), and below the open window's size (45 for the inventory, the {@code S2D}'s slots + 36
 *       for others). An out-of-range button in mode 2 or a slot beyond the window throws on the 1.8.8 main thread,
 *       which is how click crashers lag it. Not judged in creative (the creative inventory clicks on its own terms). Exact.</li>
 *   <li><b>CrasherC</b> (books, signs, plugin messages): book edits ({@code MC|BEdit}/{@code MC|BSign}) and sign
 *       updates are sent once per closed editor, which needs a right click (4 ticks apart): more than
 *       {@value #EDIT_BURST} in a burst refilling {@value #EDIT_RATE} a second fail; other plugin messages refill
 *       {@value #PAYLOAD_RATE} a second from {@value #PAYLOAD_BURST} (anvil renames send one per key). A book with more
 *       than 50 pages, a page over 256 characters or a title over 16 also fails ({@code GuiScreenBook} limits).</li>
 *   <li><b>CrasherE</b> (chat, commands, tab completion): a {@code C01} chat message or command is sent once per
 *       Enter in {@code GuiChat} (which closes it, so the next needs the chat key again) or per click on a chat or book
 *       component that runs a command; more than {@value #CHAT_BURST} in a burst refilling {@value #CHAT_RATE} a
 *       second fail. A {@code C14} tab completion is sent once per Tab key event while no completion is shown, so
 *       holding Tab sends at the system's key repeat rate (at most about 30 a second): more than {@value #TAB_BURST}
 *       refilling {@value #TAB_RATE} a second fail. Spigot 1.8.8 limits chat (not commands, not tab completion) itself;
 *       every command and tab completion runs on the main thread.</li>
 *   <li><b>CrasherD</b> (numbers): a position or rotation that is NaN or infinite, or a position beyond the world
 *       border's 30,000,000 blocks (y beyond +-{@value #MAX_Y}). Exact.</li>
 *   <li><b>CrasherF</b> (packets outside their screen): a {@code C10} creative inventory action while the client cannot
 *       be in creative ({@code PlayerControllerMP.sendSlotPacket} and {@code sendPacketDropItem} send it only when
 *       {@code isCreative()}, from the creative inventory, a creative pick-block or drop), and a {@code C14} tab
 *       completion longer than {@value #TAB_TEXT_LIMIT} characters outside creative from a 1.7-1.10 client
 *       ({@code GuiChat}'s field holds {@value #TAB_TEXT_LIMIT} and the request carries the text up to the cursor;
 *       only a command block, edited in creative, holds more). Exact.</li>
 * </ul>
 * A failure weighs 2 (threshold 2.5: the second is confirmed); a flood reports at most once a second with the number of
 * packets that failed in it, so a crasher cannot flood the alert log either. O(1) per packet, no allocation unless
 * it reports.
 */
public final class CrasherChecks {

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

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck flood = new SubCheck(CheckType.CRASHER_A);
    private final SubCheck click = new SubCheck(CheckType.CRASHER_B);
    private final SubCheck payload = new SubCheck(CheckType.CRASHER_C);
    private final SubCheck numbers = new SubCheck(CheckType.CRASHER_D);
    private final SubCheck chat = new SubCheck(CheckType.CRASHER_E);
    private final SubCheck screen = new SubCheck(CheckType.CRASHER_F);

    private final Bucket packets = new Bucket(FLOOD_BURST);
    private final Bucket edits = new Bucket(EDIT_BURST);
    private final Bucket payloads = new Bucket(PAYLOAD_BURST);
    private final Bucket chats = new Bucket(CHAT_BURST);
    private final Bucket tabs = new Bucket(TAB_BURST);

    private long packetCount;
    private long clicksJudged;
    private long payloadsJudged;
    private long chatsJudged;
    private long screenJudged;
    private long droppedFlood;
    private long droppedOther;

    public CrasherChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    /** CrasherA: one client packet arrived. True if it failed (no token left). */
    public boolean onPacket(PlayerContext player, long nanos) {
        packetCount++;
        CheckSettings s = config.get().get(CheckType.CRASHER_A);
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
        CheckSettings s = config.get().get(CheckType.CRASHER_B);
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

    /** CrasherC: a book edit, sign update or other plugin message ({@link #PAYLOAD_BOOK} ...). */
    public boolean onPayload(PlayerContext player, long nanos, int kind) {
        CheckSettings s = config.get().get(CheckType.CRASHER_C);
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
        CheckSettings s = config.get().get(CheckType.CRASHER_C);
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
        CheckSettings s = config.get().get(CheckType.CRASHER_C);
        if (!s.enabled) {
            return false;
        }
        droppedOther++;
        payload.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, "book edit that cannot be read as an item");
        return true;
    }

    /** CrasherE: a chat message, command or tab completion ({@link #CHAT_MESSAGE} ...). True if it failed. */
    public boolean onChat(PlayerContext player, long nanos, int kind) {
        CheckSettings s = config.get().get(CheckType.CRASHER_E);
        if (!s.enabled) {
            return false;
        }
        chatsJudged++;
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
        CheckSettings s = config.get().get(CheckType.CRASHER_F);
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
        CheckSettings s = config.get().get(CheckType.CRASHER_F);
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
     * CrasherA/B: packets dropped before the session existed (between the server's PLAY handler and
     * {@code PlayerJoinEvent}, where the platform judges without a session): {@code flood} beyond the
     * {@link #BEFORE_JOIN_PACKETS} a client sends there, {@code invalid} clicks, book edits and sign updates the client
     * cannot send before it is in the world. Reported once, when the session sees its first packet.
     */
    public void onBeforeJoin(PlayerContext player, int flood, int invalid) {
        if (flood > 0) {
            CheckSettings s = config.get().get(CheckType.CRASHER_A);
            if (s.enabled) {
                droppedFlood += flood;
                this.flood.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, flood
                        + " packets before the join beyond " + BEFORE_JOIN_PACKETS);
            }
        }
        if (invalid > 0) {
            CheckSettings s = config.get().get(CheckType.CRASHER_B);
            if (s.enabled) {
                droppedOther += invalid;
                click.fail(player, s, sink, SubCheck.FULL_WEIGHT_AT, invalid
                        + " window clicks, book edits or sign updates before the join (the 1.8.9 client never sends them)");
            }
        }
    }

    /** Whether CrasherD is on: a flying packet {@link #onFlying} keeps out of the models is then the server's to cancel. */
    public boolean numbersOn() {
        return config.get().get(CheckType.CRASHER_D).enabled;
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
        CheckSettings s = config.get().get(CheckType.CRASHER_D);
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
            if (last != Long.MIN_VALUE && nanos > last) {
                tokens = Math.min(capacity, tokens + (nanos - last) * rate / SECOND);
            }
            last = Math.max(last, nanos);
            if (tokens >= 1.0D) {
                tokens -= 1.0D;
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

    public static boolean judges(CheckType type) {
        return type.family().equals("Crasher");
    }

    private SubCheck sub(CheckType type) {
        switch (type) {
            case CRASHER_A:
                return flood;
            case CRASHER_B:
                return click;
            case CRASHER_C:
                return payload;
            case CRASHER_D:
                return numbers;
            case CRASHER_E:
                return chat;
            case CRASHER_F:
                return screen;
            default:
                throw new IllegalArgumentException(type.id() + " is not a Crasher check");
        }
    }

    public double buffer(CheckType type) {
        return sub(type).buffer();
    }

    public int violations(CheckType type) {
        return sub(type).violations();
    }

    public long failures(CheckType type) {
        return sub(type).failures();
    }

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

    /** CrasherE: chat messages, commands and tab completions counted. */
    public long chatsJudged() {
        return chatsJudged;
    }

    /** CrasherF: creative actions outside creative and tab completions judged. */
    public long screenJudged() {
        return screenJudged;
    }

    /** Packets that failed CrasherA / B-F (dropped when the check's mitigation is on). */
    public long failedFlood() {
        return droppedFlood;
    }

    public long failedOther() {
        return droppedOther;
    }
}
