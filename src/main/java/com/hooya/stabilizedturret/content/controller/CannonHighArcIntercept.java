package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.content.controller.CannonBallisticsCompat.MovingTargetSolution;
import com.hooya.stabilizedturret.content.controller.CannonBallisticsCompat.ShotProfile;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** Finds the late, descending intercept through CBC's swept tick segments. */
final class CannonHighArcIntercept {
    private static final double ANGLE_STEP = 1.0e-4;
    private static final double HIT_ERROR_SQR = 1.0e-6;
    private static final double[] QUADRATIC_DRAG_SEEDS = {0.6, 1.0, 0.25, 0.0};

    private CannonHighArcIntercept() {}

    static @Nullable MovingTargetSolution solve(
            ShotProfile profile, Vec3 target, Vec3 targetVelocity, int lifetime
    ) {
        if (!finite(target) || !finite(targetVelocity) || !finite(profile.muzzle())
                || !finite(profile.carrierVelocity()) || !Double.isFinite(profile.drag())
                || !Double.isFinite(profile.gravity()) || !(profile.gravity() < 0.0)
                || !Double.isFinite(profile.muzzleSpeed()) || !(profile.muzzleSpeed() > 1.0e-5)
                || lifetime < 1) return null;
        Vec3 displacement = target.subtract(profile.muzzle());
        if (!profile.quadraticDrag() || profile.drag() <= 0.0) {
            Launch seed = linearSeed(profile, displacement, targetVelocity, lifetime,
                    Math.clamp(profile.drag(), 0.0, 1.0));
            return seed == null ? null : validate(profile, target, targetVelocity, seed);
        }
        for (double scale : QUADRATIC_DRAG_SEEDS) {
            double drag = Math.min(0.999, scale * profile.drag() * profile.muzzleSpeed());
            Launch seed = linearSeed(profile, displacement, targetVelocity, lifetime, drag);
            if (seed == null) {
                // The linear approximation can put the late root beyond the
                // lifetime even when the exact drag model has a reachable arc.
                seed = new Launch(required(profile, displacement, targetVelocity, lifetime, drag)
                        .normalize(), lifetime);
            }
            MovingTargetSolution solution = refine(profile, target, targetVelocity, lifetime, seed);
            if (solution != null) return solution;
        }
        return null;
    }

    private static @Nullable Launch linearSeed(
            ShotProfile profile, Vec3 displacement, Vec3 targetVelocity, int lifetime, double drag
    ) {
        double retained = 1.0 - drag;
        double halfStep = 1.0 - 0.5 * drag;
        double velocityResponse = 1.0;
        double gravityVelocity = 0.0;
        double reach = 0.0;
        Vec3 required = displacement;
        Launch latest = null;
        for (int tick = 0; tick < lifetime; tick++) {
            double responseStep = velocityResponse * halfStep;
            double gravityStep = gravityVelocity * halfStep + 0.5 * profile.gravity();
            double reachStep = responseStep * profile.muzzleSpeed();
            Vec3 requiredStep = targetVelocity.subtract(profile.carrierVelocity().scale(responseStep))
                    .add(0, -gravityStep, 0);
            double endReach = reach + reachStep;
            Vec3 endRequired = required.add(requiredStep);
            if (endRequired.lengthSqr() >= endReach * endReach) {
                double fraction = risingCrossing(required, requiredStep, reach, reachStep);
                if (Double.isFinite(fraction)) {
                    Vec3 direction = required.add(requiredStep.scale(fraction)).normalize();
                    double launchY = direction.y * profile.muzzleSpeed() + profile.carrierVelocity().y;
                    if (launchY > 0.0 && responseStep * launchY + gravityStep < 0.0) {
                        latest = new Launch(direction, tick + fraction);
                    }
                }
            }
            // Even the highest possible projectile is now below the target,
            // with a vertical separation that cannot decrease again.
            if (endRequired.y > endReach && requiredStep.y >= reachStep
                    && (drag == 0.0 || targetVelocity.y >= profile.gravity() / drag)) break;
            reach = endReach;
            required = endRequired;
            velocityResponse *= retained;
            gravityVelocity = gravityVelocity * retained + profile.gravity();
        }
        return latest;
    }

    private static double risingCrossing(Vec3 start, Vec3 step, double reach, double reachStep) {
        // Both the displacement required at impact and the reach provided
        // by muzzle speed are affine within one CBC movement segment.
        // Minimize their squared difference before bracketing the late root.
        double a = step.lengthSqr() - reachStep * reachStep;
        double b = start.dot(step) - reach * reachStep;
        double c = start.lengthSqr() - reach * reach;
        double low = a > 0.0 ? Math.clamp(-b / a, 0.0, 1.0) : 0.0;
        if (!((a * low + 2.0 * b) * low + c < 0.0)) return Double.NaN;
        double high = 1.0;
        for (int iteration = 0; iteration < 28; iteration++) {
            double middle = (low + high) * 0.5;
            if ((a * middle + 2.0 * b) * middle + c < 0.0) {
                low = middle;
            } else {
                high = middle;
            }
        }
        return (low + high) * 0.5;
    }

    private static Vec3 required(
            ShotProfile profile, Vec3 displacement, Vec3 targetVelocity, double time, double drag
    ) {
        return MovingTargetIntercept.requiredVelocity(
                displacement.add(targetVelocity.scale(time)), time, profile.gravity(), drag)
                .subtract(profile.carrierVelocity());
    }

    private static @Nullable MovingTargetSolution refine(
            ShotProfile profile, Vec3 target, Vec3 targetVelocity, int lifetime, Launch seed
    ) {
        Vec3 displacement = target.subtract(profile.muzzle());
        Launch launch = seed;
        for (int iteration = 0; iteration < 12; iteration++) {
            Vec3 direction = launch.direction();
            if (direction.lengthSqr() < 1.0e-8) return null;
            double ticks = launch.ticks();
            Sample sample = sample(profile, direction, ticks);
            Vec3 miss = displacement.add(targetVelocity.scale(ticks)).subtract(sample.position());
            if (miss.lengthSqr() <= HIT_ERROR_SQR) return validate(profile, target, targetVelocity, launch);
            Vec3 side = lateral(direction);
            Vec3 up = direction.cross(side);
            Vec3 sideDerivative = directionDerivative(profile, launch, sample, side);
            Vec3 upDerivative = directionDerivative(profile, launch, sample, up);
            Vec3 tickDerivative = sample.movement().subtract(targetVelocity);
            Vec3 normal = sideDerivative.cross(upDerivative);
            double determinant = normal.dot(tickDerivative);
            if (!Double.isFinite(determinant) || Math.abs(determinant) < 1.0e-9) return null;
            double sideStep = miss.dot(upDerivative.cross(tickDerivative)) / determinant;
            double upStep = miss.dot(tickDerivative.cross(sideDerivative)) / determinant;
            double tickStep = miss.dot(normal) / determinant;
            double scale = Math.min(1.0, Math.min(0.30 / Math.hypot(sideStep, upStep),
                    Math.max(2.0, ticks * 0.35) / Math.abs(tickStep)));
            if (!Double.isFinite(scale)) return null;
            Vec3 next = direction.add(side.scale(sideStep * scale)).add(up.scale(upStep * scale)).normalize();
            launch = new Launch(next, Math.clamp(ticks + tickStep * scale, 0.25, lifetime));
        }
        return validate(profile, target, targetVelocity, launch);
    }

    private static @Nullable MovingTargetSolution validate(
            ShotProfile profile, Vec3 target, Vec3 targetVelocity, Launch launch
    ) {
        Vec3 direction = launch.direction();
        Vec3 initialVelocity = direction.scale(profile.muzzleSpeed()).add(profile.carrierVelocity());
        if (initialVelocity.y <= 0.0) return null;
        Sample impact = sample(profile, direction, launch.ticks());
        Vec3 predicted = target.add(targetVelocity.scale(launch.ticks()));
        double missSquared = impact.position().distanceToSqr(predicted.subtract(profile.muzzle()));
        if (!(missSquared <= HIT_ERROR_SQR) || !(impact.movement().y < 0.0)) return null;
        if (profile.quadraticDrag() && profile.drag() > 0.0) {
            // Refinement can converge on the other root. At the late root,
            // moving the intercept later requires increasing launch speed.
            Vec3 side = lateral(direction);
            Vec3 normal = directionDerivative(profile, launch, impact, side)
                    .cross(directionDerivative(profile, launch, impact, direction.cross(side)));
            Vec3 radial = sample(profile, direction.scale(1.0 + ANGLE_STEP), launch.ticks())
                    .position().subtract(impact.position());
            if (!(normal.dot(radial) * normal.dot(impact.movement().subtract(targetVelocity)) < 0.0)) {
                return null;
            }
        }
        return new MovingTargetSolution(predicted, direction, launch.ticks());
    }

    private static Vec3 lateral(Vec3 direction) {
        Vec3 side = new Vec3(-direction.z, 0.0, direction.x);
        return side.lengthSqr() < 1.0e-8 ? new Vec3(1, 0, 0) : side.normalize();
    }

    private static Vec3 directionDerivative(ShotProfile profile, Launch launch, Sample base, Vec3 axis) {
        Vec3 perturbed = launch.direction().add(axis.scale(ANGLE_STEP)).normalize();
        return sample(profile, perturbed, launch.ticks()).position()
                .subtract(base.position()).scale(1.0 / ANGLE_STEP);
    }

    private static Sample sample(ShotProfile profile, Vec3 launch, double ticks) {
        Vec3 position = Vec3.ZERO;
        Vec3 velocity = launch.scale(profile.muzzleSpeed()).add(profile.carrierVelocity());
        int impactTick = (int) Math.ceil(ticks);
        for (int tick = 1; tick < impactTick; tick++) {
            CannonProjectileFlight.Step step = CannonProjectileFlight.step(
                    position, velocity, profile.gravity(), profile.drag(), profile.quadraticDrag());
            position = step.position();
            velocity = step.velocity();
        }
        Vec3 movement = CannonProjectileFlight.step(
                position, velocity, profile.gravity(), profile.drag(), profile.quadraticDrag())
                .position().subtract(position);
        return new Sample(position.add(movement.scale(ticks - impactTick + 1.0)), movement);
    }

    private static boolean finite(Vec3 value) {
        return value != null && Double.isFinite(value.x) && Double.isFinite(value.y) && Double.isFinite(value.z);
    }

    private record Launch(Vec3 direction, double ticks) {}

    private record Sample(Vec3 position, Vec3 movement) {}
}
