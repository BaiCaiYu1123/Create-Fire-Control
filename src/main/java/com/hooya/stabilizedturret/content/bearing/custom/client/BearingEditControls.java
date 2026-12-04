package com.hooya.stabilizedturret.content.bearing.custom.client;

import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;

final class BearingEditControls {
    static final int PIXELS_PER_BLOCK = 16;

    enum HandleMode {
        OFFSET("drag_offset", true),
        PIVOT("drag_pivot", true),
        ROTATION("drag_rotation", false),
        AXIS_DIRECTION("drag_axis_direction", false);

        final String label;
        final boolean translation;

        HandleMode(String label, boolean translation) {
            this.label = label;
            this.translation = translation;
        }

        HandleMode forOperation(boolean move) {
            return switch (this) {
                case OFFSET, ROTATION -> move ? OFFSET : ROTATION;
                case PIVOT, AXIS_DIRECTION -> move ? PIVOT : AXIS_DIRECTION;
            };
        }
    }

    static final class EditHistory {
        private static final int MAX_EDITS = 64;
        private final ArrayDeque<CustomBearingSettings> snapshots = new ArrayDeque<>();

        void record(CustomBearingSettings before, CustomBearingSettings after) {
            if (before.equals(after)) return;
            if (snapshots.size() == MAX_EDITS) snapshots.removeFirst();
            snapshots.addLast(before);
        }

        CustomBearingSettings undo(CustomBearingSettings current) {
            CustomBearingSettings previous;
            while ((previous = snapshots.pollLast()) != null) {
                if (!previous.equals(current)) return previous;
            }
            return current;
        }

        void clear() { snapshots.clear(); }
    }

    /** Keep the last committed increment as the origin when Shift is pressed or released mid-drag. */
    static final class DragSnap {
        private final boolean translation;
        private double valueOrigin;
        private double pointerOrigin;
        private double lastPointer;
        private double value;
        private boolean fine;

        DragSnap(double initialValue, boolean translation, boolean fine) {
            this.translation = translation;
            value = valueOrigin = initialValue;
            this.fine = fine;
        }

        double sample(double displacement, boolean fine) {
            if (fine != this.fine) {
                valueOrigin = value;
                pointerOrigin = lastPointer;
                this.fine = fine;
            }
            double step = translation ? (fine ? .1 : 1) / PIXELS_PER_BLOCK : (fine ? 1 : 5);
            lastPointer = displacement;
            value = valueOrigin + Math.rint((displacement - pointerOrigin) / step) * step;
            return value;
        }
    }

    /** Accumulate successive signed changes across the angular seam. */
    static double accumulatedAngle(double accumulated, Vec3 previous, Vec3 next, Vec3 axis) {
        double delta = Math.toDegrees(Math.atan2(axis.dot(previous.cross(next)), previous.dot(next)));
        return accumulated + Mth.wrapDegrees(delta);
    }

    static double component(Vec3 v, int axis) {
        return axis == 0 ? v.x : axis == 1 ? v.y : v.z;
    }

    static Vec3 withComponent(Vec3 v, int axis, double value) {
        return new Vec3(axis == 0 ? value : v.x, axis == 1 ? value : v.y, axis == 2 ? value : v.z);
    }

    private BearingEditControls() {}
}
