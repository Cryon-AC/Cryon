package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.knockbackdisplace.KnockbackDisplaceChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.combat.AttackResult;

import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.EnumMap;
import java.util.Map;

/**
 * Command-line summary of a trace: packet counts, latency and every attack's geometry, replayed through the current
 * core. Usage: {@code java -cp <classpath> com.rajozost.anticheat.replay.TraceReport <file.actrace> [--attacks]}.
 */
public final class TraceReport {

    private TraceReport() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 1) {
            System.err.println("usage: TraceReport <file.actrace> [--attacks]");
            System.exit(2);
        }
        boolean listAttacks = args.length > 1 && args[1].equals("--attacks");
        try (InputStream in = new BufferedInputStream(new FileInputStream(args[0]))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            Counter counter = new Counter();
            Map<AttackResult.Status, Integer> statuses = new EnumMap<>(AttackResult.Status.class);
            double[] stats = {Double.POSITIVE_INFINITY, 0, 0, 0}; // min ray, max ray, sum ray, count
            ctx.addAttackListener((p, a) -> {
                statuses.merge(a.status, 1, Integer::sum);
                if (a.status == AttackResult.Status.OK && a.minRayDistance != Double.POSITIVE_INFINITY) {
                    stats[0] = Math.min(stats[0], a.minRayDistance);
                    stats[1] = Math.max(stats[1], a.minRayDistance);
                    stats[2] += a.minRayDistance;
                    stats[3]++;
                }
                if (listAttacks) {
                    System.out.println("  tick " + a.clientTick + " " + a);
                }
            });
            CombatChecks checks = new CombatChecks(CheckConfig::defaults, v -> {
                if (listAttacks) {
                    System.out.println("  VIOLATION " + v);
                }
            });
            ctx.addAttackListener(checks);
            ctx.addInteractListener(checks);
            // The report has no world: a hit only a swimming 1.13+ client's eye explains is judged with that eye.
            ctx.addTickListener((p, nanos) ->
                    checks.drain((minX, minY, minZ, maxX, maxY, maxZ, ackedSequence) -> false));
            TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> {
                if (listAttacks) {
                    System.out.println("  VIOLATION " + v);
                }
            });
            ctx.addTickListener(timer);
            KillAuraChecks killAura = new KillAuraChecks(CheckConfig::defaults, v -> {
                if (listAttacks) {
                    System.out.println("  VIOLATION " + v);
                }
            });
            ctx.addAttackListener(killAura);
            ctx.addTickListener(killAura);
            ctx.addFlagListener(killAura);
            ctx.addItemUseListener(killAura);
            ctx.addPlaceListener(killAura);
            AutoClickerChecks clicker = new AutoClickerChecks(CheckConfig::defaults, v -> {
                if (listAttacks) {
                    System.out.println("  VIOLATION " + v);
                }
            });
            InventoryChecks inventory = new InventoryChecks(CheckConfig::defaults, v -> {
                if (listAttacks) {
                    System.out.println("  VIOLATION " + v);
                }
            });
            ctx.addTickListener(clicker);
            ctx.addTickListener(inventory);
            ctx.addWindowListener(inventory);
            CriticalsChecks criticals = new CriticalsChecks(CheckConfig::defaults, v -> {
                if (listAttacks) {
                    System.out.println("  VIOLATION " + v);
                }
            });
            KnockbackDelayChecks knockbackDelay = new KnockbackDelayChecks(CheckConfig::defaults, v -> {
                if (listAttacks) {
                    System.out.println("  VIOLATION " + v);
                }
            });
            ctx.addTickListener(criticals);
            ctx.addAttackListener(criticals);
            ctx.addTransactionListener(criticals);
            ctx.addMotionListener(knockbackDelay);
            ctx.addTransactionListener(knockbackDelay);
            ctx.addTickListener(knockbackDelay);
            KnockbackDisplaceChecks knockbackDisplace = new KnockbackDisplaceChecks(CheckConfig::defaults, v -> {
                if (listAttacks) {
                    System.out.println("  VIOLATION " + v);
                }
            });
            ctx.addAttackListener(knockbackDisplace);
            ctx.addTickListener(knockbackDisplace);
            FastBreakChecks fastBreak = new FastBreakChecks(CheckConfig::defaults, v -> {
                if (listAttacks) {
                    System.out.println("  VIOLATION " + v);
                }
            });
            ctx.addDigListener(fastBreak);
            ctx.addTickListener(fastBreak);
            ctx.addMotionListener(fastBreak);
            EntityWallChecks entityWalls = new EntityWallChecks(CheckConfig::defaults, v -> {
                if (listAttacks) {
                    System.out.println("  VIOLATION " + v);
                }
            });
            ctx.addAttackListener(entityWalls);
            ctx.addTickListener(entityWalls);
            InteractChecks interact = new InteractChecks(CheckConfig::defaults, v -> {
                if (listAttacks) {
                    System.out.println("  VIOLATION " + v);
                }
            });
            ctx.addPlaceListener(interact);
            ctx.addDigListener(interact);
            ctx.addPacketFieldListener(interact);
            ctx.addTickListener(interact);
            long records = reader.replay(new ConnectionEventsTee(counter, ctx));
            double seconds = (counter.lastNanos - counter.firstNanos) / 1e9;

            System.out.printf("trace %s (%s) comment=\"%s\"%n", args[0], reader.playerName(), reader.comment());
            System.out.printf("records %d over %.1f s%n", records, seconds);
            System.out.printf("flying %d (%.2f/s), attacks %d, swings %d, transactions out/in %d/%d, teleports %d%n",
                    counter.flying, seconds > 0 ? counter.flying / seconds : 0, counter.attacks, counter.swings,
                    counter.txOut, counter.txIn, counter.teleports);
            System.out.printf("digging %d, block places %d, entity right clicks %d (with hit point %d)%n",
                    counter.digs, counter.places, counter.interacts, counter.interactsAt);
            System.out.printf("entity packets: spawn %d, move %d, teleport %d, destroy %d%n",
                    counter.spawns, counter.moves, counter.entityTeleports, counter.destroys);
            System.out.printf("transaction RTT median %.1f ms, anomalies %d, unanswered teleports %d, pending teleports %d%n",
                    ctx.latency().medianRttNanos() / 1e6, ctx.latency().anomalyCount(), ctx.unansweredTeleports(),
                    ctx.pendingTeleports());
            System.out.println("attack statuses " + statuses);
            if (stats[3] > 0) {
                System.out.printf("favourable ray distance (hits that a ray reaches): min %.3f, max %.3f%n",
                        stats[0], stats[1]);
            }
            System.out.printf("game-mode packets %d, last game mode %d%n", counter.gameModes, ctx.gameMode().latest());
            StringBuilder line = new StringBuilder("checks (default settings) over " + checks.evaluatedAttacks()
                    + " evaluated attacks:");
            for (CheckType t : CheckType.values()) {
                if (t.family().equals("Timer") || KillAuraChecks.judges(t) || AutoClickerChecks.judges(t)
                        || KnockbackDelayChecks.judges(t) || KnockbackDisplaceChecks.judges(t)
                        || FastBreakChecks.judges(t) || t.family().equals("Wall")
                        || CriticalsChecks.judges(t) || InteractChecks.judges(t)) {
                    continue;
                }
                line.append(String.format(" %s failed %d / violations %d;", t.id(), checks.failedAttacks(t),
                        checks.violations(t)));
            }
            System.out.println(line);
            System.out.printf("timer over %d ticks: max ahead %.1f ms, max slow balance %.1f ms; TimerA failed %d / "
                            + "violations %d; TimerB failed %d / violations %d%n", timer.evaluatedTicks(),
                    timer.maxAheadNanos() / 1e6, timer.maxSlowNanos() / 1e6, timer.failedTicks(CheckType.TIMER_A),
                    timer.violations(CheckType.TIMER_A), timer.failedTicks(CheckType.TIMER_B),
                    timer.violations(CheckType.TIMER_B));
            StringBuilder aura = new StringBuilder("killaura (default settings; WallA and WallC are not replayed, it needs the "
                    + "world's blocks, which traces do not carry):");
            for (CheckType t : CheckType.values()) {
                if (KillAuraChecks.judges(t)) {
                    aura.append(String.format(" %s judged %d, failed %d / violations %d;", t.id(), killAura.judged(t),
                            killAura.failures(t), killAura.violations(t)));
                }
            }
            aura.append(String.format(" off-step combat rotations %d, mouse step %.5f deg", killAura.failedRotations(),
                    killAura.mouseStep()));
            System.out.println(aura);
            System.out.printf("WallB (every other player counts as cover; traces carry no deaths or mobs): judged %d "
                            + "(%d standing still), eye in a player %d, failed %d / violations %d%n", entityWalls.judged(),
                    entityWalls.stillHeld(), entityWalls.eyeInside(), entityWalls.failures(), entityWalls.violations());
            StringBuilder uses = new StringBuilder(String.format("interact (InteractA needs blocks, not replayed): %d digs, "
                    + "%d with a player near:", interact.digsJudged(), interact.playerJudged()));
            for (CheckType t : new CheckType[]{CheckType.INTERACT_B, CheckType.INTERACT_C, CheckType.INTERACT_D,
                CheckType.INTERACT_E}) {
                uses.append(String.format(" %s failed %d / violations %d;", t.id(), interact.failures(t),
                        interact.violations(t)));
            }
            System.out.println(uses);
            StringBuilder click = new StringBuilder(String.format("clicks %d over %d ticks: max %d in 1 s, max %.1f/s "
                            + "over 5 s; AutoClickerA failed %d / violations %d; AutoClickerB lowest ratio %.2f, failed %d "
                            + "/ violations %d; AutoClickerC max %d in 0.5 s, failed %d / violations %d; intervals (ticks:count)",
                    clicker.clicks(), clicker.ticks(), clicker.maxSecondClicks(), clicker.maxWindowCps(),
                    clicker.failures(CheckType.AUTOCLICKER_A), clicker.violations(CheckType.AUTOCLICKER_A),
                    clicker.minRhythmRatio(), clicker.failures(CheckType.AUTOCLICKER_B),
                    clicker.violations(CheckType.AUTOCLICKER_B), clicker.maxBurstClicks(),
                    clicker.failures(CheckType.AUTOCLICKER_C), clicker.violations(CheckType.AUTOCLICKER_C)));
            for (int i = 0; i <= 8; i++) {
                click.append(' ').append(i).append(':').append(clicker.interval(i));
            }
            System.out.println(click);
            System.out.printf("inventory: opens %d (C16) / %d (S2D), clicks %d, closes %d / %d (server), slot changes %d; "
                            + "InventoryWalkA most walking ticks in a window %d, failed %d / violations %d; InventoryWalkB ticks with a"
                            + " window open %d, failed %d / violations %d; InventoryWalkD judged %d, failed %d / violations %d%n",
                    counter.inventoryOpens, counter.windowOpens, counter.windowClicks, counter.windowCloses,
                    counter.serverCloses, counter.slotChanges, inventory.maxWalkingTicks(), inventory.failures(),
                    inventory.violations(), inventory.turnTicksJudged(), inventory.failuresB(),
                    inventory.violationsB(), inventory.sprintClicksJudged(), inventory.failuresD(),
                    inventory.violationsD());
            System.out.printf("criticals: CriticalsA failed %d / violations %d (%d out of combat); CriticalsB failed %d "
                            + "/ violations %d (%d out of combat); CriticalsC %d combat jumps, air %.3f / ground %.3f, "
                            + "failed %d / violations %d; CriticalsD air/ground held ratio %.2f, failed %d / violations %d%n",
                    criticals.failures(CheckType.CRITICALS_A), criticals.violations(CheckType.CRITICALS_A),
                    criticals.unattached(CheckType.CRITICALS_A), criticals.failures(CheckType.CRITICALS_B),
                    criticals.violations(CheckType.CRITICALS_B), criticals.unattached(CheckType.CRITICALS_B),
                    criticals.airPhases(), criticals.airMedian(), criticals.groundMedian(),
                    criticals.failures(CheckType.CRITICALS_C), criticals.violations(CheckType.CRITICALS_C),
                    criticals.maxHeldRatio(), criticals.failures(CheckType.CRITICALS_D),
                    criticals.violations(CheckType.CRITICALS_D));
            System.out.printf("knockback: KnockbackDelayA %d knockbacks judged, %d held (longest %.0f ms), connection "
                            + "otherwise %.2f%%, failed %d / violations %d; KnockbackDelayB %d held 15+ ms, failed %d / violations %d; "
                            + "KnockbackDisplaceA %d hits judged, largest "
                            + "returned flick %.1f deg (%.1f deg with the flicked ray missing), failed %d / violations %d; KnockbackDisplaceB failed %d / "
                            + "violations %d; KnockbackDisplaceC (mouse step %.5f) %d added angles, failed %d / violations %d%n",
                    knockbackDelay.judged(), knockbackDelay.delayed(), knockbackDelay.maxOnsetMs(),
                    100.0D * knockbackDelay.baselineShare(), knockbackDelay.failures(), knockbackDelay.violations(),
                    knockbackDelay.slowed(), knockbackDelay.failures(CheckType.KNOCKBACK_DELAY_B),
                    knockbackDelay.violations(CheckType.KNOCKBACK_DELAY_B),
                    knockbackDisplace.judged(), knockbackDisplace.maxFlick(), knockbackDisplace.maxMissedFlick(),
                    knockbackDisplace.failures(), knockbackDisplace.violations(),
                    knockbackDisplace.failures(CheckType.KNOCKBACK_DISPLACE_B),
                    knockbackDisplace.violations(CheckType.KNOCKBACK_DISPLACE_B), knockbackDisplace.mouseStep(),
                    knockbackDisplace.addedAngles(), knockbackDisplace.failures(CheckType.KNOCKBACK_DISPLACE_C),
                    knockbackDisplace.violations(CheckType.KNOCKBACK_DISPLACE_C));
            System.out.printf("blocks: FastBreakA %d breaks timed (traces before 2026-10-25 carry no dug blocks), "
                            + "fastest failed x%.2f, failed %d / violations %d%n", fastBreak.judged(),
                    fastBreak.maxSpeed(), fastBreak.failures(), fastBreak.violations());
        }
    }

    private static final class Counter implements ConnectionEvents {
        long firstNanos = Long.MIN_VALUE;
        long lastNanos;
        long flying, attacks, swings, digs, places, txOut, txIn, teleports, spawns, moves, entityTeleports, destroys, gameModes;
        long interacts, interactsAt;
        long slotChanges, windowClicks, windowCloses, inventoryOpens, windowOpens, serverCloses;

        private void at(long nanos) {
            if (firstNanos == Long.MIN_VALUE) {
                firstNanos = nanos;
            }
            lastNanos = nanos;
        }

        @Override
        public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook,
                                 float yaw, float pitch, boolean onGround) {
            at(nanos);
            flying++;
        }

        @Override
        public void clientAttack(long nanos, int entityId) {
            at(nanos);
            attacks++;
        }

        @Override
        public void clientSwing(long nanos) {
            at(nanos);
            swings++;
        }

        @Override
        public void clientInteractEntity(long nanos, int entityId, boolean at, float x, float y, float z) {
            at(nanos);
            if (at) {
                interactsAt++;
            } else {
                interacts++;
            }
        }

        @Override
        public void clientDigging(long nanos, int action) {
            at(nanos);
            digs++;
        }

        @Override
        public void clientBlockPlace(long nanos, int face) {
            at(nanos);
            places++;
        }

        @Override
        public void clientEntityAction(long nanos, int action) {
            at(nanos);
        }

        @Override
        public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
            at(nanos);
            txIn++;
        }

        @Override
        public void clientKeepAlive(long nanos, long id) {
            at(nanos);
        }

        @Override
        public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
            at(nanos);
            txOut++;
        }

        @Override
        public void serverKeepAlive(long nanos, long id) {
            at(nanos);
        }

        @Override
        public void serverSpawnPlayer(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
            at(nanos);
            spawns++;
        }

        @Override
        public void serverEntityRelativeMove(long nanos, int entityId, int dx, int dy, int dz, boolean onGround) {
            at(nanos);
            moves++;
        }

        @Override
        public void serverEntityTeleport(long nanos, int entityId, int x, int y, int z, boolean onGround) {
            at(nanos);
            entityTeleports++;
        }

        @Override
        public void serverEntitySpawn(long nanos, int entityId, int type, double x, double y, double z) {
            at(nanos);
            spawns++;
        }

        @Override
        public void serverEntityDelta(long nanos, int entityId, int dx, int dy, int dz, boolean onGround) {
            at(nanos);
            moves++;
        }

        @Override
        public void serverEntityPosition(long nanos, int entityId, double x, double y, double z, boolean base,
                                         boolean onGround) {
            at(nanos);
            entityTeleports++;
        }

        @Override
        public void serverDestroyEntities(long nanos, int[] entityIds) {
            at(nanos);
            destroys++;
        }

        @Override
        public void serverPlayerPosLook(long nanos, double x, double y, double z, float yaw, float pitch, int flags) {
            at(nanos);
            teleports++;
        }

        @Override
        public void serverRespawn(long nanos) {
            at(nanos);
        }

        @Override
        public void serverSelfDeath(long nanos) {
            at(nanos);
        }

        @Override
        public void serverFishBite(long nanos) {
            at(nanos);
        }

        @Override
        public void serverGameMode(long nanos, int gameMode) {
            at(nanos);
            gameModes++;
        }

        @Override
        public void serverJoinGame(long nanos, int selfEntityId) {
            at(nanos);
        }

        @Override
        public void serverAttachEntity(long nanos, int entityId, int vehicleId) {
            at(nanos);
        }

        @Override
        public void serverCamera(long nanos, int entityId) {
            at(nanos);
        }

        @Override
        public void serverEntityVelocity(long nanos, int entityId, int velX, int velY, int velZ) {
            at(nanos);
        }

        @Override
        public void traceSelfState(long nanos, double x, double y, double z, float yaw, float pitch,
                                   boolean onGround) {
            at(nanos);
        }

        @Override
        public void serverExplosion(long nanos, float motionX, float motionY, float motionZ) {
            at(nanos);
        }

        @Override
        public void serverEntityEffect(long nanos, int entityId, int effectId, int amplifier) {
            at(nanos);
        }

        @Override
        public void serverRemoveEntityEffect(long nanos, int entityId, int effectId) {
            at(nanos);
        }

        @Override
        public void clientHeldItemChange(long nanos, int slot) {
            at(nanos);
            slotChanges++;
        }

        @Override
        public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
            at(nanos);
            windowClicks++;
        }

        @Override
        public void clientCloseWindow(long nanos, int windowId) {
            at(nanos);
            windowCloses++;
        }

        @Override
        public void clientStatus(long nanos, int action) {
            at(nanos);
            if (action == STATUS_OPEN_INVENTORY) {
                inventoryOpens++;
            }
        }

        @Override
        public void serverOpenWindow(long nanos, int windowId) {
            at(nanos);
            windowOpens++;
        }

        @Override
        public void serverCloseWindow(long nanos, int windowId) {
            at(nanos);
            serverCloses++;
        }

        @Override
        public void serverHeldItemChange(long nanos, int slot) {
            at(nanos);
        }

        @Override
        public void traceItemUse(long nanos, int kind) {
            at(nanos);
        }

        @Override
        public void serverSetSlot(long nanos, int windowId, int slot) {
            at(nanos);
        }

        @Override
        public void serverWindowItems(long nanos, int windowId) {
            at(nanos);
        }

        @Override
        public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency) {
            at(nanos);
        }

        @Override
        public void placeTarget(long nanos, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
            at(nanos);
        }
    }
}
