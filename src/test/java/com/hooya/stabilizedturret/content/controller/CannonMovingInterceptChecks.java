package com.hooya.stabilizedturret.content.controller;

import net.minecraft.world.phys.Vec3;

public final class CannonMovingInterceptChecks {
    private CannonMovingInterceptChecks() {
    }

    public static void main(String[] args) {
        fastIncomingTargetStaysInFrontOfGun();
        stationaryTargetRetainsNormalFlightTime();
        unreachableRecedingTargetHasNoFalseSolution();
        highArcUsesLaterDescendingIntercept();
        highArcUsesExactDragAndMovingFrames();
        highArcRespectsProjectileLifetime();
    }

    private static void fastIncomingTargetStaysInFrontOfGun() {
        MovingTargetIntercept.Solution solution =
                MovingTargetIntercept.solve(
                        Vec3.ZERO, Vec3.ZERO, 4.0, 0.0, 0.0, false, 1200.0,
                        new Vec3(0.0, 0.0, 600.0),
                        new Vec3(0.0, 0.0, -12.0));
        require(solution != null, "fast incoming target must be interceptable");
        requireNear(solution.flightTicks(), 37.5, 0.01,
                "incoming intercept time must include target closing speed");
        require(solution.target().z > 0.0,
                "incoming prediction must remain in front of the muzzle");
        require(solution.launchDirection().z > 0.99,
                "gun must not reverse toward the extrapolated post-passage position");
    }

    private static void stationaryTargetRetainsNormalFlightTime() {
        MovingTargetIntercept.Solution solution =
                MovingTargetIntercept.solve(
                        Vec3.ZERO, Vec3.ZERO, 4.0, 0.0, 0.0, false, 1200.0,
                        new Vec3(0.0, 0.0, 600.0),
                        Vec3.ZERO);
        require(solution != null, "stationary target must be interceptable");
        requireNear(solution.flightTicks(), 150.0, 0.01,
                "stationary intercept time must remain range / muzzle speed");
        require(solution.launchDirection().z > 0.99,
                "stationary target direction must remain unchanged");
    }

    private static void unreachableRecedingTargetHasNoFalseSolution() {
        MovingTargetIntercept.Solution solution =
                MovingTargetIntercept.solve(
                        Vec3.ZERO, Vec3.ZERO, 4.0, 0.0, 0.0, false, 1200.0,
                        new Vec3(0.0, 0.0, 100.0),
                        new Vec3(0.0, 0.0, 6.0));
        require(solution == null,
                "a faster receding target must not create a false rearward intercept");
    }

    private static void highArcUsesLaterDescendingIntercept() {
        var profile = profile(Vec3.ZERO, 0.0, false, 240);
        Vec3 target = new Vec3(130.0, 0.0, 0.0);
        var low = CannonBallisticsCompat.solveMovingTarget(profile, target, Vec3.ZERO);
        var high = CannonBallisticsCompat.solveHighArc(profile, target, Vec3.ZERO);
        require(low != null && high != null, "both paths must hit the target in range");
        require(low.flightTicks() < 40.0 && high.flightTicks() > 140.0,
                "high arc must select the later intercept");
        require(low.launchDirection().y < 0.3 && high.launchDirection().y > 0.9,
                "high arc must launch at a steeper angle");
        requireImpact(profile, high, target, Vec3.ZERO);
    }

    private static void highArcUsesExactDragAndMovingFrames() {
        Vec3 carrier = new Vec3(0.4, 0.13, -0.25);
        Vec3 targetVelocity = new Vec3(0.12, 0.04, 0.33);
        Vec3 launch = new Vec3(0.45, 0.87, 0.19).normalize();
        for (boolean quadratic : new boolean[]{false, true}) {
            var profile = profile(carrier, quadratic ? 0.018 : 0.014, quadratic, 240);
            double flightTicks = quadratic ? 78.25 : 98.75;
            Vec3 expected = flight(profile, launch, flightTicks).position();
            Vec3 target = expected.subtract(targetVelocity.scale(flightTicks));
            var high = CannonBallisticsCompat.solveHighArc(profile, target, targetVelocity);
            require(high != null, "moving high arc must survive exact drag refinement");
            requireNear(high.flightTicks(), flightTicks, 0.01, "exact swept intercept time");
            require(high.launchDirection().dot(launch) > 0.99999, "intercept must preserve the high launch angle");
            requireImpact(profile, high, target, targetVelocity);
        }
    }

    private static void highArcRespectsProjectileLifetime() {
        Vec3 nearbyLowerTarget = new Vec3(50.0, -10.0, 0.0);
        for (boolean quadratic : new boolean[]{false, true}) {
            var profile = profile(Vec3.ZERO, quadratic ? 0.008 : 0.0, quadratic, 24);
            require(CannonBallisticsCompat.solveLaunchDirection(profile, nearbyLowerTarget) != null,
                    "the low arc is reachable within the shortened lifetime");
            require(CannonBallisticsCompat.solveHighArc(profile, nearbyLowerTarget, Vec3.ZERO) == null,
                    "the short-lived high-arc solve must not return the descending low arc");
        }
    }

    private static CannonBallisticsCompat.ShotProfile profile(
            Vec3 carrierVelocity, double drag, boolean quadratic, int lifetime
    ) {
        return new CannonBallisticsCompat.ShotProfile(Vec3.ZERO, new Vec3(1, 0, 0), carrierVelocity,
                6.0, -0.08, drag, quadratic, "test", "test", 4, 1, lifetime, 0.0, 1.0, 0.0);
    }

    private static void requireImpact(
            CannonBallisticsCompat.ShotProfile profile, CannonBallisticsCompat.MovingTargetSolution solution,
            Vec3 target, Vec3 targetVelocity
    ) {
        var impact = flight(profile, solution.launchDirection(), solution.flightTicks());
        Vec3 predicted = target.add(targetVelocity.scale(solution.flightTicks()));
        require(impact.velocity().y < 0.0, "the high-arc shell must descend on impact");
        requireNear(impact.position().distanceTo(predicted), 0.0, 0.0011,
                "the real CBC segment must intersect the predicted target");
    }

    private static CannonProjectileFlight.Step flight(
            CannonBallisticsCompat.ShotProfile profile, Vec3 direction, double ticks
    ) {
        Vec3 position = profile.muzzle();
        Vec3 velocity = direction.scale(profile.muzzleSpeed()).add(profile.carrierVelocity());
        for (int tick = 0; tick < ticks; tick++) {
            var next = CannonProjectileFlight.step(
                    position, velocity, profile.gravity(), profile.drag(), profile.quadraticDrag());
            double fraction = Math.min(1.0, ticks - tick);
            position = position.lerp(next.position(), fraction);
            velocity = velocity.lerp(next.velocity(), fraction);
        }
        return new CannonProjectileFlight.Step(position, velocity);
    }

    private static void requireNear(
            double actual,
            double expected,
            double tolerance,
            String message
    ) {
        require(Math.abs(actual - expected) <= tolerance,
                message + ": expected=" + expected + ", actual=" + actual);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
