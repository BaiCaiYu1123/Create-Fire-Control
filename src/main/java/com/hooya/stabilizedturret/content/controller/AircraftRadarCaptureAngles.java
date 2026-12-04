package com.hooya.stabilizedturret.content.controller;

import io.netty.buffer.ByteBuf;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/** Total width and height, in degrees, of each square capture window. */
public record AircraftRadarCaptureAngles(double dogfight, double helmet) {
    public static final double MIN = 1.0;
    public static final double MAX = 90.0;
    public static final AircraftRadarCaptureAngles DEFAULT = new AircraftRadarCaptureAngles(5.0, 3.0);
    public static final StreamCodec<ByteBuf, AircraftRadarCaptureAngles> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.DOUBLE, AircraftRadarCaptureAngles::dogfight,
            ByteBufCodecs.DOUBLE, AircraftRadarCaptureAngles::helmet,
            AircraftRadarCaptureAngles::new);

    public AircraftRadarCaptureAngles {
        dogfight = clamp(dogfight, 5.0);
        helmet = clamp(helmet, 3.0);
    }

    void save(CompoundTag tag) {
        tag.putDouble("AircraftRadarDogfightAngle", dogfight);
        tag.putDouble("AircraftRadarHelmetAngle", helmet);
    }

    static AircraftRadarCaptureAngles load(CompoundTag tag) {
        return new AircraftRadarCaptureAngles(
                tag.contains("AircraftRadarDogfightAngle", Tag.TAG_ANY_NUMERIC)
                        ? tag.getDouble("AircraftRadarDogfightAngle") : DEFAULT.dogfight,
                tag.contains("AircraftRadarHelmetAngle", Tag.TAG_ANY_NUMERIC)
                        ? tag.getDouble("AircraftRadarHelmetAngle") : DEFAULT.helmet);
    }

    private static double clamp(double value, double fallback) {
        return Double.isFinite(value) ? Math.clamp(value, MIN, MAX) : fallback;
    }
}
