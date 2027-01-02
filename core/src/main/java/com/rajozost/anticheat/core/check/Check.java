package com.rajozost.anticheat.core.check;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The checks an owner sees: in the menu, config.yml, alerts, commands and {@code violations.log}. Each is made of
 * rules, and a rule of one or more signs of the same cheat ({@link RuleGroups}): the {@link CheckType}s, which judge on
 * their own and keep their IDs in traces, telemetry and the player history. Every one belongs to exactly one check.
 */
public enum Check {
    REACH("Reach", "Hits or clicks players from further away than vanilla can.",
            "Reach", "Misplace", "AntiFireball"),
    HITBOX("Hitbox", "Hits that only land because the target's hitbox was made bigger.", "Hitbox"),
    KILLAURA("KillAura", "Attacks in an order, at targets or with turns no real client makes (KillAura,"
            + " KnockbackDisplace, weapon swaps).", "KillAura", "KnockbackDisplace", "AutoToolB", "AutoToolC"),
    AUTOBLOCK("AutoBlock", "Blocks with the sword while hitting, or blocks as no hand can.", "AutoBlock", "BlockHit"),
    TRIGGERBOT("TriggerBot", "Clicks by itself when a player comes under the crosshair.", "TriggerBot"),
    AIM("Aim", "Rotations made by an aimbot or aim assist instead of a mouse.",
            "Aim", "KillAuraD"),
    WALL("Wall", "Hits through blocks, another player, a painting or an item frame.", "Wall"),
    AUTOCLICKER("AutoClicker", "Clicks too fast or too regular for a hand.", "AutoClicker"),
    VELOCITY("Velocity", "Times its jumps, hits or its connection to the knockback the server sent.",
            "Velocity", "KnockbackDelay"),
    HITTIMING("HitTiming", "Hits or resets its sprint with a timing no hand keeps (WTap,"
            + " HitSelect).", "WTap", "HitSelect"),
    CRITICALS("Criticals", "Critical hits without a real fall.", "Criticals"),
    CRYSTAL("Crystal", "Uses end crystals, respawn anchors or totems as no hand can (CrystalAura, AnchorAura,"
            + " AutoTotem).", "CrystalAura", "AnchorAura", "AutoTotem"),

    MOVEMENT("Movement", "Moves where vanilla physics cannot lead: Speed, Fly, Jump, Sprint, NoFall,"
            + " NoSlow, KeepSprint, less knockback, ladders and mounts.", "Prediction", "Jump", "GroundSpoof",
            "HorseJump", "Vehicle", "BadPacketsG"),
    PHASE("Phase", "Moves into or through blocks (Phase, NoClip, VClip).", "Phase"),
    INVENTORY_WALK("InventoryWalk", "Walks, turns or sprints with an inventory open.",
            "InventoryWalk"),

    TIMER("Timer", "The client runs faster or slower than 20 ticks per second, or saves ticks up (TickBase).",
            "Timer", "TickBase"),
    BACKTRACK("Backtrack", "Holds the server's packets back to hit targets where they were.",
            "Backtrack", "BlinkG"),
    BLINK("Blink", "Holds its own packets back while the game keeps running (Blink, FakeLag).",
            "Blink", "FakeLag"),
    PINGSPOOF("PingSpoof", "Fakes a ping or answers the server's probes wrongly.",
            "PingSpoof", "BadPacketsA", "BadPacketsB", "BadPacketsQ", "BadPacketsY"),

    SCAFFOLD("Scaffold", "Places blocks it cannot see, reach or place that fast (Scaffold, Tower,"
            + " FastPlace).", "Scaffold", "FastPlace"),
    BLOCKBREAK("BlockBreak", "Digs or uses blocks too fast, too many at once, through walls or as a bot (FastBreak,"
            + " Nuker, AutoTool, AutoMine), or finds ores nobody can see (XRay).", "FastBreak", "Nuker", "Interact",
            "AutoTool", "AutoMine", "XRay"),
    AUTOITEM("AutoItem", "Uses items and inventories faster than a human (ChestStealer, AutoPot, Refill,"
            + " AutoFish).", "ChestStealer", "Refill", "AutoPot", "FastBow", "AutoFish", "AutoToolD"),
    BADPACKETS("BadPackets", "Sends packets, or an order of packets, a vanilla client never sends.",
            "BadPackets", "PacketOrder", "VehicleC"),
    CRASHER("Crasher", "Sends packets that only exist to lag or crash the server.", "Crasher"),
    CLIENT("Client", "Joined with a forbidden or disguised client.", "Client");

    private static final Check[] OF = new Check[CheckType.values().length];
    private static final String[] KEY = new String[OF.length];
    private static final String[] LABEL = new String[OF.length];

    static {
        CheckType[] types = CheckType.values();
        // A rule named on its own wins over its family.
        for (CheckType type : types) {
            Check check = null;
            for (Check c : values()) {
                if (c.sources.contains(type.id())) {
                    check = c;
                    break;
                }
                if (c.sources.contains(type.family())) {
                    check = c;
                }
            }
            if (check == null) {
                throw new IllegalStateException(type.id() + " belongs to no check: add its family to Check");
            }
            int i = type.ordinal();
            OF[i] = check;
            KEY[i] = type.family().equals(check.label) ? type.id().substring(type.family().length()) : type.id();
            check.signs.add(type);
        }
        for (Check c : values()) {
            c.signs.sort(Comparator.comparing((CheckType t) -> !t.family().equals(c.label)).thenComparing(CheckType::id));
            for (CheckType type : c.signs) {
                CheckType lead = RuleGroups.lead(type);
                if (OF[lead.ordinal()] != c) {
                    throw new IllegalStateException(type.id() + " and " + lead.id() + " are in two checks");
                }
                LABEL[type.ordinal()] = c.label + " (" + KEY[lead.ordinal()] + ")";
                if (lead == type) {
                    c.rules.add(type);
                }
            }
        }
    }

    private final String label;
    private final String text;
    /** The {@link CheckType} families and single IDs this check is made of. */
    private final List<String> sources;
    private final List<CheckType> rules = new ArrayList<>();
    private final List<CheckType> signs = new ArrayList<>();

    Check(String label, String text, String... sources) {
        this.label = label;
        this.text = text;
        this.sources = java.util.Arrays.asList(sources);
    }

    /** The name an owner sees and config.yml uses, such as {@code Reach}. */
    public String label() {
        return label;
    }

    /** What the check catches, one or two sentences. */
    public String text() {
        return text;
    }

    /** The check's rules: its own family by letter, then those from others. */
    public List<CheckType> rules() {
        return Collections.unmodifiableList(rules);
    }

    /** Everything that judges for the check: its rules and their further signs ({@link RuleGroups}), in order. */
    public List<CheckType> signs() {
        return Collections.unmodifiableList(signs);
    }

    public static Check of(CheckType rule) {
        return OF[rule.ordinal()];
    }

    /**
     * The name inside its check of the rule {@code type} is a sign of: its letter ({@code A}), or its ID if it came from
     * another family.
     */
    public static String rule(CheckType type) {
        return KEY[RuleGroups.lead(type).ordinal()];
    }

    /** {@link #rule} for the type itself: what config.yml calls its own section. */
    public static String key(CheckType type) {
        return KEY[type.ordinal()];
    }

    /** {@code Reach (A)} or {@code Reach (MisplaceA)}, the rule's name for each of its signs. No allocation. */
    public static String label(CheckType rule) {
        return LABEL[rule.ordinal()];
    }

    /** {@link #label(CheckType)} and, for a further sign of the rule, which one: {@code Wall (A), sign WallC}. */
    public static String labelAndSign(CheckType type) {
        return RuleGroups.isLead(type) ? label(type) : label(type) + ", sign " + type.id();
    }

    /** {@link #labelAndSign} for a stored rule ID; an ID that no longer exists is returned as it is. */
    public static String labelAndSign(String id) {
        CheckType type = CheckType.byId(id);
        return type == null ? id : labelAndSign(type);
    }

    /** {@link #label(CheckType)} for a stored rule ID; an ID that no longer exists is returned as it is. */
    public static String labelOf(String id) {
        CheckType type = CheckType.byId(id);
        return type == null ? id : label(type);
    }

    /** Case-insensitive lookup by {@link #label()}; null if unknown. */
    public static Check byName(String name) {
        for (Check c : values()) {
            if (c.label.equalsIgnoreCase(name)) {
                return c;
            }
        }
        return null;
    }

    /**
     * The rule a person means: {@code ReachA}, {@code Reach(A)}, {@code Reach (A)} or {@code Reach.A}; also one sign
     * of a rule by its own ID or letter. Null if none.
     */
    public static CheckType parseRule(String text) {
        String wanted = squash(text);
        for (CheckType type : CheckType.values()) {
            if (squash(type.id()).equals(wanted) || squash(of(type).label + key(type)).equals(wanted)) {
                return type;
            }
        }
        return RenamedRules.byFormerId(wanted);
    }

    private static String squash(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetterOrDigit(s.charAt(i))) {
                b.append(s.charAt(i));
            }
        }
        return b.toString().toLowerCase(Locale.ROOT);
    }
}
