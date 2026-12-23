package com.rajozost.anticheat.core.check.crystalaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.TickGrid;

import java.util.function.Supplier;

/**
 * CrystalAuraA: end crystals placed, broken or aimed at by a module (1.9+ clients), whatever its delays are. One
 * {@link Evidence} of five kinds:
 *
 * <ul>
 *   <li><b>Hits</b> follow the crystal ({@link SightTest}). An episode starts with the player's click that places a
 *       crystal; the sight is the tick the crystal appears in; the next click is the player's next left click, on the
 *       crystal, on the block below or on nothing.</li>
 *   <li><b>Places</b> follow the explosion ({@link SightTest}). It starts with the hit that breaks a crystal; the sight
 *       is the tick the crystal is gone in; the next click is the player's next right click, on whatever it hits.</li>
 *   <li><b>Both</b> together: an aura does both, and is known in half the time.</li>
 *   <li><b>Pace</b>: the next crystal is hit exactly as many ticks after the last one, whenever there is one to hit
 *       ({@link HitPace}): a module that waits out its own delay between two hits.</li>
 *   <li><b>Aim</b> goes through the exact middle of the crystals ({@link ExactAim}).</li>
 * </ul>
 *
 * <p>Network thread only. No allocation unless the check reports.
 */
public final class CrystalAuraChecks implements PlayerContext.TickListener, PlayerContext.PlaceListener,
        PlayerContext.DigListener, PlayerContext.InteractListener, PlayerContext.LeftClickListener,
        PlayerContext.ItemUseListener, PlayerContext.CrystalListener, PlayerContext.TransactionListener,
        TickGrid.Ticks {

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private static final int HITS = 0;
    private static final int PLACES = 1;
    private static final int BOTH = 2;
    private static final int AIM = 3;
    private static final int PACE = 4;

    private final SubCheck check = new SubCheck(CheckType.CRYSTALAURA_A);
    private final Evidence evidence = new Evidence(5);
    private final TickGrid grid = new TickGrid(this);
    private final SightTest hits = new SightTest();
    private final SightTest places = new SightTest();
    private final HitPace pace = new HitPace();
    private final ExactAim aim = new ExactAim();
    private final TickClicks.Look look = new TickClicks.Look();
    private final TickClicks left = new TickClicks(look);
    private final TickClicks right = new TickClicks(look);
    /** A click on a block whose place has not come yet. */
    private boolean blockClick;
    /** Attacks of the running tick whose swing has not come yet. */
    private int swingsDue;

    public CrystalAuraChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    // ---- clicks --------------------------------------------------------------------------------------------------

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        rightClick(player, nanos);
        blockClick = true;
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        blockClick = false;
        long block = key(x, y, z);
        right.click(block);
        hits.cause(grid, block);
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        right.click();
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean released) {
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z) {
        rightClick(player, nanos);
        TrackedPlayer crystal = crystal(player, entityId);
        if (crystal == null) {
            right.click();
        } else if (!at) {
            right.click(key(crystal));
        }
    }

    private void rightClick(PlayerContext player, long nanos) {
        if (blockClick) {
            blockClick = false;
            right.click();
        }
        grid.arrive(player, nanos);
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        if (action == ConnectionEvents.DIG_START) {
            grid.arrive(player, nanos);
            left.click();
        }
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
    }

    @Override
    public void onAttackClick(PlayerContext player, int entityId, long nanos) {
        grid.arrive(player, nanos);
        swingsDue++;
        TrackedPlayer crystal = crystal(player, entityId);
        if (crystal == null) {
            left.click();
            return;
        }
        long block = key(crystal);
        left.click(block);
        // A click on its block before the hit placed nothing: the crystal stood there.
        aim.hit(player, crystal);
        hits.forget(block);
        pace.hit(grid, block);
        places.cause(grid, block);
    }

    @Override
    public void onSwingClick(PlayerContext player, long nanos) {
        grid.arrive(player, nanos);
        if (swingsDue > 0) {
            swingsDue--;
        } else {
            left.click();
        }
    }

    private static TrackedPlayer crystal(PlayerContext player, int id) {
        TrackedPlayer mob = player.mobs().get(id);
        return mob != null && mob.mobType() == MobSizes.ENDER_CRYSTAL ? mob : null;
    }

    // ---- the server ----------------------------------------------------------------------------------------------

    @Override
    public void onCrystalSpawn(PlayerContext player, int entityId, int fixedX, int fixedY, int fixedZ) {
        long block = key(fixedX >> 5, (fixedY >> 5) - 1, fixedZ >> 5);
        hits.sent(block, player.latency().sentSequence());
        pace.appeared(block, player.latency().sentSequence());
    }

    @Override
    public void onCrystalDestroy(PlayerContext player, int entityId) {
        long block = key(player.mobs().get(entityId));
        places.sent(block, player.latency().sentSequence());
        pace.gone(block);
    }

    // ---- judged at the end of the client tick ----------------------------------------------------------------------

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        grid.acked(player, sequence, nanos);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        grid.tick(player, nanos);
    }

    @Override
    public void onTickClosed(PlayerContext player, boolean idle) {
        look.tick(player.self(), player.protocol(), idle);
        if (blockClick) {
            blockClick = false;
            right.click();
        }
        swingsDue = 0;
        double hit = hits.tick(grid, left);
        double placed = places.tick(grid, right);
        double aimed = aim.tick(player);
        double paced = pace.tick(grid, look);
        left.clear();
        right.clear();
        if (hit != 0D || placed != 0D || aimed != 0D || paced != 0D) {
            judge(player, hit, placed, aimed, paced);
        }
    }

    private void judge(PlayerContext player, double hit, double placed, double aimed, double paced) {
        boolean both = evidence.add(BOTH, hit + placed);
        if (!evidence.add(HITS, hit) && !both) {
            hits.restart();
        }
        if (!evidence.add(PLACES, placed) && !both) {
            places.restart();
        }
        if (!evidence.add(AIM, aimed)) {
            aim.restart();
        }
        if (paced != 0D && !evidence.add(PACE, paced)) {
            pace.restart();
        }
        int result = evidence.settle();
        CheckSettings s = config.get().get(CheckType.CRYSTALAURA_A);
        if (result < 0) {
            check.pass(s);
        } else if (result > 0 && s.enabled) {
            check.fail(player, s, sink, 1.0D, detail());
        }
    }

    private String detail() {
        switch (evidence.strongest()) {
            case HITS:
                return String.format("hit end crystals the sooner, the sooner each one appeared, before a hand can answer to"
                        + " it: in %d of %d cases", hits.runFollowed(), hits.runFollowed() + hits.runAgainst());
            case PLACES:
                return String.format("placed end crystals the sooner, the sooner the last one was gone, before a hand can"
                        + " answer to it: in %d of %d cases", places.runFollowed(),
                        places.runFollowed() + places.runAgainst());
            case BOTH:
                int followed = hits.runFollowed() + places.runFollowed();
                return String.format("hit and placed end crystals the sooner, the sooner it saw the last one come or go,"
                        + " before a hand can answer to it: in %d of %d cases", followed,
                        followed + hits.runAgainst() + places.runAgainst());
            case PACE:
                return String.format("hit %d of %d end crystals exactly %d ticks after the last one, whenever one was there",
                        pace.met(), pace.judged(), pace.pace());
            default:
                return String.format("aimed at the exact middle of %d of %d end crystals", aim.met(), aim.judged());
        }
    }

    /** The block an end crystal stands on. */
    private static long key(TrackedPlayer crystal) {
        return key((int) Math.floor(crystal.serverX()), (int) Math.floor(crystal.serverY()) - 1,
                (int) Math.floor(crystal.serverZ()));
    }

    private static long key(int x, int y, int z) {
        return (x & 0x3FFFFFFL) << 38 | (z & 0x3FFFFFFL) << 12 | y & 0xFFFL;
    }

    // ---- for /ac info and tests ------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.CRYSTALAURA_A;
    }

    public int violations() {
        return check.violations();
    }

    public double buffer() {
        return check.buffer();
    }

    public long failures() {
        return check.failures();
    }

    /** Reported from {@link Evidence#FIRST} on. */
    public double evidence() {
        return evidence.value();
    }

    /** Hits ({@code true}) or places after a sight that fell in a certain tick. */
    public long judged(boolean hit) {
        return (hit ? hits : places).judged();
    }

    /** Ticks in which the next hit was due by the pace of the last ones, since it last spoke for a hand. */
    public int paced() {
        return pace.judged();
    }

    /** Clicks after a sooner or later sight than before that followed it. */
    public long followed(boolean hit) {
        return (hit ? hits : places).followed();
    }

    public long against(boolean hit) {
        return (hit ? hits : places).against();
    }
}
