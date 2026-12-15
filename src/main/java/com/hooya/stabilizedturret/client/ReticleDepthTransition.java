package com.hooya.stabilizedturret.client;

import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Short HUD-only transition when a marker crosses a depth discontinuity. */
final class ReticleDepthTransition {
    private static final double DEPTH_RATIO = 1.5;
    private static final long DURATION_NANOS = 100_000_000L;

    private long lastFrame;
    private long start;
    private double lastDepth;
    private double x, y;

    private static boolean depthJump(double a, double b) {
        return Math.max(a, b) >= DEPTH_RATIO * Math.min(a, b);
    }

    static Vec3 packetPoint(Vec3 previous, Vec3 current, float partialTick, @Nullable Vec3 camera) {
        // Lerp from a sky point in world space and almost the entire visible
        // movement lands in the last frame. Blend that change only on the HUD.
        if (camera != null && depthJump(previous.distanceTo(camera), current.distanceTo(camera))) return current;
        return previous.lerp(current, Math.clamp(partialTick, 0, 1));
    }

    // Coordinates are relative to the view centre in units of focal length.
    // Keep zoom, GUI scaling and rounding out of the history.
    void update(double targetX, double targetY, double depth, long now) {
        if (lastDepth == 0 || now < lastFrame || now - lastFrame >= DURATION_NANOS) {
            start = now - DURATION_NANOS;
        } else if (depthJump(lastDepth, depth)) {
            start = lastFrame;
        }
        if (now - start >= DURATION_NANOS) {
            x = targetX;
            y = targetY;
        } else {
            // Consume only this frame's share of the remaining movement. A
            // reversal at an edge starts from the visible point without overshoot.
            double alpha = 1.0 - remaining(now - start) / remaining(lastFrame - start);
            x += (targetX - x) * alpha;
            y += (targetY - y) * alpha;
        }
        lastFrame = now;
        lastDepth = depth;
    }

    private static double remaining(long elapsed) {
        // Complement of smoothstep, evaluated without subtracting nearly equal values.
        double t = (double) elapsed / DURATION_NANOS;
        return (1 - t) * (1 - t) * (1 + 2 * t);
    }

    double x() { return x; }
    double y() { return y; }
}
