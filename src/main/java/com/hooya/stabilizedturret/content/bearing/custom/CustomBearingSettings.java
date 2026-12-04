package com.hooya.stabilizedturret.content.bearing.custom;

import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;

/** Positions are in blocks along the containing level's XYZ axes. Angles are in degrees. */
public record CustomBearingSettings(Mode mode, boolean hidden, Vec3 offset, Vec3 pivotOffset,
                                    double angle, double yaw, double tilt, double axisTwist, Vec3 restAngles,
                                    Drive drive, boolean rotateAxisWithStructure) {
    public enum Mode { DYNAMIC, PHYSICAL }

    public record Drive(double negativeLimit, double positiveLimit, double rpm, boolean wingBearingMode) {
        public static final double MAX_RPM = 256;
        public static final Drive DEFAULT = new Drive(-20, 20, 30, false);

        public Drive(double negativeLimit, double positiveLimit, double rpm) {
            this(negativeLimit, positiveLimit, rpm, true);
        }

        public Drive {
            negativeLimit = finiteClamp(negativeLimit, -180, 0, -20);
            positiveLimit = finiteClamp(positiveLimit, 0, 180, 20);
            rpm = finiteClamp(rpm, 0, MAX_RPM, 30);
        }

        public double limit(double angle) {
            if (!Double.isFinite(angle)) return 0;
            return wingBearingMode ? Mth.clamp(angle, negativeLimit, positiveLimit) : Mth.wrapDegrees(angle);
        }

        public double redstoneTarget(int signal) {
            return (signal < 0 ? negativeLimit : positiveLimit) * (Math.abs(signal) / 15.0);
        }

        public double advance(double angle, double target, double speedDegPerSecond) {
            if (!wingBearingMode) return advanceUnbounded(angle, target, speedDegPerSecond);
            double step = speedDegPerSecond / 20;
            return angle + Mth.clamp(limit(target) - angle, -step, step);
        }

        static double advanceUnbounded(double angle, double target, double speedDegPerSecond) {
            double step = speedDegPerSecond / 20;
            return Mth.wrapDegrees(angle + Mth.clamp(Mth.wrapDegrees(target - angle), -step, step));
        }

        private static double finiteClamp(double value, double min, double max, double fallback) {
            return Double.isFinite(value) ? Mth.clamp(value, min, max) : fallback;
        }
    }

    public static final double MAX_OFFSET = 32;
    public static final CustomBearingSettings DEFAULT = new CustomBearingSettings(
            Mode.DYNAMIC, false, Vec3.ZERO, Vec3.ZERO, 0, 0, 0);

    public CustomBearingSettings(Mode mode, boolean hidden, Vec3 offset, Vec3 pivotOffset,
                                 double angle, double yaw, double tilt) {
        this(mode, hidden, offset, pivotOffset, angle, yaw, tilt, 0, Vec3.ZERO, Drive.DEFAULT, false);
    }

    public CustomBearingSettings {
        offset = bounded(offset);
        pivotOffset = bounded(pivotOffset);
        // Keep the positive stop distinct from the negative stop across mode changes.
        if (drive.wingBearingMode || angle != 180) angle = drive.limit(angle);
        yaw = degrees(yaw);
        tilt = degrees(tilt);
        axisTwist = degrees(axisTwist);
        restAngles = new Vec3(degrees(restAngles.x), degrees(restAngles.y), degrees(restAngles.z));
    }

    public CustomBearingSettings withMode(Mode mode) {
        return new CustomBearingSettings(mode, hidden, offset, pivotOffset, angle, yaw, tilt, axisTwist, restAngles, drive,
                rotateAxisWithStructure);
    }

    public CustomBearingSettings withHidden(boolean hidden) {
        return new CustomBearingSettings(mode, hidden, offset, pivotOffset, angle, yaw, tilt, axisTwist, restAngles, drive,
                rotateAxisWithStructure);
    }

    public CustomBearingSettings withRotateAxisWithStructure(boolean follow) {
        return new CustomBearingSettings(mode, hidden, offset, pivotOffset, angle, yaw, tilt, axisTwist, restAngles, drive, follow);
    }

    public CustomBearingSettings withPosition(Vec3 offset, Vec3 pivotOffset) {
        return new CustomBearingSettings(mode, hidden, offset, pivotOffset, angle, yaw, tilt, axisTwist, restAngles, drive,
                rotateAxisWithStructure);
    }

    public CustomBearingSettings withAxisAngles(double yaw, double tilt, double twist) {
        return new CustomBearingSettings(mode, hidden, offset, pivotOffset, angle, yaw, tilt, twist, restAngles, drive,
                rotateAxisWithStructure);
    }

    public CustomBearingSettings withRestAngles(Vec3 rotation) {
        return new CustomBearingSettings(mode, hidden, offset, pivotOffset, angle, yaw, tilt, axisTwist, rotation, drive,
                rotateAxisWithStructure);
    }

    public CustomBearingSettings withAngle(double angle) {
        return new CustomBearingSettings(mode, hidden, offset, pivotOffset, angle, yaw, tilt, axisTwist, restAngles, drive,
                rotateAxisWithStructure);
    }

    public CustomBearingSettings withTransform(CustomBearingSettings source) {
        return new CustomBearingSettings(mode, hidden, source.offset, source.pivotOffset, angle, source.yaw,
                source.tilt, source.axisTwist, source.restAngles, drive, rotateAxisWithStructure);
    }

    public CustomBearingSettings withDrive(Drive drive) {
        return new CustomBearingSettings(mode, hidden, offset, pivotOffset, angle, yaw, tilt, axisTwist, restAngles, drive,
                rotateAxisWithStructure);
    }

    public boolean hasSameTransform(CustomBearingSettings other) {
        return offset.equals(other.offset) && pivotOffset.equals(other.pivotOffset) && restAngles.equals(other.restAngles)
                && angle == other.angle && yaw == other.yaw && tilt == other.tilt && axisTwist == other.axisTwist;
    }

    public Vec3 pivot(Direction facing) {
        return restPivot(facing).add(offset);
    }

    public Vec3 restPivot(Direction facing) {
        return mountPoint(facing).add(pivotOffset);
    }

    Vec3 childJointOffset(Direction facing) {
        Vec3 childAxis = rotate(axis(facing), restRotation().conjugate());
        return restPivot(facing).subtract(childAxis.scale(0.001f));
    }

    public static Vec3 mountPoint(Direction facing) {
        return Vec3.atLowerCornerOf(facing.getNormal()).scale(-15.0 / 32);
    }

    public static Quaterniond mountingRotation(Direction facing) {
        return switch (facing) {
            case UP -> new Quaterniond();
            case DOWN -> new Quaterniond().rotationAxis(Math.PI, 1, 0, 0);
            case NORTH -> new Quaterniond().rotationAxis(-Math.PI / 2, 1, 0, 0);
            case SOUTH -> new Quaterniond().rotationAxis(Math.PI / 2, 1, 0, 0);
            case WEST -> new Quaterniond().rotationAxis(Math.PI / 2, 0, 0, 1);
            case EAST -> new Quaterniond().rotationAxis(-Math.PI / 2, 0, 0, 1);
        };
    }

    public static Direction positiveRedstoneSide(Direction facing) {
        return switch (facing) {
            case UP -> Direction.NORTH;
            case DOWN -> Direction.SOUTH;
            default -> Direction.UP;
        };
    }

    public Vec3 axis(Direction facing) {
        double azimuth = Math.toRadians(yaw);
        double inclination = Math.toRadians(tilt);
        double horizontal = Math.sin(inclination);
        Vec3 axis = new Vec3(Math.sin(azimuth) * horizontal, Math.cos(inclination), Math.cos(azimuth) * horizontal);
        return rotate(axis, mountingRotation(facing));
    }

    public Quaterniond axisRotation(Direction facing) {
        return mountingRotation(facing).rotateY(Math.toRadians(yaw)).rotateX(Math.toRadians(tilt))
                .rotateY(Math.toRadians(axisTwist));
    }

    public CustomBearingSettings withAxisRotation(Direction facing, Quaterniondc orientation) {
        Quaterniond local = mountingRotation(facing).conjugate().mul(orientation);
        Vector3d normal = local.transform(new Vector3d(0, 1, 0));
        double horizontal = Math.hypot(normal.x, normal.z);
        double nextTilt = Math.atan2(horizontal, normal.y);
        double nextYaw = horizontal > 1e-9 ? Math.atan2(normal.x, normal.z) : Math.toRadians(yaw);
        if (tilt < 0 && horizontal > 1e-9) {
            nextYaw = Mth.wrapDegrees(Math.toDegrees(nextYaw) + 180) * Math.PI / 180;
            nextTilt = -nextTilt;
        }
        Vector3d twist = new Quaterniond().rotationY(nextYaw).rotateX(nextTilt).conjugate().mul(local)
                .transform(new Vector3d(0, 0, 1));
        return withAxisAngles(Math.toDegrees(nextYaw), Math.toDegrees(nextTilt), Math.toDegrees(Math.atan2(twist.x, twist.z)));
    }

    public Quaterniond rotation(Direction facing, double angle) {
        Vec3 axis = axis(facing);
        return new Quaterniond().rotationAxis(Math.toRadians(angle), axis.x, axis.y, axis.z);
    }

    public Quaterniond restRotation() {
        return new Quaterniond().rotationXYZ(Math.toRadians(restAngles.x), Math.toRadians(restAngles.y),
                Math.toRadians(restAngles.z));
    }

    public Quaterniond structureRotation(Direction facing, double angle) {
        return rotation(facing, angle).mul(restRotation());
    }

    public CustomBearingSettings rotateStructure(Direction facing, double motorAngle, Quaterniondc delta) {
        Quaterniond motor = rotation(facing, motorAngle);
        if (rotateAxisWithStructure) {
            return withRestAngles(eulerAngles(restRotation().premul(delta)))
                    .withAxisRotation(facing, axisRotation(facing).premul(delta));
        }
        var rest = new Quaterniond(motor).conjugate().mul(delta).mul(motor).mul(restRotation());
        return withRestAngles(eulerAngles(rest));
    }

    public static Vec3 eulerAngles(Quaterniondc orientation) {
        // XYZ decomposition with a defined representation at the two singularities.
        var x = orientation.transform(new Vector3d(1, 0, 0));
        var y = orientation.transform(new Vector3d(0, 1, 0));
        var z = orientation.transform(new Vector3d(0, 0, 1));
        double cosY = Math.hypot(z.y, z.z);
        double pitch = Math.atan2(z.x, cosY);
        double roll = cosY > 1e-9 ? Math.atan2(-z.y, z.z) : Math.atan2(y.z, y.y);
        double yaw = cosY > 1e-9 ? Math.atan2(-y.x, x.x) : 0;
        return new Vec3(Math.toDegrees(roll), Math.toDegrees(pitch), Math.toDegrees(yaw));
    }

    public Vec3 transform(Vec3 rest, Direction facing, Quaterniondc rotation) {
        Vec3 pivot = restPivot(facing);
        return pivot.add(offset).add(rotate(rest.subtract(pivot), rotation));
    }

    public static Vec3 rotate(Vec3 point, Quaterniondc rotation) {
        return vec(rotation.transform(vector(point)));
    }

    public static Vector3d vector(Vec3 point) {
        return new Vector3d(point.x, point.y, point.z);
    }

    public static Vec3 vec(org.joml.Vector3dc point) {
        return new Vec3(point.x(), point.y(), point.z());
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putBoolean("Physical", mode == Mode.PHYSICAL);
        tag.putBoolean("Hidden", hidden);
        putVector(tag, "Offset", offset);
        putVector(tag, "PivotOffset", pivotOffset);
        tag.putDouble("Angle", angle);
        tag.putDouble("Yaw", yaw);
        tag.putDouble("Tilt", tilt);
        tag.putDouble("AxisTwist", axisTwist);
        putVector(tag, "Rest", restAngles);
        tag.putDouble("NegativeLimit", drive.negativeLimit);
        tag.putDouble("PositiveLimit", drive.positiveLimit);
        tag.putDouble("SpeedRpm", drive.rpm);
        tag.putBoolean("WingBearingMode", drive.wingBearingMode);
        tag.putBoolean("RotateAxisWithStructure", rotateAxisWithStructure);
        return tag;
    }

    public static CustomBearingSettings load(CompoundTag tag) {
        Drive defaults = Drive.DEFAULT;
        return new CustomBearingSettings(tag.getBoolean("Physical") ? Mode.PHYSICAL : Mode.DYNAMIC,
                tag.getBoolean("Hidden"), getVector(tag, "Offset"), getVector(tag, "PivotOffset"),
                tag.getDouble("Angle"), tag.getDouble("Yaw"), tag.getDouble("Tilt"), tag.getDouble("AxisTwist"), getVector(tag, "Rest"),
                new Drive(numberOr(tag, "NegativeLimit", defaults.negativeLimit),
                        numberOr(tag, "PositiveLimit", defaults.positiveLimit),
                        numberOr(tag, "SpeedRpm", defaults.rpm), tag.contains("WingBearingMode", Tag.TAG_BYTE)
                                ? tag.getBoolean("WingBearingMode") : tag.getBoolean("LimitsEnabled")),
                tag.getBoolean("RotateAxisWithStructure"));
    }

    private static double numberOr(CompoundTag tag, String key, double fallback) {
        return tag.contains(key, Tag.TAG_ANY_NUMERIC) ? tag.getDouble(key) : fallback;
    }

    private static void putVector(CompoundTag tag, String key, Vec3 vec) {
        tag.putDouble(key + "X", vec.x);
        tag.putDouble(key + "Y", vec.y);
        tag.putDouble(key + "Z", vec.z);
    }

    private static Vec3 getVector(CompoundTag tag, String key) {
        return new Vec3(tag.getDouble(key + "X"), tag.getDouble(key + "Y"), tag.getDouble(key + "Z"));
    }

    private static Vec3 bounded(Vec3 value) {
        return new Vec3(coordinate(value.x), coordinate(value.y), coordinate(value.z));
    }

    private static double coordinate(double value) {
        return Double.isFinite(value) ? Mth.clamp(value, -MAX_OFFSET, MAX_OFFSET) : 0;
    }

    private static double degrees(double value) {
        return Double.isFinite(value) ? Mth.clamp(value, -180, 180) : 0;
    }
}
