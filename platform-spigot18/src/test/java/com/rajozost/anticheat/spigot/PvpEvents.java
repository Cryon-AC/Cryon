package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Puts between the events of a simulated fight what its simulation leaves out, as a server and a vanilla client do it:
 * <ul>
 *   <li>A world change: respawn and teleport; the client answers after everything written before them, and no longer
 *   hits a crystal of the old world. Half the time the crystals are sent again (the same place, loaded anew).</li>
 *   <li>Crystals that leave the player's sight and come back with the same id.</li>
 *   <li>Placing with the off hand: the main hand's click on the block comes first and does nothing.</li>
 * </ul>
 * Broken: one event in 100 is lost, repeated or swapped with the next.
 */
final class PvpEvents implements InvocationHandler {

    static final int WORLDS = 0;
    static final int TRACKED = 1;
    static final int OFFHAND = 2;
    static final int KINDS = 3;
    private static final int END_CRYSTAL = 426;

    private final ConnectionEvents out;
    private final Random r;
    private final boolean offhand;
    private final boolean broken;
    final int[] done = new int[KINDS];

    /** The server's crystals, and those the client no longer has. */
    private final Map<Integer, Object[]> crystals = new LinkedHashMap<>();
    private final Set<Integer> gone = new HashSet<>();
    /** World changes on the way: the transaction before each, the teleport's id, the crystals that go with it. */
    private final ArrayDeque<Object[]> changes = new ArrayDeque<>();
    private int transaction;
    private int teleport = 100;
    private double x = 0.5D;
    private double y = 64D;
    private double z = 0.5D;
    private float yaw = -90F;
    private float pitch;
    private boolean swingWithOffhand;
    private Object[] held;
    private Method heldMethod;

    PvpEvents(ConnectionEvents out, long seed, boolean offhand, boolean broken) {
        this.out = out;
        this.r = new Random(seed);
        this.offhand = offhand;
        this.broken = broken;
    }

    ConnectionEvents sink() {
        return (ConnectionEvents) Proxy.newProxyInstance(ConnectionEvents.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, this);
    }

    @Override
    public Object invoke(Object proxy, Method m, Object[] a) throws Throwable {
        if (m.getDeclaringClass() == Object.class) {
            return m.invoke(this, a);
        }
        if (broken) {
            int fault = r.nextInt(300);
            if (fault == 0) {
                return null;
            }
            if (fault == 1) {
                event(m, a);
            } else if (fault == 2 && held == null) {
                held = a;
                heldMethod = m;
                return null;
            }
        }
        event(m, a);
        if (held != null) {
            Object[] late = held;
            held = null;
            event(heldMethod, late);
        }
        return null;
    }

    private void event(Method m, Object[] a) throws Throwable {
        long t = (Long) a[0];
        switch (m.getName()) {
            case "serverTransaction":
                pass(m, a);
                transaction = (short) a[2];
                if (r.nextInt(400) == 0) {
                    changeWorld(t);
                } else if (!crystals.isEmpty() && r.nextInt(60) == 0) {
                    track(t);
                }
                return;
            case "serverEntitySpawn":
                crystals.put((Integer) a[1], a);
                break;
            case "serverDestroyEntities": {
                int id = ((int[]) a[1])[0];
                if (crystals.remove(id) == null) {
                    return;
                }
                break;
            }
            case "clientTransaction":
                pass(m, a);
                if (!changes.isEmpty() && (short) a[2] == (Integer) changes.peek()[0]) {
                    arrive(t, changes.poll());
                }
                return;
            case "clientAttack":
                if (gone.contains((Integer) a[1])) {
                    return; // not there any more: a swing at nothing
                }
                break;
            case "clientFlying":
                if ((Boolean) a[1]) {
                    x = (Double) a[2];
                    y = (Double) a[3];
                    z = (Double) a[4];
                }
                if ((Boolean) a[5]) {
                    yaw = (Float) a[6];
                    pitch = (Float) a[7];
                }
                break;
            case "placeTarget":
                if (offhand && r.nextInt(3) > 0) {
                    pass(m, a);
                    out.clientOffhand(t, ConnectionEvents.OFFHAND_USE_ON, END_CRYSTAL, ConnectionEvents.USE_NONE,
                            (Integer) a[1], (Integer) a[2], (Integer) a[3], 1);
                    swingWithOffhand = true;
                    done[OFFHAND]++;
                    return;
                }
                break;
            case "clientSwing":
                if (swingWithOffhand) {
                    swingWithOffhand = false;
                    out.clientOffhand(t, ConnectionEvents.OFFHAND_SWING, -1, ConnectionEvents.USE_NONE, 0, 0, 0, 0);
                    return;
                }
                break;
            default:
        }
        pass(m, a);
    }

    private void pass(Method m, Object[] a) throws Throwable {
        try {
            m.invoke(out, a);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private void changeWorld(long t) {
        done[WORLDS]++;
        int id = teleport++;
        Set<Integer> old = new HashSet<>(crystals.keySet());
        out.serverRespawn(t);
        out.serverTeleport(t, id, x, y, z, 0D, 0D, 0D, yaw, pitch, 0);
        if (r.nextBoolean()) {
            for (Object[] c : crystals.values()) {
                spawn(t, c);
            }
            old.clear();
        } else {
            crystals.clear();
        }
        changes.add(new Object[]{transaction, id, old, x, y, z, yaw, pitch});
    }

    private void arrive(long t, Object[] change) {
        @SuppressWarnings("unchecked")
        Set<Integer> old = (Set<Integer>) change[2];
        gone.addAll(old);
        out.clientTeleportConfirm(t, (Integer) change[1]);
        out.clientFlying(t, true, (Double) change[3], (Double) change[4], (Double) change[5], true, (Float) change[6],
                (Float) change[7], false);
    }

    /** The server stops showing a crystal and shows it again some packets later in the same tick. */
    private void track(long t) {
        done[TRACKED]++;
        Object[] c = crystals.values().iterator().next();
        out.serverDestroyEntities(t, new int[]{(Integer) c[1]});
        spawn(t, c);
    }

    private void spawn(long t, Object[] c) {
        out.serverEntitySpawn(t, (Integer) c[1], (Integer) c[2], (Double) c[3], (Double) c[4], (Double) c[5]);
    }
}
