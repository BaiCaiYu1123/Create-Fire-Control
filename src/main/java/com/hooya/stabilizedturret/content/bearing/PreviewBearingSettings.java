package com.hooya.stabilizedturret.content.bearing;

import com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** One device's complete override. Defaults remain owned by the host computer. */
public record PreviewBearingSettings(double depression, double elevation, double speed,
                                    boolean reversed, boolean headHidden, Vec3 offset, YawLimits limits,
                                    @Nullable Vec3 pivotOffset, int geometryRevision) {
    public PreviewBearingSettings(double depression, double elevation, double speed,
                                  boolean reversed, boolean headHidden, Vec3 offset, YawLimits limits) {
        this(depression, elevation, speed, reversed, headHidden, offset, limits, null, -1);
    }

    public PreviewBearingSettings withOffsets(Vec3 offset, @Nullable Vec3 pivotOffset) {
        return withGeometry(offset, pivotOffset, -1);
    }

    public PreviewBearingSettings withGeometry(Vec3 offset, @Nullable Vec3 pivotOffset, int revision) {
        return new PreviewBearingSettings(depression, elevation, speed, reversed, headHidden,
                offset, limits, pivotOffset, revision);
    }

    public boolean finite() {
        return Double.isFinite(depression) && Double.isFinite(elevation) && Double.isFinite(speed)
                && offset != null && finite(offset) && (pivotOffset == null || finite(pivotOffset)) && limits != null;
    }

    private static boolean finite(Vec3 vector) {
        return Double.isFinite(vector.x) && Double.isFinite(vector.y) && Double.isFinite(vector.z);
    }

    public PreviewBearingSettings clamped() {
        double max = pivotOffset == null ? 20 : CustomBearingSettings.MAX_OFFSET;
        return new PreviewBearingSettings(Math.clamp(depression, 0, 90), Math.clamp(elevation, 0, 89),
                Math.clamp(speed, 0, 720), reversed, headHidden, clamp(offset, max), limits,
                pivotOffset == null ? null : clamp(pivotOffset, max), geometryRevision);
    }

    private static Vec3 clamp(Vec3 offset, double max) {
        return new Vec3(Math.clamp(offset.x, -max, max), Math.clamp(offset.y, -max, max),
                Math.clamp(offset.z, -max, max));
    }

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putDouble("Depression", depression); tag.putDouble("Elevation", elevation);
        tag.putDouble("Speed", speed); tag.putBoolean("Reversed", reversed);
        tag.putBoolean("HeadHidden", headHidden);
        tag.putDouble("OffsetX", offset.x); tag.putDouble("OffsetY", offset.y); tag.putDouble("OffsetZ", offset.z);
        if (pivotOffset != null) {
            tag.putDouble("PivotX", pivotOffset.x);
            tag.putDouble("PivotY", pivotOffset.y);
            tag.putDouble("PivotZ", pivotOffset.z);
            tag.putInt("GeometryRevision", geometryRevision);
        }
        limits.save(tag);
        return tag;
    }

    public static PreviewBearingSettings load(CompoundTag tag) {
        return new PreviewBearingSettings(tag.getDouble("Depression"), tag.getDouble("Elevation"),
                tag.getDouble("Speed"), tag.getBoolean("Reversed"), tag.getBoolean("HeadHidden"),
                new Vec3(tag.getDouble("OffsetX"), tag.getDouble("OffsetY"), tag.getDouble("OffsetZ")),
                YawLimits.load(tag), tag.contains("PivotX", Tag.TAG_ANY_NUMERIC)
                        ? new Vec3(tag.getDouble("PivotX"), tag.getDouble("PivotY"), tag.getDouble("PivotZ")) : null,
                tag.contains("GeometryRevision", Tag.TAG_ANY_NUMERIC) ? tag.getInt("GeometryRevision") : -1);
    }
}
