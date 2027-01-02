package com.rajozost.anticheat.core.sim;

import java.util.PriorityQueue;

/** What is still to happen in a simulation, by its time in ms; at the same time in the order it was planned. */
final class SimEvents {

    private final PriorityQueue<Event> events = new PriorityQueue<>();
    private long order;

    void at(double time, Runnable what) {
        events.add(new Event(time, order++, what));
    }

    boolean before(double end) {
        return !events.isEmpty() && events.peek().time < end;
    }

    /** When the next one happens. */
    double time() {
        return events.peek().time;
    }

    Runnable next() {
        return events.poll().what;
    }

    private static final class Event implements Comparable<Event> {
        private final double time;
        private final long order;
        private final Runnable what;

        Event(double time, long order, Runnable what) {
            this.time = time;
            this.order = order;
            this.what = what;
        }

        @Override
        public int compareTo(Event o) {
            int c = Double.compare(time, o.time);
            return c != 0 ? c : Long.compare(order, o.order);
        }
    }
}
