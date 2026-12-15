package com.hooya.stabilizedturret.content.bearing;

import dev.ryanhcode.sable.api.physics.PhysicsPipeline;
import dev.ryanhcode.sable.api.physics.constraint.ConstraintJointAxis;
import dev.ryanhcode.sable.api.physics.constraint.GenericConstraintConfiguration;
import dev.ryanhcode.sable.api.physics.constraint.GenericConstraintHandle;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.Set;

public final class BearingHinge {
    private static final Set<ConstraintJointAxis> STANDARD_LOCKS = Set.of(
            ConstraintJointAxis.LINEAR_X, ConstraintJointAxis.LINEAR_Y, ConstraintJointAxis.LINEAR_Z,
            ConstraintJointAxis.ANGULAR_Y, ConstraintJointAxis.ANGULAR_Z);
    // Retained for the predictor's reinforced-joint comparison fixture.
    private static final double STOCK_ANGULAR_FREQUENCY = 2 * Math.PI * 550;
    static final double POSITION_STIFFNESS = 8 * STOCK_ANGULAR_FREQUENCY * STOCK_ANGULAR_FREQUENCY;
    static final double POSITION_DAMPING = POSITION_STIFFNESS * 0.04;

    private BearingHinge() {}

    /** Advance a local anchor by at most one block per second, including during a motor handoff. */
    public static boolean advanceAnchor(Vector3d anchor, Vector3dc target, double timeStep) {
        double step = Math.max(0, timeStep);
        double distance = anchor.distance(target);
        if (distance <= step) {
            anchor.set(target);
            return true;
        }
        anchor.lerp(target, step / distance);
        return false;
    }

    public static @Nullable GenericConstraintHandle create(PhysicsPipeline pipeline, @Nullable ServerSubLevel parent,
            ServerSubLevel child, Vector3dc parentAnchor, Vector3dc childAnchor,
            Quaterniondc parentFrame, Quaterniondc childFrame) {
        var hinge = pipeline.addConstraint(parent, child, new GenericConstraintConfiguration(
                parentAnchor, childAnchor, parentFrame, childFrame, STANDARD_LOCKS));
        if (hinge == null || !hinge.isValid()) return hinge;
        try {
            hinge.setContactsEnabled(false);
            return hinge;
        } catch (RuntimeException failure) {
            if (hinge.isValid()) hinge.remove();
            throw failure;
        }
    }
}
