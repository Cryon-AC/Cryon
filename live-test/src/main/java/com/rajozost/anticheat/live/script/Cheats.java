package com.rajozost.anticheat.live.script;

import com.rajozost.anticheat.live.Bot;
import com.rajozost.anticheat.live.RemotePlayer;

/** The cheat scripts: each changes one thing a legit script does. */
public final class Cheats {

    private Cheats() {
    }

    /** Reach 3.4: the pick finds the target up to 3.4 blocks, and it keeps 3.4-3.7 blocks away. */
    public static Fighter reach(String target) {
        Fighter f = new Fighter(target) {
            @Override
            public void start(Bot b) {
                super.start(b);
                b.entityReach = 3.4D;
            }
        };
        f.keepDistance = 3.75D;
        f.minDistance = 3.45D;
        return f;
    }

    /**
     * Jump reset: a fighter that jumps in the tick each knockback comes in, by the jump key ({@code key}) or by calling
     * the jump itself ({@code LivingEntity.jumpFromGround}).
     */
    public static Fighter jumpReset(String target, boolean key) {
        return new Fighter(target) {
            private int taken;

            @Override
            public void tick(Bot b) {
                super.tick(b);
                boolean knockback = b.knockbacks != taken;
                taken = b.knockbacks;
                if (!knockback || !b.p.onGround) {
                    return;
                }
                if (key) {
                    b.jump = true;
                } else if (!b.jump) {
                    b.p.motionY = Math.max((double) 0.42F, b.p.motionY);
                }
            }
        };
    }

    /**
     * Misplace 0.1: every other player is shown 0.1 block closer (the pick, the hits and the block-hit points use
     * the moved box); block-hits now and then, like {@link #blockHitter}.
     */
    public static Fighter misplace(String target) {
        Fighter f = new Fighter(target) {
            @Override
            public void start(Bot b) {
                super.start(b);
                b.misplace = 0.1D;
            }
        };
        f.rightClickChance = 0.15D;
        return f;
    }

    /** Legit: a fighter that also block-hits (right clicks the target now and then, empty hand). */
    public static Fighter blockHitter(String target) {
        Fighter f = new Fighter(target);
        f.rightClickChance = 0.15D;
        return f;
    }

    /** KeepSprint: no x0.6 and no sprint stop on a sprint hit. */
    public static Fighter keepSprint(String target) {
        Fighter f = new Fighter(target) {
            @Override
            public void start(Bot b) {
                super.start(b);
                b.keepSprint = true;
            }
        };
        f.keepDistance = 1.8D;
        return f;
    }

    /** Timer 1.05: 21 ticks a second. */
    public static Walker timer(double x, double z, double speed) {
        return new Walker(x, z, 8) {
            @Override
            public void start(Bot b) {
                super.start(b);
                b.timerSpeed = speed;
            }
        };
    }

    /** Blink In: handles nothing the server sends for {@code holdTicks}, then all of it, every {@code everyTicks}. */
    public static Walker blinkIn(double x, double z, int holdTicks, int everyTicks) {
        return new Walker(x, z, 8) {
            private int t;

            @Override
            public void tick(Bot b) {
                super.tick(b);
                b.holdInbound = t++ % everyTicks >= everyTicks - holdTicks;
            }
        };
    }

    /** Blink: holds every outgoing packet for {@code holdTicks}, then sends them at once, every {@code everyTicks}. */
    public static Walker blink(double x, double z, int holdTicks, int everyTicks) {
        return blink(x, z, holdTicks, everyTicks, false);
    }

    /** {@code bothWays}: it handles nothing the server sends meanwhile either, as {@link #blinkIn}. */
    public static Walker blink(double x, double z, int holdTicks, int everyTicks, boolean bothWays) {
        return new Walker(x, z, 8) {
            private int t;

            @Override
            public void tick(Bot b) {
                super.tick(b);
                int phase = t++ % everyTicks;
                b.holdInbound = bothWays && phase >= everyTicks - holdTicks;
                if (phase == everyTicks - holdTicks) {
                    b.holdOutgoing();
                } else if (phase == 0 && t > 1) {
                    b.releaseHeld();
                }
            }
        };
    }

    /** NoSlow: blocks with the sword while sprinting at full speed. */
    public static Walker noSlow(double x, double z) {
        Walker w = new Walker(x, z, 10) {
            private int t;

            @Override
            public void start(Bot b) {
                super.start(b);
                b.noSlow = true;
            }

            @Override
            public void tick(Bot b) {
                super.tick(b);
                int slot = b.hotbarSlotOf(267);
                if (slot >= 0 && slot != b.heldSlot) {
                    b.selectSlot(slot);
                }
                int phase = t++ % 80;
                b.useKey = phase >= 30;
                b.sneakKey = false;
                b.sprintKey = true;
                b.forward = 1;
            }
        };
        w.inventory = false;
        return w;
    }

    /** Speed: keeps 5 % more motion than the client's friction leaves, every tick. */
    public static Walker speed(double x, double z) {
        return new Walker(x, z, 6.0D) {
            @Override
            public void afterMove(Bot b) {
                b.p.motionX *= 1.05D;
                b.p.motionZ *= 1.05D;
            }
        };
    }

    /** Strafe: every move goes 20 degrees beside the view, a direction no keys give, also in the air. */
    public static Walker strafe(double x, double z) {
        Walker w = new Walker(x, z, 10) {
            private double fromX;
            private double fromZ;

            @Override
            public void tick(Bot b) {
                super.tick(b);
                fromX = b.p.x;
                fromZ = b.p.z;
            }

            @Override
            public void afterMove(Bot b) {
                if (b.forward == 0 || b.p.collidedHorizontally) {
                    return;
                }
                double a = Math.toRadians(b.yaw + 20.0D);
                double moved = Math.hypot(b.p.x - fromX, b.p.z - fromZ);
                double motion = Math.hypot(b.p.motionX, b.p.motionZ);
                b.p.x = fromX - Math.sin(a) * moved;
                b.p.z = fromZ + Math.cos(a) * moved;
                b.p.motionX = -Math.sin(a) * motion;
                b.p.motionZ = Math.cos(a) * motion;
            }
        };
        w.inventory = false;
        return w;
    }

    /** Step and ReverseStep: walks up and down full blocks (rows across its way) in one tick, without a jump. */
    public static Walker step(double x, double z, int ground) {
        Walker w = new Walker(x, z, 8) {
            private boolean wasOnGround;

            @Override
            public void tick(Bot b) {
                super.tick(b);
                b.jump = false;
                b.sneakKey = false;
                wasOnGround = b.p.onGround;
            }

            @Override
            public void afterMove(Bot b) {
                if (wasOnGround && b.p.onGround && b.p.collidedHorizontally && b.p.y < ground + 0.5D) {
                    double a = Math.toRadians(b.yaw);
                    b.p.x -= Math.sin(a) * 0.2D;
                    b.p.y += 1.0D;
                    b.p.z += Math.cos(a) * 0.2D;
                } else if (wasOnGround && !b.p.onGround && b.p.y > ground + 0.5D) {
                    b.p.y = ground;
                    b.p.motionY = 0.0D;
                    b.p.onGround = true;
                }
            }
        };
        w.inventory = false;
        return w;
    }

    /** NoStop: sprints without telling the server, which only ever sees a walking player. */
    public static Walker silentSprint(double x, double z) {
        Walker w = new Walker(x, z, 10) {
            @Override
            public void start(Bot b) {
                super.start(b);
                b.silentSprint = true;
            }
        };
        w.inventory = false;
        return w;
    }

    /** Fly: no fall after a jump (hovers until the next jump). */
    public static Walker fly(double x, double z) {
        Walker w = new Walker(x, z, 8) {
            private double y;

            @Override
            public void tick(Bot b) {
                super.tick(b);
                y = b.p.y;
                b.jump = b.random.nextInt(15) == 0;
            }

            @Override
            public void afterMove(Bot b) {
                if (!b.p.onGround && b.p.motionY < 0.0D && b.p.y < y) {
                    b.p.y = y;
                    b.p.motionY = 0.0D;
                }
            }
        };
        w.inventory = false;
        return w;
    }

    /**
     * Hover: steps off a platform towards +x and never falls by itself. Only setbacks bring it down, so the fall damage
     * it takes at the ground is what they counted.
     */
    public static Hover hover(double edgeX) {
        return hover(edgeX, Double.POSITIVE_INFINITY);
    }

    /**
     * {@link #hover(double)}, but it falls for real down to {@code belowY} and hovers only from there: a setback to the
     * platform it fell from would save it from the fall (or from the void).
     */
    public static Hover hover(double edgeX, double belowY) {
        return new Hover(edgeX, belowY);
    }

    /** See {@link #hover(double, double)}. */
    public static final class Hover implements Bot.Script {
        private final double edgeX;
        private final double belowY;
        private double y;
        private boolean fell;
        private double last = Double.NaN;
        /** Times something put the bot more than 3 blocks higher than it was: a setback out of its fall. */
        public volatile int lifts;

        Hover(double edgeX, double belowY) {
            this.edgeX = edgeX;
            this.belowY = belowY;
        }

        @Override
        public void tick(Bot b) {
            y = b.p.y;
            if (fell && y > last + 3.0D) {
                lifts++;
            }
            fell = b.p.x > edgeX && !b.p.onGround;
            last = y;
            b.forward = b.p.x < edgeX + 0.6D ? 1 : 0;
            b.strafe = 0;
        }

        @Override
        public void afterMove(Bot b) {
            if (!b.p.onGround && b.p.y < y && y < belowY) {
                b.p.y = y;
                b.p.motionY = 0.0D;
            }
        }
    }

    /**
     * Click crasher: every 2 s a click in the player's own inventory (45 slots) on a slot beyond it. The 1.8.8 server
     * looks it up in {@code Container.getSlot} and throws on the main thread.
     */
    public static Bot.Script slotBeyondWindow() {
        return new Bot.Script() {
            private int t;

            @Override
            public void tick(Bot b) {
                b.forward = 0;
                b.strafe = 0;
                if (++t % 40 == 0) {
                    b.rawWindowClick(0, 60, 0, 0);
                }
            }
        };
    }

    /** Velocity 0 %: a target that stands and takes no knockback. */
    public static Dummy velocity() {
        return new Dummy() {
            @Override
            public void start(Bot b) {
                super.start(b);
                b.ignoreVelocity = true;
            }
        };
    }

    /**
     * Phase (HClip): walks back and forth along x; where the wall at {@code wallX} stops it, the next position is on
     * the far side of the 1-block wall (one packet through it). Creeping in is no test: the vanilla server already
     * pulls back any box deeper than 0.0625 in a block.
     */
    public static Bot.Script phase(int wallX, double z) {
        return new Bot.Script() {
            private Aim aim;
            private int dir = 1;

            @Override
            public void start(Bot b) {
                aim = new Aim(b.random);
            }

            @Override
            public void tick(Bot b) {
                if (dir > 0 && b.p.x > wallX + 4.0D) {
                    dir = -1;
                } else if (dir < 0 && b.p.x < wallX - 3.0D) {
                    dir = 1;
                }
                double gz = z - b.p.z;
                aim.toward(b, dir > 0 ? -90.0F + (float) (gz * 10.0D) : 90.0F - (float) (gz * 10.0D), 5.0F);
                b.forward = 1;
                b.strafe = 0;
                b.sprintKey = false;
            }

            @Override
            public void afterMove(Bot b) {
                if (b.p.collidedHorizontally) {
                    b.p.x = dir > 0 ? wallX + 1.31D : wallX - 0.31D;
                    b.p.collidedHorizontally = false;
                }
            }
        };
    }

    /** AirPlace: every 2 s a block "placed" against an air block beside it (no block there to click). */
    public static Bot.Script airPlace() {
        return new Bot.Script() {
            private Aim aim;
            private int t;
            private int n;

            @Override
            public void start(Bot b) {
                aim = new Aim(b.random);
            }

            @Override
            public void tick(Bot b) {
                int slot = b.hotbarSlotOf(3);
                if (slot >= 0 && slot != b.heldSlot) {
                    b.selectSlot(slot);
                }
                int x = Bot.floor(b.p.x) + 2;
                int y = Bot.floor(b.p.y) + 1;
                int z = Bot.floor(b.p.z) - 3 + (n % 7);
                aim.toward(b, x + 0.5D, y + 0.5D, z + 0.5D);
                b.forward = 0;
                if (++t % 40 == 0 && b.world.state(x, y, z) == 0 && b.world.state(x, y - 1, z) == 0) {
                    int[] held = b.inventory[36 + b.heldSlot];
                    b.sendPlace(x, y, z, 1, held, 0.5F, 1.0F, 0.5F);
                    b.swing();
                    n++;
                }
            }
        };
    }

    /**
     * Scaffold without rotation: walks backwards along +x on a bridge at {@code y} and places the next block against
     * the side of the last one while looking straight ahead (never at the block).
     */
    public static Bot.Script scaffold(int startX, int y, int z) {
        return new Bot.Script() {
            private int lastX = startX;
            private Aim aim;
            private int pause;

            @Override
            public void start(Bot b) {
                aim = new Aim(b.random);
            }

            @Override
            public void tick(Bot b) {
                int slot = b.hotbarSlotOf(3);
                if (slot >= 0 && slot != b.heldSlot) {
                    b.selectSlot(slot);
                }
                aim.toward(b, 90.0F + (float) ((z + 0.5D - b.p.z) * 20.0D), 4.0F);
                if (pause > 0) {
                    pause--;
                    b.forward = 0;
                    return;
                }
                b.forward = -1;
                b.sprintKey = false;
                if (b.p.x >= lastX + 0.85D && b.world.state(lastX + 1, y, z) == 0) {
                    int[] held = b.inventory[36 + b.heldSlot];
                    b.sendPlace(lastX, y, z, 5, held, 1.0F, 0.5F, 0.5F);
                    b.world.set(lastX + 1, y, z, 3 << 4);
                    b.swing();
                    lastX++;
                    if (b.random.nextInt(6) == 0) {
                        pause = 10 + b.random.nextInt(20);
                    }
                } else if (b.world.state(lastX + 1, y, z) != 0) {
                    lastX++;
                }
            }
        };
    }

    /**
     * KillAura through a wall: hits the named player behind it 4 times a second, and touches the wall in between, by turns
     * with the use key and the attack key (a dig started and cancelled). The client's own touches must not take the wall
     * away from WallA.
     */
    public static Bot.Script wallAura(String target) {
        return new Bot.Script() {
            private Aim aim;
            private int t;

            @Override
            public void start(Bot b) {
                aim = new Aim(b.random);
            }

            @Override
            public void tick(Bot b) {
                b.forward = 0;
                b.strafe = 0;
                RemotePlayer r = b.player(target);
                if (r == null) {
                    return;
                }
                aim.toward(b, r.x, r.y + 1.2D, r.z);
                int phase = t++ % 20;
                if (phase == 1) {
                    b.usePresses = 1;
                } else if (phase == 11) {
                    b.dig(true);
                } else if (phase == 12) {
                    b.dig(false);
                } else if (phase % 4 == 3) {
                    b.swing();
                    b.attack(r);
                }
            }
        };
    }

    /** KillAura through a painting: aims at the player behind it and hits, 5 times a second. */
    public static Bot.Script paintingAura(String target) {
        return new Bot.Script() {
            private Aim aim;
            private int t;

            @Override
            public void start(Bot b) {
                aim = new Aim(b.random);
            }

            @Override
            public void tick(Bot b) {
                b.forward = 0;
                b.strafe = 0;
                RemotePlayer r = b.player(target);
                if (r == null) {
                    return;
                }
                aim.toward(b, r.x, r.y + 1.2D, r.z);
                if (t++ % 4 == 3) {
                    b.swing();
                    b.attack(r);
                }
            }
        };
    }

    /** KillAura: hits both named players in the same tick without turning to either, 3 times a second. */
    public static Bot.Script multiAura(String a, String c) {
        return new Bot.Script() {
            private int t;

            @Override
            public void tick(Bot b) {
                b.forward = 0;
                if (++t % 7 != 0) {
                    return;
                }
                RemotePlayer ra = b.player(a);
                RemotePlayer rc = b.player(c);
                if (ra == null || rc == null) {
                    return;
                }
                b.swing();
                b.attack(ra);
                b.attack(rc);
            }
        };
    }
}
