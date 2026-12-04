package com.hooya.stabilizedturret.content.controller;

import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/** The current search window in radar-local azimuth and elevation. */
public record AircraftRadarSector(AircraftRadarAngles angles, double centerAzimuth, double centerElevation) {
    public static final double MANUAL_SLEW_DEGREES_PER_TICK = 60.0 / 20.0;

    public AircraftRadarSector {
        double azimuthTravel = angles.maxAzimuth() * 0.5 - angles.searchHalfWidth();
        double elevationTravel = angles.maxElevation() * 0.5 - angles.searchHalfHeight();
        centerAzimuth = Math.clamp(centerAzimuth, -azimuthTravel, azimuthTravel);
        centerElevation = Math.clamp(centerElevation, -elevationTravel, elevationTravel);
    }

    public AircraftRadarSector slew(double horizontal, double vertical) {
        double scale = MANUAL_SLEW_DEGREES_PER_TICK / Math.max(1.0, Math.hypot(horizontal, vertical));
        return new AircraftRadarSector(angles, centerAzimuth + horizontal * scale, centerElevation + vertical * scale);
    }

    public boolean contains(Bearing bearing) {
        return inSearchWindow(resolveBearing(bearing));
    }

    public boolean withinMechanicalLimits(Bearing bearing) {
        return Math.abs(bearing.azimuth) <= angles.maxAzimuth() * 0.5
                && Math.abs(bearing.elevation) <= angles.maxElevation() * 0.5;
    }

    public Bearing resolveBearing(Bearing bearing) {
        if (Math.abs(bearing.elevation) == 90.0) return new Bearing(centerAzimuth, bearing.elevation);
        if (angles.maxElevation() <= 180.0 || inSearchWindow(bearing)) return bearing;

        // Pitch past vertical reaches the same direction with the yaw reversed.
        Bearing overPole = new Bearing(Mth.wrapDegrees(bearing.azimuth + 180.0),
                Math.copySign(180.0 - Math.abs(bearing.elevation), bearing.elevation));
        if (inSearchWindow(overPole)
                || (withinMechanicalLimits(overPole) && !withinMechanicalLimits(bearing))) return overPole;
        return bearing;
    }

    private boolean inSearchWindow(Bearing bearing) {
        return Math.abs(bearing.azimuth - centerAzimuth) <= angles.searchHalfWidth()
                && Math.abs(bearing.elevation - centerElevation) <= angles.searchHalfHeight();
    }

    public record Bearing(double azimuth, double elevation) {}

    public static AircraftRadarSector acquisitionPlot(AircraftRadarAngles limits, Frame frame, Vec3 direction, double angle) {
        var angles = new AircraftRadarAngles(limits.maxAzimuth(), limits.maxElevation(), angle, angle);
        var bearing = frame.bearing(direction);
        return new AircraftRadarSector(angles, bearing.azimuth, bearing.elevation);
    }

    /** A square view from the pilot's camera, oriented using the aircraft's up vector. */
    public record CaptureWindow(Vec3 origin, Frame frame, double halfExtent) {
        public static CaptureWindow of(Vec3 origin, Vec3 direction, Vec3 aircraftUp, double angle) {
            return new CaptureWindow(origin, Frame.of(direction, aircraftUp), Math.tan(Math.toRadians(angle * 0.5)));
        }

        public Vec3 corner(int horizontal, int vertical) {
            return origin.add(frame.forward)
                    .add(frame.right.scale(horizontal * halfExtent))
                    .add(frame.up.scale(vertical * halfExtent));
        }

        public boolean contains(Vec3 point) {
            Vec3 offset = point.subtract(origin);
            double depth = offset.dot(frame.forward);
            double limit = depth * halfExtent;
            return depth > 0.0 && Math.abs(offset.dot(frame.right)) <= limit
                    && Math.abs(offset.dot(frame.up)) <= limit;
        }
    }

    public record Frame(Vec3 forward, Vec3 up, Vec3 right) {
        private static final Vec3 WORLD_UP = new Vec3(0, 1, 0);

        public static Frame horizonAligned(Vec3 forward) {
            return of(forward, WORLD_UP);
        }

        public static Frame of(Vec3 forward, Vec3 up) {
            Vec3 aim = forward.normalize();
            Vec3 right = aim.cross(up).normalize();
            if (right.lengthSqr() < 1.0e-8) {
                Vec3 referenceUp = Math.abs(aim.y) > 0.9 ? new Vec3(0, 0, -1) : WORLD_UP;
                right = aim.cross(referenceUp).normalize();
            }
            return new Frame(aim, right.cross(aim), right);
        }

        public Bearing bearing(Vec3 offset) {
            double ahead = offset.dot(forward);
            double lateral = offset.dot(right);
            return new Bearing(Math.toDegrees(Math.atan2(lateral, ahead)),
                    Math.toDegrees(Math.atan2(offset.dot(up), Math.hypot(ahead, lateral))));
        }

        public Vec3 direction(double azimuth, double elevation) {
            double yaw = Math.toRadians(azimuth);
            double pitch = Math.toRadians(elevation);
            return forward.scale(Math.cos(pitch) * Math.cos(yaw))
                    .add(right.scale(Math.cos(pitch) * Math.sin(yaw)))
                    .add(up.scale(Math.sin(pitch)));
        }
    }
}
