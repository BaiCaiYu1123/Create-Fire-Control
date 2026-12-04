package com.hooya.stabilizedturret.content.controller;

import io.netty.buffer.ByteBuf;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/** Configured total angles, in degrees. The search window fits inside the mechanical limits. */
public record AircraftRadarAngles(double maxAzimuth, double maxElevation, double searchAzimuth, double searchElevation) {
    public static final double MIN_AZIMUTH = 10.0;
    public static final double MIN_ELEVATION = 2.0;
    public static final double MAX_LIMIT = 280.0;
    public static final double MAX_SEARCH = 180.0;
    public static final AircraftRadarAngles DEFAULT = new AircraftRadarAngles(240.0, 240.0, 140.0, 140.0);

    public static final StreamCodec<ByteBuf, AircraftRadarAngles> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.DOUBLE, AircraftRadarAngles::maxAzimuth,
            ByteBufCodecs.DOUBLE, AircraftRadarAngles::maxElevation,
            ByteBufCodecs.DOUBLE, AircraftRadarAngles::searchAzimuth,
            ByteBufCodecs.DOUBLE, AircraftRadarAngles::searchElevation,
            AircraftRadarAngles::new);

    public boolean isFinite() {
        return Double.isFinite(maxAzimuth) && Double.isFinite(maxElevation)
                && Double.isFinite(searchAzimuth) && Double.isFinite(searchElevation);
    }

    AircraftRadarAngles clamped() {
        return new AircraftRadarAngles(
                clamp(maxAzimuth, MIN_AZIMUTH, MAX_LIMIT, DEFAULT.maxAzimuth),
                clamp(maxElevation, MIN_ELEVATION, MAX_LIMIT, DEFAULT.maxElevation),
                clamp(searchAzimuth, MIN_AZIMUTH, MAX_SEARCH, DEFAULT.searchAzimuth),
                clamp(searchElevation, MIN_ELEVATION, MAX_SEARCH, DEFAULT.searchElevation));
    }

    public double searchHalfWidth() { return Math.min(searchAzimuth, maxAzimuth) * 0.5; }
    public double searchHalfHeight() { return Math.min(searchElevation, maxElevation) * 0.5; }

    void save(CompoundTag tag) {
        tag.putDouble("AircraftRadarMaxAzimuth", maxAzimuth);
        tag.putDouble("AircraftRadarMaxElevation", maxElevation);
        tag.putDouble("AircraftRadarSearchAzimuth", searchAzimuth);
        tag.putDouble("AircraftRadarSearchElevation", searchElevation);
    }

    static AircraftRadarAngles load(CompoundTag tag) {
        // Older saves use a horizontal half-angle and a vertical total angle for search.
        double legacyAzimuth = read(tag, "AircraftRadarHorizontalHalfAngle", DEFAULT.searchAzimuth * 0.5) * 2.0;
        double legacyElevation = read(tag, "AircraftRadarVerticalAngle", DEFAULT.searchElevation);
        return new AircraftRadarAngles(
                read(tag, "AircraftRadarMaxAzimuth", DEFAULT.maxAzimuth),
                read(tag, "AircraftRadarMaxElevation", DEFAULT.maxElevation),
                read(tag, "AircraftRadarSearchAzimuth", legacyAzimuth),
                read(tag, "AircraftRadarSearchElevation", legacyElevation)).clamped();
    }

    private static double read(CompoundTag tag, String key, double fallback) {
        return tag.contains(key, Tag.TAG_ANY_NUMERIC) ? tag.getDouble(key) : fallback;
    }

    private static double clamp(double value, double minimum, double maximum, double fallback) {
        return Double.isFinite(value) ? Math.clamp(value, minimum, maximum) : fallback;
    }
}
