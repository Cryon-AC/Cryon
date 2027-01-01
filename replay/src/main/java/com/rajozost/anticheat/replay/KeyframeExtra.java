package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;

/** Records a segment's keyframe needs from outside the context (the platform's chunk columns). */
public interface KeyframeExtra {
    /** Netty thread; allocates nothing. */
    void write(ConnectionEvents w, long nanos);
}
