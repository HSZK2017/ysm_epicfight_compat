package com.ysmef.compat.model.runtime;

/** A simulation advances once per display frame, independently of how many passes draw it. */
final class PhysicsFrameGate {
    private long lastFrame = Long.MIN_VALUE;
    private long frames;

    long frames() { return frames; }

    boolean advance(long frame, AnimatorLod.PhysicsCadence cadence) {
        if (frame == lastFrame) return false;
        lastFrame = frame;
        return cadence.simulatesOn(++frames);
    }
}
