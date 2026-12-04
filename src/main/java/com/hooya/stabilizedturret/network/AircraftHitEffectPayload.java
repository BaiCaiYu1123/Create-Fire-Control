package com.hooya.stabilizedturret.network;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.client.AircraftHitParticles;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.UUID;

public record AircraftHitEffectPayload(ResourceLocation dimension, UUID body, Vec3 localCenter, Vec3 worldCenter,
                                       float scale) implements CustomPacketPayload {
    public static final int MOTION_INTERVAL = 2;
    public static final double MAX_VIEW_DISTANCE = 20_000.0;
    public static final Type<AircraftHitEffectPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "aircraft_hit_effect"));
    public static final StreamCodec<RegistryFriendlyByteBuf, AircraftHitEffectPayload> STREAM_CODEC = StreamCodec.of(
            (buffer, payload) -> {
                buffer.writeResourceLocation(payload.dimension);
                buffer.writeUUID(payload.body);
                writeVec(buffer, payload.localCenter);
                writeVec(buffer, payload.worldCenter);
                buffer.writeFloat(payload.scale);
            },
            buffer -> new AircraftHitEffectPayload(buffer.readResourceLocation(), buffer.readUUID(),
                    readVec(buffer), readVec(buffer), buffer.readFloat()));

    private static void writeVec(RegistryFriendlyByteBuf buffer, Vec3 vector) {
        buffer.writeDouble(vector.x);
        buffer.writeDouble(vector.y);
        buffer.writeDouble(vector.z);
    }

    private static Vec3 readVec(RegistryFriendlyByteBuf buffer) {
        return new Vec3(buffer.readDouble(), buffer.readDouble(), buffer.readDouble());
    }

    public static void handle(AircraftHitEffectPayload payload, IPayloadContext context) {
        if (FMLEnvironment.dist == Dist.CLIENT) context.enqueueWork(() -> AircraftHitParticles.start(payload));
    }

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }

    public record SmokeOnly(AircraftHitEffectPayload effect) implements CustomPacketPayload {
        public static final Type<SmokeOnly> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "aircraft_hit_smoke"));
        public static final StreamCodec<RegistryFriendlyByteBuf, SmokeOnly> STREAM_CODEC =
                AircraftHitEffectPayload.STREAM_CODEC.map(SmokeOnly::new, SmokeOnly::effect);

        public static void handle(SmokeOnly payload, IPayloadContext context) {
            AircraftHitEffectPayload.handle(payload.effect, context);
        }

        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record Motion(ResourceLocation dimension, UUID body, Vec3 worldCenter) implements CustomPacketPayload {
        public static final Type<Motion> TYPE = new Type<>(
                ResourceLocation.fromNamespaceAndPath(StabilizedTurret.MOD_ID, "aircraft_hit_motion"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Motion> STREAM_CODEC = StreamCodec.of(
                (buffer, payload) -> {
                    buffer.writeResourceLocation(payload.dimension);
                    buffer.writeUUID(payload.body);
                    writeVec(buffer, payload.worldCenter);
                },
                buffer -> new Motion(buffer.readResourceLocation(), buffer.readUUID(), readVec(buffer)));

        public static void handle(Motion payload, IPayloadContext context) {
            if (FMLEnvironment.dist == Dist.CLIENT) context.enqueueWork(() -> AircraftHitParticles.motion(payload));
        }

        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }
}
