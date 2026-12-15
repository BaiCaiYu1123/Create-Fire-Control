package com.hooya.stabilizedturret.content.magazine;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/** Shared local pose. Offsets in tenths of a pixel, scale in twentieths, reflection after rotation. */
public record FoldingMagazineAdjustment(int heightTenths, int forwardTenths, int rightTenths,
                                        Rotation rotation, int scaleUnits, int mirrorAxes) {
    static final int LEGACY_ROLL_STEP = 225;
    static final int FULL_TURN = 3600;
    public static final int NORMAL_SCALE = 20, MIN_SCALE = 10, MAX_SCALE = 40;
    public static final FoldingMagazineAdjustment DEFAULT = new FoldingMagazineAdjustment(0, 0, 0, 0, NORMAL_SCALE);
    private static final int MIRROR_X = 1;
    private static final int MIRROR_Y = 2;
    private static final int MIRROR_Z = 4;
    private static final double EPSILON = 1e-12;

    /** Local rotation before mirror, independent of the mounting face. */
    public record Rotation(double x, double y, double z, double w) {
        public Rotation {
            double norm = Math.sqrt(x * x + y * y + z * z + w * w);
            if (!Double.isFinite(norm) || norm < EPSILON) {
                x = y = z = 0;
                w = 1;
            } else {
                // Avoid changing saved unit-quaternion bits on each read or offset adjustment.
                if (Math.abs(norm - 1) > 1e-15) {
                    x /= norm;
                    y /= norm;
                    z /= norm;
                    w /= norm;
                }
                x = snap(x);
                y = snap(y);
                z = snap(z);
                w = snap(w);
                // q and -q are equivalent. Use one sign for equality and storage.
                if (w < 0 || (w == 0 && (x != 0 ? x < 0 : y != 0 ? y < 0 : z < 0))) {
                    x = snap(-x);
                    y = snap(-y);
                    z = snap(-z);
                    w = snap(-w);
                }
            }
        }

        private static double snap(double value) {
            if (Math.abs(value) < EPSILON) return 0;
            return Math.abs(Math.abs(value) - 1) < EPSILON ? Math.copySign(1, value) : value;
        }

        private static Rotation fromLegacyRoll(int tenths) {
            double half = Math.toRadians(Math.floorMod(tenths, FULL_TURN) / 20.0);
            return new Rotation(0, 0, -Math.sin(half), Math.cos(half));
        }

        private Vec3 apply(Vec3 vector) {
            double tx = 2 * (y * vector.z - z * vector.y);
            double ty = 2 * (z * vector.x - x * vector.z);
            double tz = 2 * (x * vector.y - y * vector.x);
            return new Vec3(vector.x + w * tx + (y * tz - z * ty),
                vector.y + w * ty + (z * tx - x * tz),
                vector.z + w * tz + (x * ty - y * tx));
        }
    }

    public FoldingMagazineAdjustment(int heightTenths, int forwardTenths, int rightTenths, int rollTenths, int scaleUnits) {
        this(heightTenths, forwardTenths, rightTenths, Rotation.fromLegacyRoll(rollTenths), scaleUnits);
    }

    public FoldingMagazineAdjustment(int heightTenths, int forwardTenths, int rightTenths, Rotation rotation, int scaleUnits) {
        this(heightTenths, forwardTenths, rightTenths, rotation, scaleUnits, 0);
    }

    public FoldingMagazineAdjustment {
        heightTenths = Math.clamp(heightTenths, -160, 160);
        forwardTenths = Math.clamp(forwardTenths, -160, 160);
        rightTenths = Math.clamp(rightTenths, -160, 160);
        scaleUnits = Math.clamp(scaleUnits, MIN_SCALE, MAX_SCALE);
        mirrorAxes &= MIRROR_X | MIRROR_Y | MIRROR_Z;
    }

    public double scale() { return scaleUnits / 20.0; }

    private Vec3 localOffsetTenths() { return new Vec3(rightTenths, heightTenths, -forwardTenths); }

    public Vec3 offset(FoldingMagazineOrientation facing) {
        return facing.vector(localOffsetTenths().scale(1.0 / 160));
    }

    Vec3 transform(Vec3 vector) { return reflect(rotation.apply(vector), mirrorAxes); }

    public int rollTenths() {
        return Math.floorMod((int) Math.round(Math.toDegrees(-2 * Math.atan2(rotation.z, rotation.w)) * 10), FULL_TURN);
    }

    public FoldingMagazineAdjustment translate(Vec3 blockAxis, FoldingMagazineOrientation facing, int tenths) {
        Vec3 movement = facing.localVector(blockAxis).scale(tenths);
        return withOffset(localOffsetTenths().add(movement), mirrorAxes);
    }

    public int offsetAlong(Vec3 blockAxis, FoldingMagazineOrientation facing) {
        return (int) localOffsetTenths().dot(facing.localVector(blockAxis));
    }

    public FoldingMagazineAdjustment withScale(int units) {
        return new FoldingMagazineAdjustment(heightTenths, forwardTenths, rightTenths, rotation, units, mirrorAxes);
    }

    private static int mirrorBit(Direction normal, FoldingMagazineOrientation facing) {
        Vec3 localNormal = facing.localVector(Vec3.atLowerCornerOf(normal.getNormal()));
        return switch (Direction.getNearest(localNormal.x, localNormal.y, localNormal.z).getAxis()) {
            case X -> MIRROR_X;
            case Y -> MIRROR_Y;
            case Z -> MIRROR_Z;
        };
    }

    public boolean mirrored(Direction normal, FoldingMagazineOrientation facing) {
        return (mirrorAxes & mirrorBit(normal, facing)) != 0;
    }

    public FoldingMagazineAdjustment mirrorAcross(Direction normal, FoldingMagazineOrientation facing) {
        int axis = mirrorBit(normal, facing);
        // Reflections are applied after rotation. This also reflects the current translation.
        return withOffset(reflect(localOffsetTenths(), axis), mirrorAxes ^ axis);
    }

    /** Editor angles use the build grid, before reflection. Keep the precise quaternion for other edits. */
    public Vec3 gridAngles(FoldingMagazineOrientation facing) {
        Vec3 v = facing.vector(new Vec3(rotation.x, rotation.y, rotation.z));
        double x = v.x, y = v.y, z = v.z, w = rotation.w;
        double sinY = 2 * (x * z + y * w);
        // At ±90° the first and last angles are coupled. Use Z = 0 for a stable equivalent pose.
        if (Math.abs(sinY) >= 1 - EPSILON)
            return new Vec3(Math.toDegrees(2 * Math.atan2(x, w)), Math.copySign(90, sinY), 0);
        return new Vec3(Math.toDegrees(Math.atan2(2 * (x * w - y * z), 1 - 2 * (x * x + y * y))),
            Math.toDegrees(Math.asin(sinY)),
            Math.toDegrees(Math.atan2(2 * (z * w - x * y), 1 - 2 * (y * y + z * z))));
    }

    public FoldingMagazineAdjustment withGridAngles(FoldingMagazineOrientation facing, Vec3 degrees) {
        var q = new Quaterniond().rotationXYZ(Math.toRadians(degrees.x), Math.toRadians(degrees.y), Math.toRadians(degrees.z));
        Vec3 v = facing.localVector(new Vec3(q.x, q.y, q.z));
        return new FoldingMagazineAdjustment(heightTenths, forwardTenths, rightTenths, new Rotation(v.x, v.y, v.z, q.w), scaleUnits, mirrorAxes);
    }

    public boolean reversesWinding() {
        return (Integer.bitCount(mirrorAxes) & 1) != 0;
    }

    private FoldingMagazineAdjustment withOffset(Vec3 local, int axes) {
        return new FoldingMagazineAdjustment((int) local.y, -(int) local.z, (int) local.x, rotation, scaleUnits, axes);
    }

    private static Vec3 reflect(Vec3 vector, int axes) {
        if (axes == 0) return vector;
        return new Vec3((axes & MIRROR_X) == 0 ? vector.x : -vector.x,
            (axes & MIRROR_Y) == 0 ? vector.y : -vector.y,
            (axes & MIRROR_Z) == 0 ? vector.z : -vector.z);
    }

    public FoldingMagazineAdjustment rotateAroundFace(Direction face, FoldingMagazineOrientation facing, int tenths) {
        Vec3 axis = rotationAxis(face, facing);
        // Prepend the rotation so the hit face is fixed in block space, even after earlier adjustments.
        Quaterniond result = new Quaterniond().rotationAxis(Math.toRadians(-tenths / 10.0), axis.x, axis.y, axis.z)
            .mul(rotation.x(), rotation.y(), rotation.z(), rotation.w());
        return new FoldingMagazineAdjustment(heightTenths, forwardTenths, rightTenths,
            new Rotation(result.x, result.y, result.z, result.w), scaleUnits, mirrorAxes);
    }

    private Vec3 rotationAxis(Direction face, FoldingMagazineOrientation facing) {
        // Conjugating a rotation by a reflection changes its axial vector by det(S) * S.
        Vec3 axis = reflect(facing.localVector(Vec3.atLowerCornerOf(face.getNormal())), mirrorAxes);
        return reversesWinding() ? axis.reverse() : axis;
    }

    static FoldingMagazineAdjustment read(CompoundTag tag) {
        int scale = tag.contains("Scale", Tag.TAG_INT) ? tag.getInt("Scale") : DEFAULT.scaleUnits;
        if (tag.contains("Rotation", Tag.TAG_COMPOUND)) {
            var q = tag.getCompound("Rotation");
            return new FoldingMagazineAdjustment(tag.getInt("HeightTenths"), tag.getInt("ForwardTenths"),
                    tag.getInt("RightTenths"), new Rotation(q.getDouble("X"), q.getDouble("Y"), q.getDouble("Z"),
                    q.getDouble("W")), scale, tag.getInt("MirrorAxes"));
        }
        if (tag.contains("RollTenths", Tag.TAG_INT)) {
            return new FoldingMagazineAdjustment(tag.getInt("HeightTenths"), tag.getInt("ForwardTenths"),
                    tag.getInt("RightTenths"), tag.getInt("RollTenths"), scale);
        }
        return new FoldingMagazineAdjustment(Math.clamp(tag.getInt("Height"), -16, 16) * 10,
                Math.clamp(tag.getInt("Forward"), -16, 16) * 10, Math.clamp(tag.getInt("Right"), -16, 16) * 10,
                (tag.getInt("Roll") & 15) * LEGACY_ROLL_STEP, scale);
    }

    CompoundTag write() {
        var tag = new CompoundTag();
        tag.putInt("HeightTenths", heightTenths);
        tag.putInt("ForwardTenths", forwardTenths);
        tag.putInt("RightTenths", rightTenths);
        tag.putInt("RollTenths", rollTenths());
        var q = new CompoundTag();
        q.putDouble("X", rotation.x);
        q.putDouble("Y", rotation.y);
        q.putDouble("Z", rotation.z);
        q.putDouble("W", rotation.w);
        tag.put("Rotation", q);
        if (mirrorAxes != 0) tag.putInt("MirrorAxes", mirrorAxes);
        tag.putInt("Scale", scaleUnits);
        return tag;
    }
}
